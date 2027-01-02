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

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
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
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The electrical-limit floor, requirement by requirement.
 * <p>
 * Covers the scenarios of <em>Electrical limits outrank optimization</em> ("Budget respected at dispatch time",
 * "Phase-aware headroom"), the four dispositions - trim, defer, leave untouched, refuse with a reason - with the
 * ladder's own two exceptions, and the freeze half of the safe state.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ElectricalLimitFloorTest {

    private static final String TEST_ALGORITHM = "test";

    private ElectricalLimitFloor floor() {
        return new ElectricalLimitFloor(new PowerEstimator(230));
    }

    @Test
    public void budgetIsRespectedAtDispatchTime() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating)).participant(ParticipantState.of(boiler)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1),
                        Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().participantId(), is("heating"));
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("boiler"));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void anAlreadyLoadedSiteLeavesLessHeadroom() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(4000).participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).detail(), containsString("6000 W available"));
    }

    @Test
    public void phaseHeadroomIsAccountedForBeyondTheSiteTotal() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2000)
                .uncontrolledPhaseWatts(1, 2000).participant(state).build();
        Decision sixteenAmps = Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1);

        ElectricalLimitFloor.Result result = floor().apply(context, List.of(sixteenAmps));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        ElectricalLimitFloor.Admission admission = result.admitted().get(0);
        assertThat(admission.original(), is(sixteenAmps));
        ControlAction trimmed = admission.decision().action();
        assertThat(trimmed, instanceOf(ControlAction.SetCurrent.class));
        double amperes = ((ControlAction.SetCurrent) trimmed).current().doubleValue();
        // 1680 W of phase headroom is 7.3 A, rounded down to the 1 A step
        assertThat(amperes, is(7.0));
        assertThat(amperes * 230 + 2000, lessThanOrEqualTo(3680.0));
    }

    @Test
    public void aTrimmedSetpointIsRoundedDownToTheConfiguredStep() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2000)
                .uncontrolledPhaseWatts(1, 2000).participant(state).build();
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Power", ControllableProfile.watts(500, 3000), 1);
        EnergyContext heating = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(2000))
                .uncontrolledWatts(500).participant(ParticipantState.of(heater)).build();

        ControlAction current = new ElectricalLimitFloor(new PowerEstimator(230), 0.5, 100)
                .apply(context, List.of(Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1)))
                .admitted().get(0).decision().action();
        ControlAction power = floor()
                .apply(heating, List.of(Decision.of("heater", ControlAction.watts(3000), TEST_ALGORITHM, 1))).admitted()
                .get(0).decision().action();

        assertThat(((ControlAction.SetCurrent) current).current().doubleValue(), is(7.0));
        // 1500 W of headroom, rounded down to the default 230 W step
        assertThat(((ControlAction.SetPower) power).power().doubleValue(), is(1380.0));
    }

    @Test
    public void aTrimThatRoundsBelowTheMinimumIsDeferred() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        // 6.5 A of phase headroom with a 4 A step rounds to 4 A, below the 6 A minimum
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2185)
                .uncontrolledPhaseWatts(1, 2185).participant(state).build();

        ElectricalLimitFloor.Result result = new ElectricalLimitFloor(new PowerEstimator(230), 4, 230).apply(context,
                List.of(Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void theSameDecisionPassesUntrimmedWhenOnlyTheTotalIsDeclared() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(20000))
                .uncontrolledWatts(2000).uncontrolledPhaseWatts(1, 2000).participant(state).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).original(), is(nullValue()));
    }

    @Test
    public void aTrimBelowTheDeclaredMinimumBecomesADeferral() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(3000)
                .uncontrolledPhaseWatts(1, 3000).participant(state).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void decisionsThatReduceLoadAreNeverTrimmed() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(9000).participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.off(), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.rejected(), is(empty()));
    }

    @Test
    public void theFloorAppliesWhicheverAlgorithmProposed() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating)).participant(ParticipantState.of(boiler)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), "compiled-add-on", 1),
                        Decision.of("boiler", ControlAction.on(), "user-script", 2)));

        assertThat(result.rejected().get(0).decision().algorithmId(), is("user-script"));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    /**
     * The ladder is fixed and states its own two exceptions. A device protection is <em>not</em> one of them: it
     * outranks optimization and level gates, and it is outranked by the electrical limits, so a duty-cycle guarantee
     * that would push the site past its budget is deferred like anything else and runs as soon as headroom exists.
     * There is one ladder and nothing selects another.
     */
    @Test
    public void aProtectionIsOutrankedByTheElectricalLimitAndNothingCanReorderThat() {
        EnergyConsumer fridge = simple("fridge", 1, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(9000).participant(ParticipantState.of(fridge)).build();
        Decision dutyCycle = new Decision("fridge", ControlAction.on(), "protections", 1,
                DecisionKind.DEVICE_PROTECTION, "maximum OFF time exceeded");

        ElectricalLimitFloor.Result result = floor().apply(context, List.of(dutyCycle));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    /**
     * The first of the ladder's two stated exceptions: a consumer its owner marked hands-off is never shed, and its
     * draw is booked so that everything else is trimmed <em>against</em> it rather than competing with it. Marking a
     * device hands-off therefore costs the floor nothing - which is the whole reason the flag exists instead of users
     * deleting the declaration.
     */
    @Test
    public void aHandsOffLoadIsBookedAndNeverSteered() {
        EnergyConsumer manual = handsOff("manual", 1, 3000);
        EnergyConsumer heating = simple("heating", 2, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(manual).withReportedState("ON").withMeasuredWatts(3000))
                .participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("manual", ControlAction.off(), TEST_ALGORITHM, 1),
                        Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 2)));

        // the hands-off decision passes the floor untouched; the engine's own prohibitions withhold it afterwards
        ElectricalLimitFloor.Admission untouched = result.admitted().stream()
                .filter(admission -> "manual".equals(admission.decision().participantId())).findFirst().orElseThrow();
        assertThat(untouched.decision().action(), is(ControlAction.off()));
        assertThat(untouched.detail(), containsString("hands-off"));
        // its 3 kW was booked, so the 9 kW heating no longer fits under the 10 kW budget, and the refusal says why
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("heating"));
        assertThat(result.rejected().get(0).detail(), containsString("manual"));
        assertThat(result.rejected().get(0).detail(), containsString("does not allow the floor to shed"));
    }

    /**
     * The second stated exception: a Batch program already running is left alone, whatever the overload.
     */
    @Test
    public void aRunningBatchProgrammeIsNotInterrupted() {
        EnergyConsumer dishwasher = EnergyConsumer.of("dishwasher", "Dishwasher_Switch",
                new BatchProfile(new QuantityType<Power>(2000, Units.WATT), Duration.ofHours(2), null), 1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(dishwasher).withReportedState("ON").withMeasuredWatts(2000)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("dishwasher", ControlAction.off(), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).detail(), containsString("running batch program"));
    }

    /**
     * Shape decides how, priority decides who. Two loads, one continuous and one a switch: the continuous one is
     * trimmed to the boundary and the switch is deferred, because a switch has no intermediate value - not because
     * one of them happened to be easier to act on.
     */
    @Test
    public void theShapeOfALoadDecidesWhetherItIsTrimmedOrDeferred() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        EnergyConsumer heating = simple("heating", 2, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(wallbox)).participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("wallbox", ControlAction.amperes(32), TEST_ALGORITHM, 1),
                        Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().participantId(), is("wallbox"));
        assertThat(result.admitted().get(0).original(), is(not(nullValue())));
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("heating"));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    /**
     * Untrimmability never reorders the shedding. With the roles reversed - the better-priority load a switch that
     * can only be deferred, the worse-priority one a continuous load that could be trimmed to fit - the switch is
     * still served first and the continuous load is the one that gives way. A floor that resolved overloads by
     * reaching for whatever was easiest to act on would quietly invert the user's priorities.
     */
    @Test
    public void untrimmabilityDoesNotChangeTheShedOrder() {
        EnergyConsumer heating = simple("heating", 1, 4000);
        EnergyConsumer wallbox = wallbox("wallbox", 2, 6, 32);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(6000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating))
                .participant(ParticipantState.of(wallbox).withPhases(Set.of(1))).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1),
                        Decision.of("wallbox", ControlAction.amperes(32), TEST_ALGORITHM, 2)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted().get(0).decision().participantId(), is("heating"));
        assertThat(result.admitted().get(0).original(), is(nullValue()));
        // the worse-priority load is the one that gives way, by trimming rather than by being skipped over
        assertThat(result.admitted().get(1).decision().participantId(), is("wallbox"));
        assertThat(result.admitted().get(1).original(), is(not(nullValue())));
    }

    /**
     * Deferring a Simple load that is <em>already running</em> means switching it off - the deferral is still
     * published so a planner can reschedule it, and a switch-off is admitted in its place so that the site actually
     * comes back inside its limits.
     */
    @Test
    public void deferringALoadThatIsAlreadyRunningSwitchesItOff() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating).withReportedState("ON").withMeasuredWatts(9000)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.off()));
        assertThat(result.admitted().get(0).decision().kind(), is(DecisionKind.ELECTRICAL_LIMIT));
    }

    /**
     * A running load inside its declared minimum runtime is <strong>held</strong>, not shed: the ladder puts device
     * protections above optimization, and the floor may not resolve an overload by breaking one. Getting this
     * backwards would cut a compressor's run short every time the site got busy.
     */
    @Test
    public void aProtectionHoldsALoadUntilTheOverloadSwitchesItOffAsALastResort() {
        EnergyConsumer compressor = EnergyConsumer.of("compressor", "Compressor_Switch",
                new SimpleProfile(new QuantityType<Power>(9000, Units.WATT), null, Duration.ofMinutes(15), null, null,
                        null, LevelGate.always()),
                1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(compressor).withReportedState("ON").withMeasuredWatts(9000)
                        .withLastChangedAt(T0.minus(Duration.ofMinutes(5))))
                .build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("compressor", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        // no switch-off was admitted in its place: the protection outranks the deferral
        assertThat(result.admitted(), is(empty()));

        // the reading of the phase carries the load, which declares no phase, and is under a quarter over its budget
        EnergyContext measured = context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.unlimited().withPhaseWatts(1, 8000)).uncontrolledWatts(0)
                .uncontrolledPhaseWatts(1, 9000).measuredPhase(1).participant(context.consumers().getFirst()).build();
        PhaseOverloadAlgorithm response = new PhaseOverloadAlgorithm(SteeringSettings.defaults());
        assertThat(response.evaluate(measured), is(empty()));

        // a minute later the phase is still over
        EnergyContext later = EnergyContext.builder(T0.plusSeconds(60), EnergyLevel.NORMAL).limits(measured.limits())
                .uncontrolledWatts(0).uncontrolledPhaseWatts(1, 9000).measuredPhase(1)
                .participant(context.consumers().getFirst()).build();
        List<Decision> overload = response.evaluate(later);
        ElectricalLimitFloor.Result shed = floor().apply(later, overload);

        assertThat(shed.admitted(), hasSize(1));
        assertThat(shed.admitted().get(0).decision().action(), is(ControlAction.off()));
    }

    private static EnergyContext sunnySite(double importWatts) {
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withPhases(Set.of(1, 2, 3)).withReportedState("14 A").withMeasuredWatts(9660);
        // 4000 W of house load and a car at 14 A, most of it from the sun
        return context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(4000)).gridWatts(-importWatts)
                .uncontrolledWatts(4000).participant(car).build();
    }

    @Test
    public void aReductionIsSentAsDecidedWhileTheImportIsWithinTheBudget() {
        Decision reduce = Decision.of("ev", ControlAction.amperes(8), TEST_ALGORITHM, 1);

        ElectricalLimitFloor.Result result = floor().apply(sunnySite(3660), List.of(reduce));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(8)));
    }

    @Test
    public void aReductionThatDoesNotFitStillGivesWayToTheFloorWhileTheImportIsOverTheBudget() {
        Decision reduce = Decision.of("ev", ControlAction.amperes(8), TEST_ALGORITHM, 1);

        ElectricalLimitFloor.Result result = floor().apply(sunnySite(4500), List.of(reduce));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.stop()));
    }

    @Test
    public void anIncreaseIsHeldToTheBooksAlsoWhileTheImportIsWithinTheBudget() {
        Decision raise = Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1);

        ElectricalLimitFloor.Result result = floor().apply(sunnySite(3660), List.of(raise));

        assertThat(result.admitted().stream().map(admission -> admission.decision().action()).toList(),
                not(hasItem(ControlAction.amperes(32))));
    }

    private static EnergyContext.Builder threePhasesOf25A(double first, double others) {
        return context(EnergyLevel.NORMAL)
                .limits(ElectricalLimits.unlimited().withPhaseWatts(1, 5750).withPhaseWatts(2, 5750).withPhaseWatts(3,
                        5750))
                .uncontrolledWatts(0).uncontrolledPhaseWatts(1, first).uncontrolledPhaseWatts(2, others)
                .uncontrolledPhaseWatts(3, others).measuredPhase(1).measuredPhase(2).measuredPhase(3);
    }

    @Test
    public void aCarWithoutDeclaredPhasesIsNotRaisedOnADrawItsMeterStillShows() {
        // turned down from 20 A to 7 A: the first phase reads 1000 W, an oven of 3000 W and the 1610 W of the car
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withReportedState("7 A").withMeasuredWatts(13800);
        EnergyContext context = threePhasesOf25A(5610, 2610).participant(car).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(7)));
    }

    @Test
    public void aCarWhoseMeterLagsIsNotRaisedToASetpointItsOldDrawWouldCover() {
        // turned down from 20 A to 7 A, its meter still shows the 13800 W of before; 18 A would draw less than that.
        // The house takes 4000 W and the car really 4830 W, so the import is within the 10000 W
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withPhases(Set.of(1, 2, 3)).withReportedState("7 A").withMeasuredWatts(13800);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).gridWatts(-8830)
                .uncontrolledWatts(4000).participant(car).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(18), TEST_ALGORITHM, 1)));

        // 6000 W are free, at up to 759 W for an ampere: it keeps its 7 A, not the 18 A that would bring the import
        // to 16420 W
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(7)));
    }

    @Test
    public void aPhaseThatReadsLessThanACarWithoutDeclaredPhasesDrawsIsNotCountedBelowZero() {
        // the sun carries most of the car on every phase
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withReportedState("16 A").withMeasuredWatts(11040);
        EnergyContext context = threePhasesOf25A(1000, 1000).participant(car).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1)));

        // no more than the fuse of a phase carries
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(25)));
    }

    @Test
    public void aRaiseIsTrimmedAtWhatAnAmpereOfTheCarReallyDraws() {
        // at 241 V a car at 21 A draws 15183 W, 723 W for every ampere
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withPhases(Set.of(1, 2, 3)).withReportedState("21 A").withMeasuredWatts(15183);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(17250))
                .uncontrolledWatts(1700).participant(car).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1)));

        // 15550 W is free next to the other load: 21 A at 723 W, where 22 A would draw 15906 W
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(21)));
    }

    /** A car on three phases that reports this current and draws this power, next to the given other load. */
    private static EnergyContext carNextTo(double amperes, double measuredWatts, double budget, double otherWatts) {
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withPhases(Set.of(1, 2, 3)).withReportedState(amperes + " A").withMeasuredWatts(measuredWatts);
        return context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(budget)).uncontrolledWatts(otherWatts)
                .participant(car).build();
    }

    @Test
    public void aRaiseThatFitsAtTheNominalVoltageIsTrimmedAtWhatAnAmpereReallyDraws() {
        // at 240 V a car at 31 A draws 22320 W, 720 W for every ampere
        EnergyContext context = carNextTo(31, 22320, 36570, 14000);

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(32), TEST_ALGORITHM, 1)));

        // 22570 W is free next to the other load: 32 A is 22080 W on paper and 23040 W at the meter
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(31)));
    }

    @Test
    public void aTrimmedCurrentIsNeverBelowTheMinimumOfTheCharger() {
        // at 253 V a car at its minimum of 6 A draws 4554 W, 759 W for every ampere
        EnergyContext context = carNextTo(6, 4554, 10000, 5800);
        ElectricalLimitFloor halfAmpereSteps = new ElectricalLimitFloor(new PowerEstimator(230), 0.5,
                SteeringSettings.DEFAULT_POWER_STEP);

        ElectricalLimitFloor.Result result = halfAmpereSteps.apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(10), TEST_ALGORITHM, 1)));

        // 4200 W is free: 5.5 A at the meter, which no charger takes, and 6 A at the nominal voltage
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(6)));
    }

    @Test
    public void aCarAtItsMinimumIsNotStoppedForWhatTheMainsVoltageAdds() {
        // at 240 V a car at its minimum of 6 A draws 4320 W, and 4200 W is free next to the other load
        EnergyContext context = carNextTo(6, 4320, 10000, 5800);

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(10), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(6)));
    }

    @Test
    public void aCarWhoseMinimumDoesNotFitAtTheNominalVoltageIsStillRefused() {
        EnergyContext context = carNextTo(6, 4320, 10000, 5900);

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("ev", ControlAction.amperes(10), TEST_ALGORITHM, 1)));

        // 4100 W is free, under the 4140 W of 6 A
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void anOverloadAnswerAboveTheSetpointInForceIsHeldToTheBooksLikeAnyOtherDecision() {
        ParticipantState car = ParticipantState.of(wallbox("ev", 1, 6, 32).withMeasurement("EV_Power"))
                .withPhases(Set.of(1, 2, 3)).withReportedState("10 A").withMeasuredWatts(6900);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(12000))
                .uncontrolledWatts(6000).participant(car).build();
        Decision raise = new Decision("ev", ControlAction.amperes(15), PhaseOverloadAlgorithm.ID, 0,
                DecisionKind.ELECTRICAL_LIMIT, "the site is over its power budget");

        ElectricalLimitFloor.Result result = floor().apply(context, List.of(raise));

        // 6000 W is free next to the other load, 8 A
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(8)));
    }

    /**
     * The same hold, on a site that does not persist the compressor's Item. The protection then runs on the
     * first-observation clock, and the floor has to read <em>that</em> clock too: if it read the device history alone
     * it would find no protection, shed the load, and break a minimum runtime the engine is simultaneously reporting
     * that it is enforcing.
     */
    @Test
    public void aProtectionOnTheFirstObservationClockHoldsTheLoadJustTheSame() {
        EnergyConsumer compressor = EnergyConsumer.of("compressor", "Compressor_Switch",
                new SimpleProfile(new QuantityType<Power>(9000, Units.WATT), null, Duration.ofMinutes(15), null, null,
                        null, LevelGate.always()),
                1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(compressor).withReportedState("ON").withMeasuredWatts(9000)
                        .withFirstObservedAt(T0.minus(Duration.ofMinutes(5))))
                .build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("compressor", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(result.admitted(), is(empty()));
    }

    /**
     * A managed load that is running, measured and decided about by nobody this cycle still occupies headroom.
     * <p>
     * That is the ordinary case rather than an exotic one: a device already in the state it would be commanded to
     * gets no decision at all, and the snapshot subtracts its measured draw from the uncontrolled figure precisely
     * because the floor is supposed to be accounting for it directly. Booked in neither place, three kilowatts of
     * boiler would be invisible and the site would be dispatched past the budget the floor exists to defend.
     */
    @Test
    public void aRunningLoadNobodyDecidedAboutStillOccupiesHeadroom() {
        EnergyConsumer boiler = simple("boiler", 2, 3000).withMeasurement("Boiler_Power");
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000))
                .participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat("9 kW does not fit beside a boiler already drawing 3 kW of a 10 kW budget", result.admitted(),
                is(empty()));
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).detail(), containsString("7000 W available"));
    }

    /**
     * Its own pre-booking is available to its own decision, because a command replaces what a device draws rather
     * than adding to it - otherwise every metered load would be counted twice the moment anything addressed it.
     */
    @Test
    public void aRunningLoadIsNotChargedTwiceForItsOwnDecision() {
        EnergyConsumer boiler = simple("boiler", 2, 3000).withMeasurement("Boiler_Power");
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(4000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(3000)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
    }

    /**
     * And when the floor does shed a running load, the headroom it was holding is released to what comes after it -
     * otherwise shedding would free nothing within the cycle that decided to shed.
     */
    @Test
    public void sheddingARunningLoadFreesItsHeadroomForTheRest() {
        EnergyConsumer boiler = simple("boiler", 1, 8000).withMeasurement("Boiler_Power");
        EnergyConsumer heating = simple("heating", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(3000)
                .participant(ParticipantState.of(boiler).withReportedState("ON").withMeasuredWatts(8000))
                .participant(ParticipantState.of(heating)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 1),
                        Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 2)));

        assertThat("8 kW does not fit beside 3 kW of uncontrolled load", result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("boiler"));
        assertThat("the boiler is deferred and switched off", result.admitted().get(0).decision().action(),
                is(ControlAction.off()));
        assertThat("and the 3 kW heating then fits in what it freed", result.admitted(), hasSize(2));
        assertThat(result.admitted().get(1).decision().participantId(), is("heating"));
    }

    private static final EnergyConsumer HEAT_PUMP = EnergyConsumer.of("heatpump", "HeatPump_Mode",
            ModeControllableProfile.of("blocked", "normal", "encouraged", "forced"), 1);

    @Test
    public void aRaiseOfUnknownDemandIsDeferredWhileALimitIsDeclared() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(HEAT_PUMP)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(result.rejected().get(0).detail(), containsString("demand unknown"));
    }

    private static final EnergyProvider AMPERE_BATTERY = EnergyProvider
            .of("battery", "Battery_Power", ProviderRole.BATTERY).withControl("Battery_Current",
                    new QuantityType<>(-50, Units.AMPERE), new QuantityType<>(50, Units.AMPERE));

    private ElectricalLimitFloor.Result batteryAt(double amperes, double uncontrolled, boolean stale) {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000))
                .uncontrolledWatts(uncontrolled).measurementsStale(stale)
                .participant(ParticipantState.of(AMPERE_BATTERY).withMeasuredWatts(0)).build();
        return floor().apply(context,
                List.of(Decision.of("battery", ControlAction.amperes(amperes), TEST_ALGORITHM, 1)));
    }

    @Test
    public void aBatteryInAmperesIsBroughtToRestAndDischargesUnderALimit() {
        for (double amperes : new double[] { 0, -20 }) {
            for (boolean stale : new boolean[] { false, true }) {
                ElectricalLimitFloor.Result result = batteryAt(amperes, 12000, stale);

                assertThat(result.rejected(), is(empty()));
                assertThat(result.admitted(), hasSize(1));
                assertThat(result.admitted().get(0).decision().action(), is(ControlAction.amperes(amperes)));
            }
        }
    }

    @Test
    public void aBatteryInAmperesChargesWithWhatFitsTheLimit() {
        assertThat(batteryAt(10, 1000, false).admitted().get(0).decision().action(), is(ControlAction.amperes(10)));
        // an ampere counts as 690 W, so 4000 W of headroom carries 5 A of it
        assertThat(batteryAt(20, 6000, false).admitted().get(0).decision().action(), is(ControlAction.amperes(5)));
        assertThat(batteryAt(20, 10000, false).admitted(), is(empty()));
        assertThat(batteryAt(20, 1000, true).admitted(), is(empty()));
    }

    @Test
    public void aRaiseOfUnknownDemandIsDeferredUnderAPhaseLimitToo() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.unlimited().withPhaseWatts(1, 3680))
                .participant(ParticipantState.of(HEAT_PUMP).withReportedState("normal")).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("encouraged"), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    private ElectricalLimitFloor.Result raised(double uncontrolled, String reported, String wanted) {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000))
                .uncontrolledWatts(uncontrolled).participant(ParticipantState.of(HEAT_PUMP).withReportedState(reported))
                .build();
        return floor().apply(context, List.of(Decision.of("heatpump", ControlAction.mode(wanted), TEST_ALGORITHM, 1)));
    }

    @Test
    public void aDeviceInItsLowestModeMayGoOneModeUpWithoutADeclaredDraw() {
        ElectricalLimitFloor.Result result = raised(1000, "blocked", "normal");

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.mode("normal")));
        assertThat(result.admitted().get(0).detail(), containsString("not counted against the budget"));
    }

    @Test
    public void aDeviceInItsLowestModeGetsTheNextModeInPlaceOfAHigherOneWithoutADeclaredDraw() {
        ElectricalLimitFloor.Result result = raised(1000, "blocked", "forced");

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.mode("normal")));
        assertThat(result.admitted().get(0).original(), is(notNullValue()));
    }

    @Test
    public void aDeviceInItsLowestModeStaysThereWhileTheSiteHasNoHeadroom() {
        ElectricalLimitFloor.Result result = raised(5000, "blocked", "normal");

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    @Test
    public void theNextModeIsHeldAgainstTheHeadroomWhereItsDrawIsDeclared() {
        EnergyConsumer heatPump = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("blocked", "normal", "encouraged", "forced")
                        .withModeDraws(Map.of("normal", new QuantityType<>(2000, Units.WATT))),
                1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000))
                .uncontrolledWatts(4000).participant(ParticipantState.of(heatPump).withReportedState("blocked"))
                .build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected(), hasSize(1));
    }

    @Test
    public void aDeviceProtectionStartsALoadOfUnknownDemand() {
        EnergyConsumer freezer = EnergyConsumer.of("freezer", "Freezer_Switch",
                new SimpleProfile(null, null, null, null, null, null, LevelGate.always()), 1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(freezer).withReportedState("OFF")).build();
        Decision start = new Decision("freezer", ControlAction.on(), TEST_ALGORITHM, 1, DecisionKind.DEVICE_PROTECTION,
                "off for too long");

        ElectricalLimitFloor.Result result = floor().apply(context, List.of(start));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(floor().apply(context, List.of(Decision.of("freezer", ControlAction.on(), TEST_ALGORITHM, 1)))
                .rejected(), hasSize(1));
    }

    @Test
    public void aLoweringActionOfUnknownDemandPasses() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(HEAT_PUMP).withReportedState("forced"))
                .build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("normal"), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).detail(), containsString("demand unknown"));
    }

    @Test
    public void theMostRestrictedModePassesWhateverTheDeviceReports() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(HEAT_PUMP)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("blocked"), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
    }

    @Test
    public void aRaiseOfUnknownDemandIsAdmittedWhileNoLimitIsDeclared() {
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.unlimited())
                .participant(ParticipantState.of(HEAT_PUMP)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).detail(), containsString("demand unknown"));
    }

    /**
     * A mode the site declared a draw for books that draw, so a change to it that does not fit is deferred for want
     * of headroom.
     */
    @Test
    public void aModeWithADeclaredDrawIsBookedAgainstTheBudget() {
        EnergyConsumer heatPump = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("blocked", "normal", "encouraged", "forced")
                        .withModeDraws(Map.of("forced", new QuantityType<>(2400, Units.WATT))),
                1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(heatPump).withReportedState("normal")).build();

        ElectricalLimitFloor.Result undeclared = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("encouraged"), TEST_ALGORITHM, 1)));
        ElectricalLimitFloor.Result tooMuch = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat("a figure for one mode says nothing about another", undeclared.rejected().get(0).detail(),
                containsString("demand unknown"));
        assertThat(tooMuch.admitted(), is(empty()));
        assertThat(tooMuch.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(tooMuch.rejected().get(0).detail(), containsString("no headroom"));
    }

    /**
     * What the floor books is the larger of the declared figure and the live measurement <em>while the load is
     * running</em> - so an appliance that ignores the envelope it was given is constrained rather than hidden behind
     * the command it did not honor.
     */
    @Test
    public void aDeviceThatIgnoresItsEnvelopeIsBookedAtWhatItActuallyDraws() {
        EnergyConsumer heating = simple("heating", 1, 3000);
        EnergyConsumer boiler = simple("boiler", 2, 3000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(7000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating).withReportedState("ON").withMeasuredWatts(5000))
                .participant(ParticipantState.of(boiler)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1),
                        Decision.of("boiler", ControlAction.on(), TEST_ALGORITHM, 2)));

        // 5000 booked for the heating rather than its declared 3000, so 3000 for the boiler no longer fits
        assertThat(result.rejected(), hasSize(1));
        assertThat(result.rejected().get(0).decision().participantId(), is("boiler"));
    }

    /**
     * An idle load is booked at its declaration, not at the nothing it currently measures - otherwise a site could
     * admit every load it owns on the grounds that none of them is drawing yet.
     */
    @Test
    public void anIdleLoadIsBookedAtItsDeclarationRatherThanAtItsMeasurement() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(5000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating).withReportedState("OFF").withMeasuredWatts(0)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), is(empty()));
        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

    /**
     * Every cycle books from scratch: nothing a previous cycle admitted is carried forward as a reserve.
     */
    @Test
    public void noReserveIsCarriedBetweenCycles() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(10000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating)).build();
        List<Decision> decisions = List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1));
        ElectricalLimitFloor floor = floor();

        assertThat(floor.apply(context, decisions).admitted(), hasSize(1));
        assertThat(floor.apply(context, decisions).admitted(), hasSize(1));
        assertThat(floor.apply(context, decisions).admitted(), hasSize(1));
    }

    @Test
    public void staleSafetyMeasurementsRefuseIncreasesButAllowReductions() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(20000))
                .participant(ParticipantState.of(heating)).measurementsStale(true).build();

        ElectricalLimitFloor.Result increase = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));
        assertThat(increase.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(increase.rejected().get(0).detail(), containsString("stale"));

        ElectricalLimitFloor.Result reduction = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.off(), TEST_ALGORITHM, 1)));
        assertThat(reduction.admitted(), hasSize(1));
    }

    private static EnergyContext overloaded(ParticipantState state) {
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        return context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(3000).uncontrolledPhaseWatts(1, 3000)
                .participant(state).build();
    }

    @Test
    public void deferringARunningWallboxDeclaredToStopStopsIt() {
        ParticipantState state = ParticipantState.of(wallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("16 A");
        Decision sixteenAmps = Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1);

        ElectricalLimitFloor.Result result = floor().apply(overloaded(state), List.of(sixteenAmps));

        assertThat(result.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.stop()));
        assertThat(result.admitted().get(0).decision().kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(result.admitted().get(0).original(), is(sixteenAmps));
    }

    @Test
    public void deferringAWallboxDeclaredToHoldSendsItsMinimumAndOneNotRunningGetsNothing() {
        ParticipantState holding = ParticipantState.of(holdingWallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("16 A");
        ParticipantState stopped = ParticipantState.of(wallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("0 A");
        List<Decision> sixteenAmps = List.of(Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1));

        List<ElectricalLimitFloor.Admission> held = floor().apply(overloaded(holding), sixteenAmps).admitted();
        assertThat(held, hasSize(1));
        assertThat(held.get(0).decision().action(), is(ControlAction.amperes(6)));
        assertThat(held.get(0).decision().kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(floor().apply(overloaded(stopped), sixteenAmps).admitted(), is(empty()));
    }

    @Test
    public void aStopPassesTheFloorEvenWhileTheMeasurementsAreStale() {
        ParticipantState state = ParticipantState.of(wallbox("wallbox", 1, 6, 32)).withPhases(Set.of(1, 2, 3))
                .withReportedState("6 A");
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(3000).measurementsStale(true).participant(state).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("wallbox", ControlAction.stop(), TEST_ALGORITHM, 1)));

        assertThat(result.rejected(), is(empty()));
        assertThat(result.admitted().get(0).decision().action(), is(ControlAction.stop()));
        assertThat(new PowerEstimator(230).loadWatts(state, ControlAction.stop()).getAsDouble(), is(0.0));
    }

    @Test
    public void theFloorsStandInCarriesTheBudgetItEnforces() {
        EnergyConsumer heating = simple("heating", 1, 9000);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000)).uncontrolledWatts(0)
                .participant(ParticipantState.of(heating).withReportedState("ON").withMeasuredWatts(9000)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heating", ControlAction.on(), TEST_ALGORITHM, 1)));

        Decision standIn = result.admitted().get(0).decision();
        assertThat(standIn.reasonCode(), is(ReasonCodes.ELECTRICAL_LIMIT_FLOOR));
        assertThat(standIn.reasonParams(), hasEntry("limitW", (Object) 3000.0));
        assertThat(standIn.reasonParams(), hasEntry("neededW", (Object) 9000.0));
        assertThat(standIn.reasonParams(), hasEntry("headroomW", (Object) 3000.0));
    }

    @Test
    public void aTrimmedDecisionKeepsItsCodeAndGainsTheHeadroom() {
        EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
        ParticipantState state = ParticipantState.of(wallbox).withPhases(Set.of(1, 2, 3));
        ElectricalLimits limits = ElectricalLimits.ofWatts(20000).withPhaseWatts(1, 3680).withPhaseWatts(2, 3680)
                .withPhaseWatts(3, 3680);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(limits).uncontrolledWatts(2000)
                .uncontrolledPhaseWatts(1, 2000).participant(state).build();
        Decision sixteenAmps = Decision.of("wallbox", ControlAction.amperes(16), TEST_ALGORITHM, 1)
                .withReasonCode("SURPLUS_SETPOINT", Map.of("surplusW", 11000.0));

        Decision trimmed = floor().apply(context, List.of(sixteenAmps)).admitted().get(0).decision();

        assertThat(trimmed.reasonCode(), is("SURPLUS_SETPOINT"));
        assertThat(trimmed.reasonParams(), hasEntry("surplusW", (Object) 11000.0));
        assertThat(trimmed.reasonParams(), hasKey("headroomW"));
    }
}
