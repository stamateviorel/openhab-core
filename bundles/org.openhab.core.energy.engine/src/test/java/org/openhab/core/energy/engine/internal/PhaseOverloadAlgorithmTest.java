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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Three phases of 32 A, 7360 W each, with 2000 W of other load on every phase unless a test says otherwise.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PhaseOverloadAlgorithmTest {

    private final PhaseOverloadAlgorithm algorithm = new PhaseOverloadAlgorithm(SteeringSettings.defaults());
    private final MutableClock clock = new MutableClock(T0);

    private static EnergyConsumer car(String id, Set<Integer> phases) {
        return wallbox(id, 10, 6, 32).withPhases(phases).withMeasurement(id + "_Power");
    }

    private static ParticipantState charging(EnergyConsumer car, double amperes) {
        return ParticipantState.of(car).withReportedState(amperes + " A").withPhases(car.phases())
                .withMeasuredWatts(amperes * 230 * car.phases().size());
    }

    private static EnergyContext.Builder site(double otherWattsPerPhase) {
        EnergyContext.Builder builder = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3)).gridWatts(0);
        for (int phase = 1; phase <= 3; phase++) {
            builder.uncontrolledPhaseWatts(phase, otherWattsPerPhase).measuredPhase(phase);
        }
        return builder;
    }

    private static double amperes(Decision decision) {
        return ((ControlAction.SetCurrent) decision.action()).current().doubleValue();
    }

    private static final Set<Integer> ALL = Set.of(1, 2, 3);

    @Test
    public void theLoadWithinAllBudgetsIsLeftAlone() {
        EnergyConsumer car = car("car", ALL);

        assertThat(algorithm.evaluate(site(2000).participant(charging(car, 20)).build()), is(empty()));
    }

    @Test
    public void anOverloadedPhaseReducesTheCarJustEnough() {
        EnergyConsumer car = car("car", ALL);

        List<Decision> decisions = algorithm.evaluate(site(2000).participant(charging(car, 32)).build());

        // 32 A is 7360 W per phase with 2000 W of other load: 6000 W off 22080 W is 16080 W, 23 A on three phases
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(23.0));
        assertThat(decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(decisions.get(0).algorithmId(), is(PhaseOverloadAlgorithm.ID));
    }

    @Test
    public void theLargestLoadOnThePhaseIsReducedFirst() {
        EnergyConsumer small = car("a_small", ALL);
        EnergyConsumer large = car("z_large", ALL);

        List<Decision> decisions = algorithm
                .evaluate(site(2000).participant(charging(small, 8)).participant(charging(large, 24)).build());

        // 2000 W over on every phase: 6000 W off the 16560 W of the large one, 10560 W is 15 A on three phases
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("z_large"));
        assertThat(amperes(decisions.get(0)), is(15.0));
    }

    @Test
    public void whenTheLargestIsAtItsMinimumTheNextOneIsReducedBeforeAnythingIsStopped() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);

        List<Decision> decisions = algorithm
                .evaluate(site(4000).participant(charging(first, 16)).participant(charging(second, 16)).build());

        assertThat(decisions, hasSize(2));
        assertThat(decisions.get(0).participantId(), is("a"));
        assertThat(amperes(decisions.get(0)), is(6.0));
        assertThat(decisions.get(1).participantId(), is("b"));
        assertThat(amperes(decisions.get(1)), is(8.0));
    }

    @Test
    public void whenEverythingIsAtItsMinimumTheLargestIsStoppedFirst() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);

        List<Decision> decisions = algorithm
                .evaluate(site(7000).participant(charging(first, 6)).participant(charging(second, 6)).build());

        assertThat(decisions, hasSize(2));
        assertThat(decisions.stream().allMatch(decision -> decision.action() instanceof ControlAction.Stop), is(true));
    }

    @Test
    public void onlyTheConsumersOfTheOverloadedPhaseAreTouched() {
        EnergyConsumer onFirst = car("one", Set.of(1));
        EnergyConsumer onSecond = car("two", Set.of(2));
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3))
                .gridWatts(0).uncontrolledPhaseWatts(1, 2000).uncontrolledPhaseWatts(2, 2000)
                .uncontrolledPhaseWatts(3, 0).measuredPhase(1).measuredPhase(2).measuredPhase(3)
                .participant(charging(onFirst, 32)).participant(charging(onSecond, 16)).build();

        List<Decision> decisions = algorithm.evaluate(context);

        // phase 1 carries 2000 + 7360 = 9360 W against 7360 W; phase 2 is within its budget
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("one"));
        assertThat(amperes(decisions.get(0)), is(23.0));
    }

    @Test
    public void aPhaseWithoutAReadingOfItsOwnIsNotJudged() {
        EnergyConsumer car = car("car", ALL);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3))
                .gridWatts(0).uncontrolledPhaseWatts(1, 9000).uncontrolledPhaseWatts(2, 9000)
                .uncontrolledPhaseWatts(3, 9000).participant(charging(car, 32)).build();

        assertThat(algorithm.evaluate(context), is(empty()));
    }

    @Test
    public void aStaleSnapshotIsLeftToTheSafeState() {
        EnergyConsumer car = car("car", ALL);

        assertThat(algorithm.evaluate(site(2000).measurementsStale(true).participant(charging(car, 32)).build()),
                is(empty()));
    }

    @Test
    public void aHandsOffConsumerAndOneAwaitingItsCommandAreNotTouched() {
        EnergyConsumer handsOff = car("hands", ALL).withHandsOff();
        EnergyConsumer waiting = car("waiting", ALL);

        EnergyContext context = site(2000).participant(charging(handsOff, 32))
                .participant(charging(waiting, 16).withPendingCommand(ControlAction.amperes(16))).build();

        assertThat(algorithm.evaluate(context), is(empty()));
    }

    @Test
    public void anOnOffLoadIsSwitchedOffWhenReducingIsNotEnough() {
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Switch", SimpleProfile.switchingAt(500), 10)
                .withPhases(Set.of(1)).withMeasurement("Heater_Power");
        ParticipantState running = ParticipantState.of(heater).withReportedState("ON").withPhases(Set.of(1))
                .withMeasuredWatts(3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3))
                .gridWatts(0).uncontrolledPhaseWatts(1, 6000).measuredPhase(1).participant(running).build();

        List<Decision> decisions = algorithm.evaluate(context);

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    /** A load on phase 1 that is two minutes into its minimum on time of fifteen. */
    private static ParticipantState held(String id, int priority, double watts) {
        SimpleProfile profile = new SimpleProfile(null, null, Duration.ofMinutes(15), null, null, null,
                LevelGate.always());
        EnergyConsumer consumer = EnergyConsumer.of(id, id + "_Switch", profile, priority).withPhases(Set.of(1))
                .withMeasurement(id + "_Power");
        return ParticipantState.of(consumer).withReportedState("ON").withPhases(Set.of(1)).withMeasuredWatts(watts)
                .withLastChangedAt(T0.minus(Duration.ofMinutes(2)));
    }

    private static EnergyContext.Builder firstPhase(double otherWatts) {
        return firstPhaseAt(T0, otherWatts);
    }

    private static EnergyContext.Builder firstPhaseAt(Instant at, double otherWatts) {
        return EnergyContext.builder(at, EnergyLevel.NORMAL).limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3))
                .gridWatts(0).uncontrolledPhaseWatts(1, otherWatts).measuredPhase(1);
    }

    /** An on/off load without a protection that is on and draws the given power. */
    private static ParticipantState running(String id, int priority, double watts) {
        return ParticipantState.of(simple(id, priority, watts).withMeasurement(id + "_Power")).withReportedState("ON")
                .withMeasuredWatts(watts);
    }

    @Test
    public void aLoadInItsMinimumOnTimeIsKeptWhileAnUnprotectedOneCanStillBeStopped() {
        EnergyConsumer car = car("car", Set.of(1));

        // 4300 + 1380 + 3000 W is 1320 W over, and stopping the car takes 1380 W off
        List<Decision> decisions = algorithm
                .evaluate(firstPhase(4300).participant(charging(car, 6)).participant(held("heater", 50, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("car"));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
    }

    @Test
    public void aLoadInItsMinimumOnTimeIsSwitchedOffLastWhenNothingElseIsLeft() {
        EnergyConsumer car = car("car", Set.of(1));

        List<Decision> decisions = steps(
                firstPhase(6000).participant(charging(car, 6)).participant(held("heater", 50, 3000)).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("car"));

        decisions = steps(firstPhaseAt(T0.plusSeconds(120), 6000).participant(charging(car, 0))
                .participant(held("heater", 50, 3000)).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("heater"));
        Decision last = decisions.get(0);
        assertThat(last.action(), is(ControlAction.off()));
        assertThat(last.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(last.reason(), containsString("minimum on time is cut short to protect the fuse"));
    }

    @Test
    public void theLeastImportantLoadInItsMinimumOnTimeGoesFirstAndOnlyAsManyAsNeeded() {
        EnergyContext.Builder site = firstPhase(3000);
        assertThat(algorithm.evaluate(threeHeld(site)), is(empty()));

        List<Decision> decisions = algorithm.evaluate(threeHeld(firstPhaseAt(T0.plusSeconds(60), 3000)));

        // 1140 W over: the 1500 W of the least important one is enough
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("third"));
    }

    private static EnergyContext threeHeld(EnergyContext.Builder site) {
        return site.participant(held("first", 1, 3000)).participant(held("second", 2, 1000))
                .participant(held("third", 3, 1500)).build();
    }

    @Test
    public void aLoadInItsMinimumOnTimeIsKeptWhileAReductionIsStillOnItsWay() {
        EnergyConsumer car = car("car", Set.of(1));
        ParticipantState reduced = charging(car, 20).withPendingCommand(ControlAction.amperes(6));

        List<Decision> decisions = algorithm
                .evaluate(firstPhase(2000).participant(reduced).participant(held("heater", 50, 3000)).build());

        assertThat(decisions, is(empty()));
    }

    /** A site with a total budget only, importing the given power. */
    private static EnergyContext.Builder totalOnly(Instant at, double budget, double importWatts) {
        return EnergyContext.builder(at, EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(budget))
                .gridWatts(-importWatts);
    }

    private static ParticipantState steeredBattery() {
        return ParticipantState.of(EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -5000, 5000, null)).withMeasuredWatts(0);
    }

    @Test
    public void anImportAboveTheTotalBudgetReducesTheCarJustEnough() {
        EnergyConsumer car = car("car", ALL);

        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 10000, 12300).participant(charging(car, 16)).build());

        // 2300 W off 11040 W is 8740 W, 12 A on three phases
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(12.0));
        assertThat(decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(decisions.get(0).reason(), containsString("the site is over its power budget by 2300 W"));
    }

    @Test
    public void anImportWithinTheTotalBudgetLeavesEverythingAlone() {
        EnergyConsumer car = car("car", ALL);

        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 9900).participant(charging(car, 16)).build()), is(empty()));
        assertThat(
                algorithm.evaluate(
                        totalOnly(T0, 10000, 12300).measurementsStale(true).participant(charging(car, 16)).build()),
                is(empty()));
    }

    @Test
    public void theTotalBudgetShedsALoadInItsMinimumOnTimeLast() {
        EnergyConsumer car = car("car", ALL);

        // stopping the car leaves 5860 W, under a quarter too much
        List<Decision> decisions = steps(
                totalOnly(T0, 5000, 10000).participant(charging(car, 6)).participant(held("heater", 50, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("car"));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));

        decisions = steps(totalOnly(T0.plusSeconds(120), 5000, 5860).participant(charging(car, 0))
                .participant(held("heater", 50, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("heater"));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
        assertThat(decisions.get(0).reason(), containsString("minimum on time is cut short"));
    }

    @Test
    public void whatAPhaseTakesOffIsNotTakenOffAgainForTheTotal() {
        EnergyConsumer onFirst = car("one", Set.of(1));
        EnergyConsumer onSecond = car("two", Set.of(2));
        EnergyContext context = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofWatts(11000).withPhaseWatts(1, 5750).withPhaseWatts(2, 5750))
                .gridWatts(-12100).uncontrolledPhaseWatts(1, 2000).uncontrolledPhaseWatts(2, 400).measuredPhase(1)
                .measuredPhase(2).participant(charging(onFirst, 20)).participant(charging(onSecond, 20)).build();

        List<Decision> decisions = algorithm.evaluate(context);

        // phase 1 is 850 W over and the site 1100 W: 16 A instead of 20 A on phase 1 takes 920 W off, the rest is small
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("one", "two"));
        assertThat(amperes(decisions.get(0)), is(16.0));
        assertThat(amperes(decisions.get(1)), is(19.0));
    }

    @Test
    public void aSteeredBatteryIsGivenTheTimeToCoverTheImportFirst() {
        EnergyConsumer car = car("car", ALL);

        assertThat(algorithm.evaluate(
                totalOnly(T0, 10000, 12300).participant(charging(car, 16)).participant(steeredBattery()).build()),
                is(empty()));

        // what the battery does not cover is taken off the car: 600 W off 11040 W is 15 A
        List<Decision> decisions = algorithm.evaluate(totalOnly(T0.plusSeconds(60), 10000, 10600)
                .participant(charging(car, 16)).participant(steeredBattery()).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(15.0));
    }

    private List<Decision> withBattery(double importWatts) {
        List<Decision> decisions = algorithm.evaluate(totalOnly(clock.instant(), 10000, importWatts)
                .participant(charging(car("car", ALL), 16)).participant(steeredBattery()).build());
        clock.advance(Duration.ofSeconds(60));
        return decisions;
    }

    @Test
    public void aShortDipDoesNotStartTheBatteryWaitOver() {
        assertThat(withBattery(12300), is(empty()));
        assertThat(withBattery(9500), is(empty()));

        assertThat(withBattery(12300), hasSize(1));
    }

    @Test
    public void anExcessThatStayedAwayForTwoMinutesStartsTheBatteryWaitOver() {
        for (double importWatts : new double[] { 12300, 9500, 9500, 9500, 12300 }) {
            assertThat(withBattery(importWatts), is(empty()));
        }

        assertThat(withBattery(12300), hasSize(1));
    }

    @Test
    public void theBatteryWaitEndsOnAReadingThatIsNewer() {
        EnergyConsumer car = car("car", ALL);
        Instant read = T0.minusSeconds(5);

        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 12300).gridReadAt(read).participant(charging(car, 16))
                .participant(steeredBattery()).build()), is(empty()));
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(60), 10000, 12300).gridReadAt(read)
                .participant(charging(car, 16)).participant(steeredBattery()).build()), is(empty()));

        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(120), 10000, 12300).gridReadAt(T0.plusSeconds(100))
                .participant(charging(car, 16)).participant(steeredBattery()).build()), hasSize(1));
    }

    private static ParticipantState reporting(EnergyConsumer car, double amperes, double measuredWatts) {
        return ParticipantState.of(car).withReportedState(amperes + " A").withPhases(car.phases())
                .withMeasuredWatts(measuredWatts);
    }

    @Test
    public void aCarWhoseMeterLagsIsSentLessThanItReportsAndNeverMore() {
        EnergyConsumer car = car("car", ALL);

        // the car was turned down to 10 A and confirmed it, and its own meter still shows the 16 A of before
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 12000, 12500).participant(reporting(car, 10, 11040)).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(9.0));

        // 1900 W off the 6900 W of 10 A is 5000 W, 7 A
        decisions = new PhaseOverloadAlgorithm(SteeringSettings.defaults())
                .evaluate(totalOnly(T0, 10000, 11900).participant(reporting(car, 10, 11040)).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(7.0));
    }

    @Test
    public void aReductionIsAtLeastOneStepBelowTheSetpointInForce() {
        EnergyConsumer car = car("car", ALL);

        // at 241 V a car at 22 A draws 15906 W, and 356 W off that is still 22 A at the nominal 230 V
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 17250, 17606).participant(reporting(car, 22, 15906)).build());

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(21.0));
    }

    @Test
    public void aLoadThatReportsOffIsNotCommandedAndTheNextOneIsTaken() {
        ParticipantState stuck = running("a_stuck", 10, 3000).withReportedState("OFF");

        List<Decision> decisions = algorithm.evaluate(
                totalOnly(T0, 10000, 13000).participant(stuck).participant(running("boiler", 10, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void whatIsOffAlreadyIsNotCommandedForItsStandbyDraw() {
        EnergyConsumer car = car("car", ALL);

        List<Decision> decisions = algorithm.evaluate(totalOnly(T0, 4200, 5010).participant(reporting(car, 0, 8))
                .participant(running("plug", 10, 2).withReportedState("OFF")).build());

        assertThat(decisions, is(empty()));
    }

    @Test
    public void aPhaseWithSolarIsJudgedOnWhatItImports() {
        ParticipantState first = running("first", 10, 3000).withPhases(Set.of(1));
        ParticipantState second = running("second", 10, 3200).withPhases(Set.of(1));

        // 6200 W of heating and 300 W of other load, 3000 W of it from the sun: the fuse of 25 A carries 15 A
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.unlimited().withPhaseWatts(1, 5750))
                .gridWatts(-3500).uncontrolledPhaseWatts(1, 0).measuredPhase(1).phaseImportWatts(1, 3500)
                .participant(first).participant(second).build();

        assertThat(algorithm.evaluate(context), is(empty()));
    }

    @Test
    public void aReductionOnItsWayCountsBeforeAnotherLoadIsSwitchedOff() {
        EnergyConsumer car = car("car", ALL);
        ParticipantState reduced = charging(car, 16).withPendingCommand(ControlAction.amperes(11));

        // 3000 W over, and the car is about to take 3450 W off
        List<Decision> decisions = algorithm.evaluate(
                totalOnly(T0, 10000, 13000).participant(reduced).participant(running("boiler", 20, 3000)).build());

        assertThat(decisions, is(empty()));
    }

    private static EnergyContext.Builder boilerAndCar(Instant at, double importWatts, boolean boilerOn) {
        ParticipantState boiler = running("boiler", 20, boilerOn ? 3000 : 0).withReportedState(boilerOn ? "ON" : "OFF");
        return totalOnly(at, 10000, importWatts).participant(boiler).participant(charging(car("car", ALL), 6));
    }

    @Test
    public void aReadingThatIsNoNewerThanTheLastDecisionIsNotJudgedAgain() {
        Instant read = T0.minusSeconds(10);

        List<Decision> decisions = steps(boilerAndCar(T0, 12000, true).gridReadAt(read).build());
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("boiler"));

        // the boiler is off and the grid reading has not been renewed
        assertThat(steps(boilerAndCar(T0.plusSeconds(60), 12000, false).gridReadAt(read).build()), is(empty()));

        // a reading taken after the switch still shows 2000 W too much
        decisions = steps(boilerAndCar(T0.plusSeconds(120), 12000, false).gridReadAt(T0.plusSeconds(100)).build());
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("car"));
    }

    @Test
    public void withoutReadingTimesTheResponseWaitsForTheMeterToSettle() {
        assertThat(steps(boilerAndCar(T0, 12000, true).build()), hasSize(1));

        assertThat(steps(boilerAndCar(T0.plusSeconds(60), 12000, false).build()), is(empty()));

        assertThat(steps(boilerAndCar(T0.plusSeconds(120), 12000, false).build()), hasSize(1));
    }

    @Test
    public void aMinimumOnTimeIsKeptWhileACarAwaitingItsCommandCanStillBeTurnedDown() {
        EnergyConsumer car = car("car", Set.of(1));
        ParticipantState raised = reporting(car, 10, 3680).withPendingCommand(ControlAction.amperes(16));

        // 1680 + 3680 + 3000 W is 1000 W over
        for (int seconds = 0; seconds <= 60; seconds += 60) {
            assertThat(algorithm.evaluate(firstPhaseAt(T0.plusSeconds(seconds), 1680).participant(raised)
                    .participant(held("heater", 50, 3000)).build()), is(empty()));
        }

        List<Decision> decisions = algorithm.evaluate(firstPhaseAt(T0.plusSeconds(120), 1680)
                .participant(charging(car, 16)).participant(held("heater", 50, 3000)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("car"));
        assertThat(amperes(decisions.get(0)), is(11.0));
    }

    @Test
    public void aDeviceInShadowIsNotCountedAsShed() {
        EnergyConsumer car = car("a_car", ALL);

        List<Decision> decisions = algorithm.evaluate(totalOnly(T0, 10000, 14000).shadowedParticipants(Set.of("a_car"))
                .participant(charging(car, 16)).participant(running("boiler", 20, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
    }

    @Test
    public void aRunningProgramAndALoadOfUnknownDrawAreNotCountedAsShed() {
        EnergyConsumer washer = EnergyConsumer
                .of("a_washer", "Washer_Switch", BatchProfile.flat(2000, Duration.ofHours(2)), 90)
                .withMeasurement("Washer_Power");
        EnergyConsumer unknown = EnergyConsumer.of("b_unknown", "Unknown_Switch",
                new SimpleProfile(null, null, null, null, null, null, LevelGate.always()), 80);

        List<Decision> decisions = algorithm.evaluate(totalOnly(T0, 10000, 12000)
                .participant(ParticipantState.of(washer).withReportedState("ON").withMeasuredWatts(2000))
                .participant(ParticipantState.of(unknown).withReportedState("ON"))
                .participant(running("boiler", 20, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
    }

    @Test
    public void theLeastImportantLoadIsSwitchedOffBeforeAMoreImportantCarIsStopped() {
        EnergyConsumer car = wallbox("car", 1, 6, 32).withPhases(ALL).withMeasurement("car_Power");

        // the car at its minimum draws 4140 W, more than the boiler, and is the more important of the two
        List<Decision> decisions = algorithm.evaluate(totalOnly(T0, 10000, 11000).participant(charging(car, 6))
                .participant(running("boiler", 50, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aChargerThatHoldsItsMinimumIsStoppedOnlyForAnOverloadThatLasts() {
        EnergyConsumer car = holdingWallbox("car", 10, 6, 16).withPhases(Set.of(1)).withMeasurement("car_Power");

        // 2680 W over: the charger goes to its minimum, which leaves 380 W too much
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 8000, 10680).participant(charging(car, 16)).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(6.0));

        decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(120), 8000, 8380).participant(charging(car, 6)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
        assertThat(decisions.get(0).reason(), containsString("holds its minimum"));
    }

    @Test
    public void aMinimumOnTimeIsNotCutForAnExcessSeenOnce() {
        assertThat(algorithm.evaluate(firstPhase(6000).participant(held("heater", 50, 3000)).build()), is(empty()));

        // back within the budget for a while, then a second single reading above it
        assertThat(
                algorithm
                        .evaluate(firstPhaseAt(T0.plusSeconds(60), 4000).participant(held("heater", 50, 3000)).build()),
                is(empty()));
        assertThat(
                algorithm.evaluate(
                        firstPhaseAt(T0.plusSeconds(180), 4000).participant(held("heater", 50, 3000)).build()),
                is(empty()));
        assertThat(
                algorithm.evaluate(
                        firstPhaseAt(T0.plusSeconds(240), 6000).participant(held("heater", 50, 3000)).build()),
                is(empty()));
    }

    @Test
    public void aMinimumOnTimeIsCutOnlyOnANewerReadingAMinuteLater() {
        Instant read = T0.minusSeconds(5);
        assertThat(
                algorithm.evaluate(firstPhase(6000).phaseReadAt(1, read).participant(held("heater", 50, 3000)).build()),
                is(empty()));
        assertThat(algorithm.evaluate(firstPhaseAt(T0.plusSeconds(60), 6000).phaseReadAt(1, read)
                .participant(held("heater", 50, 3000)).build()), is(empty()));

        List<Decision> decisions = algorithm.evaluate(firstPhaseAt(T0.plusSeconds(120), 6000)
                .phaseReadAt(1, T0.plusSeconds(110)).participant(held("heater", 50, 3000)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void onlyTheMinimumOnTimesThatAreNeededAreCut() {
        // 1000 W over: the 200 W of the less important load does not help, the 3000 W of the other is enough
        assertThat(algorithm.evaluate(
                firstPhase(5160).participant(held("small", 50, 200)).participant(held("large", 10, 3000)).build()),
                is(empty()));

        List<Decision> decisions = algorithm.evaluate(firstPhaseAt(T0.plusSeconds(60), 5160)
                .participant(held("small", 50, 200)).participant(held("large", 10, 3000)).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("large"));
    }

    /** What the response asks of the loads, leaving out what it only keeps off. */
    private List<Decision> steps(EnergyContext context) {
        return algorithm.evaluate(context).stream()
                .filter(decision -> !(decision.action() instanceof ControlAction.Hold)).toList();
    }

    private static String clock(Instant at) {
        return DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(at);
    }

    private List<Decision> boilerOff(int afterSeconds) {
        return boiler(afterSeconds, 7000, false);
    }

    /** A boiler of 3000 W on a site with a total budget of 10000 W. */
    private List<Decision> boiler(int afterSeconds, double importWatts, boolean on) {
        return algorithm.evaluate(totalOnly(T0.plusSeconds(afterSeconds), 10000, importWatts)
                .participant(running("boiler", 20, on ? 3000 : 0).withReportedState(on ? "ON" : "OFF")).build());
    }

    @Test
    public void aLoadSwitchedOffForTheFuseIsKeptOffForFiveMinutesAndSaysWhy() {
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 10000, 11000).participant(running("boiler", 20, 3000)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));

        for (int seconds = 60; seconds < 300; seconds += 60) {
            decisions = boilerOff(seconds);
            assertThat(decisions, hasSize(1));
            assertThat(decisions.get(0).action(), is(ControlAction.hold()));
            assertThat(decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
            assertThat(decisions.get(0).reason(), is("switched off for the fuse at " + clock(T0)
                    + ", not restarted before " + clock(T0.plusSeconds(300))));
        }

        assertThat(boilerOff(300), is(empty()));
    }

    @Test
    public void aStoppedCarIsKeptStoppedForFiveMinutes() {
        EnergyConsumer car = car("car", ALL);
        assertThat(
                algorithm.evaluate(totalOnly(T0, 10000, 14500).participant(charging(car, 6)).build()).get(0).action(),
                is(ControlAction.stop()));

        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(120), 10000, 9000).participant(charging(car, 0)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.hold()));
        assertThat(decisions.get(0).reason(), startsWith("stopped for the fuse at " + clock(T0)));
    }

    @Test
    public void aLoadThatWasTurnedDownIsNotRaisedForFiveMinutes() {
        EnergyConsumer car = car("car", ALL);
        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 11000).participant(charging(car, 16)).build()), hasSize(1));

        for (int seconds = 60; seconds < 300; seconds += 60) {
            List<Decision> decisions = algorithm
                    .evaluate(totalOnly(T0.plusSeconds(seconds), 10000, 9000).participant(charging(car, 14)).build());
            assertThat(decisions, hasSize(1));
            assertThat(decisions.get(0).action(), is(ControlAction.hold()));
            assertThat(decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
            assertThat(decisions.get(0).reason(), is(
                    "turned down for the fuse at " + clock(T0) + ", not raised before " + clock(T0.plusSeconds(300))));
        }

        assertThat(
                algorithm.evaluate(totalOnly(T0.plusSeconds(300), 10000, 9000).participant(charging(car, 14)).build()),
                is(empty()));
    }

    @Test
    public void aLoadSomeoneTurnedUpAgainIsNotKeptDown() {
        EnergyConsumer car = car("car", ALL);
        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 11000).participant(charging(car, 16)).build()), hasSize(1));

        assertThat(
                algorithm.evaluate(totalOnly(T0.plusSeconds(60), 10000, 9500).participant(charging(car, 16)).build()),
                is(empty()));
    }

    @Test
    public void aLoadThatDrewMoreThanItsRatingStaysOffUntilThatMuchFits() {
        // rated 2000 W and drawing 2200 W next to 8000 W of other load
        ParticipantState off = running("boiler", 20, 2000).withMeasuredWatts(0).withReportedState("OFF");
        assertThat(
                algorithm
                        .evaluate(totalOnly(T0, 10000, 10200)
                                .participant(running("boiler", 20, 2000).withMeasuredWatts(2200)).build())
                        .get(0).action(),
                is(ControlAction.off()));

        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(300), 10000, 8000).participant(off).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.hold()));
        assertThat(decisions.get(0).reason(), is("switched off for the fuse at " + clock(T0)
                + ", not restarted while there is no room for the 2200 W it draws"));

        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(360), 10000, 7800).participant(off).build()),
                is(empty()));
    }

    @Test
    public void aLoadShedAgainWithinTheHourAfterItsRestartWaitsTwiceAsLongUpToAnHour() {
        int at = 0;
        for (int minutes : new int[] { 5, 10, 20, 40, 60, 60 }) {
            assertThat(boiler(at, 11000, true).get(0).action(), is(ControlAction.off()));
            assertThat(boiler(at + minutes * 60 - 60, 7000, false), hasSize(1));
            assertThat(boiler(at + minutes * 60, 7000, false), is(empty()));
            // it is switched on again, and a minute later the site is over its budget once more
            assertThat(boiler(at + minutes * 60 + 60, 10000, true), is(empty()));
            at += minutes * 60 + 120;
        }
    }

    @Test
    public void aLoadShedAgainMoreThanAnHourAfterItsRestartWaitsFiveMinutes() {
        boiler(0, 11000, true);
        assertThat(boiler(300, 7000, false), is(empty()));
        assertThat(boiler(360, 10000, true), is(empty()));

        assertThat(boiler(4020, 11000, true).get(0).action(), is(ControlAction.off()));
        assertThat(boiler(4260, 7000, false), hasSize(1));
        assertThat(boiler(4320, 7000, false), is(empty()));
    }

    @Test
    public void aModeDeviceThatWasRestrictedIsKeptThereLikeALoadThatWasSwitchedOff() {
        EnergyConsumer pump = EnergyConsumer
                .of("pump", "pump_Mode",
                        ModeControllableProfile.of("blocked", "normal").withModeDraws(Map.of("blocked",
                                new QuantityType<>(0, Units.WATT), "normal", new QuantityType<>(2000, Units.WATT))),
                        20)
                .withMeasurement("pump_Power");
        ParticipantState blocked = ParticipantState.of(pump).withReportedState("blocked").withMeasuredWatts(0);
        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 10500)
                .participant(ParticipantState.of(pump).withReportedState("normal").withMeasuredWatts(2500)).build())
                .get(0).action(), is(ControlAction.mode("blocked")));

        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(240), 10000, 7000).participant(blocked).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.hold()));
        assertThat(decisions.get(0).reason(), startsWith("restricted for the fuse at " + clock(T0)));

        // the wait is over, and the 2500 W it drew do not fit next to 8000 W
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(300), 10000, 8000).participant(blocked).build()),
                hasSize(1));
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(360), 10000, 7000).participant(blocked).build()),
                is(empty()));
    }

    @Test
    public void aChargerDeclaredToHoldItsMinimumIsStartedAgainOnceThereIsRoom() {
        EnergyConsumer car = holdingWallbox("car", 10, 6, 16).withPhases(Set.of(1)).withMeasurement("car_Power");
        algorithm.evaluate(totalOnly(T0, 8000, 10680).participant(charging(car, 16)).build());
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(120), 8000, 8380).participant(charging(car, 6)).build())
                .get(0).action(), is(ControlAction.stop()));

        // the wait is over while the cooking goes on: 7000 + 1380 W do not fit
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(480), 8000, 7000).participant(charging(car, 0)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.hold()));

        decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(1800), 8000, 500).participant(charging(car, 0)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.amperes(6)));
        assertThat(decisions.get(0).kind(), is(DecisionKind.OPTIMIZATION));
        assertThat(decisions.get(0).reason(), is(
                "stopped for the fuse at " + clock(T0.plusSeconds(120)) + ", and there is room for its minimum again"));

        assertThat(
                algorithm.evaluate(totalOnly(T0.plusSeconds(1860), 8000, 1880).participant(charging(car, 6)).build()),
                is(empty()));
    }

    @Test
    public void aChargerThatStopsBelowItsMinimumIsLeftToWhoeverStartsIt() {
        EnergyConsumer car = car("car", ALL);
        algorithm.evaluate(totalOnly(T0, 10000, 14500).participant(charging(car, 6)).build());

        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(300), 10000, 500).participant(charging(car, 0)).build()),
                is(empty()));
    }

    @Test
    public void theRestartWaitEndsWhenTheDeviceDisappearsAndWhenTheEngineIsStopped() {
        algorithm.evaluate(totalOnly(T0, 10000, 11000).participant(running("boiler", 20, 3000)).build());
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(60), 10000, 8000).build()), is(empty()));
        assertThat(boilerOff(120), is(empty()));

        PhaseOverloadAlgorithm stopped = new PhaseOverloadAlgorithm(SteeringSettings.defaults());
        stopped.evaluate(totalOnly(T0, 10000, 11000).participant(running("boiler", 20, 3000)).build());
        stopped.engineStopped();
        assertThat(stopped.evaluate(totalOnly(T0.plusSeconds(60), 10000, 8000)
                .participant(running("boiler", 20, 0).withReportedState("OFF")).build()), is(empty()));
    }

    @Test
    public void aStopOfTheEngineStartsTheBatteryWaitOver() {
        assertThat(withBattery(12300), is(empty()));
        algorithm.engineStopped();

        assertThat(withBattery(12300), is(empty()));
        assertThat(withBattery(12300), hasSize(1));
    }

    @Test
    public void aSmallExcessOfTheTotalBudgetIsNoOverload() {
        // under one percent of 10000 W
        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 10090).participant(running("boiler", 20, 3000)).build()),
                is(empty()));
        assertThat(algorithm.evaluate(totalOnly(T0, 10000, 10110).participant(running("boiler", 20, 3000)).build()),
                hasSize(1));
    }

    @Test
    public void onASmallBudgetTheExcessThatIsNoOverloadIsFiftyWatts() {
        assertThat(algorithm.evaluate(totalOnly(T0, 3000, 3040).participant(running("boiler", 20, 2000)).build()),
                is(empty()));
        assertThat(algorithm.evaluate(totalOnly(T0, 3000, 3060).participant(running("boiler", 20, 2000)).build()),
                hasSize(1));
    }

    @Test
    public void aPhaseHasNoSuchMargin() {
        // 7360 W is the budget of the phase
        assertThat(
                algorithm.evaluate(
                        firstPhase(4380).participant(running("boiler", 20, 3000).withPhases(Set.of(1))).build()),
                hasSize(1));
    }

    @Test
    public void aCarChargingOnOnePhaseOfAThreePhaseWallboxIsTurnedDownAndNotStopped() {
        EnergyConsumer car = car("car", ALL);

        // 16 A on one phase is 3680 W: 500 W off that is under 6 A at what three phases would draw
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 10000, 10500).participant(reporting(car, 16, 3680)).build());

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(6.0));
    }

    @Test
    public void aCarThatDrawsLessThanItsSetpointIsTurnedDownToWhatHelpsAtOnce() {
        EnergyConsumer car = car("car", ALL);

        // an 11 kW car on a wallbox set to 32 A: 3000 W off 11040 W is 8040 W, 11 A on three phases
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0, 17250, 20250).participant(reporting(car, 32, 11040)).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(11.0));

        assertThat(steps(totalOnly(T0.plusSeconds(120), 17250, 16800).participant(reporting(car, 11, 7590)).build()),
                is(empty()));
    }

    @Test
    public void aSetpointInWattsIsTurnedDownWattForWatt() {
        EnergyConsumer heater = EnergyConsumer.of("heater", "heater_Setpoint", ControllableProfile.watts(460, 5060), 10)
                .withMeasurement("heater_Power");
        ParticipantState drawing = ParticipantState.of(heater).withReportedState("5060 W").withMeasuredWatts(2000);

        // set to 5060 W and drawing 2000 W: 300 W off that is 1700 W, 1610 W on the step grid
        List<Decision> decisions = algorithm.evaluate(totalOnly(T0, 10000, 10300).participant(drawing).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.watts(1610)));
    }

    /** Two cars at 20 A on three phases of 32 A, with the given other load in amperes on every phase. */
    private List<Decision> twoCars(int afterSeconds, double otherAmperes, ParticipantState first,
            ParticipantState second) {
        EnergyContext.Builder builder = EnergyContext.builder(T0.plusSeconds(afterSeconds), EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3)).gridWatts(0);
        for (int phase = 1; phase <= 3; phase++) {
            builder.uncontrolledPhaseWatts(phase, otherAmperes * 230).measuredPhase(phase);
        }
        return steps(builder.participant(first).participant(second).build());
    }

    @Test
    public void aCarThatDoesNotFollowItsCommandIsAskedAgainAndTheNextOneIsTurnedDown() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);

        // 40 A on 32 A: the first car is to give 8 A
        List<Decision> decisions = twoCars(0, 0, charging(first, 20), charging(second, 20));
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("a"));
        assertThat(amperes(decisions.get(0)), is(12.0));

        // its command has lapsed and it still reports 20 A
        decisions = twoCars(120, 0, charging(first, 20), charging(second, 20));
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("a", "b"));
        assertThat(amperes(decisions.get(0)), is(12.0));
        assertThat(amperes(decisions.get(1)), is(12.0));

        // 4 A more of other load while the command to the first car is on its way again: it is not counted on
        decisions = twoCars(240, 4, charging(first, 20).withPendingCommand(ControlAction.amperes(12)),
                charging(second, 12));
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("b"));
        assertThat(amperes(decisions.get(0)), is(8.0));
    }

    @Test
    public void aCarThatReportsAnotherStateIsCountedOnAgain() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);
        twoCars(0, 0, charging(first, 20), charging(second, 20));
        twoCars(120, 0, charging(first, 20), charging(second, 20));

        // 18 A and 12 A next to 4 A of other load: the first car follows now, and 2 A off it is enough
        List<Decision> decisions = twoCars(240, 4, charging(first, 18), charging(second, 12));

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("a"));
        assertThat(amperes(decisions.get(0)), is(16.0));
    }

    @Test
    public void aRelayThatDoesNotSwitchOffIsAskedAgainAndTheNextLoadIsSwitchedOff() {
        ParticipantState stuck = running("a_stuck", 50, 3000);
        ParticipantState boiler = running("boiler", 10, 3000);
        assertThat(steps(totalOnly(T0, 10000, 12000).participant(stuck).participant(boiler).build()).stream()
                .map(Decision::participantId).toList(), contains("a_stuck"));

        List<Decision> decisions = steps(
                totalOnly(T0.plusSeconds(120), 10000, 12000).participant(stuck).participant(boiler).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), containsInAnyOrder("a_stuck", "boiler"));
        assertThat(decisions.stream().map(Decision::action).toList(), everyItem(is(ControlAction.off())));
    }

    @Test
    public void aSwitchOffThatTurnsOutNotToBeNeededIsGivenBack() {
        // 2500 W over: the three plugs of the least importance do not help, and the boiler alone is enough
        List<Decision> decisions = steps(firstPhase(6260).participant(running("plug1", 90, 100).withPhases(Set.of(1)))
                .participant(running("plug2", 90, 200).withPhases(Set.of(1)))
                .participant(running("plug3", 90, 300).withPhases(Set.of(1)))
                .participant(running("boiler", 50, 3000).withPhases(Set.of(1))).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("boiler"));
    }

    @Test
    public void peaksWithAReadingWithinTheBudgetBetweenThemCutNoMinimumOnTime() {
        // an oven element that is on every other minute, next to a load in its minimum on time
        for (int seconds = 0; seconds <= 720; seconds += 60) {
            assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(seconds), 10000, seconds % 120 == 0 ? 11000 : 9000)
                    .participant(held("heater", 50, 3000)).build()), is(empty()));
        }
    }

    @Test
    public void twoShortPeaksNinetySecondsApartCutNoMinimumOnTime() {
        for (int[] reading : new int[][] { { 0, 11000 }, { 30, 9000 }, { 60, 9000 }, { 90, 11000 } }) {
            assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(reading[0]), 10000, reading[1])
                    .participant(held("heater", 50, 3000)).build()), is(empty()));
        }
    }

    @Test
    public void whatIsLeftAQuarterOverTheBudgetCutsAMinimumOnTimeAtOnce() {
        // 9500 W on a phase of 7360 W, and nothing else to switch off
        List<Decision> decisions = algorithm.evaluate(firstPhase(6500).participant(held("heater", 50, 3000)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
        assertThat(decisions.get(0).reason(), containsString("minimum on time is cut short"));
    }

    @Test
    public void aChargerWhoseModeKeepsItChargingIsStoppedLikeAnyOther() {
        for (ChargeMode mode : List.of(ChargeMode.FAST, ChargeMode.MINSURPLUS)) {
            ParticipantState car = charging(car("car", Set.of(1)), 6).withChargeMode(mode);

            // 6500 + 1380 W on a phase of 7360 W
            List<Decision> decisions = new PhaseOverloadAlgorithm(SteeringSettings.defaults())
                    .evaluate(firstPhase(6500).participant(car).build());

            assertThat(decisions, hasSize(1));
            assertThat(decisions.get(0).action(), is(ControlAction.stop()));
        }
    }

    @Test
    public void aLoadThatDeclaresAMaximumOffTimeIsSwitchedOffLast() {
        SimpleProfile profile = new SimpleProfile(null, null, null, null, null, Duration.ofHours(4),
                LevelGate.always());
        ParticipantState freezer = ParticipantState
                .of(EnergyConsumer.of("freezer", "freezer_Switch", profile, 90).withMeasurement("freezer_Power"))
                .withReportedState("ON").withMeasuredWatts(200);

        // 250 W over: the freezer would do as the least important load, and the boiler goes in its place
        List<Decision> decisions = algorithm.evaluate(
                totalOnly(T0, 10000, 10250).participant(freezer).participant(running("boiler", 10, 3000)).build());
        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("boiler"));

        PhaseOverloadAlgorithm alone = new PhaseOverloadAlgorithm(SteeringSettings.defaults());
        assertThat(alone.evaluate(totalOnly(T0, 10000, 10250).participant(freezer).build()), is(empty()));
        decisions = alone.evaluate(totalOnly(T0.plusSeconds(60), 10000, 10250).participant(freezer).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
        assertThat(decisions.get(0).reason(), containsString("although it declares a maximum off time"));
    }

    @Test
    public void aWaitForANewerReadingGivesUpAfterFiveMinutes() {
        // a meter that reports only when its value changes: the reading is three hours old and stays
        Instant read = T0.minus(Duration.ofHours(3));
        for (int seconds = 0; seconds < 300; seconds += 60) {
            assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(seconds), 10000, 11000).gridReadAt(read)
                    .participant(held("heater", 50, 3000)).build()), is(empty()));
        }

        List<Decision> decisions = algorithm.evaluate(totalOnly(T0.plusSeconds(300), 10000, 11000).gridReadAt(read)
                .participant(held("heater", 50, 3000)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void theBatteryWaitGivesUpOnAReadingThatIsNotRenewed() {
        EnergyConsumer car = car("car", ALL);
        Instant read = T0.minus(Duration.ofHours(3));
        for (int seconds = 0; seconds < 300; seconds += 60) {
            assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(seconds), 10000, 12300).gridReadAt(read)
                    .participant(charging(car, 16)).participant(steeredBattery()).build()), is(empty()));
        }

        List<Decision> decisions = algorithm.evaluate(totalOnly(T0.plusSeconds(300), 10000, 12300).gridReadAt(read)
                .participant(charging(car, 16)).participant(steeredBattery()).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(12.0));
    }

    /** A site whose first phase of 25 A is read every few seconds and whose total comes in every five minutes. */
    private static EnergyContext.Builder fastPhaseSlowTotal(int afterSeconds, double otherWatts) {
        Instant now = T0.plusSeconds(afterSeconds);
        return EnergyContext.builder(now, EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofWatts(17250).withPhaseWatts(1, 5750)).gridWatts(-6000)
                .gridReadAt(T0.minusSeconds(100)).uncontrolledPhaseWatts(1, otherWatts).measuredPhase(1)
                .phaseReadAt(1, now.minusSeconds(2));
    }

    @Test
    public void aPhaseIsJudgedOnItsOwnReadingWhateverTheAgeOfTheTotal() {
        EnergyConsumer car = car("car", Set.of(1));

        // 2530 + 3450 W is 230 W over
        List<Decision> decisions = algorithm
                .evaluate(fastPhaseSlowTotal(0, 2530).participant(charging(car, 15)).build());
        assertThat(amperes(decisions.get(0)), is(14.0));

        // an oven adds 920 W, and the reading of the total has not been renewed
        decisions = steps(fastPhaseSlowTotal(60, 3450).participant(charging(car, 14)).build());
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(10.0));
    }

    @Test
    public void aClockThatIsSetBackStartsTheWaitsOver() {
        Instant ahead = T0.plus(Duration.ofHours(1));
        EnergyConsumer car = car("car", ALL);
        assertThat(algorithm.evaluate(
                totalOnly(ahead, 10000, 12300).participant(charging(car, 16)).participant(steeredBattery()).build()),
                is(empty()));

        assertThat(withBattery(12300), is(empty()));
        assertThat(withBattery(12300), hasSize(1));
    }

    @Test
    public void aModeDeviceWithSeveralModesFitsAgainAtTheModeItWasIn() {
        EnergyConsumer pump = EnergyConsumer.of("pump", "pump_Mode",
                ModeControllableProfile.of("blocked", "normal", "recommended", "forced")
                        .withModeDraws(Map.of("blocked", new QuantityType<>(0, Units.WATT), "normal",
                                new QuantityType<>(1500, Units.WATT), "recommended",
                                new QuantityType<>(3000, Units.WATT), "forced", new QuantityType<>(5000, Units.WATT))),
                20).withMeasurement("pump_Power");
        ParticipantState blocked = ParticipantState.of(pump).withReportedState("blocked").withMeasuredWatts(0);
        assertThat(algorithm.evaluate(totalOnly(T0, 5750, 6000)
                .participant(ParticipantState.of(pump).withReportedState("normal").withMeasuredWatts(1400)).build())
                .get(0).action(), is(ControlAction.mode("blocked")));

        // the wait is over, and the 1500 W of the mode it was in do not fit next to 4500 W
        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(300), 5750, 4500).participant(blocked).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reason(), is("restricted for the fuse at " + clock(T0)
                + ", not restarted while there is no room for the 1500 W it draws"));

        // next to a base load of 1000 W they fit, whatever its strongest mode would draw
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(360), 5750, 1000).participant(blocked).build()),
                is(empty()));
    }

    @Test
    public void aLoadThatDidNotFollowItsSwitchOffIsNotKeptAsItIs() {
        assertThat(boiler(0, 11000, true).get(0).action(), is(ControlAction.off()));

        // the switch-off got lost: the boiler is still on, and what else caused the overload is gone
        assertThat(boiler(120, 9000, true), is(empty()));

        // once it is off it is kept off like any other load that was shed
        assertThat(boiler(180, 6000, false).get(0).action(), is(ControlAction.hold()));
    }

    @Test
    public void aStoppedCarThatStillReportsItsOldSetpointIsNotRestartedForFiveMinutes() {
        EnergyConsumer car = car("car", ALL);
        assertThat(
                algorithm.evaluate(totalOnly(T0, 10000, 14500).participant(charging(car, 6)).build()).get(0).action(),
                is(ControlAction.stop()));

        // it stopped at once, and its Item is polled so slowly that it still says 6 A after the command has lapsed
        List<Decision> decisions = algorithm.evaluate(
                totalOnly(T0.plusSeconds(90), 10000, 6000).participant(charging(car, 6).withMeasuredWatts(0)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.hold()));
        assertThat(decisions.get(0).reason(),
                is("stopped for the fuse at " + clock(T0) + ", not restarted before " + clock(T0.plusSeconds(300))));
    }

    @Test
    public void aCarThatOnceDidNotFollowIsCountedOnAgainOnceTheBudgetsHeldForFiveMinutes() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);
        twoCars(0, 0, charging(first, 20), charging(second, 20));
        twoCars(120, 0, charging(first, 20), charging(second, 20));
        assertThat(twoCars(240, 0, charging(first, 20), charging(second, 12)), is(empty()));

        // the next evening there are 3 A of other load: the first car gives them, and the second is left alone
        List<Decision> decisions = twoCars(86400, 3, charging(first, 20), charging(second, 12));

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("a"));
        assertThat(amperes(decisions.get(0)), is(17.0));
    }

    @Test
    public void aDeviceThatDoesNotFollowStaysMarkedWhileTheOverloadLasts() {
        EnergyConsumer first = car("a", ALL);
        EnergyConsumer second = car("b", ALL);
        twoCars(0, 0, charging(first, 20), charging(second, 20));
        twoCars(120, 0, charging(first, 20), charging(second, 20));

        // ten minutes later the second car has not followed either and the phases are still over
        List<Decision> decisions = twoCars(720, 0, charging(first, 20), charging(second, 20));

        assertThat(decisions.stream().map(Decision::participantId).toList(), containsInAnyOrder("a", "b"));
        assertThat(decisions.stream().map(Decision::action).toList(), everyItem(is(ControlAction.stop())));
    }

    @Test
    public void twoJudgementsAfterADipAreNoExcessThatLasts() {
        // an oven element on a cycle of 15 s: over at 0 and 15 s, within the budget until 75 s, over again from 90 s
        for (int seconds = 0; seconds <= 135; seconds += 15) {
            boolean over = seconds <= 15 || seconds >= 90;
            assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(seconds), 10000, over ? 11000 : 9000)
                    .participant(held("heater", 50, 3000)).build()), is(empty()));
        }

        List<Decision> decisions = algorithm
                .evaluate(totalOnly(T0.plusSeconds(150), 10000, 11000).participant(held("heater", 50, 3000)).build());
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    /** A charger declared to hold its minimum that is stopped for the fuse two minutes after the start. */
    private EnergyConsumer stoppedHoldingCharger() {
        EnergyConsumer car = holdingWallbox("car", 10, 6, 16).withPhases(Set.of(1)).withMeasurement("car_Power");
        algorithm.evaluate(totalOnly(T0, 8000, 10680).participant(charging(car, 16)).build());
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(120), 8000, 8380).participant(charging(car, 6)).build())
                .get(0).action(), is(ControlAction.stop()));
        return car;
    }

    @Test
    public void aChargerDeclaredToHoldItsMinimumIsNotStartedAgainMoreThanAnHourAfterItsStop() {
        EnergyConsumer car = stoppedHoldingCharger();

        // the cooking goes on for an hour
        assertThat(steps(totalOnly(T0.plusSeconds(3600), 8000, 7000).participant(charging(car, 0)).build()),
                is(empty()));

        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(3780), 8000, 500).participant(charging(car, 0)).build()),
                is(empty()));
    }

    @Test
    public void aChargerDeclaredToHoldItsMinimumIsNotStartedAgainOnceItsCarWasUnplugged() {
        EnergyConsumer car = stoppedHoldingCharger();
        Instant unplugged = T0.plusSeconds(180);
        assertThat(
                algorithm.evaluate(totalOnly(unplugged, 8000, 7000)
                        .participant(charging(car, 0).withReady(false).withReadyChangedAt(unplugged)).build()),
                is(empty()));

        // half an hour later a car is plugged in, with room for its minimum and without sun
        Instant plugged = T0.plusSeconds(1800);
        assertThat(algorithm.evaluate(
                totalOnly(plugged, 8000, 500).participant(charging(car, 0).withReadyChangedAt(plugged)).build()),
                is(empty()));
    }

    @Test
    public void aChargerThatWasPluggedInAgainBetweenTwoCyclesIsNotStartedAgainEither() {
        EnergyConsumer car = stoppedHoldingCharger();

        Instant plugged = T0.plusSeconds(1700);
        assertThat(algorithm.evaluate(totalOnly(T0.plusSeconds(1800), 8000, 500)
                .participant(charging(car, 0).withReadyChangedAt(plugged)).build()), is(empty()));
    }

    @Test
    public void theFloorLetsTheReductionThroughWhateverTheBudgetSays() {
        EnergyConsumer car = car("car", ALL);
        EnergyContext context = site(2000).participant(charging(car, 32)).build();
        List<Decision> decisions = algorithm.evaluate(context);

        ElectricalLimitFloor.Result result = new ElectricalLimitFloor(new PowerEstimator(230)).apply(context,
                decisions);

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision(), is(decisions.get(0)));
    }
}
