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
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ControllableSurplusAlgorithmTest {

    private static final Set<Integer> THREE_PHASES = Set.of(1, 2, 3);

    private final SurplusAllocation shared = new SurplusAllocation(SteeringSettings.defaults());
    private final ControllableSurplusAlgorithm algorithm = new ControllableSurplusAlgorithm(shared);
    private final DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);

    private static EnergyConsumer threePhaseWallbox(int priority) {
        return wallbox("ev", priority, 6, 16).withPhases(THREE_PHASES);
    }

    private static ParticipantState idle(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("0 A").withPhases(consumer.phases());
    }

    private static ParticipantState charging(EnergyConsumer consumer, double amperes) {
        return ParticipantState.of(consumer).withReportedState(amperes + " A").withPhases(consumer.phases())
                .withMeasuredWatts(amperes * 230 * Math.max(1, consumer.phases().size()));
    }

    private List<Decision> evaluate(double gridWatts, ParticipantState... states) {
        EnergyContext.Builder builder = context(EnergyLevel.NORMAL).gridWatts(gridWatts);
        for (ParticipantState state : states) {
            builder.participant(state);
        }
        return algorithm.evaluate(builder.build());
    }

    private static double amperes(Decision decision) {
        return ((ControlAction.SetCurrent) decision.action()).current().doubleValue();
    }

    @Test
    public void anIdleWallboxStartsAtTheWholeAmperesTheSurplusCoversOnItsThreePhases() {
        List<Decision> decisions = evaluate(5000, idle(threePhaseWallbox(10)));

        assertThat(decisions, hasSize(1));
        // 5000 W over 3 x 230 V is 7.2 A
        assertThat(amperes(decisions.get(0)), is(7.0));
        assertThat(decisions.get(0).algorithmId(), is(ControllableSurplusAlgorithm.ID));
    }

    @Test
    public void aWallboxDeclaringNoPhasesIsWeighedOnOnePhaseAndClampedToItsMaximum() {
        List<Decision> decisions = evaluate(5000, idle(wallbox("ev", 10, 6, 16)));

        // 5000 W over 230 V is 21.7 A, above the 16 A maximum
        assertThat(amperes(decisions.get(0)), is(16.0));
    }

    @Test
    public void aPowerBoundedConsumerIsSetInWattsRoundedDownToThePowerStep() {
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Power", ControllableProfile.watts(500, 3000), 10);

        List<Decision> decisions = evaluate(1234, ParticipantState.of(heater).withReportedState("0 W"));

        assertThat(decisions, hasSize(1));
        assertThat(((ControlAction.SetPower) decisions.get(0).action()).power().doubleValue(), is(1150.0));
    }

    @Test
    public void anIdleWallboxIsNotStartedBelowItsMinimum() {
        // 6 A on three phases needs 4140 W
        assertThat(evaluate(4000, idle(threePhaseWallbox(10))), is(empty()));
    }

    @Test
    public void aChargingWallboxIsHeldAtItsMinimumWhenTheSiteImports() {
        List<Decision> decisions = evaluate(-5000, charging(threePhaseWallbox(10), 10));

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(6.0));
    }

    @Test
    public void aChargingWallboxAlreadyAtItsMinimumIsLeftAlone() {
        assertThat(evaluate(-5000, charging(threePhaseWallbox(10), 6)), is(empty()));
    }

    @Test
    public void aChangeSmallerThanOneStepIsNotSent() {
        // 8 A draws 5520 W; 400 W more is 8.58 A, which rounds down to the current setpoint
        assertThat(evaluate(400, charging(threePhaseWallbox(10), 8)), is(empty()));

        List<Decision> decisions = evaluate(700, charging(threePhaseWallbox(10), 8));
        assertThat(amperes(decisions.get(0)), is(9.0));
    }

    @Test
    public void aSetpointIsNotChangedSoonerThanTheIntervalAfterItsLastChange() {
        ParticipantState recent = charging(threePhaseWallbox(10), 8).withLastChangedAt(T0.minusSeconds(30));
        assertThat(evaluate(2000, recent), is(empty()));

        ParticipantState settled = charging(threePhaseWallbox(10), 8).withLastChangedAt(T0.minusSeconds(90));
        assertThat(amperes(evaluate(2000, settled).get(0)), is(10.0));
    }

    @Test
    public void aSetpointOutsideItsBoundsIsCorrectedAtOnce() {
        ParticipantState recent = charging(threePhaseWallbox(10), 20).withLastChangedAt(T0.minusSeconds(5));

        assertThat(amperes(evaluate(0, recent).get(0)), is(16.0));
    }

    @Test
    public void theStepAndTheIntervalAreConfigurable() {
        ControllableSurplusAlgorithm coarse = new ControllableSurplusAlgorithm(
                new SurplusAllocation(Map.<String, Object> of("setpointCurrentStep", 2, "setpointInterval", 0)));
        ParticipantState recent = charging(threePhaseWallbox(10), 8).withLastChangedAt(T0.minusSeconds(1));
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(1000).participant(recent).build();

        // 6520 W is 9.4 A: one ampere more than now, which is less than the configured step of two
        assertThat(coarse.evaluate(context), is(empty()));

        EnergyContext more = context(EnergyLevel.NORMAL).gridWatts(1500).participant(recent).build();
        // 7020 W is 10.2 A, on the two-ampere grid 10 A
        assertThat(amperes(coarse.evaluate(more).get(0)), is(10.0));
    }

    @Test
    public void theNominalVoltageConvertsCurrentToPower() {
        ControllableSurplusAlgorithm us = new ControllableSurplusAlgorithm(
                new SurplusAllocation(Map.<String, Object> of("nominalVoltage", 120)));

        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(1000).participant(idle(wallbox("ev", 10, 6, 16)))
                .build();

        assertThat(amperes(us.evaluate(context).get(0)), is(8.0));
    }

    @Test
    public void aWallboxThatIsNotReadyHandsOffOrAwaitingAnAcknowledgementIsLeftAlone() {
        EnergyConsumer ev = threePhaseWallbox(10);

        assertThat(evaluate(9000, idle(ev).withReady(false)), is(empty()));
        assertThat(evaluate(9000, idle(ev.withHandsOff())), is(empty()));
        assertThat(evaluate(9000, idle(ev).withCommandPending(true)), is(empty()));
    }

    @Test
    public void aBetterPriorityWallboxTakesTheSurplusBeforeAnOnOffConsumer() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(6000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        List<Decision> setpoints = algorithm.evaluate(context);
        List<Decision> switches = onOff.evaluate(context);

        // 8 A takes 5520 W and leaves 480 W, short of the boiler's 2000 W threshold
        assertThat(amperes(setpoints.get(0)), is(8.0));
        assertThat(switches, is(empty()));
    }

    @Test
    public void aBetterPriorityOnOffConsumerTakesTheSurplusBeforeAWallbox() {
        EnergyConsumer boiler = simple("boiler", 10, 2000);
        EnergyConsumer ev = threePhaseWallbox(20);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(6000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        List<Decision> switches = onOff.evaluate(context);
        List<Decision> setpoints = algorithm.evaluate(context);

        assertThat(switches, hasSize(1));
        assertThat(switches.get(0).action(), is(ControlAction.on()));
        // 4000 W left is 5.8 A, short of the 6 A minimum
        assertThat(setpoints, is(empty()));
    }

    @Test
    public void aStartedOnOffConsumerIsBookedAtItsRatedPower() {
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler_Switch",
                new SimpleProfile(new QuantityType<>(500, Units.WATT), new QuantityType<>(3000, Units.WATT), null, null,
                        null, null, LevelGate.always()),
                10);
        EnergyConsumer ev = threePhaseWallbox(20);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(6000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        assertThat(onOff.evaluate(context).get(0).action(), is(ControlAction.on()));
        // 3000 W left is 4.3 A, short of the 6 A minimum
        assertThat(algorithm.evaluate(context), is(empty()));
    }

    @Test
    public void whatAWallboxLeavesBelowItsMaximumGoesToTheNextConsumer() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(14000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        // 16 A takes 11040 W and leaves 2960 W
        assertThat(amperes(algorithm.evaluate(context).get(0)), is(16.0));
        assertThat(onOff.evaluate(context).get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void aSurplusThatFallsShortShedsTheWorsePriorityOnOffConsumerFirst() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(-1500)
                .participant(charging(ev, 10).withLastChangedAt(T0.minus(Duration.ofMinutes(5))))
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(2000)).build();

        // switching the boiler off covers the import, so the better-priority wallbox keeps its 10 A
        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(onOff.evaluate(context).get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aBetterPriorityWallboxTakesOverWhatAWorsePriorityOnOffConsumerDraws() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(2000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000)).build();

        // 2000 W exported plus the boiler's 3000 W is 7.2 A for the wallbox, and too little is left for the boiler
        assertThat(amperes(algorithm.evaluate(context).get(0)), is(7.0));
        assertThat(onOff.evaluate(context).get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void anOnOffConsumerInsideItsMinimumRuntimeIsNotTakenOver() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler_Switch",
                new SimpleProfile(new QuantityType<>(2000, Units.WATT), null, Duration.ofMinutes(15), null, null, null,
                        LevelGate.always()),
                20);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(2000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000)
                        .withLastChangedAt(T0.minus(Duration.ofMinutes(5))))
                .build();

        // only the 2000 W exported is on offer: 2.9 A, short of the wallbox minimum
        assertThat(algorithm.evaluate(context), is(empty()));
    }

    @Test
    public void setpointConsumersAreLeftOutOfTheAllocationWhileNothingSteersThem() {
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(6000).participant(idle(ev))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        assertThat(new DefaultSurplusAlgorithm().evaluate(context).get(0).action(), is(ControlAction.on()));

        SurplusAllocation shadowing = new SurplusAllocation(
                Map.<String, Object> of("shadowedAlgorithms", ControllableSurplusAlgorithm.ID));
        new ControllableSurplusAlgorithm(shadowing);
        assertThat(new DefaultSurplusAlgorithm(shadowing).evaluate(context).get(0).action(), is(ControlAction.on()));

        algorithm.deactivate();
        assertThat(onOff.evaluate(context).get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void inTheEngineTheAlgorithmCanBeKeptInShadowWhileTheOnOffConsumersAreSteered() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        EnergyConsumer ev = threePhaseWallbox(10);
        EnergyConsumer boiler = simple("boiler", 20, 2000);
        reader.putWatts("Grid_Power", 14000);
        reader.put("ev_Current", new QuantityType<>(0, Units.AMPERE));
        reader.put("boiler_Switch", OnOffType.OFF);
        EnergyEngine engine = new EnergyEngine(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false, "shadowedAlgorithms", ControllableSurplusAlgorithm.ID)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, ev, boiler));
        engine.addActuationSink(sink);
        engine.addAlgorithm(onOff);
        engine.addAlgorithm(algorithm);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).participantId(), is("ev"));
        assertThat(amperes(outcome.shadowed().get(0)), is(16.0));
        assertThat(sink.dispatched(), hasSize(1));
        assertThat(sink.dispatched().get(0).participantId(), is("boiler"));
    }

    @Test
    public void inTheEngineTheElectricalLimitTrimsTheProposedCurrent() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        EnergyConsumer ev = threePhaseWallbox(10);
        reader.putWatts("Grid_Power", 14000);
        reader.put("ev_Current", new QuantityType<>(0, Units.AMPERE));
        EnergyEngine engine = new EnergyEngine(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false, "budget", 6000)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, ev));
        engine.addActuationSink(sink);
        engine.addAlgorithm(algorithm);

        engine.runCycleNow();

        assertThat(sink.dispatched(), hasSize(1));
        assertThat(amperes(sink.dispatched().get(0)) * 230 * 3, lessThanOrEqualTo(6000.0));
        assertThat(amperes(sink.dispatched().get(0)), greaterThanOrEqualTo(6.0));
    }
}
