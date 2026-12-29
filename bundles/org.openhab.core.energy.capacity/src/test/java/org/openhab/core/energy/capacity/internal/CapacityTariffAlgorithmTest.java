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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
        EnergyContext.Builder builder = EnergyContext.builder(at(minutes), EnergyLevel.NORMAL).gridWatts(-importWatts);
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

        // the limit took 3450 W off the car, and 3000 W of import leaves 1700 W under the line of 4700 W
        List<Decision> carried = algorithm.evaluate(site(30, 3000, charging(11)));

        assertThat(carried, hasSize(1));
        assertThat(amperes(carried.get(0)), is(11.0));
        assertThat(plan(algorithm).capacity.limited, contains("car"));
    }

    @Test
    public void theLimitIsLiftedAtTheStartOfASlotThatHasRoomForTheLoad() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        algorithm.evaluate(site(15, 8000, charging(16)));
        algorithm.evaluate(site(16, 4000, charging(11)));
        algorithm.evaluate(site(30, 3000, charging(11)));

        assertThat(algorithm.evaluate(site(40, 1000, charging(11))), hasSize(1));
        assertThat(algorithm.evaluate(site(45, 1000, charging(11))), is(empty()));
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

        // 2200 W under the line and 1000 W of export carry the 3000 W
        assertThat(algorithm.evaluate(site(15, -1000, boiler(false))), is(empty()));
    }

    @Test
    public void aCarLimitedByMoreThanTheWholeLineResumesOnceItsMinimumFits() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        assertThat(algorithm.evaluate(site(15, 12000, charging(16))).get(0).action(), is(ControlAction.stop()));
        algorithm.evaluate(site(16, 1000, stopped()));

        // the line is 4700 W and the car needs 4140 W to run at all
        assertThat(algorithm.evaluate(site(30, 1000, stopped())), hasSize(1));
        assertThat(algorithm.evaluate(site(45, 500, stopped())), is(empty()));
        // it starts where the engine puts it and is lowered to what fits
        List<Decision> lowered = algorithm.evaluate(site(46, 7400, charging(10)));
        assertThat(lowered, hasSize(1));
        assertThat(amperes(lowered.get(0)), is(6.0));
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
        // 3300 W for the rest of the slot now ends it at 2200 W or less
        assertThat(algorithm.evaluate(site(7, 300, boiler(false))), is(empty()));
        assertThat(algorithm.evaluate(site(8, 3300, boiler(true))), is(empty()));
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
        assertThat(algorithm.evaluate(site(7, 300, boiler(false))), is(empty()));

        // another load takes the room, and gives it back a moment later
        assertThat(algorithm.evaluate(site(8, 9000, boiler(true))), hasSize(1));
        assertThat(algorithm.evaluate(site(9, 0, boiler(false))), hasSize(1));
        assertThat(algorithm.evaluate(site(14, 0, boiler(false))), hasSize(1));
    }

    /** Switched loads that always want to run, on a site of which nothing else is steered, in cycles of a minute. */
    private static final class Loads {

        private final CapacityTariffAlgorithm algorithm = algorithm(Map.of("capacityMinimumDemand", 2500));
        private final List<EnergyConsumer> loads = new ArrayList<>();
        private final Map<String, Double> ratedWatts = new HashMap<>();
        private final Set<String> running = new HashSet<>();
        private final Map<String, Instant> changedAt = new HashMap<>();
        private final Map<String, Integer> minutesOn = new HashMap<>();
        private final Map<String, String> reasons = new HashMap<>();
        private int minute;
        private double slotWh;
        private double highestSlotWatts;

        Loads add(String id, int priority, double watts, int minOnMinutes) {
            loads.add(
                    EnergyConsumer.of(id, id + "_Switch", new SimpleProfile(null, new QuantityType<>(watts, Units.WATT),
                            Duration.ofMinutes(minOnMinutes), null, null, null, LevelGate.always()), priority));
            ratedWatts.put(id, watts);
            running.add(id);
            changedAt.put(id, T0.minus(Duration.ofHours(1)));
            return this;
        }

        /** Runs the site on and counts afresh. */
        Loads run(int minutes, double houseWatts) {
            minutesOn.clear();
            highestSlotWatts = 0;
            for (int end = minute + minutes; minute < end; minute++) {
                double grid = houseWatts;
                List<ParticipantState> states = new ArrayList<>();
                for (EnergyConsumer load : loads) {
                    boolean on = running.contains(load.id());
                    if (on) {
                        grid += ratedWatts.getOrDefault(load.id(), 0.0);
                        minutesOn.merge(load.id(), 1, Integer::sum);
                    }
                    states.add(ParticipantState.of(load).withReportedState(on ? "ON" : "OFF")
                            .withLastChangedAt(changedAt.getOrDefault(load.id(), T0)));
                }
                List<Decision> decisions = algorithm
                        .evaluate(site(minute, grid, states.toArray(ParticipantState[]::new)));
                slotWh += Math.max(0, grid) / 60;
                if (minute % 15 == 14) {
                    highestSlotWatts = Math.max(highestSlotWatts, slotWh * 4);
                    slotWh = 0;
                }
                reasons.clear();
                decisions.forEach(decision -> reasons.put(decision.participantId(), decision.reason()));
                for (EnergyConsumer load : loads) {
                    boolean limited = reasons.containsKey(load.id());
                    if (limited ? running.remove(load.id()) : running.add(load.id())) {
                        changedAt.put(load.id(), at(minute));
                    }
                }
            }
            return this;
        }

        int on(String id) {
            return minutesOn.getOrDefault(id, 0);
        }
    }

    private static final int DAY = 24 * 60;

    @Test
    public void aLoadThatNoSlotCarriesForItsMinimumOnTimeDoesNotKeepASmallerOneOff() {
        for (int minOn : new int[] { 10, 20 }) {
            Loads site = new Loads().add("pump", 10, 3000, minOn).add("boiler", 50, 1500, 0).run(DAY, 400);

            // 9 minutes of 3000 W is all a slot has to spare
            assertThat(site.on("pump"), is(lessThan(5)));
            assertThat(site.reasons, hasEntry(is("pump"), containsString("at least " + minOn + " min")));
            assertThat(site.on("boiler"), is(greaterThan(DAY - 60)));
            assertThat(site.highestSlotWatts, is(lessThanOrEqualTo(2500.0)));
        }
    }

    @Test
    public void aLoadThatWasPassedOverComesBackBeforeTheOneThatTookItsRoom() {
        Loads site = new Loads().add("pump", 10, 3000, 20).add("boiler", 50, 1500, 0).run(120, 400);

        // the house exports 1000 W now, which carries the pump but not both
        site.run(DAY, -1000);

        assertThat(site.on("pump"), is(greaterThan(DAY - 60)));
        assertThat(site.on("boiler"), is(lessThan(60)));
        assertThat(site.highestSlotWatts, is(lessThanOrEqualTo(2500.0)));
    }

    @Test
    public void aLoadThatWaitsForTheRestOfASlotKeepsItsRoom() {
        Loads site = new Loads().add("pump", 10, 3000, 5).add("boiler", 50, 1500, 0).run(DAY, 400);

        assertThat(site.on("pump"), is(greaterThan(DAY / 2)));
        assertThat(site.on("boiler"), is(lessThan(5)));
        assertThat(site.highestSlotWatts, is(lessThanOrEqualTo(2500.0)));
    }

    @Test
    public void theMostImportantLoadIsReleasedFirstAndTheRestWaits() {
        CapacityTariffAlgorithm algorithm = algorithm(Map.of());
        fiveKilowattPeak(algorithm);
        EnergyConsumer important = wallbox("important", 10, 6, 32).withPhases(ALL).withMeasurement("i_Power");
        EnergyConsumer spare = wallbox("spare", 40, 6, 32).withPhases(ALL).withMeasurement("s_Power");
        ParticipantState first = ParticipantState.of(important).withReportedState("16.0 A").withPhases(ALL)
                .withMeasuredWatts(16 * 230 * 3);
        ParticipantState second = ParticipantState.of(spare).withReportedState("16.0 A").withPhases(ALL)
                .withMeasuredWatts(16 * 230 * 3);
        // 8300 W over the line: the spare car goes down to 6 A, which takes 6900 W off, and the important one to 13 A
        assertThat(algorithm.evaluate(site(15, 13000, first, second)), hasSize(2));
        algorithm.evaluate(site(16, 4000, first, second));

        // 2700 W of room brings the important car's 2070 W back, and then not the spare car's 6900 W
        List<Decision> left = algorithm.evaluate(site(30, 2000, first, second));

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
