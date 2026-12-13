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
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.ToDoubleBiFunction;
import java.util.stream.Collectors;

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
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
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

    static final String STORAGE_NAME = "org.openhab.core.energy.battery";
    static final String LOAD_KEY = "houseLoad";
    static final String CORRECTION_KEY = "solarCorrection";

    private final BatteryWriteGuard guard = new BatteryWriteGuard();
    private final AtomicReference<@Nullable Instant> unusableSince = new AtomicReference<>();

    private volatile BatterySettings settings;
    private volatile Supplier<Optional<SlotSeries>> prices = Optional::empty;
    private volatile Supplier<Optional<ForecastSeries>> solar = Optional::empty;
    private volatile Supplier<ZoneId> zone = ZoneId::systemDefault;
    private volatile @Nullable Storage<Object> storage;
    private volatile HouseLoadProfile load = new HouseLoadProfile();
    private volatile SolarForecastCorrection correction = new SolarForecastCorrection();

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

    /** Binds the time zone the house load is learned in. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setTimeZoneProvider(TimeZoneProvider provider) {
        zone = provider::getTimeZone;
    }

    /** Unbinds the time zone provider. */
    protected void unsetTimeZoneProvider(TimeZoneProvider provider) {
        zone = ZoneId::systemDefault;
    }

    /** Binds the storage that keeps the learned house load and forecast correction over a restart. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStorageService(StorageService service) {
        Storage<Object> opened = service.getStorage(STORAGE_NAME, getClass().getClassLoader());
        if (opened.get(LOAD_KEY) instanceof HouseLoadProfile.State kept) {
            load = new HouseLoadProfile(kept);
        }
        if (opened.get(CORRECTION_KEY) instanceof SolarForecastCorrection.State kept) {
            correction = new SolarForecastCorrection(kept);
        }
        storage = opened;
    }

    /** Unbinds the storage. */
    protected void unsetStorageService(StorageService service) {
        storage = null;
    }

    /** Takes the learned figures of a test, and its time zone. */
    void setLearning(HouseLoadProfile profile, SolarForecastCorrection forecastCorrection, ZoneId timeZone) {
        load = profile;
        correction = forecastCorrection;
        zone = () -> timeZone;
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
        BatterySettings current = settings;
        guard.retain(context.providers().stream().map(ParticipantState::id).collect(Collectors.toSet()));
        if (gridWatts.isEmpty() || context.measurementsStale()) {
            return unusableReadings(context, current);
        }
        unusableSince.set(null);
        learn(context);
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
            BatteryFillPlanner.Now price = pricePlan(current, context, state, minWatts, maxWatts);
            BatteryPlanner.Plan plan = new BatteryPlanner(current).plan(new BatteryPlanner.Input(
                    gridWatts.getAsDouble(), state.measuredWatts(), minWatts, maxWatts, state.stateOfCharge(),
                    battery.hasStateOfCharge(), reserve, price, context.limits().totalBudgetWatts()));
            guard.admit(battery.id(), plan, context.timestamp(), current).ifPresent(
                    admitted -> decisions.add(new Decision(battery.id(), ControlAction.watts(admitted.watts()), ID,
                            battery.priority(), kindOf(admitted), admitted.reason())));
        }
        return decisions;
    }

    private static DecisionKind kindOf(BatteryPlanner.Plan plan) {
        if (plan.shaving()) {
            return DecisionKind.ELECTRICAL_LIMIT;
        }
        return plan.protective() ? DecisionKind.DEVICE_PROTECTION : DecisionKind.OPTIMIZATION;
    }

    /**
     * Holds the batteries where they are while the readings are unusable, and sends them back to neutral once they
     * have been unusable for the configured time. Nothing is known about the site then, so the setpoint of a moment
     * ago is as likely to be harmful as helpful.
     */
    private List<Decision> unusableReadings(EnergyContext context, BatterySettings current) {
        Instant now = context.timestamp();
        Instant since = unusableSince.updateAndGet(previous -> previous == null ? now : previous);
        if (since == null || Duration.between(since, now).compareTo(current.neutralTimeout()) < 0) {
            return List.of();
        }
        String reason = "no usable readings for " + Durations.describe(Duration.between(since, now))
                + ", back to neutral";
        List<Decision> decisions = new ArrayList<>();
        for (Decision decision : neutralDecisions(context, reason)) {
            if (!guard.isNeutral(decision.participantId())) {
                guard.sentNeutral(decision.participantId(), now);
                decisions.add(decision);
            }
        }
        return decisions;
    }

    /**
     * Returns the decisions that send every steered battery that is not already at zero back to neutral, which is what
     * the engine asks for when it stops.
     *
     * @param context a snapshot of the participants
     * @return one decision per battery that is not at neutral
     */
    List<Decision> neutralDecisions(EnergyContext context) {
        return neutralDecisions(context, "the energy manager stopped, back to neutral");
    }

    private List<Decision> neutralDecisions(EnergyContext context, String reason) {
        List<Decision> decisions = new ArrayList<>();
        for (ParticipantState state : context.providers()) {
            Optional<EnergyProvider> provider = state.provider();
            if (provider.isEmpty() || provider.get().role() != ProviderRole.BATTERY
                    || !provider.get().isControllable()) {
                continue;
            }
            ControlAction neutral = ControlAction.watts(0);
            String reported = state.reportedState();
            if (reported == null || !EngineAcknowledgementTracker.reportsExactly(neutral, reported)) {
                decisions.add(new Decision(provider.get().id(), neutral, ID, provider.get().priority(),
                        DecisionKind.DEVICE_PROTECTION, reason));
            }
        }
        return decisions;
    }

    /** Learns the house load and how far the solar forecast is off from what this cycle measured. */
    private void learn(EnergyContext context) {
        Instant now = context.timestamp();
        ZoneId timeZone = zone.get();
        boolean changed = load.observe(now, houseLoadWatts(context), timeZone);
        QuantityType<?> pv = context.pvPower();
        OptionalDouble pvWatts = pv == null ? OptionalDouble.empty() : EngineUnits.watts(pv);
        Optional<ForecastSeries> forecast = solar.get();
        if (forecast.isPresent()) {
            ForecastSeries series = forecast.get();
            Instant midnight = LocalDate.ofInstant(now, timeZone).atStartOfDay(timeZone).toInstant();
            double day = solarKwh(series, midnight, midnight.plus(Duration.ofDays(1)));
            double watts = solarKwh(series, now, now.plusSeconds(60)) * 60_000;
            changed |= correction.observe(now, pvWatts.isPresent() ? Math.max(0, pvWatts.getAsDouble()) : null, watts,
                    day, timeZone);
        }
        Storage<Object> kept = storage;
        if (changed && kept != null) {
            kept.put(LOAD_KEY, load.state());
            kept.put(CORRECTION_KEY, correction.state());
        }
    }

    /**
     * Returns the load the battery has to cover: the draw the engine does not steer, together with the metered
     * consumers it leaves alone, which draw the same whatever the battery plans.
     */
    static double houseLoadWatts(EnergyContext context) {
        double watts = context.uncontrolledLoadWatts();
        for (ParticipantState state : context.consumers()) {
            if (EngineProhibitions.isHandsOff(state) && state.hasMeasurement()) {
                watts += Math.max(0, state.measuredWatts());
            }
        }
        return watts;
    }

    /**
     * Plans the battery against the prices, if the site wants it. Without a state of charge, a capacity, prices or
     * a day of learned house load, the battery is left on self-consumption.
     */
    private BatteryFillPlanner.Now pricePlan(BatterySettings current, EnergyContext context, ParticipantState state,
            double minWatts, double maxWatts) {
        Double soc = state.stateOfCharge();
        Double capacity = current.capacityKwh();
        if (!current.priceAware() || soc == null || capacity == null) {
            return BatteryFillPlanner.Now.selfConsumption("");
        }
        Optional<SlotSeries> series = prices.get();
        HouseLoadProfile profile = load;
        if (series.isEmpty() || !profile.isReady()) {
            return BatteryFillPlanner.Now.selfConsumption("");
        }
        ZoneId timeZone = zone.get();
        Optional<ForecastSeries> forecast = solar.get();
        SolarForecastCorrection factor = correction;
        ToDoubleBiFunction<Instant, Instant> solarKwh = forecast.isEmpty() ? (from, to) -> 0
                : (from, to) -> solarKwh(forecast.get(), from, to) * factor.factor(from, timeZone);
        Double reading = context.batteryReservePercent();
        double reserve = current
                .effectiveReserve(reading == null ? OptionalDouble.empty() : OptionalDouble.of(reading));
        BatteryFillPlanner.Battery battery = new BatteryFillPlanner.Battery(capacity, soc, reserve, current.maxSoc(),
                current.efficiencyPercent(), Math.max(0, maxWatts), Math.max(0, -minWatts), current.minSpread());
        return new BatteryFillPlanner(context.timestamp(), series.get(), current.horizon(), solarKwh,
                (from, to) -> profile.kilowattHours(from, to, timeZone), battery).plan();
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
