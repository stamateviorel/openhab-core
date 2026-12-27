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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.support.BatterySettings;

/**
 * A battery the engine steers goes back to neutral when the engine stops, and only then.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryNeutralOnStopTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);

    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -4000, 4000, "Battery_SoC");

    private EnergyEngine engine(Map<String, Object> configuration, String reportedSetpoint) {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", -1500).put("Battery_SoC",
                new org.openhab.core.library.types.DecimalType(50));
        reader.put("Battery_Setpoint", org.openhab.core.types.UnDefType.NULL);
        if (!reportedSetpoint.isEmpty()) {
            reader.put("Battery_Setpoint", new org.openhab.core.library.types.StringType(reportedSetpoint));
        }
        EnergyEngine engine = EnergyEngine.create(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(sink);
        engine.registerAlgorithm(new BatteryAlgorithm(BatterySettings.defaults()));
        return engine;
    }

    private List<Decision> neutrals() {
        return sink.dispatched().stream().filter(decision -> decision.action().equals(ControlAction.watts(0))).toList();
    }

    @Test
    public void stoppingTheEngineSendsTheBatteryToNeutralOnce() {
        EnergyEngine engine = engine(Map.of("shadow", false), "-1500 W");

        engine.setStopped(true);
        engine.runCycleNow();
        engine.runCycleNow();

        assertThat(neutrals(), hasSize(1));
        assertThat(neutrals().get(0).participantId(), is("battery"));
        assertThat(neutrals().get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
    }

    @Test
    public void aStopFromConfigurationIsNoticedByTheFirstHaltedCycle() {
        EnergyEngine engine = engine(Map.of("shadow", false, "stopped", true), "-1500 W");

        engine.runCycleNow();
        engine.runCycleNow();

        assertThat(neutrals(), hasSize(1));
    }

    @Test
    public void releasingAndStoppingAgainSendsNeutralAgain() {
        EnergyEngine engine = engine(Map.of("shadow", false), "-1500 W");

        engine.setStopped(true);
        engine.setStopped(false);
        engine.setStopped(true);

        assertThat(neutrals(), hasSize(2));
    }

    @Test
    public void inShadowModeNothingIsWritten() {
        EnergyEngine engine = engine(Map.of("shadow", true), "-1500 W");

        engine.setStopped(true);
        engine.runCycleNow();

        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aBatteryTheEngineKeepsInShadowIsLeftAlone() {
        EnergyEngine engine = engine(Map.of("shadow", false, "shadowedParticipants", "battery"), "-1500 W");

        engine.setStopped(true);

        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aBatteryThatIsAlreadyAtZeroIsNotWrittenTo() {
        EnergyEngine engine = engine(Map.of("shadow", false), "0 W");

        engine.setStopped(true);

        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aBatteryTheEngineSentToNeutralGetsItsSetpointBackOnceTheGuardLetsAChangeThrough() {
        EnergyEngine engine = engine(Map.of("shadow", false), "-1500 W");
        engine.runCycleNow();
        assertThat(sink.dispatched().stream().map(Decision::action).toList(), contains(ControlAction.watts(-1500)));

        engine.setShadow(true);
        engine.setShadow(false);
        engine.runCycleNow();
        clock.advance(BatterySettings.defaults().minInterval().plusSeconds(1));
        engine.runCycleNow();

        assertThat(sink.dispatched().stream().map(Decision::action).toList(),
                contains(ControlAction.watts(-1500), ControlAction.watts(0), ControlAction.watts(-1500)));
    }

    @Test
    public void shuttingTheEngineDownAlsoSendsTheBatteryToNeutral() {
        EnergyEngine engine = engine(Map.of("shadow", false), "-1500 W");

        engine.deactivate();

        assertThat(neutrals(), hasSize(1));
    }
}
