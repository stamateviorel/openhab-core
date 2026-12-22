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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.allocation.SurplusAllocation;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;

/**
 * Whether a discharging home battery counts against the surplus a consumer may claim.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryDischargeTest {

    private static final Set<Integer> THREE_PHASES = Set.of(1, 2, 3);

    private static List<Decision> walk(EnergyContext context) {
        SurplusAllocation allocation = new SurplusAllocation(instantSwitching());
        new ControllableSurplusAlgorithm(allocation);
        return allocation.allocate(context);
    }

    private static EnergyContext dischargingBattery(BatteryDischarge choice, int evPriority) {
        EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY).withPriority(50);
        EnergyConsumer ev = holdingWallbox("ev", evPriority, 6, 16).withPhases(THREE_PHASES);
        // a running charger at 10 A, the grid at 0 W, the battery covering 3 kW of it
        return context(EnergyLevel.NORMAL).gridWatts(0).batteryDischarge(choice)
                .participant(ParticipantState.of(battery).withMeasuredWatts(-3000))
                .participant(ParticipantState.of(ev).withReportedState("10 A").withPhases(THREE_PHASES)
                        .withMeasuredWatts(6900).withLastChangedAt(T0.minus(Duration.ofHours(1))))
                .build();
    }

    @Test
    public void byDefaultADischargingBatteryFeedsARunningCharger() {
        assertThat(walk(dischargingBattery(BatteryDischarge.IGNORE, 90)), is(empty()));
        assertThat(dischargingBattery(BatteryDischarge.IGNORE, 90).signedSurplusWattsFor(90).getAsDouble(), is(0.0));
    }

    @Test
    public void subtractingTheDischargeLeavesTheChargerOnlyWhatThePanelsDeliver() {
        List<Decision> decisions = walk(dischargingBattery(BatteryDischarge.SUBTRACT, 10));

        // 6900 W of its own draw less 3000 W from the battery is 5.7 A, held at its 6 A minimum
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.amperes(6)));
        assertThat(dischargingBattery(BatteryDischarge.SUBTRACT, 10).signedSurplusWattsFor(10).getAsDouble(),
                is(-3000.0));
        assertThat(dischargingBattery(BatteryDischarge.SUBTRACT, 10).surplusWatts().getAsDouble(), is(0.0));
    }

    @Test
    public void byPriorityOnlyAConsumerOutrankingTheBatteryMayRunOnIt() {
        assertThat(walk(dischargingBattery(BatteryDischarge.PRIORITY, 10)), is(empty()));

        List<Decision> outranked = walk(dischargingBattery(BatteryDischarge.PRIORITY, 90));
        assertThat(outranked, hasSize(1));
        assertThat(outranked.get(0).action(), is(ControlAction.amperes(6)));
    }

    @Test
    public void theDischargeChoiceIsReadFromTheConfiguration() {
        assertThat(EnergyEngineConfiguration.defaults().batteryDischarge(), is(BatteryDischarge.IGNORE));
        assertThat(EnergyEngineConfiguration.fromProperties(Map.of("batteryDischarge", "subtract")).batteryDischarge(),
                is(BatteryDischarge.SUBTRACT));
        assertThat(EnergyEngineConfiguration.fromProperties(Map.of("batteryDischarge", "Priority")).batteryDischarge(),
                is(BatteryDischarge.PRIORITY));
        assertThat(EnergyEngineConfiguration.fromProperties(Map.of("batteryDischarge", "sometimes")).batteryDischarge(),
                is(BatteryDischarge.IGNORE));
    }
}
