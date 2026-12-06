/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.core.energy.engine.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Steers every home battery that declares a control Item. See {@link BatteryPlanner} for what it asks of a battery
 * and {@link BatterySettings} for what can be configured. Like every algorithm it is silent in shadow mode: its
 * decisions are logged and published but nothing is written.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class BatteryAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "battery";

    private volatile BatterySettings settings;
    private volatile Supplier<Optional<SlotSeries>> prices = Optional::empty;
    private volatile Supplier<Optional<ForecastSeries>> solar = Optional::empty;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public BatteryAlgorithm(Map<String, Object> properties) {
        this(BatterySettings.fromProperties(properties));
    }

    BatteryAlgorithm(BatterySettings settings) {
        this.settings = settings;
    }

    /** Binds the price plane that tells the cheap hours from the dear ones. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPriceRegistry(EnergyPriceRegistry registry) {
        prices = () -> {
            try {
                return Optional.of(registry.effectiveConsumptionPrice().toEnergyUnit(Units.KILOWATT_HOUR).values());
            } catch (PriceCompositionException e) {
                return Optional.empty();
            }
        };
    }

    /** Unbinds the price plane. */
    protected void unsetPriceRegistry(EnergyPriceRegistry registry) {
        prices = Optional::empty;
    }

    /** Binds the forecast plane whose solar forecast tells how much the battery will fill by itself. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecastRegistry(ForecastRegistry registry) {
        solar = () -> registry.getSeries(ForecastRole.SOLAR_PRODUCTION);
    }

    /** Unbinds the forecast plane. */
    protected void unsetForecastRegistry(ForecastRegistry registry) {
        solar = Optional::empty;
    }

    /** Takes the series of a test in place of the planes. */
    void setSeriesSources(Supplier<Optional<SlotSeries>> priceSource, Supplier<Optional<ForecastSeries>> solarSource) {
        prices = priceSource;
        solar = solarSource;
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = BatterySettings.fromProperties(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        QuantityType<?> grid = context.gridPower();
        OptionalDouble gridWatts = grid == null ? OptionalDouble.empty() : EngineUnits.watts(grid);
        if (gridWatts.isEmpty() || context.measurementsStale()) {
            return List.of();
        }
        BatterySettings current = settings;
        List<Decision> decisions = new ArrayList<>();
        for (ParticipantState state : context.providers()) {
            Optional<EnergyProvider> maybeProvider = state.provider();
            if (maybeProvider.isEmpty() || maybeProvider.get().role() != ProviderRole.BATTERY
                    || !maybeProvider.get().isControllable() || !state.hasMeasurement()) {
                continue;
            }
            EnergyProvider battery = maybeProvider.get();
            Double reading = context.batteryReservePercent();
            OptionalDouble reserve = reading == null ? OptionalDouble.empty() : OptionalDouble.of(reading);
            double minWatts = bound(battery.minPower(), Double.NEGATIVE_INFINITY);
            double maxWatts = bound(battery.maxPower(), Double.POSITIVE_INFINITY);
            BatteryPriceStrategy.Request price = priceRequest(current, context, state, maxWatts);
            BatteryPlanner.Plan plan = new BatteryPlanner(current)
                    .plan(new BatteryPlanner.Input(gridWatts.getAsDouble(), state.measuredWatts(), minWatts, maxWatts,
                            state.stateOfCharge(), battery.hasStateOfCharge(), reserve, price));
            decisions.add(new Decision(battery.id(), ControlAction.watts(plan.watts()), ID, battery.priority(),
                    plan.protective() ? DecisionKind.DEVICE_PROTECTION : DecisionKind.OPTIMIZATION, plan.reason()));
        }
        return decisions;
    }

    /**
     * Asks the price plane, if the site wants it. Without a state of charge the battery cannot be planned against
     * the hours, so it is left on self-consumption.
     */
    private BatteryPriceStrategy.Request priceRequest(BatterySettings current, EnergyContext context,
            ParticipantState state, double maxWatts) {
        Double soc = state.stateOfCharge();
        if (!current.priceAware() || soc == null) {
            return BatteryPriceStrategy.Request.NONE;
        }
        Optional<SlotSeries> series = prices.get();
        if (series.isEmpty()) {
            return BatteryPriceStrategy.Request.NONE;
        }
        Optional<ForecastSeries> forecast = solar.get();
        return new BatteryPriceStrategy(current).request(context.timestamp(), series.get(),
                forecast.isEmpty() ? null : (from, to) -> solarKwh(forecast.get(), from, to), soc,
                Double.isFinite(maxWatts) ? Math.max(0, maxWatts) : 0);
    }

    /** Adds up the forecast solar energy between two instants, taking the share of a slot that overlaps. */
    private static double solarKwh(ForecastSeries forecast, Instant from, Instant to) {
        double total = 0;
        try {
            for (int i = 0; i < forecast.size(); i++) {
                Slot slot = forecast.slotAt(i);
                Instant start = slot.start().isAfter(from) ? slot.start() : from;
                Instant end = slot.end().isBefore(to) ? slot.end() : to;
                if (end.isAfter(start)) {
                    total += forecast.energyKilowattHoursAt(i) * Duration.between(start, end).toMillis()
                            / (double) slot.duration().toMillis();
                }
            }
        } catch (IllegalStateException e) {
            // a forecast in a unit that carries no energy says nothing about the battery
            return 0;
        }
        return total;
    }

    private static double bound(@Nullable QuantityType<?> limit, double unbounded) {
        if (limit == null) {
            return unbounded;
        }
        OptionalDouble watts = EngineUnits.watts(limit);
        return watts.isPresent() ? watts.getAsDouble() : unbounded;
    }
}
