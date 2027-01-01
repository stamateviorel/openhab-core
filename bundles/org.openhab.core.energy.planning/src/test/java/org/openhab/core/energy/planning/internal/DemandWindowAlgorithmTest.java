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
package org.openhab.core.energy.planning.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.test.storage.VolatileStorageService;

/**
 * A boiler that has to deliver 4 kWh by 07:00 on a 2 kW element, with the clock at 10:00.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class DemandWindowAlgorithmTest {

    private final SurplusAllocation allocation = SurplusAllocation.withSettings(instantSwitching());
    private final DemandWindowAlgorithm algorithm = new DemandWindowAlgorithm(allocation, () -> ZoneOffset.UTC);
    private @Nullable SlotSeries ranking;

    @BeforeEach
    public void readTheRankingOfTheTest() {
        algorithm.setRanking(() -> Optional.ofNullable(ranking));
    }

    private static EnergyConsumer boiler() {
        SimpleProfile profile = new SimpleProfile(null, new QuantityType<>(2000, Units.WATT), null, null, null, null,
                LevelGate.always());
        return EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
    }

    private static ParticipantState off(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("OFF");
    }

    private static ParticipantState on(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("ON").withMeasuredWatts(2000);
    }

    private List<Decision> evaluate(Instant now, ParticipantState state) {
        return algorithm
                .evaluate(EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(0).participant(state).build());
    }

    private static Instant at(int hoursAfterT0) {
        return T0.plus(Duration.ofHours(hoursAfterT0));
    }

    private static double[] prices(int hours, int... cheapHours) {
        double[] values = new double[hours];
        java.util.Arrays.fill(values, 30);
        for (int hour : cheapHours) {
            values[hour] = 5;
        }
        return values;
    }

    @Test
    public void theBoilerRunsInTheCheapestHoursBeforeItsDeadline() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));
        ParticipantState state = off(boiler());

        assertThat(evaluate(at(0), state), is(empty()));
        assertThat(evaluate(at(2), state), is(empty()));

        List<Decision> decisions = evaluate(at(3), state);
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.on()));
        assertThat(decisions.get(0).algorithmId(), is(DemandWindowAlgorithm.ID));

        for (int minute = 5; minute <= 120; minute += 5) {
            evaluate(at(3).plus(Duration.ofMinutes(minute)), on(boiler()));
        }
        assertThat(evaluate(at(5), state), is(empty()));
    }

    @Test
    public void aRunningBoilerIsLeftRunningAndGetsNoDecision() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));

        assertThat(evaluate(at(3), on(boiler())), is(empty()));
    }

    @Test
    public void withoutPricesTheBoilerRunsAtTheLatestTimeThatStillDeliversIt() {
        ParticipantState state = off(boiler());

        // 4 kWh on 2 kW is two hours, so 05:00 is the latest start for 07:00
        assertThat(evaluate(at(18), state), is(empty()));
        List<Decision> decisions = evaluate(at(19), state);
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reason(), containsString("has to run now"));
    }

    @Test
    public void thePricesOnlyCoverPartOfTheWindowThenTheLatestStartStillHolds() {
        ranking = SlotSeries.hourly(T0, prices(5));

        assertThat(evaluate(at(18), off(boiler())), is(empty()));
        assertThat(evaluate(at(19), off(boiler())), hasSize(1));
    }

    @Test
    public void pricesThatEndAtMidnightDoNotMakeADaytimeHourLookLikeTheBestOne() {
        // 10:15 with prices known to 24:00 only: 10:00-11:00 is the cheapest known hour, the night is still unpriced
        ranking = SlotSeries.hourly(T0, prices(14, 0));

        assertThat(evaluate(T0.plus(Duration.ofMinutes(15)), off(boiler())), is(empty()));
    }

    @Test
    public void onceTheNightPricesArriveTheCheapNightHoursAreChosen() {
        ranking = SlotSeries.hourly(T0, prices(21, 0, 17, 18));

        assertThat(evaluate(at(3), off(boiler())), is(empty()));
        assertThat(evaluate(at(16), off(boiler())), is(empty()));
        assertThat(evaluate(at(17), off(boiler())), hasSize(1));
        assertThat(evaluate(at(18), off(boiler())), hasSize(1));
    }

    @Test
    public void whenTheUnpricedRemainderCannotHoldTheRunTheBestPricedHourIsUsed() {
        // prices to 06:00, deadline 07:00: one hour is unpriced, two are needed, so one has to come from the priced
        // part
        ranking = SlotSeries.hourly(T0, prices(20, 19));

        assertThat(evaluate(at(18), off(boiler())), is(empty()));
        assertThat(evaluate(at(19), off(boiler())), hasSize(1));
    }

    @Test
    public void withOnePriceForEveryHourTheBoilerRunsInTheSunniestHours() {
        // a fixed tariff is published as a single long slot
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);
        double[] sun = new double[24];
        sun[2] = 5000;
        sun[3] = 6000;
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(T0, sun).withSense(SeriesSense.HIGHER_IS_BETTER)));
        ParticipantState state = off(boiler());

        assertThat(evaluate(at(0), state), is(empty()));

        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(0), at(36), plan);
        assertThat(plan.starts.get(0).start, is(at(2).toString()));

        List<Decision> decisions = evaluate(at(2), state);
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reasonParams(), hasEntry("rankingNow", (Object) 30.0));
        assertThat(decisions.get(0).reasonParams(), hasEntry("rankingWorstPicked", (Object) 30.0));
    }

    @Test
    public void pricesThatDifferAreNotOverruledByTheSun() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(T0, 6000, 6000, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER)));

        assertThat(evaluate(at(0), off(boiler())), is(empty()));
        assertThat(evaluate(at(3), off(boiler())), hasSize(1));
    }

    @Test
    public void withOnePriceOnlyTheHourTheSunCannotGiveIsRunInTheDark() {
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(at(3), 6000).withSense(SeriesSense.HIGHER_IS_BETTER)));

        // two hours are needed and one is sunny
        assertThat(evaluate(at(0), off(boiler())), hasSize(1));
        for (int minute = 5; minute <= 60; minute += 5) {
            evaluate(at(0).plus(Duration.ofMinutes(minute)), on(boiler()));
        }
        assertThat(evaluate(at(1), off(boiler())), is(empty()));
        assertThat(evaluate(at(3), off(boiler())), hasSize(1));
    }

    @Test
    public void withOnePriceAndNoSunBeforeTheDeadlineTheBoilerRunsAtOnce() {
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(T0, 6000, 6000).withSense(SeriesSense.HIGHER_IS_BETTER)));

        assertThat(evaluate(at(18), off(boiler())), hasSize(1));
    }

    @Test
    public void aPlannedStartOfTheDailyEnergyIsTakenWhenTheForecastMovesAsItIsReached() {
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);
        double[] sun = { 0, 5000, 1000, 5000, 5000 };
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(T0, sun).withSense(SeriesSense.HIGHER_IS_BETTER)));
        ParticipantState state = off(boiler());
        assertThat(evaluate(at(1).minusSeconds(10), state), is(empty()));

        // the correction of the forecast shifts the hour that has just begun below the later ones
        sun[1] = 4990;

        assertThat(evaluate(at(1).plusSeconds(10), state), hasSize(1));
        assertThat(evaluate(at(1).plus(Duration.ofMinutes(5)), on(boiler())), is(empty()));
    }

    @Test
    public void hoursTheSunChoseAreReportedAsTheSolarForecasts() {
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);
        algorithm.setSolarForecast(
                () -> Optional.of(SlotSeries.hourly(T0, 0, 0, 5000, 6000).withSense(SeriesSense.HIGHER_IS_BETTER)));

        evaluate(at(0), off(boiler()));
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(0), at(36), plan);
        assertThat(plan.starts.get(0).reason, containsString("on the solar forecast"));
        assertThat(plan.starts.get(0).reasonParams, hasEntry("source", (Object) "solar forecast"));

        List<Decision> decisions = evaluate(at(2), off(boiler()));
        assertThat(decisions.get(0).reason(), containsString("on the solar forecast"));
        assertThat(decisions.get(0).reasonParams(), hasEntry("source", (Object) "solar forecast"));
    }

    @Test
    public void hoursThePricesChoseAreReportedAsTheObjectiveRankings() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));

        List<Decision> decisions = evaluate(at(3), off(boiler()));

        assertThat(decisions.get(0).reason(), not(containsString("solar")));
        assertThat(decisions.get(0).reasonParams(), hasEntry("source", (Object) "objective ranking"));
    }

    @Test
    public void theForecastIsNotAskedForWhileThePricesDiffer() {
        AtomicInteger reads = new AtomicInteger();
        algorithm.setSolarForecast(() -> {
            reads.incrementAndGet();
            return Optional.empty();
        });
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));

        evaluate(at(0), off(boiler()));

        assertThat(reads.get(), is(0));
    }

    @Test
    public void aForecastSourceThatFailsCountsAsNoForecast() {
        algorithm.setSolarForecast(() -> {
            throw new IllegalStateException("broken");
        });
        ranking = SlotSeries.uniform(T0, Duration.ofHours(48), 30);

        assertThat(evaluate(at(0), off(boiler())), hasSize(1));
    }

    @Test
    public void spareSolarStillRunsTheBoilerWhileThePlanWaitsForPrices() {
        ranking = SlotSeries.hourly(T0, prices(14, 0));
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT),
                new QuantityType<>(2000, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
        ParticipantState state = off(boiler);
        allocation.join(DefaultSurplusAlgorithm.ID);

        List<Decision> decisions = allocation
                .allocate(EnergyContext.builder(at(0), EnergyLevel.NORMAL).gridWatts(3000).participant(state).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.on()));
    }

    @Test
    public void energyTakenFromSpareSolarCountsTowardsTheTarget() {
        EnergyConsumer boiler = boiler();
        // two hours at 2 kW on solar, booked in five-minute cycles
        for (int minute = 0; minute <= 120; minute += 5) {
            evaluate(T0.plus(Duration.ofMinutes(minute)), on(boiler));
        }

        // 4 kWh delivered: nothing is left to run for, not even at the latest start
        assertThat(evaluate(at(19), off(boiler)), is(empty()));
    }

    @Test
    public void halfTheTargetFromSolarShortensTheRunToOneHour() {
        EnergyConsumer boiler = boiler();
        for (int minute = 0; minute <= 60; minute += 5) {
            evaluate(T0.plus(Duration.ofMinutes(minute)), on(boiler));
        }

        // 2 kWh are missing, an hour on 2 kW, so the latest start is 06:00
        assertThat(evaluate(at(19), off(boiler)), is(empty()));
        assertThat(evaluate(at(20), off(boiler)), hasSize(1));
    }

    @Test
    public void aGapBetweenCyclesLongerThanTenMinutesIsNotBookedAsRunningTime() {
        EnergyConsumer boiler = boiler();
        evaluate(T0, on(boiler));
        evaluate(at(3), on(boiler));

        assertThat(evaluate(at(19), off(boiler)), hasSize(1));
    }

    @Test
    public void aNewWindowStartsAtTheDeadlineAndTheCountStartsAgain() {
        EnergyConsumer boiler = boiler();
        for (int minute = 0; minute <= 120; minute += 5) {
            evaluate(T0.plus(Duration.ofMinutes(minute)), on(boiler));
        }
        assertThat(evaluate(at(19), off(boiler)), is(empty()));

        // the next day: 07:00 has passed and the window of the following 07:00 is empty
        assertThat(evaluate(at(20), off(boiler)), is(empty()));
        assertThat(evaluate(at(24 + 19), off(boiler)), hasSize(1));
    }

    @Test
    public void aChargeModeOtherThanAutoIsNotPlanned() {
        for (ChargeMode mode : new ChargeMode[] { ChargeMode.SURPLUS, ChargeMode.OFF }) {
            EnergyConsumer boiler = boiler().withChargeMode(mode, null);

            assertThat(mode.key(), evaluate(at(19), off(boiler)), is(empty()));
        }
    }

    @Test
    public void aBoilerThatIsNotReadyIsNotStarted() {
        assertThat(evaluate(at(19), off(boiler()).withReady(false)), is(empty()));
    }

    @Test
    public void aBoilerWithoutARatedPowerCannotBePlanned() {
        EnergyConsumer unrated = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));

        assertThat(evaluate(at(19), off(unrated)), is(empty()));
    }

    @Test
    public void aClosedLevelGateIsNotOverriddenByThePlan() {
        SimpleProfile gated = new SimpleProfile(null, new QuantityType<>(2000, Units.WATT), null, null, null, null,
                LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", gated, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));

        assertThat(evaluate(at(19), off(boiler)), is(empty()));
    }

    private static ParticipantState idle(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("ON").withMeasuredWatts(0);
    }

    /** Runs five-minute cycles with the boiler on, drawing the given power, and returns the decisions of the last. */
    private List<Decision> cycles(DemandWindowAlgorithm under, Instant start, int minutes, ParticipantState state) {
        List<Decision> last = List.of();
        for (int minute = 0; minute <= minutes; minute += 5) {
            last = under.evaluate(EnergyContext.builder(start.plus(Duration.ofMinutes(minute)), EnergyLevel.NORMAL)
                    .gridWatts(0).participant(state).build());
        }
        return last;
    }

    /** One cycle of the whole walk with the house drawing 1 kW from the grid, so no surplus keeps the boiler on. */
    private List<Decision> importing(Instant now, ParticipantState state) {
        return allocation
                .allocate(EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(-1000).participant(state).build());
    }

    private static boolean switchesOff(List<Decision> decisions) {
        return decisions.stream().anyMatch(decision -> decision.action().equals(ControlAction.off()));
    }

    @Test
    public void aBoilerThatCutsItselfOutIsStoppedOnceItHasDrawnNothingForFifteenMinutes() {
        EnergyConsumer boiler = boiler();
        // it starts at 05:00, draws 2 kW for 25 minutes and then its thermostat opens
        assertThat(cycles(algorithm, at(19), 25, on(boiler)), is(empty()));

        assertThat(cycles(algorithm, at(19).plus(Duration.ofMinutes(30)), 10, idle(boiler)), is(empty()));
        List<Decision> decisions = cycles(algorithm, at(19).plus(Duration.ofMinutes(45)), 5, idle(boiler));

        assertThat(switchesOff(decisions), is(true));
        assertThat(decisions.get(0).algorithmId(), is(DemandWindowAlgorithm.ID));
        assertThat(decisions.get(0).reason(), containsString("is met"));
    }

    @Test
    public void aBoilerThatDrewNothingFromTheStartIsNotTakenAsSatisfied() {
        assertThat(switchesOff(cycles(algorithm, at(19), 90, idle(boiler()))), is(false));
    }

    @Test
    public void aBoilerWithoutAMeasurementKeepsRunningUntilTheDeadline() {
        EnergyConsumer boiler = boiler();
        ParticipantState reportedOnly = ParticipantState.of(boiler).withReportedState("ON");

        assertThat(switchesOff(cycles(algorithm, at(19), 110, reportedOnly)), is(false));
    }

    @Test
    public void aBriefDipInTheDrawIsNotTheThermostat() {
        EnergyConsumer boiler = boiler();
        cycles(algorithm, at(19), 20, on(boiler));
        cycles(algorithm, at(19).plus(Duration.ofMinutes(25)), 10, idle(boiler));

        assertThat(switchesOff(cycles(algorithm, at(19).plus(Duration.ofMinutes(35)), 20, on(boiler))), is(false));
        assertThat(switchesOff(cycles(algorithm, at(19).plus(Duration.ofMinutes(60)), 10, idle(boiler))), is(false));
    }

    @Test
    public void aSatisfiedBoilerIsNotStartedAgainBeforeTheNextWindow() {
        EnergyConsumer boiler = boiler();
        cycles(algorithm, at(19), 25, on(boiler));
        cycles(algorithm, at(19).plus(Duration.ofMinutes(30)), 20, idle(boiler));

        // off again and 04:00 of "tomorrow's" count has not begun: nothing makes it run before 07:00
        assertThat(evaluate(at(19).plus(Duration.ofMinutes(70)), off(boiler)), is(empty()));
        assertThat(evaluate(at(20).plus(Duration.ofMinutes(30)), off(boiler)), is(empty()));
        // the next window plans it again
        assertThat(evaluate(at(24 + 19), off(boiler)), hasSize(1));
    }

    @Test
    public void aSatisfiedBoilerIsNotStartedAgainAfterARestart() {
        VolatileStorageService storage = new VolatileStorageService();
        algorithm.setStorageService(storage);
        EnergyConsumer boiler = boiler();
        cycles(algorithm, at(19), 25, on(boiler));
        cycles(algorithm, at(19).plus(Duration.ofMinutes(30)), 20, idle(boiler));

        DemandWindowAlgorithm restarted = new DemandWindowAlgorithm(SurplusAllocation.withSettings(instantSwitching()),
                () -> ZoneOffset.UTC);
        restarted.setStorageService(storage);

        // 06:10 with 4 kWh asked by 07:00: a count that started again would force it on at once
        assertThat(cycles(restarted, at(19).plus(Duration.ofMinutes(70)), 20, off(boiler)), is(empty()));
        // the next window plans it again
        assertThat(cycles(restarted, at(24 + 19), 0, off(boiler)), hasSize(1));
    }

    @Test
    public void whatWasDeliveredBeforeARestartStillCounts() {
        VolatileStorageService storage = new VolatileStorageService();
        algorithm.setStorageService(storage);
        EnergyConsumer boiler = boiler();
        // 03:00 to 04:00 at 2 kW is 2 kWh of the 4 kWh
        cycles(algorithm, at(17), 60, on(boiler));

        DemandWindowAlgorithm restarted = new DemandWindowAlgorithm(SurplusAllocation.withSettings(instantSwitching()),
                () -> ZoneOffset.UTC);
        restarted.setStorageService(storage);

        // the missing 2 kWh take an hour, so nothing forces it before 06:00
        assertThat(cycles(restarted, at(18), 0, off(boiler)), is(empty()));
        assertThat(cycles(restarted, at(20), 0, off(boiler)), hasSize(1));
    }

    @Test
    public void aStorageThatBindsAfterTheFirstCyclesStillHandsOverItsCount() {
        VolatileStorageService storage = new VolatileStorageService();
        algorithm.setStorageService(storage);
        EnergyConsumer boiler = boiler();
        cycles(algorithm, at(17), 60, on(boiler));

        DemandWindowAlgorithm restarted = new DemandWindowAlgorithm(SurplusAllocation.withSettings(instantSwitching()),
                () -> ZoneOffset.UTC);
        cycles(restarted, at(18), 0, off(boiler));
        restarted.setStorageService(storage);

        // 2 kWh were delivered before the restart, so nothing forces it before 06:00
        assertThat(cycles(restarted, at(19), 0, off(boiler)), is(empty()));
        assertThat(cycles(restarted, at(20), 0, off(boiler)), hasSize(1));
    }

    @Test
    public void aStorageThatComesBackIsWrittenFromWhatWasCountedMeanwhile() {
        VolatileStorageService storage = new VolatileStorageService();
        algorithm.setStorageService(storage);
        EnergyConsumer boiler = boiler();
        cycles(algorithm, at(17), 30, on(boiler));
        algorithm.unsetStorageService(storage);
        cycles(algorithm, at(17).plus(Duration.ofMinutes(35)), 25, on(boiler));
        algorithm.setStorageService(storage);
        cycles(algorithm, at(18).plus(Duration.ofMinutes(5)), 0, off(boiler));

        DemandWindowAlgorithm restarted = new DemandWindowAlgorithm(SurplusAllocation.withSettings(instantSwitching()),
                () -> ZoneOffset.UTC);
        restarted.setStorageService(storage);

        // an hour at 2 kW was counted once, not the half hour of before the storage went twice
        assertThat(cycles(restarted, at(19), 0, off(boiler)), is(empty()));
        assertThat(cycles(restarted, at(20), 0, off(boiler)), hasSize(1));
    }

    @Test
    public void energyTakenInAnotherChargeModeCountsTowardsTheTarget() {
        EnergyConsumer fast = boiler().withChargeMode(ChargeMode.FAST, null);
        cycles(algorithm, T0, 120, on(fast));

        // back in auto the 4 kWh are there: nothing is left to run for, not even at the latest start
        assertThat(evaluate(at(19), off(boiler())), is(empty()));
    }

    @Test
    public void energyTakenBehindAClosedLevelGateCountsTowardsTheTarget() {
        SimpleProfile gated = new SimpleProfile(null, new QuantityType<>(2000, Units.WATT), null, null, null, null,
                LevelGate.atLeast(EnergyLevel.ENCOURAGED));
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", gated, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
        cycles(algorithm, T0, 120, on(boiler));

        assertThat(algorithm.evaluate(
                EnergyContext.builder(at(19), EnergyLevel.ENCOURAGED).gridWatts(0).participant(off(boiler)).build()),
                is(empty()));
    }

    @Test
    public void spareSolarCanStillSwitchASatisfiedBoilerOnTheSameDay() {
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT),
                new QuantityType<>(2000, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
        allocation.join(DefaultSurplusAlgorithm.ID);
        cycles(algorithm, at(19), 25, on(boiler));
        assertThat(switchesOff(cycles(algorithm, at(19).plus(Duration.ofMinutes(30)), 20, idle(boiler))), is(true));

        // 06:00 is still before the deadline, there is surplus now: that is the surplus walk's own decision
        List<Decision> decisions = allocation.allocate(
                EnergyContext.builder(at(20), EnergyLevel.NORMAL).gridWatts(3000).participant(off(boiler)).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.on()));
        assertThat(decisions.get(0).algorithmId(), is(DefaultSurplusAlgorithm.ID));
    }

    @Test
    public void aBoilerHeldOnBySurplusIsNotStoppedWhileTheSurplusCoversIt() {
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT),
                new QuantityType<>(2000, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(4, LocalTime.of(7, 0)));
        allocation.join(DefaultSurplusAlgorithm.ID);
        cycles(algorithm, at(19), 25, on(boiler));
        cycles(algorithm, at(19).plus(Duration.ofMinutes(30)), 20, idle(boiler));

        List<Decision> decisions = allocation
                .allocate(EnergyContext.builder(at(19).plus(Duration.ofMinutes(55)), EnergyLevel.NORMAL).gridWatts(3000)
                        .participant(idle(boiler)).build());

        assertThat(switchesOff(decisions), is(false));
    }

    @Test
    public void theTimeCanBeConfiguredAndZeroTurnsTheDetectionOff() {
        EnergyConsumer boiler = boiler();
        SurplusAllocation own = SurplusAllocation.withSettings(instantSwitching());
        DemandWindowAlgorithm slow = new DemandWindowAlgorithm(
                SteeringSettings.fromProperties(java.util.Map.of("demandSatisfiedAfter", 40)), () -> ZoneOffset.UTC,
                own);
        cycles(slow, at(19), 25, on(boiler));
        assertThat(switchesOff(cycles(slow, at(19).plus(Duration.ofMinutes(30)), 30, idle(boiler))), is(false));
        assertThat(switchesOff(cycles(slow, at(19).plus(Duration.ofMinutes(65)), 10, idle(boiler))), is(true));

        SurplusAllocation none = SurplusAllocation.withSettings(instantSwitching());
        DemandWindowAlgorithm never = new DemandWindowAlgorithm(
                SteeringSettings.fromProperties(java.util.Map.of("demandSatisfiedAfter", 0)), () -> ZoneOffset.UTC,
                none);
        cycles(never, at(19), 25, on(boiler));
        assertThat(switchesOff(cycles(never, at(19).plus(Duration.ofMinutes(30)), 60, idle(boiler))), is(false));
    }

    @Test
    public void aBoilerIsNotSwitchedOffBeforeTheSlotItWasStartedInEnds() {
        // 3 kWh on 2 kW is an hour and a half: 13:00 and the cheaper 15:00 are chosen; half an hour in, an hour is
        // left and 15:00 alone covers it, which used to hand the boiler to the surplus walk mid-slot
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT),
                new QuantityType<>(2000, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(3, LocalTime.of(7, 0)));
        double[] values = prices(24);
        values[3] = 5;
        values[5] = 1;
        ranking = SlotSeries.hourly(T0, values);
        allocation.join(DefaultSurplusAlgorithm.ID);

        assertThat(evaluate(at(3), off(boiler)), hasSize(1));
        boolean offInTheSlot = false;
        for (int minute = 5; minute <= 55; minute += 5) {
            offInTheSlot |= switchesOff(importing(at(3).plus(Duration.ofMinutes(minute)), on(boiler)));
        }
        assertThat(offInTheSlot, is(false));

        assertThat(switchesOff(importing(at(4).plus(Duration.ofMinutes(5)), on(boiler))), is(true));
    }

    @Test
    public void aRunningBoilerIsNotStoppedForASlotThatIsNearlyAsCheap() {
        // 3 kWh on 2 kW: 03:00 and 05:00 are picked; five minutes into 04:00 only 05:00 is still needed, and
        // 04:00 costs 4 % more than it
        assertThat(switchesOffFiveMinutesIntoTheSlotBetween(1.04), is(false));
    }

    @Test
    public void aRunningBoilerIsStoppedForASlotThatIsClearlyDearer() {
        assertThat(switchesOffFiveMinutesIntoTheSlotBetween(1.2), is(true));
    }

    private boolean switchesOffFiveMinutesIntoTheSlotBetween(double between) {
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT),
                new QuantityType<>(2000, Units.WATT), null, null, null, null, LevelGate.always());
        EnergyConsumer boiler = EnergyConsumer.of("boiler", "Boiler_Switch", profile, 40)
                .withDemand(Demand.kilowattHoursBy(3, LocalTime.of(7, 0)));
        double[] values = prices(24);
        values[3] = 1;
        values[4] = between;
        values[5] = 1;
        ranking = SlotSeries.hourly(T0, values);
        allocation.join(DefaultSurplusAlgorithm.ID);

        assertThat(evaluate(at(3), off(boiler)), hasSize(1));
        for (int minute = 5; minute <= 55; minute += 5) {
            importing(at(3).plus(Duration.ofMinutes(minute)), on(boiler));
        }
        return switchesOff(importing(at(4).plus(Duration.ofMinutes(5)), on(boiler)));
    }

    private EnergyPlanDTO plan(Instant now) {
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(now, now.plus(Duration.ofHours(36)), plan);
        return plan;
    }

    @Test
    public void thePlannedStartIsTheFirstOfTheCheapestHours() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));

        assertThat(evaluate(at(0), off(boiler())), is(empty()));

        EnergyPlanDTO plan = plan(at(0));
        assertThat(plan.starts, hasSize(1));
        EnergyPlanDTO.PlannedStart start = plan.starts.get(0);
        assertThat(start.participantId, is("boiler"));
        assertThat(start.algorithmId, is(DemandWindowAlgorithm.ID));
        assertThat(start.start, is(at(3).toString()));
        assertThat(start.latest, is(false));
        assertThat(start.deadline, is(at(21).toString()));
        assertThat(start.reasonCode, is(ReasonCodes.DEMAND_BEST_SLOTS));
        assertThat(start.slots, hasSize(1));
        assertThat(start.slots.get(0).start, is(at(3).toString()));
        assertThat(start.slots.get(0).end, is(at(5).toString()));
        assertThat(start.reasonParams, hasEntry("missingKWh", (Object) 4.0));
    }

    @Test
    public void theDecisionInTheCheapHourCarriesItsFigures() {
        ranking = SlotSeries.hourly(T0, prices(24, 3, 4));

        List<Decision> decisions = evaluate(at(3), off(boiler()));

        assertThat(decisions, hasSize(1));
        Decision decision = decisions.get(0);
        assertThat(decision.reason(), containsString("among the best hours"));
        assertThat(decision.reasonCode(), is(ReasonCodes.DEMAND_BEST_SLOTS));
        assertThat(decision.reasonParams(), hasEntry("rankingNow", (Object) 5.0));
        assertThat(decision.reasonParams(), hasEntry("rankingWorstPicked", (Object) 5.0));
        assertThat(decision.reasonParams(), hasEntry("missingKWh", (Object) 4.0));
        assertThat(plan(at(3)).starts.get(0).start, is(at(3).toString()));
    }

    @Test
    public void withoutPricesTheLatestStartIsPlanned() {
        assertThat(evaluate(at(0), off(boiler())), is(empty()));

        EnergyPlanDTO.PlannedStart start = plan(at(0)).starts.get(0);
        assertThat(start.start, is(at(19).toString()));
        assertThat(start.latest, is(true));
        assertThat(start.reasonCode, is(ReasonCodes.DEMAND_LATEST_START));
    }

    @Test
    public void aStartTheCyclesStoppedConfirmingDropsOutOfThePlan() {
        evaluate(at(0), off(boiler()));

        assertThat(plan(at(0).plus(PlannedStarts.STALE_AFTER).plusSeconds(1)).starts, is(empty()));
    }
}
