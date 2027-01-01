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
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.internal.CycleOutcome;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrection;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.surplus.internal.ControllableSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatchWindowAlgorithmTest {

    private static final Duration RUNTIME = Duration.ofHours(2);
    private static final Instant DEADLINE = T0.plus(Duration.ofHours(8));

    private final BatchWindowAlgorithm algorithm = new BatchWindowAlgorithm(SteeringSettings.defaults(),
            () -> ZoneOffset.UTC, SurplusAllocation.withSettings(instantSwitching()));
    private @Nullable SlotSeries ranking;
    private @Nullable SlotSeries solar;

    @BeforeEach
    public void readTheSeriesOfTheTest() {
        algorithm.setSeriesSources(() -> Optional.ofNullable(ranking), () -> Optional.ofNullable(solar));
    }

    private static EnergyConsumer dishwasher(BatchProfile profile, @Nullable Deadline deadline) {
        EnergyConsumer consumer = EnergyConsumer.of("dish", "Dish_Start", profile, 60);
        return deadline == null ? consumer
                : consumer.withDemand(Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), deadline));
    }

    private static EnergyConsumer dishwasher(@Nullable Deadline deadline) {
        return dishwasher(BatchProfile.flat(1800, RUNTIME), deadline);
    }

    private static ParticipantState off(EnergyConsumer consumer) {
        return ParticipantState.of(consumer).withReportedState("OFF").withLastChangedAt(T0.minus(Duration.ofHours(1)));
    }

    private List<Decision> evaluate(Instant now, double gridWatts, ParticipantState state) {
        EnergyContext context = EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(gridWatts).participant(state)
                .build();
        return algorithm.evaluate(context);
    }

    private static Instant at(int hoursAfterT0) {
        return T0.plus(Duration.ofHours(hoursAfterT0));
    }

    @Test
    public void theProgramStartsAtTheCheapestWindowBeforeItsDeadline() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(0), 0, state), is(empty()));
        assertThat(evaluate(at(2), 0, state), is(empty()));

        List<Decision> decisions = evaluate(at(3), 0, state);
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).action(), is(ControlAction.on()));
        assertThat(decisions.get(0).algorithmId(), is(BatchWindowAlgorithm.ID));
    }

    @Test
    public void aWindowEndingAfterTheDeadlineIsNotChosen() {
        // the cheapest two hours straddle the deadline
        ranking = SlotSeries.hourly(T0, 30, 1, 1, 30, 30, 30, 30, 30, 0, 0);

        assertThat(evaluate(at(1), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void theLoadCurveWeighsTheWindow() {
        ranking = SlotSeries.hourly(T0, 20, 1, 50, 20, 20, 9, 9, 20);
        BatchProfile frontLoaded = new BatchProfile(new QuantityType<>(1800, Units.WATT), RUNTIME, LoadCurve.of(1, 0));

        // flat, 15:00 to 17:00 costs 18 against 51 from 11:00; front-loaded, only the first hour counts
        assertThat(evaluate(at(1), 0, off(dishwasher(Deadline.at(DEADLINE)))), is(empty()));
        assertThat(evaluate(at(1), 0, off(dishwasher(frontLoaded, Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void withoutAnObjectiveRankingTheSunniestWindowIsChosen() {
        solar = SlotSeries.hourly(T0, 0, 1000, 5000, 6000, 3000, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(1), 0, state), is(empty()));
        assertThat(evaluate(at(2), 0, state), hasSize(1));
    }

    @Test
    public void theSunniestWindowIsChosenOnTheCorrectedForecast() {
        SolarForecastCorrection.State measured = new SolarForecastCorrection.State();
        measured.peakWatts = 4000;
        measured.peakDays = SolarForecastCorrection.PEAK_DAYS;
        SolarForecastCorrector corrector = new SolarForecastCorrector(new SolarForecastCorrection(measured));
        // a 9 kW hour that this site has never produced does not outweigh two hours of 4 kW
        corrector.setSources(() -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, T0,
                SlotSeries.hourly(T0, 0, 4000, 4000, 0, 9000, 0, 0, 0))), () -> ZoneOffset.UTC);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));
        solar = SlotSeries.hourly(T0, 0, 4000, 4000, 0, 9000, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
        assertThat(evaluate(at(1), 0, state), is(empty()));

        algorithm.setCorrectedSolarForecast(corrector);

        assertThat(evaluate(at(1), 0, state), hasSize(1));
    }

    @Test
    public void theObjectiveRankingOutranksTheSolarForecast() {
        ranking = SlotSeries.hourly(T0, 1, 1, 30, 30, 30, 30, 30, 30);
        solar = SlotSeries.hourly(T0, 0, 0, 5000, 6000, 0, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    /** One price for every hour, as a fixed tariff is published: a single long slot. */
    private static SlotSeries onePrice() {
        return SlotSeries.uniform(T0, Duration.ofHours(48), 30);
    }

    @Test
    public void withOnePriceForEveryHourTheSunniestWindowIsChosen() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 1000, 5000, 6000, 3000, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(1), 0, state), is(empty()));

        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(1), at(36), plan);
        assertThat(plan.starts.get(0).start, is(at(2).toString()));
        assertThat(plan.starts.get(0).reasonParams, hasEntry("source", (Object) "solar forecast"));
        assertThat(evaluate(at(2), 0, state), hasSize(1));
    }

    @Test
    public void withOnePriceTheHoursTheForecastSaysNothingAboutCountAsDark() {
        ranking = onePrice();
        solar = SlotSeries.hourly(at(3), 5000, 6000).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(0), 0, state), is(empty()));
        assertThat(evaluate(at(3), 0, state), hasSize(1));
    }

    @Test
    public void withOnePriceAndNoForecastTheProgramStartsAtOnce() {
        ranking = onePrice();

        assertThat(evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void withOnePriceAndNoSunBeforeTheDeadlineTheProgramStartsAtOnce() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 0, 0, 0, 0, 0, 0, 0, 6000).withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void withOnePriceTheSunniestWindowIsNeverLaterThanTheLatestStart() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 0, 0, 0, 0, 0, 1000, 6000, 9000).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(5), 0, state), is(empty()));
        assertThat(evaluate(at(6), 0, state), hasSize(1));
    }

    @Test
    public void withOnePriceSurplusThatIsThereNowStartsTheProgramBeforeTheSunnyWindow() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 0, 0, 5000, 6000, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);

        List<Decision> decisions = evaluate(at(0), 2000, off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reasonCode(), is(ReasonCodes.PROGRAM_SURPLUS));
    }

    @Test
    public void pricesThatDifferStillWaitForTheCheapWindowWhenTheSurplusCoversTheProgram() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);

        assertThat(evaluate(at(0), 2000, off(dishwasher(Deadline.at(DEADLINE)))), is(empty()));
    }

    @Test
    public void aProgramStartedOnSurplusBeforeItsSunnyWindowHoldsItsHoursOfTheImportBudget() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 4000, 4000, 0, 6000, 0, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
        limitPlannedImportTo(3000);
        EnergyConsumer shortRun = dishwasher(BatchProfile.flat(1800, Duration.ofHours(1)), Deadline.at(DEADLINE));

        List<Decision> decisions = algorithm.evaluate(EnergyContext.builder(at(0), EnergyLevel.NORMAL).gridWatts(1800)
                .participant(off(shortRun)).participant(off(washer())).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("dish"));
    }

    /** Two sunny hours around a weaker one, so a window that starts a few seconds late looks worse than the later. */
    private static SlotSeries twoSunnyHours() {
        return SlotSeries.hourly(T0, 0, 5000, 1000, 5000, 0, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
    }

    @Test
    public void aPlannedStartThatHasBeenReachedIsTaken() {
        ranking = onePrice();
        solar = twoSunnyHours();
        ParticipantState state = off(dishwasher(BatchProfile.flat(1800, Duration.ofHours(1)), Deadline.at(DEADLINE)));
        assertThat(evaluate(at(1).minusSeconds(10), 0, state), is(empty()));

        List<Decision> decisions = evaluate(at(1).plusSeconds(10), 0, state);

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reasonParams(), hasEntry("source", (Object) "solar forecast"));
    }

    @Test
    public void aStartThatWasPlannedForLongAgoIsPlannedAgain() {
        ranking = onePrice();
        solar = twoSunnyHours();
        ParticipantState state = off(dishwasher(BatchProfile.flat(1800, Duration.ofHours(1)), Deadline.at(DEADLINE)));
        assertThat(evaluate(at(1).minusSeconds(10), 0, state), is(empty()));

        assertThat(evaluate(at(1).plus(Duration.ofMinutes(30)), 0, state), is(empty()));
    }

    @Test
    public void aReachedStartIsNotTakenIntoAnImportBudgetThatHasFilledUp() {
        ranking = onePrice();
        solar = twoSunnyHours();
        limitPlannedImportTo(3000);
        algorithm.evaluate(EnergyContext.builder(at(1).minusSeconds(10), EnergyLevel.NORMAL).gridWatts(0)
                .participant(off(washer())).build());
        ParticipantState running = ParticipantState.of(dishwasher(Deadline.at(DEADLINE))).withReportedState("ON")
                .withLastChangedAt(at(1));

        List<Decision> decisions = algorithm.evaluate(EnergyContext.builder(at(1).plusSeconds(10), EnergyLevel.NORMAL)
                .gridWatts(0).participant(running).participant(off(washer())).build());

        assertThat(decisions, is(empty()));
    }

    /** A deadline two days off and a forecast that ends tonight: the hours after it count as dark. */
    private static ParticipantState dueInTwoDays() {
        return off(dishwasher(Deadline.at(at(48))));
    }

    @Test
    public void aShortForecastWithSunStillPlacesAProgramThatIsDueDaysLater() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 5000, 5000).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = dueInTwoDays();

        assertThat(evaluate(at(0), 0, state), is(empty()));
        assertThat(evaluate(at(1), 0, state), hasSize(1));
    }

    @Test
    public void withOnePriceAShortForecastWithoutSunIsAsGoodAsNone() {
        ranking = onePrice();
        solar = SlotSeries.hourly(T0, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(evaluate(at(0), 0, dueInTwoDays()), hasSize(1));
    }

    @Test
    public void withoutARankingAShortForecastWithoutSunIsAsGoodAsNone() {
        solar = SlotSeries.hourly(T0, 0, 0, 0).withSense(SeriesSense.HIGHER_IS_BETTER);
        ParticipantState state = dueInTwoDays();

        assertThat(evaluate(at(0), 0, state), is(empty()));

        // nothing places it, so surplus that covers it starts it
        assertThat(evaluate(at(0), 2000, state), hasSize(1));
    }

    @Test
    public void theForecastIsNotAskedForWhileThePricesDiffer() {
        AtomicInteger reads = new AtomicInteger();
        algorithm.setSeriesSources(() -> Optional.ofNullable(ranking), () -> {
            reads.incrementAndGet();
            return Optional.empty();
        });
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);

        evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(reads.get(), is(0));
    }

    @Test
    public void aForecastSourceThatFailsCountsAsNoForecast() {
        algorithm.setSeriesSources(() -> Optional.ofNullable(ranking), () -> {
            throw new IllegalStateException("broken");
        });
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        // nothing ranks the hours: it waits for its latest start
        assertThat(evaluate(at(0), 0, state), is(empty()));
        assertThat(evaluate(at(6), 0, state), hasSize(1));

        ranking = onePrice();
        assertThat(evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void theWindowIsPlannedAgainEveryCycleUntilTheProgramStarts() {
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);
        assertThat(evaluate(at(1), 0, state), is(empty()));

        ranking = SlotSeries.hourly(T0, 30, 2, 2, 5, 5, 30, 30, 30);
        assertThat(evaluate(at(1), 0, state), hasSize(1));
    }

    @Test
    public void withoutDataTheProgramStartsWhenTheSurplusCoversIt() {
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(0), 1000, state), is(empty()));
        assertThat(evaluate(at(0), 1800, state), hasSize(1));
    }

    @Test
    public void theProgramIsOfferedOnlyWhatTheBetterPrioritySurplusConsumersLeave() {
        SurplusAllocation shared = SurplusAllocation.withSettings(instantSwitching());
        new ControllableSurplusAlgorithm(shared);
        BatchWindowAlgorithm sharing = new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                shared);
        EnergyConsumer ev = holdingWallbox("ev", 10, 6, 16).withPhases(Set.of(1, 2, 3));
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(6000)
                .participant(ParticipantState.of(ev).withReportedState("0 A").withPhases(ev.phases()))
                .participant(off(dishwasher(Deadline.at(DEADLINE)))).build();

        // the wallbox takes 8 A, 5520 W, and leaves 480 W
        assertThat(sharing.evaluate(context), is(empty()));
        assertThat(algorithm.evaluate(context), hasSize(1));
    }

    @Test
    public void withoutDataOrSurplusTheProgramStartsAtTheLatestStartThatMeetsTheDeadline() {
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(evaluate(at(5), 0, state), is(empty()));
        List<Decision> decisions = evaluate(at(6), -3000, state);
        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reason(), containsString("finish by"));
    }

    @Test
    public void aDeadlineWithinTheRuntimeStartsTheProgramWhateverThePrices() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 30, 30, 30, 99, 99, 1, 1);

        assertThat(evaluate(at(7), 0, off(dishwasher(Deadline.at(DEADLINE)))), hasSize(1));
    }

    @Test
    public void withoutADeadlineTheProgramWaitsForSurplusOrTheLongestWait() {
        ranking = SlotSeries.hourly(T0, 1, 1, 1, 1);
        EnergyConsumer consumer = dishwasher(null);

        assertThat(evaluate(at(0), 0, off(consumer)), is(empty()));
        assertThat(evaluate(at(0), 2000, off(consumer)), hasSize(1));

        ParticipantState longOff = ParticipantState.of(consumer).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofHours(13)));
        assertThat(evaluate(at(0), 0, longOff).get(0).reason(), containsString("waited"));
    }

    @Test
    public void theLongestWaitIsConfigurable() {
        BatchWindowAlgorithm impatient = new BatchWindowAlgorithm(
                SteeringSettings.fromProperties(Map.<String, Object> of("batchMaxWait", 1)), () -> ZoneOffset.UTC,
                SurplusAllocation.withSettings(instantSwitching()));
        ParticipantState state = ParticipantState.of(dishwasher(null)).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofMinutes(90)));

        assertThat(impatient.evaluate(context(EnergyLevel.NORMAL).gridWatts(0).participant(state).build()), hasSize(1));
    }

    @Test
    public void aRunningProgramIsNeverInterrupted() {
        ranking = SlotSeries.hourly(T0, 99, 99, 1, 1, 1, 1, 1, 1);
        ParticipantState running = ParticipantState.of(dishwasher(Deadline.at(DEADLINE))).withReportedState("ON");

        assertThat(evaluate(at(0), -9000, running), is(empty()));
    }

    @Test
    public void aProgramWithAReadinessItemStartsOnceEachTimeItIsReady() {
        EnergyConsumer consumer = dishwasher(Deadline.at(DEADLINE)).withReadiness("Dish_Ready");

        assertThat(evaluate(at(0), 2000, off(consumer).withReady(false)), is(empty()));
        assertThat(evaluate(at(0), 2000, off(consumer)), hasSize(1));
        evaluate(at(1), 2000, ParticipantState.of(consumer).withReportedState("ON"));

        // the program has finished and the machine is still marked ready
        assertThat(evaluate(at(3), 2000, off(consumer)), is(empty()));

        evaluate(at(4), 2000, off(consumer).withReady(false));
        assertThat(evaluate(at(5), 2000, off(consumer)), hasSize(1));
    }

    @Test
    public void aProgramWithoutAReadinessItemRunsOncePerDeadline() {
        EnergyConsumer consumer = dishwasher(Deadline.daily(LocalTime.of(18, 0)));

        evaluate(at(0), 2000, ParticipantState.of(consumer).withReportedState("ON"));
        assertThat(evaluate(at(3), 2000, off(consumer)), is(empty()));

        // after 18:00 the next deadline is tomorrow's
        assertThat(evaluate(at(9), 2000, off(consumer)), hasSize(1));
    }

    @Test
    public void aProgramWithoutAReadinessItemOrADeadlineIsStartedOnce() {
        EnergyConsumer consumer = dishwasher(null);
        assertThat(evaluate(at(0), 2000, off(consumer)), hasSize(1));
        evaluate(at(1), 2000, ParticipantState.of(consumer).withReportedState("ON"));

        // it has finished: neither surplus nor the longest wait starts it again
        ParticipantState finished = ParticipantState.of(consumer).withReportedState("OFF").withLastChangedAt(at(3));
        assertThat(evaluate(at(3), 2000, finished), is(empty()));
        assertThat(evaluate(at(20), 0, finished), is(empty()));
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(20), at(56), plan);
        assertThat(plan.starts, is(empty()));
    }

    @Test
    public void suchAProgramSwitchedOnByHandCountsAsHavingRun() {
        EnergyConsumer consumer = dishwasher(null);
        evaluate(at(0), 0, ParticipantState.of(consumer).withReportedState("ON"));

        assertThat(evaluate(at(3), 2000, off(consumer)), is(empty()));
    }

    @Test
    public void itsModeGoingToOffAndBackArmsSuchAProgramAgain() {
        EnergyConsumer consumer = dishwasher(null);
        evaluate(at(1), 2000, ParticipantState.of(consumer).withReportedState("ON"));
        assertThat(evaluate(at(3), 2000, off(consumer)), is(empty()));

        assertThat(evaluate(at(4), 2000, off(consumer).withChargeMode(ChargeMode.OFF)), is(empty()));

        assertThat(evaluate(at(5), 2000, off(consumer)), hasSize(1));
    }

    @Test
    public void aProgramWhoseModeIsOffIsNotStarted() {
        ranking = SlotSeries.hourly(T0, 5, 5, 30, 30, 30, 30, 30, 30);
        EnergyConsumer plain = dishwasher(null);
        EnergyConsumer withDeadline = dishwasher(Deadline.at(DEADLINE));
        EnergyConsumer withReadiness = dishwasher(Deadline.at(DEADLINE)).withReadiness("Dish_Ready");
        ParticipantState longOff = ParticipantState.of(plain).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofHours(13))).withChargeMode(ChargeMode.OFF);

        assertThat(evaluate(at(0), 2000, off(plain).withChargeMode(ChargeMode.OFF)), is(empty()));
        assertThat(evaluate(at(0), 0, longOff), is(empty()));
        assertThat(evaluate(at(0), 2000, off(withDeadline).withChargeMode(ChargeMode.OFF)), is(empty()));
        assertThat(evaluate(at(7), 0, off(withDeadline).withChargeMode(ChargeMode.OFF)), is(empty()));
        assertThat(evaluate(at(0), 2000, off(withReadiness).withChargeMode(ChargeMode.OFF)), is(empty()));
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(7), at(36), plan);
        assertThat(plan.starts, is(empty()));
    }

    @Test
    public void aProgramThatIsHandsOffOrAwaitingAnAcknowledgementIsLeftAlone() {
        EnergyConsumer consumer = dishwasher(Deadline.at(DEADLINE));

        assertThat(evaluate(at(0), 5000, off(consumer.withHandsOff())), is(empty()));
        assertThat(evaluate(at(0), 5000, off(consumer).withCommandPending(true)), is(empty()));
    }

    @Test
    public void theFirstSlotIsCutAtNowSoTheWindowCanStartMidSlot() {
        SlotSeries hours = SlotSeries.hourly(T0, 5, 30);

        SlotSeries cut = BatchWindowAlgorithm.between(hours, T0.plus(Duration.ofMinutes(30)), at(2)).orElseThrow();

        assertThat(cut.size(), is(2));
        assertThat(cut.start(), is(T0.plus(Duration.ofMinutes(30))));
        assertThat(BatchWindowAlgorithm.between(hours, at(3), at(4)).isEmpty(), is(true));
    }

    @Test
    public void inTheEngineTheAlgorithmCanBeKeptInShadow() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        reader.putWatts("Grid_Power", 3000);
        reader.put("Dish_Start", OnOffType.OFF);
        reader.putLastChange("Dish_Start", T0.minus(Duration.ofHours(1)));
        EnergyEngine engine = EnergyEngine.create(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false, "shadowedAlgorithms", BatchWindowAlgorithm.ID)));
        engine.setParticipantSnapshotSource(new FixedParticipants(
                EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID), dishwasher(Deadline.at(DEADLINE))));
        engine.addActuationSink(sink);
        engine.addAlgorithm(algorithm);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.shadowed(), hasSize(1));
        assertThat(outcome.shadowed().get(0).action(), is(ControlAction.on()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void aProgramThatStartsIsBookedSoAWorsePriorityConsumerIsNotOfferedTheSameWatts() {
        SurplusAllocation shared = SurplusAllocation.withSettings(instantSwitching());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);
        BatchWindowAlgorithm programs = new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                shared);
        EnergyConsumer dishwasher = EnergyConsumer.of("dish", "Dish_Start", BatchProfile.flat(1800, RUNTIME), 5);
        EnergyConsumer boiler = simple("boiler", 20, 1500);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(2500).participant(off(dishwasher))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        assertThat(programs.evaluate(context), hasSize(1));
        // 700 W are left after the 1800 W program, short of the boiler's 1500 W
        assertThat(onOff.evaluate(context), is(empty()));
    }

    @Test
    public void aStartingProgramIsBookedAtTheFirstSampleOfItsLoadCurve() {
        SurplusAllocation shared = SurplusAllocation.withSettings(instantSwitching());
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);
        BatchWindowAlgorithm programs = new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                shared);
        BatchProfile heatingFirst = new BatchProfile(new QuantityType<>(1800, Units.WATT), RUNTIME,
                LoadCurve.of(0.25, 1));
        EnergyConsumer dishwasher = EnergyConsumer.of("dish", "Dish_Start", heatingFirst, 5);
        EnergyConsumer boiler = simple("boiler", 20, 1500);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(2500).participant(off(dishwasher))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        assertThat(programs.evaluate(context), hasSize(1));
        // the program draws a quarter of 1800 W at first, which leaves 2050 W
        assertThat(onOff.evaluate(context), hasSize(1));
    }

    @Test
    public void aProgramKeptInShadowIsNotBooked() {
        SurplusAllocation shared = new SurplusAllocation(
                Map.<String, Object> of("shadowedAlgorithms", BatchWindowAlgorithm.ID, "switchOnDelay", 0));
        DefaultSurplusAlgorithm onOff = new DefaultSurplusAlgorithm(shared);
        BatchWindowAlgorithm programs = new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                shared);
        EnergyConsumer dishwasher = EnergyConsumer.of("dish", "Dish_Start", BatchProfile.flat(1800, RUNTIME), 5);
        EnergyConsumer boiler = simple("boiler", 20, 1500);
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(2500).participant(off(dishwasher))
                .participant(ParticipantState.of(boiler).withReportedState("OFF")).build();

        assertThat(programs.evaluate(context), hasSize(1));
        assertThat(onOff.evaluate(context), hasSize(1));

        programs.deactivate();
        assertThat(programs.evaluate(context), is(empty()));
    }

    @Test
    public void withoutAGridReadingAProgramStillStartsAtTheLatestStartThatMeetsItsDeadline() {
        ParticipantState state = off(dishwasher(Deadline.at(DEADLINE)));

        assertThat(algorithm.evaluate(EnergyContext.builder(at(6), EnergyLevel.NORMAL).participant(state).build()),
                hasSize(1));
    }

    private static BatchWindowAlgorithm restarted() {
        return new BatchWindowAlgorithm(SteeringSettings.defaults(), () -> ZoneOffset.UTC,
                SurplusAllocation.withSettings(instantSwitching()));
    }

    @Test
    public void afterARestartAFinishedProgramStillMarkedReadyIsNotStartedAgain() {
        EnergyConsumer consumer = dishwasher(Deadline.at(DEADLINE)).withReadiness("Dish_Ready");
        // it became ready three hours ago and finished an hour ago
        ParticipantState finished = off(consumer).withReadyChangedAt(T0.minus(Duration.ofHours(3)));
        // marked ready again after that run
        ParticipantState rearmed = off(consumer).withReadyChangedAt(T0.minus(Duration.ofMinutes(30)));

        assertThat(restarted().evaluate(context(EnergyLevel.NORMAL).gridWatts(2000).participant(finished).build()),
                is(empty()));
        assertThat(restarted().evaluate(context(EnergyLevel.NORMAL).gridWatts(2000).participant(rearmed).build()),
                hasSize(1));
    }

    @Test
    public void theLongestWaitOfAReadyProgramIsCountedFromWhenItBecameReady() {
        EnergyConsumer consumer = dishwasher(null).withReadiness("Dish_Ready");
        ParticipantState readyLongAgo = ParticipantState.of(consumer).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofHours(20))).withReadyChangedAt(T0.minus(Duration.ofHours(13)));

        List<Decision> decisions = restarted()
                .evaluate(context(EnergyLevel.NORMAL).gridWatts(0).participant(readyLongAgo).build());

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reason(), containsString("waited"));
    }

    @Test
    public void afterARestartAProgramThatRanForItsDailyDeadlineIsNotStartedAgain() {
        EnergyConsumer consumer = dishwasher(Deadline.daily(LocalTime.of(18, 0)));
        // T0 is 10:00; the run ended at 09:00, after yesterday's 18:00 deadline
        ParticipantState ranToday = off(consumer);
        ParticipantState ranYesterdayMorning = ParticipantState.of(consumer).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofHours(20)));

        assertThat(restarted().evaluate(context(EnergyLevel.NORMAL).gridWatts(2000).participant(ranToday).build()),
                is(empty()));
        assertThat(
                restarted()
                        .evaluate(context(EnergyLevel.NORMAL).gridWatts(2000).participant(ranYesterdayMorning).build()),
                hasSize(1));
    }

    @Test
    public void inTheEngineTheReadinessItemHistoryKeepsAFinishedProgramFromStartingAgain() {
        MapItemStateReader reader = new MapItemStateReader();
        RecordingSink sink = new RecordingSink();
        reader.putWatts("Grid_Power", 3000);
        reader.put("Dish_Start", OnOffType.OFF);
        reader.putLastChange("Dish_Start", T0.minus(Duration.ofHours(1)));
        reader.put("Dish_Ready", OnOffType.ON);
        reader.putLastChange("Dish_Ready", T0.minus(Duration.ofHours(3)));
        EnergyEngine engine = EnergyEngine.create(mock(ScheduledExecutorService.class), new MutableClock(T0), reader,
                withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(
                new FixedParticipants(EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID),
                        dishwasher(Deadline.at(DEADLINE)).withReadiness("Dish_Ready")));
        engine.addActuationSink(sink);
        engine.addAlgorithm(restarted());

        engine.runCycleNow();
        assertThat(sink.dispatched(), is(empty()));

        reader.putLastChange("Dish_Ready", T0.minus(Duration.ofMinutes(10)));
        engine.runCycleNow();
        assertThat(sink.dispatched(), hasSize(1));
    }

    @Test
    public void aDailyProgramFinishingAfterItsDeadlineStillRunsTheNextDay() {
        EnergyConsumer consumer = dishwasher(Deadline.daily(LocalTime.of(7, 0)));
        Instant day = Instant.parse("2026-07-01T00:00:00Z");
        Instant started = day.plus(Duration.ofMinutes(5 * 60 + 30));
        Instant finished = day.plus(Duration.ofMinutes(7 * 60 + 30));
        ParticipantState running = ParticipantState.of(consumer).withReportedState("ON").withLastChangedAt(started);

        // it started at 05:30 for 07:00 and runs on past it until 07:30
        evaluate(started.plus(Duration.ofMinutes(5)), 0, running);
        evaluate(day.plus(Duration.ofMinutes(7 * 60 + 10)), 0, running);
        ParticipantState done = ParticipantState.of(consumer).withReportedState("OFF").withLastChangedAt(finished);
        evaluate(day.plus(Duration.ofMinutes(7 * 60 + 40)), 0, done);

        // the next day it has to start by 05:00 again
        List<Decision> nextDay = evaluate(day.plus(Duration.ofHours(29)), 0, done);
        assertThat(nextDay, hasSize(1));
        assertThat(nextDay.get(0).action(), is(ControlAction.on()));
        assertThat("after a restart as well", restarted().evaluate(EnergyContext
                .builder(day.plus(Duration.ofHours(29)), EnergyLevel.NORMAL).gridWatts(0).participant(done).build()),
                hasSize(1));
    }

    @Test
    public void afterARestartAOneOffDeadlineThatHasPassedDoesNotStartTheProgramAgain() {
        EnergyConsumer consumer = dishwasher(Deadline.at(T0.plus(Duration.ofHours(1))));
        ParticipantState ran = ParticipantState.of(consumer).withReportedState("OFF")
                .withLastChangedAt(T0.plus(Duration.ofMinutes(50)));

        assertThat(restarted().evaluate(EnergyContext.builder(T0.plus(Duration.ofHours(3)), EnergyLevel.NORMAL)
                .gridWatts(0).participant(ran).build()), is(empty()));
    }

    @Test
    public void thePlannedStartIsTheStartOfTheBestWindow() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);

        assertThat(evaluate(at(0), 0, off(dishwasher(Deadline.at(DEADLINE)))), is(empty()));

        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(0), at(36), plan);
        assertThat(plan.starts, hasSize(1));
        EnergyPlanDTO.PlannedStart start = plan.starts.get(0);
        assertThat(start.algorithmId, is(BatchWindowAlgorithm.ID));
        assertThat(start.start, is(at(3).toString()));
        assertThat(start.latest, is(false));
        assertThat(start.reasonCode, is(ReasonCodes.PROGRAM_BEST_WINDOW));
        assertThat(start.reasonParams, hasEntry("source", (Object) "objective ranking"));
        assertThat(start.slots.get(0).end, is(at(5).toString()));
    }

    @Test
    public void theStartDecisionCarriesItsFigures() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 30, 30);

        List<Decision> decisions = evaluate(at(3), 0, off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).reasonCode(), is(ReasonCodes.PROGRAM_BEST_WINDOW));
        assertThat(decisions.get(0).reasonParams(), hasEntry("deadline", (Object) DEADLINE.toString()));
        assertThat(decisions.get(0).reasonParams(), hasEntry("ratedW", (Object) 1800.0));
    }

    @Test
    public void aProgramWithoutADeadlinePlansItsLatestStart() {
        assertThat(evaluate(at(0), 0, off(dishwasher(null))), is(empty()));

        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(0), at(36), plan);
        assertThat(plan.starts, hasSize(1));
        assertThat(plan.starts.get(0).latest, is(true));
        assertThat(plan.starts.get(0).reasonCode, is(ReasonCodes.PROGRAM_MAX_WAIT));
        assertThat(plan.starts.get(0).deadline, is(nullValue()));
    }

    private static EnergyConsumer washer() {
        return EnergyConsumer.of("wash", "Wash_Start", BatchProfile.flat(2000, RUNTIME), 70)
                .withDemand(Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), Deadline.at(DEADLINE)));
    }

    private void limitPlannedImportTo(double watts) {
        algorithm.setImportAllowance(new ImportAllowance() {
            @Override
            public OptionalDouble allowedImportWatts(EnergyContext context) {
                return OptionalDouble.empty();
            }

            @Override
            public OptionalDouble plannedImportWatts() {
                return OptionalDouble.of(watts);
            }
        });
    }

    /** Evaluates the dishwasher and the washing machine together and returns the planned start of each. */
    private Map<String, EnergyPlanDTO.PlannedStart> plannedStarts(Instant now, ParticipantState dish) {
        EnergyContext context = EnergyContext.builder(now, EnergyLevel.NORMAL).gridWatts(0).participant(dish)
                .participant(off(washer())).build();
        algorithm.evaluate(context);
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(now, at(36), plan);
        Map<String, EnergyPlanDTO.PlannedStart> byId = new HashMap<>();
        plan.starts.forEach(start -> byId.put(start.participantId, start));
        return byId;
    }

    private static EnergyPlanDTO.PlannedStart planned(Map<String, EnergyPlanDTO.PlannedStart> starts, String id) {
        return Objects.requireNonNull(starts.get(id), id);
    }

    @Test
    public void withoutAnImportBudgetTwoProgramsTakeTheSameBestWindow() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);

        Map<String, EnergyPlanDTO.PlannedStart> starts = plannedStarts(at(0), off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(planned(starts, "dish").start, is(at(3).toString()));
        assertThat(planned(starts, "wash").start, is(at(3).toString()));
        assertThat(planned(starts, "wash").reasonParams, not(hasKey("budgetW")));
    }

    @Test
    public void underAnImportBudgetTheWorsePriorityProgramTakesTheNextBestWindowWithRoom() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);
        limitPlannedImportTo(3000);

        Map<String, EnergyPlanDTO.PlannedStart> starts = plannedStarts(at(0), off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(planned(starts, "dish").start, is(at(3).toString()));
        assertThat(planned(starts, "wash").start, is(at(6).toString()));
        assertThat(planned(starts, "wash").reasonParams, hasEntry("budgetW", (Object) 3000.0));
    }

    @Test
    public void programsThatFitUnderTheImportBudgetTogetherShareTheBestWindow() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);
        limitPlannedImportTo(4000);

        Map<String, EnergyPlanDTO.PlannedStart> starts = plannedStarts(at(0), off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(planned(starts, "dish").start, is(at(3).toString()));
        assertThat(planned(starts, "wash").start, is(at(3).toString()));
    }

    @Test
    public void aRunningProgramHoldsItsHoursOfTheImportBudget() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);
        limitPlannedImportTo(3000);
        ParticipantState running = ParticipantState.of(dishwasher(Deadline.at(DEADLINE))).withReportedState("ON")
                .withLastChangedAt(at(3));

        Map<String, EnergyPlanDTO.PlannedStart> starts = plannedStarts(at(3), running);

        assertThat(planned(starts, "wash").start, is(at(6).toString()));
    }

    @Test
    public void aProgramTooLargeForTheImportBudgetKeepsItsBestWindow() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);
        limitPlannedImportTo(1000);

        Map<String, EnergyPlanDTO.PlannedStart> starts = plannedStarts(at(0), off(dishwasher(Deadline.at(DEADLINE))));

        assertThat(planned(starts, "dish").start, is(at(3).toString()));
        assertThat(planned(starts, "dish").latest, is(false));
        assertThat(planned(starts, "dish").reasonParams, not(hasKey("budgetW")));
    }

    @Test
    public void aProgramThatFitsIsPlacedAroundOneThatIsTooLargeForTheImportBudget() {
        ranking = SlotSeries.hourly(T0, 30, 30, 30, 5, 5, 30, 20, 20);
        limitPlannedImportTo(1900);
        EnergyConsumer large = EnergyConsumer.of("dish", "Dish_Start", BatchProfile.flat(2500, RUNTIME), 60)
                .withDemand(Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), Deadline.at(DEADLINE)));
        EnergyConsumer small = EnergyConsumer.of("wash", "Wash_Start", BatchProfile.flat(1500, RUNTIME), 70)
                .withDemand(Demand.of(new QuantityType<>(1.5, Units.KILOWATT_HOUR), Deadline.at(DEADLINE)));
        algorithm.evaluate(EnergyContext.builder(at(0), EnergyLevel.NORMAL).gridWatts(0).participant(off(large))
                .participant(off(small)).build());
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(at(0), at(36), plan);
        Map<String, EnergyPlanDTO.PlannedStart> starts = new HashMap<>();
        plan.starts.forEach(start -> starts.put(start.participantId, start));

        assertThat(planned(starts, "dish").start, is(at(3).toString()));
        assertThat(planned(starts, "wash").start, is(at(6).toString()));
    }
}
