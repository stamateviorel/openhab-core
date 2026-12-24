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
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The electrical-limit floor, requirement by requirement.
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

    @Test
    public void aProtectionHoldsALoadTheOverloadWouldOtherwiseShed() {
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
    }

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

    @Test
    public void aModeChangeIsExemptFromTheBudgetRatherThanDeferredByIt() {
        EnergyConsumer heatPump = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("blocked", "normal", "encouraged", "forced"), 1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(1000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(heatPump)).build();

        ElectricalLimitFloor.Result result = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat(result.admitted(), hasSize(1));
        assertThat(result.admitted().get(0).detail(), containsString("demand unknown"));
        assertThat(result.rejected(), is(empty()));
    }

    @Test
    public void aModeWithADeclaredDrawIsBookedAgainstTheBudget() {
        EnergyConsumer heatPump = EnergyConsumer.of("heatpump", "HeatPump_Mode",
                ModeControllableProfile.of("blocked", "normal", "encouraged", "forced")
                        .withModeDraws(Map.of("forced", new QuantityType<>(2400, Units.WATT))),
                1);
        EnergyContext context = context(EnergyLevel.NORMAL).limits(ElectricalLimits.ofWatts(3000))
                .uncontrolledWatts(1000).participant(ParticipantState.of(heatPump)).build();

        ElectricalLimitFloor.Result fits = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("normal"), TEST_ALGORITHM, 1)));
        ElectricalLimitFloor.Result tooMuch = floor().apply(context,
                List.of(Decision.of("heatpump", ControlAction.mode("forced"), TEST_ALGORITHM, 1)));

        assertThat("a mode without a declared draw stays exempt", fits.admitted(), hasSize(1));
        assertThat(tooMuch.admitted(), is(empty()));
        assertThat(tooMuch.rejected().get(0).status(), is(DecisionStatus.DEFERRED));
    }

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
