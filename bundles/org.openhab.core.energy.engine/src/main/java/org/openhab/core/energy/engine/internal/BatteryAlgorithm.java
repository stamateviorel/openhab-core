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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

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
import org.openhab.core.library.types.QuantityType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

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

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public BatteryAlgorithm(Map<String, Object> properties) {
        this(BatterySettings.fromProperties(properties));
    }

    BatteryAlgorithm(BatterySettings settings) {
        this.settings = settings;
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
            BatteryPlanner.Plan plan = new BatteryPlanner(current).plan(new BatteryPlanner.Input(
                    gridWatts.getAsDouble(), state.measuredWatts(), bound(battery.minPower(), Double.NEGATIVE_INFINITY),
                    bound(battery.maxPower(), Double.POSITIVE_INFINITY), state.stateOfCharge(),
                    battery.hasStateOfCharge(), reserve));
            decisions.add(new Decision(battery.id(), ControlAction.watts(plan.watts()), ID, battery.priority(),
                    plan.protective() ? DecisionKind.DEVICE_PROTECTION : DecisionKind.OPTIMIZATION, plan.reason()));
        }
        return decisions;
    }

    private static double bound(@Nullable QuantityType<?> limit, double unbounded) {
        if (limit == null) {
            return unbounded;
        }
        OptionalDouble watts = EngineUnits.watts(limit);
        return watts.isPresent() ? watts.getAsDouble() : unbounded;
    }
}
