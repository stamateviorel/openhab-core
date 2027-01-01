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
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.DemandPlanner;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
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
        SurplusAllocation allocation = SurplusAllocation.withSettings(settings);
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
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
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
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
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

    @Test
    public void aLoadSwitchedOnByHandKeepsTheFullSwitchOffDelay() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        EnergyConsumer boiler = ratedBoiler("boiler", 1);
        ParticipantState off = ParticipantState.of(boiler).withReportedState("OFF").withMeasuredWatts(0);
        ParticipantState on = ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000);
        Instant byHand = T0.plus(Duration.ofHours(2));

        assertThat(onOff.evaluate(at(T0, -2000, off)), is(empty()));
        assertThat(onOff.evaluate(at(byHand.minus(Duration.ofMinutes(1)), -2000, off)), is(empty()));
        assertThat(onOff.evaluate(at(byHand, -2000, on)), is(empty()));
        assertThat(onOff.evaluate(at(byHand.plus(Duration.ofMinutes(4)), -2000, on)), is(empty()));
        List<Decision> stop = onOff.evaluate(at(byHand.plus(SteeringSettings.DEFAULT_SWITCH_OFF_DELAY), -2000, on));
        assertThat(stop, hasSize(1));
        assertThat(stop.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aLoadSwitchedOffByHandKeepsTheFullSwitchOnDelay() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        EnergyConsumer boiler = ratedBoiler("boiler", 1);
        ParticipantState off = ParticipantState.of(boiler).withReportedState("OFF").withMeasuredWatts(0);
        ParticipantState on = ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000);
        Instant byHand = T0.plus(Duration.ofMinutes(10));

        assertThat(onOff.evaluate(at(T0, 4000, off)), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(SteeringSettings.DEFAULT_SWITCH_ON_DELAY), 4000, off)), hasSize(1));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(3)), 1000, on)), is(empty()));
        assertThat(onOff.evaluate(at(byHand, 4000, off)), is(empty()));
        assertThat(onOff.evaluate(at(byHand.plus(Duration.ofMinutes(1)), 4000, off)), is(empty()));
        List<Decision> start = onOff.evaluate(at(byHand.plus(SteeringSettings.DEFAULT_SWITCH_ON_DELAY), 4000, off));
        assertThat(start, hasSize(1));
        assertThat(start.get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void aSwitchItemThatIsUnknownForACycleDoesNotRestartTheSwitchOffDelay() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        EnergyConsumer boiler = ratedBoiler("boiler", 1);
        ParticipantState on = ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000);
        ParticipantState unknown = ParticipantState.of(boiler);

        // its plug drops out every fourth minute while the site imports
        for (int minute = 0; minute < 5; minute++) {
            ParticipantState state = minute % 4 == 3 ? unknown : on;
            assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(minute)), -2000, state)), is(empty()));
        }
        List<Decision> off = onOff.evaluate(at(T0.plus(Duration.ofMinutes(5)), -2000, on));
        assertThat(off, hasSize(1));
        assertThat(off.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aDemandRunStartsTheSwitchOffDelayAfresh() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        DemandRun demand = new DemandRun();
        allocation.joinDemands(demand);
        EnergyConsumer boiler = ratedBoiler("boiler", 1).withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
        ParticipantState running = ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000)
                .withLastChangedAt(T0.minus(Duration.ofHours(1)));

        assertThat(onOff.evaluate(at(T0, -2000, running)), is(empty()));
        demand.running = true;
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(1)), -2000, running)), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(40)), -2000, running)), is(empty()));
        demand.running = false;
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(41)), -2000, running)), is(empty()));
        List<Decision> off = onOff.evaluate(at(T0.plus(Duration.ofMinutes(46)), -2000, running));
        assertThat(off, hasSize(1));
        assertThat(off.get(0).action(), is(ControlAction.off()));
        assertThat(off.get(0).reason(), endsWith("for 5 min"));
    }

    @Test
    public void aGapInTheGridReadingStartsTheSwitchOnDelayAfresh() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        ParticipantState off = ParticipantState.of(ratedBoiler("boiler", 1)).withReportedState("OFF")
                .withMeasuredWatts(0);

        assertThat(onOff.evaluate(at(T0, 4000, off)), is(empty()));
        EnergyContext noGrid = EnergyContext.builder(T0.plus(Duration.ofMinutes(1)), EnergyLevel.NORMAL)
                .participant(off).build();
        assertThat(onOff.evaluate(noGrid), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(10)), 4000, off)), is(empty()));
        List<Decision> on = onOff.evaluate(at(T0.plus(Duration.ofMinutes(15)), 4000, off));
        assertThat(on, hasSize(1));
        assertThat(on.get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void aGridReadingTooOldToTrustStartsTheSwitchOnDelayAfresh() {
        SurplusAllocation allocation = SurplusAllocation.withSettings(SteeringSettings.defaults());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(allocation);
        ParticipantState off = ParticipantState.of(ratedBoiler("boiler", 1)).withReportedState("OFF")
                .withMeasuredWatts(0);

        assertThat(onOff.evaluate(at(T0, 4000, off)), is(empty()));
        EnergyContext frozen = EnergyContext.builder(T0.plus(Duration.ofMinutes(1)), EnergyLevel.NORMAL).gridWatts(4000)
                .measurementsStale(true).participant(off).build();
        assertThat(onOff.evaluate(frozen), is(empty()));
        assertThat(onOff.evaluate(at(T0.plus(Duration.ofMinutes(10)), 4000, off)), is(empty()));
        List<Decision> on = onOff.evaluate(at(T0.plus(Duration.ofMinutes(15)), 4000, off));
        assertThat(on, hasSize(1));
        assertThat(on.get(0).action(), is(ControlAction.on()));
    }

    private static EnergyContext at(Instant now, double gridWatts, ParticipantState state) {
        return EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(gridWatts).participant(state).build();
    }

    /**
     * A demand planner that holds the consumer on while {@link #running} is set.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class DemandRun implements DemandPlanner {

        private boolean running;

        @Override
        public Optional<String> mustRun(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
                SimpleProfile profile) {
            return running ? Optional.of("its demand has to be delivered now") : Optional.empty();
        }

        @Override
        public void retain(Set<String> ids) {
        }
    }
}
