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
package org.openhab.core.energy.capacity.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.internal.OverrideAlgorithm;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CapacitySettings;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.test.storage.VolatileStorageService;

/**
 * Tests for {@link CapacityTariffAlgorithm}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CapacityTariffAlgorithmTest {

    private static final Set<Integer> ALL = Set.of(1, 2, 3);
    private static final EnergyConsumer CAR = wallbox("car", 10, 6, 32).withPhases(ALL).withMeasurement("car_Power");
    private static final EnergyProvider BATTERY = EnergyProvider.controllable("battery", "Battery_Power",
            ProviderRole.BATTERY, "Battery_Setpoint", -4000, 5000, "Battery_SoC");

    private static CapacityTariffAlgorithm algorithm(Map<String, Object> extra) {
        Map<String, Object> properties = new HashMap<>(Map.of("capacityTariff", "monthly-peak"));
        properties.putAll(extra);
        CapacityTariffAlgorithm algorithm = new CapacityTariffAlgorithm(CapacitySettings.fromProperties(properties),
                SteeringSettings.defaults(), BatterySettings.defaults());
        algorithm.setZone(ZoneOffset.UTC);
        return algorithm;
    }

    private static Instant at(int minutes) {
        return T0.plus(Duration.ofMinutes(minutes));
    }

    private static ParticipantState charging(double amperes) {
        return ParticipantState.of(CAR).withReportedState(amperes + " A").withPhases(ALL)
                .withMeasuredWatts(amperes * 230 * 3);
    }

    private static EnergyContext site(int minutes, double importWatts, ParticipantState... states) {
        return site(at(minutes), importWatts, states);
    }

    private static EnergyContext site(Instant at, double importWatts, ParticipantState... states) {
        EnergyContext.Builder builder = EnergyContext.builder(at, EnergyLevel.NORMAL).gridWatts(-importWatts);
        for (ParticipantState state : states) {
            builder.participant(state);
        }
        return builder.build();
    }

    /** Draws 5000 W through the first slot, which makes 5000 W the month's billed peak. */
    private static void fiveKilowattPeak(CapacityTariffAlgorithm algorithm) {
        for (int minute = 0; minute < 15; minute += 5) {
            algorithm.evaluate(site(minute, 5000));
        }
    }

    private static double amperes(Decision decision) {
        return ((ControlAction.SetCurrent) decision.action()).current().doubleValue();
    }

    private static EnergyPlanDTO plan(CapacityTariffAlgorithm algorithm) {
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(T0, T0, plan);
        return plan;
    }

    @Test
    public void withoutATariffNothingIsTrackedOrLimited() {
        CapacityTariffAlgorithm algorithm = new CapacityTariffAlgorithm(CapacitySettings.defaults(),
                SteeringSettings.defaults(), BatterySettings.defaults());

        assertThat(algorithm.evaluate(site(0, 20000, charging(32))), is(empty()));
        assertThat(plan(algorithm).capacity, is(nullValue()));
        assertThat(algorithm.allowedImportWatts(site(0, 20000)), is(OptionalDouble.empty()));
    }

    @Test
    public void aSlotHeadingAboveTheBilledPeakLimitsTheCarJustEnough() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);

        List<Decision> decisions = algorithm.evaluate(site(15, 8000, charging(16)));

        // the threshold is 5000 W less the 300 W margin; 3300 W off the car's 11040 W leaves 7740 W, 11 A
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(11.0));
        assertThat(decisions.get(0).kind(), is(DecisionKind.LEVEL_GATE));
        assertThat(decisions.get(0).algorithmId(), is(CapacityTariffAlgorithm.ID));
    }

    @Test
    public void theLimitHoldsForTheRestOfTheSlot() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 8000, charging(16)));

        assertThat(algorithm.evaluate(site(20, 4000, charging(11))), hasSize(1));
        assertThat(algorithm.evaluate(site(29, 500, charging(11))), hasSize(1));
    }

    @Test
    public void theLimitIsCarriedIntoASlotThatHasNoRoomForTheLoad() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 8000, charging(16)));
        algorithm.evaluate(site(16, 4000, charging(11)));

        // a step of the car takes 690 W, and 4200 W of import leaves 500 W under the line of 4700 W
        List<Decision> carried = algorithm.evaluate(site(30, 4200, charging(11)));

        assertThat(carried, hasSize(1));
        assertThat(amperes(carried.get(0)), is(11.0));
        assertThat(plan(algorithm).capacity.limited, contains("car"));
    }

    @Test
    public void theLimitIsLiftedOnceASlotHasRoomForTheLoad() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 8000, charging(16)));
        algorithm.evaluate(site(16, 4000, charging(11)));
        assertThat(algorithm.evaluate(site(30, 4200, charging(11))), hasSize(1));

        assertThat(algorithm.evaluate(site(40, 1000, charging(11))), is(empty()));
    }

    private static ParticipantState drawing(ParticipantState charger, double amperes) {
        return charger.withReportedState(amperes + " A").withMeasuredWatts(amperes * 230 * 3);
    }

    private static ParticipantState stopped() {
        return ParticipantState.of(CAR).withReportedState("0.0 A").withPhases(ALL).withMeasuredWatts(0);
    }

    @Test
    public void whatTheSiteExportsIsRoomForALimitedLoad() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        assertThat(algorithm.evaluate(site(15, 12000, charging(16))).get(0).action(), is(ControlAction.stop()));
        assertThat(algorithm.evaluate(site(16, 1000, stopped())), hasSize(1));

        assertThat(algorithm.evaluate(site(30, -9000, stopped())), is(empty()));
    }

    @Test
    public void whatTheSiteExportsIsRoomForALoadLargerThanTheLine() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        algorithm.evaluate(site(0, 3300, boiler(true)));
        algorithm.evaluate(site(1, 300, boiler(false)));

        // 2200 W under the line and 1300 W of export carry the 3000 W and the margin of 300 W
        assertThat(algorithm.evaluate(site(15, -1300, boiler(false))), is(empty()));
    }

    @Test
    public void aCarLimitedByMoreThanTheWholeLineResumesOnceItsMinimumFits() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        assertThat(algorithm.evaluate(site(15, 12000, charging(16))).get(0).action(), is(ControlAction.stop()));
        algorithm.evaluate(site(16, 1000, stopped()));

        // the line is 4700 W and the car needs 4140 W to run at all, and up to 11040 W until it is lowered
        assertThat(algorithm.evaluate(site(45, 500, stopped())), hasSize(1));
        assertThat(algorithm.evaluate(site(49, 500, stopped())), is(empty()));
        // it starts where the engine puts it and is lowered to what fits once a minute at full power is counted
        List<Decision> lowered = algorithm.evaluate(site(50, 7400, charging(10)));
        assertThat(lowered, hasSize(1));
        assertThat(amperes(lowered.get(0)), is(7.0));
    }

    private static ParticipantState smallHeater(boolean on) {
        return ParticipantState.of(simple("heater", 20, 1500)).withReportedState(on ? "ON" : "OFF");
    }

    @Test
    public void aLimitAProtectionOverrulesDoesNotGrow() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        // something stronger keeps the heater on for a while, although it is limited
        for (int minute = 15; minute < 25; minute++) {
            assertThat(algorithm.evaluate(site(minute, 8000, smallHeater(true))), hasSize(1));
        }
        assertThat(algorithm.evaluate(site(25, 3000, smallHeater(false))), hasSize(1));

        // 2000 W of room under the line of 4700 W carries the 1500 W
        assertThat(algorithm.evaluate(site(30, 2700, smallHeater(false))), is(empty()));
    }

    /** The overrides of a rule, for the given participants. */
    private static EnergyOverrides overriding(String... participantIds) {
        OverrideAlgorithm overrides = new OverrideAlgorithm();
        for (String id : participantIds) {
            overrides.override(id, ControlAction.amperes(16), Duration.ofHours(1), "test");
        }
        return overrides;
    }

    @Test
    public void aLoadARuleHoldsIsNotLimitedAndTheNextOneIs() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        algorithm.setEnergyOverrides(overriding("car"));
        fiveKilowattPeak(algorithm);

        List<Decision> decisions = algorithm.evaluate(site(15, 8000, charging(16), smallHeater(true)));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("heater"));
        assertThat(decisions.get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aLimitEndsWhenARuleTakesTheLoadOver() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        assertThat(algorithm.evaluate(site(15, 8000, charging(16))), hasSize(1));

        algorithm.setEnergyOverrides(overriding("car"));

        assertThat(algorithm.evaluate(site(16, 8000, charging(16))), is(empty()));
        assertThat(plan(algorithm).capacity.limited, is(empty()));
    }

    @Test
    public void aBatteryARuleHoldsDoesNotCount() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        algorithm.setEnergyOverrides(overriding("battery"));
        fiveKilowattPeak(algorithm);
        ParticipantState battery = ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(80);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16), battery)), hasSize(1));
    }

    @Test
    public void overridesThatAreOnlyWatchedHoldNothing() {
        CapacityTariffAlgorithm algorithm = new CapacityTariffAlgorithm(
                CapacitySettings.fromProperties(Map.of("capacityTariff", "monthly-peak")),
                SteeringSettings.fromProperties(Map.of("shadowedAlgorithms", "override")), BatterySettings.defaults());
        algorithm.setZone(ZoneOffset.UTC);
        algorithm.setEnergyOverrides(overriding("car"));
        fiveKilowattPeak(algorithm);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16))), hasSize(1));
    }

    private static ParticipantState leastImportantHeater(boolean on) {
        return ParticipantState.of(simple("spare", 50, 1500)).withReportedState(on ? "ON" : "OFF");
    }

    @Test
    public void aLargeJumpRightAfterASmallLimitIsLimitedAtOnce() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 4600, boiler(true), leastImportantHeater(true)));
        List<Decision> small = algorithm.evaluate(site(24, 5400, boiler(true), leastImportantHeater(true)));
        assertThat(small, hasSize(1));
        assertThat(small.get(0).participantId(), is("spare"));

        // the heater is off, and the house draws 3000 W more
        List<Decision> large = algorithm
                .evaluate(site(at(24).plusSeconds(30), 6900, boiler(true), leastImportantHeater(false)));

        assertThat(large, hasSize(2));
    }

    @Test
    public void aGridReadingThatDoesNotShowALimitYetLimitsNothingElse() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 4600, boiler(true), leastImportantHeater(true)));
        assertThat(algorithm.evaluate(site(24, 5400, boiler(true), leastImportantHeater(true))), hasSize(1));

        assertThat(algorithm.evaluate(site(at(24).plusSeconds(15), 5450, boiler(true), leastImportantHeater(false))),
                hasSize(1));
        // a reading that has not moved for a minute is what the site draws
        assertThat(algorithm.evaluate(site(25, 5450, boiler(true), leastImportantHeater(false))), hasSize(2));
    }

    private static ParticipantState boiler(boolean on) {
        EnergyConsumer boiler = simple("boiler", 20, 3000);
        return ParticipantState.of(boiler).withReportedState(on ? "ON" : "OFF");
    }

    @Test
    public void aLoadLargerThanTheWholeLineRunsForThePartOfTheSlotThatFits() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        // 300 W of house load and a 3000 W boiler under a line of 2200 W
        assertThat(algorithm.evaluate(site(0, 3300, boiler(true))), hasSize(1));

        assertThat(algorithm.evaluate(site(1, 300, boiler(false))), hasSize(1));
        assertThat(algorithm.evaluate(site(4, 300, boiler(false))), hasSize(1));
        // 3300 W for the rest of the slot now ends it at 2200 W or less, with the margin of 300 W on top
        assertThat(algorithm.evaluate(site(8, 300, boiler(false))), is(empty()));
        assertThat(algorithm.evaluate(site(9, 3300, boiler(true))), is(empty()));
        assertThat(algorithm.evaluate(site(14, 3300, boiler(true))), is(empty()));
        assertThat(algorithm.evaluate(site(15, 3300, boiler(true))), hasSize(1));
        assertThat(plan(algorithm).capacity.billedPeakW, is(2500.0));
    }

    @Test
    public void aLoadLargerThanTheWholeLineIsNotLiftedForTheTailOfASlot() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        algorithm.evaluate(site(0, 3300, boiler(true)));
        algorithm.evaluate(site(1, 300, boiler(false)));

        assertThat(algorithm.evaluate(site(13, 300, boiler(false))), hasSize(1));
    }

    @Test
    public void aLoadWhoseMinimumOnTimeOutlastsTheSlotIsNotLifted() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "boiler_Switch", new SimpleProfile(null,
                new QuantityType<>(3000, Units.WATT), Duration.ofMinutes(10), null, null, null, LevelGate.always()),
                20);
        algorithm.evaluate(site(0, 3300,
                ParticipantState.of(boiler).withReportedState("ON").withLastChangedAt(T0.minus(Duration.ofHours(1)))));
        ParticipantState off = ParticipantState.of(boiler).withReportedState("OFF");
        algorithm.evaluate(site(1, 300, off));

        assertThat(algorithm.evaluate(site(7, 300, off)), hasSize(1));
    }

    @Test
    public void aLoadLargerThanTheWholeLineIsLiftedOnceInASlot() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        algorithm.evaluate(site(0, 3300, boiler(true)));
        algorithm.evaluate(site(1, 300, boiler(false)));
        assertThat(algorithm.evaluate(site(8, 300, boiler(false))), is(empty()));

        // another load takes the room, and gives it back a moment later
        assertThat(algorithm.evaluate(site(9, 9000, boiler(true))), hasSize(1));
        assertThat(algorithm.evaluate(site(11, 0, boiler(false))), hasSize(1));
        assertThat(algorithm.evaluate(site(14, 0, boiler(false))), hasSize(1));
    }

    @Test
    public void theMostImportantLoadIsReleasedFirstAndTheRestWaits() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        EnergyConsumer important = wallbox("important", 10, 6, 32).withPhases(ALL).withMeasurement("i_Power");
        EnergyConsumer spare = wallbox("spare", 40, 6, 32).withPhases(ALL).withMeasurement("s_Power");
        ParticipantState first = ParticipantState.of(important).withPhases(ALL);
        ParticipantState second = ParticipantState.of(spare).withPhases(ALL);
        // 8300 W over the line: the spare car goes down to 6 A, which takes 6900 W off, and the important one to 13 A
        assertThat(algorithm.evaluate(site(15, 13000, drawing(first, 16), drawing(second, 16))), hasSize(2));
        algorithm.evaluate(site(16, 4000, drawing(first, 13), drawing(second, 6)));

        // 1400 W of room raise the important car, and then leave less than the 690 W a step of the spare one takes
        List<Decision> left = algorithm.evaluate(site(30, 3300, drawing(first, 13), drawing(second, 6)));

        assertThat(left, hasSize(1));
        assertThat(left.get(0).participantId(), is("spare"));
    }

    @Test
    public void aLimitedLoadThatNothingWouldStartIsNoLongerLimited() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 8000, charging(16)));

        ParticipantState unplugged = ParticipantState.of(CAR).withReportedState("0.0 A").withPhases(ALL)
                .withMeasuredWatts(0).withReady(false);
        assertThat(algorithm.evaluate(site(20, 8000, unplugged)), is(empty()));
    }

    @Test
    public void belowTheBilledPeakNothingIsLimited() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);

        assertThat(algorithm.evaluate(site(15, 4000, charging(16))), is(empty()));
    }

    @Test
    public void theMinimumBilledDemandMayAlwaysBeDrawn() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));

        assertThat(algorithm.evaluate(site(0, 2000, charging(6))), is(empty()));
        assertThat(algorithm.evaluate(site(15, 6000, charging(16))), hasSize(1));
    }

    @Test
    public void aPeriodWithoutAPeakOrAMinimumDemandLimitsNothing() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());

        assertThat(algorithm.evaluate(site(0, 8000, charging(16))), is(empty()));
        assertThat(algorithm.allowedImportWatts(site(0, 8000)), is(OptionalDouble.empty()));
        assertThat(algorithm.evaluate(site(5, 8000, charging(16))), is(empty()));
        assertThat(algorithm.allowedImportWatts(site(5, 8000)), is(OptionalDouble.empty()));
    }

    @Test
    public void observeOnlyReportsThePeak() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityAction", "observe"));
        fiveKilowattPeak(algorithm);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16))), is(empty()));
        EnergyPlanDTO.CapacityStatus status = plan(algorithm).capacity;
        assertThat(status, is(notNullValue()));
        assertThat(status.action, is("observe"));
        assertThat(status.billedPeakW, is(5000.0));
        assertThat(status.thresholdW, is(4700.0));
        assertThat(status.importW, is(8000.0));
        assertThat(algorithm.allowedImportWatts(site(15, 8000)), is(OptionalDouble.empty()));
    }

    @Test
    public void aMistypedActionLimitsNothing() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityAction", "observ"));
        fiveKilowattPeak(algorithm);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16))), is(empty()));
        assertThat(algorithm.allowedImportWatts(site(15, 8000)), is(OptionalDouble.empty()));
        EnergyPlanDTO.CapacityStatus status = plan(algorithm).capacity;
        assertThat(status, is(notNullValue()));
        assertThat(status.action, is("observe"));
    }

    @Test
    public void plannedLoadsGetABudgetOnlyWhereTheSiteLimits() {
        CapacityTariffAlgorithm limits = algorithm(Map.of());
        assertThat(limits.plannedImportWatts(), is(OptionalDouble.empty()));
        fiveKilowattPeak(limits);
        assertThat(limits.plannedImportWatts(), is(OptionalDouble.empty()));
        limits.evaluate(site(15, 5000));
        assertThat(limits.plannedImportWatts().getAsDouble(), is(closeTo(4700, 1)));

        CapacityTariffAlgorithm observes = algorithm(Map.of("capacityAction", "observe"));
        fiveKilowattPeak(observes);
        observes.evaluate(site(15, 5000));
        assertThat(observes.plannedImportWatts(), is(OptionalDouble.empty()));
    }

    @Test
    public void fastModeIsLeftAloneUnlessTheSiteSaysOtherwise() {
        CapacityTariffAlgorithm keeps = algorithm(Map.of());
        fiveKilowattPeak(keeps);
        CapacityTariffAlgorithm limits = algorithm(Map.of("capacityLimitFast", true));
        fiveKilowattPeak(limits);

        ParticipantState fast = charging(16).withChargeMode(ChargeMode.FAST);
        assertThat(keeps.evaluate(site(15, 8000, fast)), is(empty()));
        assertThat(limits.evaluate(site(15, 8000, fast)), hasSize(1));
    }

    @Test
    public void theBatteryCarriesThePeakBeforeAnyLoadIsLimited() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        ParticipantState battery = ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(80);

        EnergyContext context = site(15, 8000, charging(16), battery);

        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(algorithm.allowedImportWatts(context).getAsDouble(), is(closeTo(4700, 1)));
    }

    @Test
    public void whatABatteryChargesWithIsNotCountedAsSpare() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        ParticipantState battery = ParticipantState.of(BATTERY).withMeasuredWatts(3000).withStateOfCharge(80);

        // 5300 W over the line, and the battery can discharge 4000 W
        List<Decision> decisions = algorithm.evaluate(site(15, 10000, charging(16), battery));

        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(14.0));
    }

    @Test
    public void aBatteryWhoseAlgorithmIsOnlyWatchedDoesNotCount() {
        CapacityTariffAlgorithm algorithm = new CapacityTariffAlgorithm(
                CapacitySettings.fromProperties(Map.of("capacityTariff", "monthly-peak")),
                SteeringSettings.fromProperties(Map.of("shadowedAlgorithms", "capacity-test,battery")),
                BatterySettings.defaults());
        algorithm.setZone(ZoneOffset.UTC);
        fiveKilowattPeak(algorithm);
        ParticipantState battery = ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(80);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16), battery)), hasSize(1));
    }

    @Test
    public void aBatteryAtItsReserveDoesNotCount() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        ParticipantState battery = ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(10);

        assertThat(algorithm.evaluate(site(15, 8000, charging(16), battery)), hasSize(1));
    }

    @Test
    public void theMonthsPeakSurvivesARestart() {
        VolatileStorageService storage = new VolatileStorageService();
        CapacityTariffAlgorithm before = algorithm(Map.of());
        before.setStorageService(storage);
        fiveKilowattPeak(before);
        before.evaluate(site(15, 1000));

        CapacityTariffAlgorithm after = algorithm(Map.of());
        after.setStorageService(storage);
        after.evaluate(site(20, 1000));

        assertThat(plan(after).capacity.billedPeakW, is(5000.0));
    }

    @Test
    public void aRestartInTheMiddleOfASlotStoresNoPeakForIt() {
        VolatileStorageService storage = new VolatileStorageService();
        CapacityTariffAlgorithm before = algorithm(Map.of("capacityAction", "observe"));
        before.setStorageService(storage);
        fiveKilowattPeak(before);
        before.evaluate(site(15, 1000));

        CapacityTariffAlgorithm after = algorithm(Map.of("capacityAction", "observe"));
        after.setStorageService(storage);
        after.evaluate(site(25, 20000));
        after.evaluate(site(30, 1000));

        assertThat(plan(after).capacity.billedPeakW, is(5000.0));
    }

    @Test
    public void aSettingThatDoesNotConcernTheTrackingKeepsTheSlotInProgress() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityAction", "observe"));
        algorithm.evaluate(site(0, 1000));

        algorithm.modified(Map.of("capacityTariff", "monthly-peak", "capacityShedMargin", 500, "capacityLimitFast",
                true, "shadowedAlgorithms", "battery"));
        algorithm.evaluate(site(12, 9000));
        algorithm.evaluate(site(15, 1000));

        // 1000 W for twelve minutes and 9000 W for three
        assertThat(plan(algorithm).capacity.billedPeakW, is(closeTo(2600, 1)));
        assertThat(plan(algorithm).capacity.action, is("limit"));
    }

    @Test
    public void aSettingTheTrackingIsBuiltFromStartsItAfresh() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityAction", "observe"));
        algorithm.evaluate(site(0, 1000));

        algorithm.modified(Map.of("capacityTariff", "monthly-peak", "capacityMinimumDemand", 2500));
        algorithm.evaluate(site(12, 9000));
        algorithm.evaluate(site(15, 1000));

        assertThat(plan(algorithm).capacity.billedPeakW, is(2500.0));
    }

    @Test
    public void aNewMonthStartsFromNothing() {
        VolatileStorageService storage = new VolatileStorageService();
        CapacityTariffAlgorithm before = algorithm(Map.of());
        before.setStorageService(storage);
        fiveKilowattPeak(before);
        before.evaluate(site(15, 1000));

        CapacityTariffAlgorithm after = algorithm(Map.of());
        after.setStorageService(storage);
        after.evaluate(
                EnergyContext.builder(T0.plus(Duration.ofDays(40)), EnergyLevel.NORMAL).gridWatts(-1000).build());

        assertThat(plan(after).capacity.billedPeakW, is(0.0));
    }

    @Test
    public void theTopSlotsTariffAveragesTheHighestSlots() {
        CapacityTariffAlgorithm algorithm = algorithm(
                Map.of("capacityTariff", "top-slots-average", "capacityPeakSlots", 2, "capacityAction", "observe"));
        algorithm.evaluate(site(0, 6000));
        algorithm.evaluate(site(15, 2000));
        algorithm.evaluate(site(30, 1000));

        assertThat(plan(algorithm).capacity.billedPeakW, is(4000.0));
    }

    @Test
    public void aSlotLengthThatDoesNotDivideAnHourIsTrackedInQuarters() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacitySlotLength", 7, "capacityAction", "observe"));

        algorithm.evaluate(site(16, 2000));

        EnergyPlanDTO.CapacityStatus status = plan(algorithm).capacity;
        assertThat(status, is(notNullValue()));
        assertThat(status.slotStart, is(at(15).toString()));
        assertThat(status.slotEnd, is(at(30).toString()));
    }

    @Test
    public void aCarAlreadyAtItsMinimumIsStoppedAsTheLastResort() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);

        List<Decision> decisions = algorithm.evaluate(site(15, 9000, charging(6)));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.stop()));
    }

    @Test
    public void aChargerDeclaredToHoldItsMinimumKeepsCharging() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        EnergyConsumer holding = holdingWallbox("car", 10, 6, 32).withPhases(ALL).withMeasurement("car_Power");
        ParticipantState state = ParticipantState.of(holding).withReportedState("6.0 A").withPhases(ALL)
                .withMeasuredWatts(6 * 230 * 3);

        assertThat(algorithm.evaluate(site(15, 9000, state)), is(empty()));
    }

    @Test
    public void theLessImportantCarIsLimitedFirst() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        EnergyConsumer important = wallbox("important", 10, 6, 32).withPhases(ALL).withMeasurement("i_Power");
        EnergyConsumer spare = wallbox("spare", 40, 6, 32).withPhases(ALL).withMeasurement("s_Power");
        ParticipantState first = ParticipantState.of(important).withReportedState("16.0 A").withPhases(ALL)
                .withMeasuredWatts(16 * 230 * 3);
        ParticipantState second = ParticipantState.of(spare).withReportedState("16.0 A").withPhases(ALL)
                .withMeasuredWatts(16 * 230 * 3);

        List<Decision> decisions = algorithm.evaluate(site(15, 8000, first, second));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("spare"));
        assertThat(amperes(decisions.get(0)), is(11.0));
    }

    @Test
    public void aSinglePhaseCarIsLimitedByItsOwnPhase() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        EnergyConsumer car = wallbox("car", 10, 6, 32).withPhases(Set.of(1)).withMeasurement("car_Power");
        ParticipantState state = ParticipantState.of(car).withReportedState("32.0 A").withPhases(Set.of(1))
                .withMeasuredWatts(32 * 230);

        List<Decision> decisions = algorithm.evaluate(site(15, 6000, state));

        // 1300 W off 7360 W leaves 6060 W, 26 A on one phase
        assertThat(decisions, hasSize(1));
        assertThat(amperes(decisions.get(0)), is(26.0));
    }
}
