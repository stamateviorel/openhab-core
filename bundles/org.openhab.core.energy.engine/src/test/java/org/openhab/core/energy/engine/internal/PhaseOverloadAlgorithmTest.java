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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.SteeringSettings;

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
        return context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofAmperesPerPhase(32, 230, 3)).gridWatts(0)
                .uncontrolledPhaseWatts(1, otherWatts).measuredPhase(1);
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

        List<Decision> decisions = algorithm
                .evaluate(firstPhase(6000).participant(charging(car, 6)).participant(held("heater", 50, 3000)).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("car", "heater"));
        Decision last = decisions.get(1);
        assertThat(last.action(), is(ControlAction.off()));
        assertThat(last.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(last.reason(), containsString("minimum on time is cut short to protect the fuse"));
    }

    @Test
    public void theLeastImportantLoadInItsMinimumOnTimeGoesFirstAndOnlyAsManyAsNeeded() {
        List<Decision> decisions = algorithm.evaluate(firstPhase(3000).participant(held("first", 1, 3000))
                .participant(held("second", 2, 1000)).participant(held("third", 3, 1500)).build());

        // 1140 W over: the 1500 W of the least important one is enough
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("third"));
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

        List<Decision> decisions = algorithm.evaluate(
                totalOnly(T0, 2000, 8000).participant(charging(car, 6)).participant(held("heater", 50, 3000)).build());

        assertThat(decisions.stream().map(Decision::participantId).toList(), contains("car", "heater"));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
        assertThat(decisions.get(1).action(), is(ControlAction.off()));
        assertThat(decisions.get(1).reason(), containsString("minimum on time is cut short"));
    }

    @Test
    public void whatAPhaseTakesOffIsNotTakenOffAgainForTheTotal() {
        EnergyConsumer onFirst = car("one", Set.of(1));
        EnergyConsumer onSecond = car("two", Set.of(2));
        EnergyContext context = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.ofWatts(11000).withPhaseWatts(1, 5750).withPhaseWatts(2, 5750))
                .gridWatts(-12000).uncontrolledPhaseWatts(1, 2000).uncontrolledPhaseWatts(2, 400).measuredPhase(1)
                .measuredPhase(2).participant(charging(onFirst, 20)).participant(charging(onSecond, 20)).build();

        List<Decision> decisions = algorithm.evaluate(context);

        // phase 1 is 850 W over and the site 1000 W: 16 A instead of 20 A on phase 1 takes 920 W off, the rest is small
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

    @Test
    public void anExcessTheBatteryCoveredStartsTheWaitOver() {
        EnergyConsumer car = car("car", ALL);
        ParticipantState charging = charging(car, 16);

        for (double importWatts : new double[] { 12300, 9500, 12300 }) {
            assertThat(algorithm.evaluate(totalOnly(clock.instant(), 10000, importWatts).participant(charging)
                    .participant(steeredBattery()).build()), is(empty()));
            clock.advance(Duration.ofSeconds(60));
        }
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
