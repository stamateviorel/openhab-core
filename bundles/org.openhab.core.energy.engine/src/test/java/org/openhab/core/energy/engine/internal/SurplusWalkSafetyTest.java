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
import java.time.Instant;
import java.util.List;
import java.util.Set;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.allocation.SurplusAllocation;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The surplus walk with commands in flight, lagging meters and switching delays.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SurplusWalkSafetyTest {

    private static final Set<Integer> THREE_PHASES = Set.of(1, 2, 3);

    private static ParticipantState idle(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("0 A").withPhases(consumer.phases());
    }

    private static EnergyConsumer ratedBoiler(String id, int priority) {
        SimpleProfile profile = new SimpleProfile(new QuantityType<Power>(3000, Units.WATT),
                new QuantityType<Power>(3000, Units.WATT), null, null, null, null, LevelGate.always());
        return EnergyConsumer.of(id, id + "_Switch", profile, priority).withMeasurement(id + "_Power");
    }

    private static List<Decision> walk(SteeringSettings settings, EnergyContext context) {
        SurplusAllocation allocation = new SurplusAllocation(settings);
        new ControllableSurplusAlgorithm(allocation);
        new DefaultSurplusAlgorithm(allocation);
        return allocation.allocate(context);
    }

    @Test
    public void aWallboxAwaitingItsCommandKeepsWhatItWasCommanded() {
        EnergyConsumer first = holdingWallbox("first", 1, 6, 16).withPhases(THREE_PHASES);
        EnergyConsumer second = holdingWallbox("second", 2, 6, 16).withPhases(THREE_PHASES);
        // 16 A was sent to the first wallbox and it has not started drawing yet
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(11040)
                .participant(idle(first).withPendingCommand(ControlAction.amperes(16))).participant(idle(second))
                .build();

        assertThat(walk(instantSwitching(), context), is(empty()));
    }

    @Test
    public void aLoadJustSwitchedOnIsBookedAtItsRatingWhileItsMeterCatchesUp() {
        EnergyConsumer first = ratedBoiler("first", 1);
        EnergyConsumer second = ratedBoiler("second", 2);
        // the first boiler was switched on 30 s ago; its plug meter still reads 0 W and the grid still exports
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(3000)
                .participant(ParticipantState.of(first).withReportedState("ON").withMeasuredWatts(0)
                        .withLastChangedAt(T0.minusSeconds(30)))
                .participant(ParticipantState.of(second).withReportedState("OFF").withMeasuredWatts(0)).build();

        assertThat(walk(instantSwitching(), context), is(empty()));
    }

    @Test
    public void aSwitchedLoadAwaitingItsCommandKeepsWhatItWasCommanded() {
        EnergyConsumer first = ratedBoiler("first", 1);
        EnergyConsumer second = ratedBoiler("second", 2);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(3000)
                .participant(ParticipantState.of(first).withReportedState("OFF").withMeasuredWatts(0)
                        .withPendingCommand(ControlAction.on()))
                .participant(ParticipantState.of(second).withReportedState("OFF").withMeasuredWatts(0)).build();

        assertThat(walk(instantSwitching(), context), is(empty()));
    }

    @Test
    public void aLoadIsSwitchedOnOnlyOnceTheSurplusHasLastedTheSwitchOnDelay() {
        SurplusAllocation allocation = new SurplusAllocation(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        ParticipantState off = ParticipantState.of(ratedBoiler("boiler", 1)).withReportedState("OFF")
                .withMeasuredWatts(0);

        assertThat(onOff.evaluate(at(T0, 4000, off)), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofSeconds(60)), 4000, off)), is(empty()));
        List<Decision> on = onOff.evaluate(at(T0.plus(SteeringSettings.DEFAULT_SWITCH_ON_DELAY), 4000, off));
        assertThat(on, hasSize(1));
        assertThat(on.get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void aLoadIsSwitchedOffOnlyOnceTheShortfallHasLastedTheSwitchOffDelay() {
        SurplusAllocation allocation = new SurplusAllocation(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        ParticipantState running = ParticipantState.of(ratedBoiler("boiler", 1)).withReportedState("ON")
                .withMeasuredWatts(3000).withLastChangedAt(T0.minus(Duration.ofHours(1)));

        // the site imports 2000 W: the boiler's own 3000 W would turn that into a 1000 W export only
        assertThat(onOff.evaluate(at(T0, -2000, running)), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(4)), -2000, running)), is(empty()));
        List<Decision> off = onOff.evaluate(at(T0.plus(SteeringSettings.DEFAULT_SWITCH_OFF_DELAY), -2000, running));
        assertThat(off, hasSize(1));
        assertThat(off.get(0).action(), is(ControlAction.off()));
    }

    private static EnergyContext at(Instant now, double gridWatts, ParticipantState state) {
        return EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(gridWatts).participant(state).build();
    }
}
