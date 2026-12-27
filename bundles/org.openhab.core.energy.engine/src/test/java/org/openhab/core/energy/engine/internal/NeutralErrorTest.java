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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.support.NeutralOnStop;
import org.openhab.core.library.types.DecimalType;

/**
 * What the engine changes when it stops writing to a battery is changed even when sending the neutral fails with an
 * error.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class NeutralErrorTest {

    private static final ControlAction CHARGE = ControlAction.watts(2000);

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -4000, 4000, "Battery_SoC");

    /** Charges the battery, and fails with an error when asked for its neutral. */
    private static final class BrokenBattery implements NeutralOnStop {

        @Override
        public String getId() {
            return "battery-steering";
        }

        @Override
        public int getPriority() {
            return 50;
        }

        @Override
        public List<Decision> evaluate(EnergyContext context) {
            return List.of(Decision.of("battery", CHARGE, getId(), getPriority()));
        }

        @Override
        public List<Decision> neutralDecisions(EnergyContext context) {
            throw new LinkageError("a class of the stopping bundle is gone");
        }
    }

    private final BrokenBattery broken = new BrokenBattery();

    private EnergyEngine engine() {
        reader.putWatts("Grid_Power", 0).putWatts("Battery_Power", 0).put("Battery_SoC", new DecimalType(50));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, battery));
        engine.addActuationSink(sink);
        engine.addAlgorithm(broken);
        engine.activate();
        return engine;
    }

    @Test
    public void theAlgorithmIsWithdrawn() {
        EnergyEngine engine = engine();

        assertThrows(LinkageError.class, () -> engine.removeAlgorithm(broken));

        assertThat(engine.algorithms(), is(empty()));
    }

    @Test
    public void shadowModeIsOnAndStaysOn() {
        EnergyEngine engine = engine();

        assertThrows(LinkageError.class, () -> engine.setShadow(true));
        engine.addActuationSink(new RecordingSink("other"));
        engine.runCycleNow();

        assertThat(engine.isShadow(), is(true));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void theNewWatchOnlyListApplies() {
        EnergyEngine engine = engine();
        Map<String, Object> watchOnly = new HashMap<>(withRecordingSink(Map.of("shadow", false)));
        watchOnly.put("shadowedParticipants", "battery");

        assertThrows(LinkageError.class, () -> engine.modified(watchOnly));
        engine.runCycleNow();

        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void theCommandTargetIsDropped() {
        EnergyEngine engine = engine();

        assertThrows(LinkageError.class, () -> engine.removeActuationSink(sink));
        engine.runCycleNow();

        assertThat(sink.dispatched(), is(empty()));
    }
}
