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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.internal.EngineTestFixtures;
import org.openhab.core.energy.engine.internal.OverrideAlgorithm;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrection;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.test.storage.VolatileStorageService;

/**
 * Self-consumption and the charge window of a home battery.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryAlgorithmTest {

    private static final EnergyProvider BATTERY = EnergyProvider.controllable("battery", "Battery_Power",
            ProviderRole.BATTERY, "Battery_Setpoint", -4000, 5000, "Battery_SoC");

    private BatterySettings settings = BatterySettings.defaults();
    private final BatteryAlgorithm algorithm = new BatteryAlgorithm(BatterySettings.defaults());

    private static EnergyContext.Builder site(double gridWatts, double batteryWatts, double soc) {
        return context(EnergyLevel.NORMAL).gridWatts(gridWatts).batteryWatts(batteryWatts)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(batteryWatts).withStateOfCharge(soc));
    }

    /** Runs one cycle on a fresh algorithm, so that what an earlier call sent does not hold this one back. */
    private List<Decision> run(EnergyContext.Builder builder) {
        return new BatteryAlgorithm(settings).evaluate(builder.build());
    }

    private static double setpoint(Decision decision) {
        return ((ControlAction.SetPower) decision.action()).power().doubleValue();
    }

    private static VolatileStorageService storageHolding(double watts) {
        VolatileStorageService service = new VolatileStorageService();
        service.getStorage(BatteryAlgorithm.STORAGE_NAME).put(BatteryAlgorithm.LOAD_KEY,
                BatteryTestFixtures.flatHouseLoad(watts).state());
        return service;
    }

    @Test
    public void theFirstStorageBoundHandsOverWhatWasLearnedBeforeARestart() {
        algorithm.setStorageService(storageHolding(500));

        assertThat(algorithm.learnedLoad().state().watts[0], is(500.0));
    }

    /**
     * The storage may come up after the first cycles of a start. What those few cycles learned must not win over the
     * week the storage holds.
     */
    @Test
    public void aStorageThatComesLateStillHandsOverWhatItHolds() {
        algorithm.setLearning(BatteryTestFixtures.flatHouseLoad(1000), ZoneOffset.UTC);

        algorithm.setStorageService(storageHolding(500));

        assertThat(algorithm.learnedLoad().state().watts[0], is(500.0));
    }

    @Test
    public void aStorageThatComesBackKeepsWhatWasLearnedInMemory() {
        VolatileStorageService first = storageHolding(500);
        algorithm.setStorageService(first);
        HouseLoadProfile learned = BatteryTestFixtures.flatHouseLoad(1000);
        algorithm.setLearning(learned, ZoneOffset.UTC);

        algorithm.unsetStorageService(first);
        algorithm.setStorageService(storageHolding(500));

        assertThat(algorithm.learnedLoad(), is(sameInstance(learned)));
    }

    @Test
    public void exportedSolarSurplusIsAbsorbedByTheBattery() {
        List<Decision> decisions = run(site(1800, 1000, 50));

        assertThat(decisions, hasSize(1));
        assertThat(setpoint(decisions.get(0)), is(2800.0));
        assertThat(decisions.get(0).participantId(), is("battery"));
        assertThat(decisions.get(0).kind(), is(DecisionKind.OPTIMIZATION));
    }

    @Test
    public void importedLoadIsCoveredByDischarging() {
        assertThat(setpoint(run(site(-1500, 0, 50)).get(0)), is(-1500.0));
        assertThat(setpoint(run(site(-1500, -500, 50)).get(0)), is(-2000.0));
    }

    @Test
    public void aBalancedSiteKeepsTheBatteryWhereItIs() {
        assertThat(setpoint(run(site(0, -700, 50)).get(0)), is(-700.0));
        assertThat(setpoint(run(site(0, 900, 50)).get(0)), is(900.0));
    }

    @Test
    public void theBatteryNeverExportsMoreThanTheHouseUses() {
        // discharging 2 kW while 600 W flows to the grid: back off by exactly that much
        assertThat(setpoint(run(site(600, -2000, 50)).get(0)), is(-1400.0));
        // a battery that discharges while the site exports would turn the discharge into a charge only by overshooting
        assertThat(setpoint(run(site(2500, -2000, 50)).get(0)), is(500.0));
    }

    @Test
    public void theSetpointStaysInsideWhatTheBatteryAccepts() {
        assertThat(setpoint(run(site(9000, 0, 50)).get(0)), is(5000.0));
        assertThat(setpoint(run(site(-9000, 0, 50)).get(0)), is(-4000.0));
    }

    @Test
    public void atTheReserveTheBatteryIsNotDischargedButStillCharged() {
        List<Decision> empty = run(site(-1500, 0, 10));

        assertThat(setpoint(empty.get(0)), is(0.0));
        assertThat(empty.get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(empty.get(0).reason(), containsString("reserve"));
        assertThat(setpoint(run(site(1500, 0, 10)).get(0)), is(1500.0));
    }

    @Test
    public void theReserveItemMovesTheReserve() {
        assertThat(setpoint(run(site(-1500, 0, 55).batteryReservePercent(60)).get(0)), is(0.0));
        assertThat(setpoint(run(site(-1500, 0, 65).batteryReservePercent(60)).get(0)), is(-1500.0));
        // without a reading the fixed reserve of 10 % stands
        assertThat(setpoint(run(site(-1500, 0, 55)).get(0)), is(-1500.0));
    }

    @Test
    public void aFullBatteryStopsChargingAtTheUpperLimit() {
        settings = BatterySettings.fromProperties(Map.of("batteryMaxSoc", "90"));

        List<Decision> full = run(site(3000, 0, 90));

        assertThat(setpoint(full.get(0)), is(0.0));
        assertThat(full.get(0).reason(), containsString("upper limit"));
        assertThat(setpoint(run(site(3000, 0, 89)).get(0)), is(3000.0));
    }

    @Test
    public void aBatteryWithoutAControlItemOrAReadingIsLeftAlone() {
        EnergyProvider readOnly = EnergyProvider.of("ro", "RO_Power", ProviderRole.BATTERY);

        List<Decision> decisions = algorithm.evaluate(context(EnergyLevel.NORMAL).gridWatts(1000)
                .participant(ParticipantState.of(readOnly).withMeasuredWatts(0))
                .participant(ParticipantState.of(BATTERY)).build());

        assertThat(decisions, is(empty()));
    }

    @Test
    public void aBatteryWhoseLimitsAreNotPowersIsNotSteered() {
        EnergyProvider inAmperes = BATTERY.withControl("Battery_Setpoint", new QuantityType<>(-16, Units.AMPERE),
                new QuantityType<>(16, Units.AMPERE));
        EnergyContext context = context(EnergyLevel.NORMAL).gridWatts(-9000).batteryWatts(0)
                .participant(ParticipantState.of(inAmperes).withMeasuredWatts(0).withStateOfCharge(50)).build();

        assertThat(algorithm.evaluate(context), is(empty()));
        EnergyPlanDTO plan = new EnergyPlanDTO();
        algorithm.contribute(T0, T0.plus(Duration.ofHours(1)), plan);
        assertThat(plan.batteries, hasSize(1));
        assertThat(plan.batteries.get(0).note, containsString("not powers"));
    }

    @Test
    public void withoutAGridReadingOrWithStaleMeasurementsNothingIsDecided() {
        assertThat(algorithm.evaluate(context(EnergyLevel.NORMAL).batteryWatts(0)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0)).build()), is(empty()));
        assertThat(algorithm.evaluate(site(1000, 0, 50).measurementsStale(true).build()), is(empty()));
    }

    @Test
    public void onlyBatteriesAreSteered() {
        EnergyConsumer boiler = simple("boiler", 50, 2000);

        assertThat(algorithm.evaluate(site(1000, 0, 50).participant(ParticipantState.of(boiler)).build()), hasSize(1));
    }

    @Test
    public void theDecisionCarriesTheBatterysDeclaredPriority() {
        EnergyProvider ranked = BATTERY.withPriority(20);

        List<Decision> decisions = algorithm.evaluate(context(EnergyLevel.NORMAL).gridWatts(500).batteryWatts(0)
                .participant(ParticipantState.of(ranked).withMeasuredWatts(0).withStateOfCharge(50)).build());

        assertThat(decisions.get(0).priority(), is(20));
    }

    /** From {@link EngineTestFixtures#T0}: one cheap hour, five ordinary ones, then six dear ones. */
    private static SlotSeries day() {
        double[] values = new double[24];
        java.util.Arrays.fill(values, 0.20);
        values[0] = 0.05;
        java.util.Arrays.fill(values, 6, 12, 0.40);
        return SlotSeries.hourly(T0, values);
    }

    private BatteryAlgorithm priceAware(String... keyValues) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("batteryStrategy", "price-aware");
        properties.put("batteryCapacity", "10");
        for (int i = 0; i < keyValues.length; i += 2) {
            properties.put(keyValues[i], keyValues[i + 1]);
        }
        BatteryAlgorithm priced = new BatteryAlgorithm(BatterySettings.fromProperties(properties));
        priced.setSeriesSources(() -> Optional.of(day()), Optional::empty);
        priced.setLearning(BatteryTestFixtures.flatHouseLoad(1000), ZoneOffset.UTC);
        return priced;
    }

    @Test
    public void priceAwareChargesFromTheGridInACheapHourForTheDearOnes() {
        List<Decision> decisions = priceAware().evaluate(site(-1000, 0, 20).build());

        assertThat(setpoint(decisions.get(0)), is(5000.0));
        assertThat(decisions.get(0).reason(), containsString("grid charging"));
    }

    @Test
    public void priceAwareHoldsTheChargeInACheapHour() {
        List<Decision> holding = priceAware("batteryMaxSoc", "90").evaluate(site(-1500, 0, 90).build());

        assertThat(setpoint(holding.get(0)), is(0.0));
        assertThat(holding.get(0).reason(), containsString("holding"));
    }

    @Test
    public void aPricePlanStillTakesTheSolarSurplus() {
        assertThat(setpoint(priceAware().evaluate(site(1500, 0, 90).build()).get(0)), is(greaterThanOrEqualTo(1500.0)));
    }

    @Test
    public void aBatteryThatCoversTheDearHoursAnywayIsNotChargedFromTheGrid() {
        // 40 kWh of battery at 90 % holds the day of 1 kW that the prices reach
        List<Decision> decisions = priceAware("batteryCapacity", "40").evaluate(site(-1000, 0, 90).build());

        assertThat(decisions.get(0).reason(), not(containsString("grid charging")));
    }

    @Test
    public void selfConsumptionNeverChargesFromTheGridWhateverThePrices() {
        BatteryAlgorithm selfConsuming = new BatteryAlgorithm(BatterySettings.defaults());
        selfConsuming.setSeriesSources(() -> Optional.of(day()), Optional::empty);
        selfConsuming.setLearning(BatteryTestFixtures.flatHouseLoad(1000), ZoneOffset.UTC);

        assertThat(setpoint(selfConsuming.evaluate(site(-1000, 0, 20).build()).get(0)), is(-1000.0));
        assertThat(
                setpoint(new BatteryAlgorithm(BatterySettings.defaults()).evaluate(site(-1000, 0, 99).build()).get(0)),
                is(-1000.0));
    }

    @Test
    public void priceAwareWithoutPricesIsSelfConsumption() {
        BatteryAlgorithm noPrices = new BatteryAlgorithm(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware", "batteryCapacity", "10")));
        noPrices.setLearning(BatteryTestFixtures.flatHouseLoad(1000), ZoneOffset.UTC);

        assertThat(setpoint(noPrices.evaluate(site(-1000, 0, 20).build()).get(0)), is(-1000.0));
    }

    @Test
    public void priceAwareWaitsUntilItHasLearnedTheHouseLoad() {
        BatteryAlgorithm priced = priceAware();
        priced.setLearning(new HouseLoadProfile(), ZoneOffset.UTC);

        assertThat(setpoint(priced.evaluate(site(-1000, 0, 20).build()).get(0)), is(-1000.0));
    }

    @Test
    public void priceAwareNeedsAStateOfCharge() {
        BatteryAlgorithm priced = priceAware();
        EnergyProvider noSoc = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
                "Battery_Setpoint", -4000, 5000, null);

        List<Decision> decisions = priced.evaluate(context(EnergyLevel.NORMAL).gridWatts(-1000).batteryWatts(0)
                .participant(ParticipantState.of(noSoc).withMeasuredWatts(0)).build());

        assertThat(setpoint(decisions.get(0)), is(-1000.0));
    }

    @Test
    public void gridChargingStopsAtTheUpperLimit() {
        List<Decision> decisions = priceAware("batteryMaxSoc", "30").evaluate(site(-1000, 0, 30).build());

        assertThat(setpoint(decisions.get(0)), is(lessThanOrEqualTo(0.0)));
        assertThat(decisions.get(0).reason(), not(containsString("grid charging")));
    }

    @Test
    public void theForecastSolarEnergyReplacesGridCharging() {
        BatteryAlgorithm sunny = priceAware();
        // 4 kW of sun for the six hours before the dear ones fills the battery for free
        sunny.setSeriesSources(() -> Optional.of(day()),
                () -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, T0,
                        SlotSeries.hourly(T0, 4000, 4000, 4000, 4000, 4000, 4000, 0, 0, 0, 0, 0, 0))));

        List<Decision> decisions = sunny.evaluate(site(-1000, 0, 20).build());

        assertThat(decisions.get(0).reason(), not(containsString("grid charging")));
    }

    @Test
    public void aForecastThatHasBeenTooHighIsScaledDown() {
        BatteryAlgorithm sunny = priceAware();
        SolarForecastCorrection.State learned = new SolarForecastCorrection.State();
        learned.learned = 0.1;
        learned.days = 5;
        SolarForecastCorrector corrector = new SolarForecastCorrector(new SolarForecastCorrection(learned));
        corrector.setSources(
                () -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, T0,
                        SlotSeries.hourly(T0, 4000, 4000, 4000, 4000, 4000, 4000, 0, 0, 0, 0, 0, 0))),
                () -> ZoneOffset.UTC);
        sunny.setCorrectedSolarForecast(corrector);

        List<Decision> decisions = sunny.evaluate(site(-1000, 0, 20).build());

        assertThat(decisions.get(0).reason(), containsString("grid charging"));
    }

    private static final Duration FIFTEEN_MINUTES = Duration.ofMinutes(15);

    private EnergyContext staleAt(Instant moment, @org.eclipse.jdt.annotation.Nullable String reported) {
        ParticipantState state = ParticipantState.of(BATTERY).withMeasuredWatts(-2000).withStateOfCharge(50);
        if (reported != null) {
            state = state.withReportedState(reported);
        }
        return EnergyContext.builder(moment, EnergyLevel.NORMAL).gridWatts(-1000).batteryWatts(-2000)
                .measurementsStale(true).participant(state).build();
    }

    @Test
    public void unusableReadingsLeaveTheBatteryAloneUntilTheTimeoutIsUp() {
        assertThat(algorithm.evaluate(staleAt(T0, "-2000 W")), is(empty()));
        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES).minusSeconds(1), "-2000 W")), is(empty()));
    }

    @Test
    public void afterTheTimeoutTheBatteryIsSentBackToNeutralOnce() {
        algorithm.evaluate(staleAt(T0, "-2000 W"));

        List<Decision> neutral = algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES), "-2000 W"));

        assertThat(neutral, hasSize(1));
        assertThat(setpoint(neutral.get(0)), is(0.0));
        assertThat(neutral.get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(neutral.get(0).reason(), containsString("back to neutral"));
        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(15), "-2000 W")), is(empty()));
    }

    @Test
    public void aNeutralTheSetpointItemNeverShowedIsSentAgainOnceTheIntervalIsUp() {
        algorithm.evaluate(staleAt(T0, "-2000 W"));
        algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES), "-2000 W"));

        List<Decision> again = algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(30), "-2000 W"));

        assertThat(again, hasSize(1));
        assertThat(setpoint(again.get(0)), is(0.0));
        // the Item may show an override by now, which the repetition must not break
        assertThat(again.get(0).kind(), is(DecisionKind.OPTIMIZATION));
        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(45), "-2000 W")), is(empty()));
    }

    @Test
    public void aNeutralASetpointItemWithoutAFigureNeverShowsIsSentOnce() {
        algorithm.evaluate(staleAt(T0, "NULL"));
        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES), "NULL")), hasSize(1));

        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(60), "NULL")), is(empty()));
    }

    @Test
    public void aBatteryAlreadyAtZeroIsNotSentToNeutralAgain() {
        algorithm.evaluate(staleAt(T0, "0 W"));

        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES), "0 W")), is(empty()));
    }

    @Test
    public void theTimeoutStartsAfreshOnceTheReadingsReturn() {
        algorithm.evaluate(staleAt(T0, "-2000 W"));
        algorithm.evaluate(site(-1000, 0, 50).build());

        assertThat(algorithm.evaluate(staleAt(T0.plus(FIFTEEN_MINUTES), "-2000 W")), is(empty()));
    }

    private static EnergyContext withoutBatteryReadingAt(Instant moment) {
        return EnergyContext.builder(moment, EnergyLevel.NORMAL).gridWatts(-1000)
                .participant(ParticipantState.of(BATTERY).withStateOfCharge(50).withReportedState("-2000 W")).build();
    }

    @Test
    public void aBatteryWhoseOwnReadingIsLeftOutIsHeldAndThenSentBackToNeutralOnce() {
        assertThat(algorithm.evaluate(withoutBatteryReadingAt(T0)), is(empty()));
        assertThat(algorithm.evaluate(withoutBatteryReadingAt(T0.plus(FIFTEEN_MINUTES).minusSeconds(1))), is(empty()));

        List<Decision> neutral = algorithm.evaluate(withoutBatteryReadingAt(T0.plus(FIFTEEN_MINUTES)));

        assertThat(neutral, hasSize(1));
        assertThat(setpoint(neutral.get(0)), is(0.0));
        assertThat(neutral.get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(neutral.get(0).reason(), allOf(containsString("Battery_Power"), containsString("back to neutral")));
        assertThat(algorithm.evaluate(withoutBatteryReadingAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(15))), is(empty()));
        // its setpoint Item still shows the old setpoint once the interval is up, so the neutral did not arrive
        assertThat(algorithm.evaluate(withoutBatteryReadingAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(30))), hasSize(1));
        assertThat(algorithm.evaluate(withoutBatteryReadingAt(T0.plus(FIFTEEN_MINUTES).plusSeconds(45))), is(empty()));
    }

    private static EnergyContext siteWithPv(Instant moment, ParticipantState pv) {
        return EnergyContext.builder(moment, EnergyLevel.NORMAL).gridWatts(-1000).uncontrolledWatts(1500)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(50)).participant(pv)
                .build();
    }

    @Test
    public void theHouseLoadIsNotLearnedWhileAProviderReadingIsLeftOut() {
        EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV);
        BatteryAlgorithm late = new BatteryAlgorithm(settings);
        BatteryAlgorithm current = new BatteryAlgorithm(settings);
        late.setLearning(new HouseLoadProfile(), ZoneOffset.UTC);
        current.setLearning(new HouseLoadProfile(), ZoneOffset.UTC);
        for (int minute = 0; minute <= 16; minute++) {
            Instant moment = T0.plus(Duration.ofMinutes(minute));
            late.evaluate(siteWithPv(moment, ParticipantState.of(pv)));
            current.evaluate(siteWithPv(moment, ParticipantState.of(pv).withMeasuredWatts(500)));
        }

        assertThat(Arrays.stream(late.learnedLoad().state().days).sum(), is(0));
        assertThat(Arrays.stream(current.learnedLoad().state().days).sum(), is(1));
    }

    private static EnergyContext siteAt(int seconds, double gridWatts, double soc) {
        return EnergyContext.builder(T0.plusSeconds(seconds), EnergyLevel.NORMAL).gridWatts(gridWatts).batteryWatts(0)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0).withStateOfCharge(soc)).build();
    }

    @Test
    public void theSetpointIsOnlyWrittenWhenItMovesByAStep() {
        assertThat(algorithm.evaluate(siteAt(0, -1500, 50)), hasSize(1));
        assertThat(algorithm.evaluate(siteAt(60, -1550, 50)), is(empty()));
        assertThat(algorithm.evaluate(siteAt(120, -1650, 50)), hasSize(1));
    }

    private static EnergyContext reporting(int seconds, EnergyProvider battery, String reported, boolean pending) {
        return EnergyContext.builder(T0.plusSeconds(seconds), EnergyLevel.NORMAL).gridWatts(-1500).batteryWatts(0)
                .participant(ParticipantState.of(battery).withMeasuredWatts(0).withStateOfCharge(50)
                        .withReportedState(reported).withCommandPending(pending))
                .build();
    }

    @Test
    public void aSetpointThatNeverReachedTheItemIsSentAgainOnceTheIntervalIsUp() {
        // as when the battery was only watched: the plan is let through and logged, the Item stays at neutral
        assertThat(algorithm.evaluate(reporting(0, BATTERY, "0 W", false)), hasSize(1));
        assertThat(algorithm.evaluate(reporting(15, BATTERY, "0 W", false)), is(empty()));

        List<Decision> again = algorithm.evaluate(reporting(30, BATTERY, "0 W", false));

        assertThat(again, hasSize(1));
        assertThat(setpoint(again.get(0)), is(-1500.0));
        assertThat(algorithm.evaluate(reporting(45, BATTERY, "0 W", false)), is(empty()));
    }

    @Test
    public void aSetpointTheItemShowsIsNotSentAgain() {
        assertThat(algorithm.evaluate(reporting(0, BATTERY, "0 W", false)), hasSize(1));

        assertThat(algorithm.evaluate(reporting(30, BATTERY, "-1500 W", false)), is(empty()));
        assertThat(algorithm.evaluate(reporting(60, BATTERY, "-1.45 kW", false)), is(empty()));
        assertThat(algorithm.evaluate(reporting(90, BATTERY, "-1500", false)), is(empty()));
    }

    @Test
    public void anItemThatCountsTheOtherWayRoundShowsTheSetpointWithTheOtherSign() {
        EnergyProvider inverted = BATTERY.inverted();
        assertThat(algorithm.evaluate(reporting(0, inverted, "0 W", false)), hasSize(1));

        assertThat(algorithm.evaluate(reporting(30, inverted, "1500 W", false)), is(empty()));
        assertThat(algorithm.evaluate(reporting(60, inverted, "-1500 W", false)), hasSize(1));
    }

    @Test
    public void aCommandStillOnItsWayOrAnItemWithoutAFigureSaysNothing() {
        assertThat(algorithm.evaluate(reporting(0, BATTERY, "0 W", false)), hasSize(1));

        assertThat(algorithm.evaluate(reporting(30, BATTERY, "0 W", true)), is(empty()));
        assertThat(algorithm.evaluate(reporting(45, BATTERY, "UNDEF", false)), is(empty()));
    }

    @Test
    public void theSetpointIsNotWrittenAgainBeforeTheIntervalIsUp() {
        assertThat(algorithm.evaluate(siteAt(0, -1500, 50)), hasSize(1));
        assertThat(algorithm.evaluate(siteAt(10, -3000, 50)), is(empty()));
        assertThat(algorithm.evaluate(siteAt(30, -3000, 50)), hasSize(1));
    }

    @Test
    public void stoppingTheDischargeAtTheReserveIsNotHeldBackByTheStepOrTheInterval() {
        algorithm.evaluate(siteAt(0, -60, 50));

        List<Decision> atReserve = algorithm.evaluate(siteAt(1, -60, 10));

        assertThat(atReserve, hasSize(1));
        assertThat(setpoint(atReserve.get(0)), is(0.0));
    }

    @Test
    public void theNeutralDecisionsForAStopSkipABatteryThatIsAlreadyThere() {
        EnergyContext moving = EnergyContext.builder(T0, EnergyLevel.NORMAL)
                .participant(ParticipantState.of(BATTERY).withReportedState("-1500 W")).build();
        EnergyContext idle = EnergyContext.builder(T0, EnergyLevel.NORMAL)
                .participant(ParticipantState.of(BATTERY).withReportedState("0 W")).build();

        assertThat(algorithm.neutralDecisions(moving), hasSize(1));
        assertThat(algorithm.neutralDecisions(idle), is(empty()));
    }

    private static EnergyContext.Builder budgeted(double budget, double gridWatts, double batteryWatts, double soc) {
        return site(gridWatts, batteryWatts, soc).limits(org.openhab.core.energy.ElectricalLimits.ofWatts(budget));
    }

    private BatteryAlgorithm holding() {
        // a cheap hour with expensive ones ahead: the price plane holds the battery
        return priceAware();
    }

    @Test
    public void importNearTheBudgetIsShavedByTheBattery() {
        // 5 kW budget, 500 W margin: 4.8 kW of house load is 300 W over the line, and the battery sits at its reserve
        List<Decision> decisions = run(budgeted(5000, -4800, 0, 10));

        assertThat(setpoint(decisions.get(0)), is(-300.0));
        assertThat(decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(decisions.get(0).reason(), containsString("budget"));
    }

    @Test
    public void shavingOnlyAsksForWhatTheSelfConsumptionDoesNotAlreadyDischarge() {
        // self-consumption already discharges as much as the battery accepts, which is more than the 300 W needed
        List<Decision> decisions = run(budgeted(5000, -4800, 0, 50));

        assertThat(setpoint(decisions.get(0)), is(-4000.0));
        assertThat(decisions.get(0).reasonCode(), is(ReasonCodes.BATTERY_SELF_CONSUMPTION));
        assertThat("the fuse needs a part of it", decisions.get(0).kind(), is(DecisionKind.ELECTRICAL_LIMIT));
    }

    @Test
    public void whatTheBatteryDoesDoesNotMoveTheShavingLine() {
        // the same 4.8 kW of house load, whether the battery carries nothing, part of it or charges meanwhile
        assertThat(setpoint(holding().evaluate(budgeted(5000, -4800, 0, 99).build()).get(0)), is(-300.0));
        assertThat(setpoint(holding().evaluate(budgeted(5000, -3800, -1000, 99).build()).get(0)), is(-300.0));
        assertThat(setpoint(holding().evaluate(budgeted(5000, -5800, 1000, 99).build()).get(0)), is(-300.0));
    }

    @Test
    public void shavingLiftsAPriceHold() {
        List<Decision> decisions = holding().evaluate(budgeted(5000, -4800, 0, 99).build());

        assertThat(setpoint(decisions.get(0)), is(-300.0));
        assertThat(decisions.get(0).reason(), containsString("discharging"));
    }

    @Test
    public void shavingLiftsTheReserveButNotAnEmptyBattery() {
        assertThat(setpoint(run(budgeted(5000, -4800, 0, 10)).get(0)), is(-300.0));
        assertThat(setpoint(run(budgeted(5000, -4800, 0, 0)).get(0)), is(0.0));
    }

    @Test
    public void shavingStaysInsideWhatTheBatteryCanDeliver() {
        assertThat(setpoint(run(budgeted(1000, -9000, 0, 10)).get(0)), is(-4000.0));
    }

    @Test
    public void belowTheLineOrWithoutABudgetNothingIsShaved() {
        assertThat(run(budgeted(5000, -4400, 0, 10)).get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(setpoint(run(site(-9000, 0, 10)).get(0)), is(0.0));
    }

    @Test
    public void theMarginIsConfigurable() {
        settings = BatterySettings.fromProperties(Map.of("batteryShaveMargin", "0"));

        assertThat(run(budgeted(5000, -4800, 0, 10)).get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
    }

    @Test
    public void aBudgetBelowTheMarginDoesNotMakeTheBatteryFeedTheGrid() {
        // 500 W margin against a budget of 300 W or less: the battery covers the import and no more
        assertThat(setpoint(run(budgeted(300, -200, 0, 10)).get(0)), is(-200.0));
        assertThat(setpoint(run(budgeted(0, 0, -1000, 10)).get(0)), is(-1000.0));
        assertThat(setpoint(run(budgeted(300, 100, 0, 10)).get(0)), is(100.0));
    }

    @Test
    public void shavingLeavesABatteryAloneWhoseStateOfChargeCannotBeRead() {
        Decision decision = run(context(EnergyLevel.NORMAL).gridWatts(-4800).batteryWatts(0)
                .participant(ParticipantState.of(BATTERY).withMeasuredWatts(0))
                .limits(org.openhab.core.energy.ElectricalLimits.ofWatts(5000))).get(0);

        assertThat(setpoint(decision), is(0.0));
        assertThat("and nothing else may charge it", decision.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(decision.reason(), containsString("state of charge unknown"));
    }

    @Test
    public void aGridChargeStaysUnderTheImportBudget() {
        // 1 kW of house load under a 5 kW budget with a 500 W margin leaves 3.5 kW of the 5 kW the price plan asks for
        Decision decision = priceAware().evaluate(budgeted(5000, -1000, 0, 20).build()).get(0);

        assertThat(setpoint(decision), is(3500.0));
        // it raises the charge of a battery that stands still, so it is no more than the wish of the price plan
        assertThat(decision.kind(), is(DecisionKind.OPTIMIZATION));
        assertThat(decision.reason(), allOf(containsString("grid charging"), containsString("budget")));
        assertThat(decision.reasonCode(), is(ReasonCodes.BATTERY_GRID_CHARGE));
        assertThat(decision.reasonParams(), hasEntry("limitW", (Object) 5000.0));
        assertThat(decision.reasonParams(), not(hasKey("limitedBySoc")));
        // the same house load while the battery already charges
        assertThat(setpoint(priceAware().evaluate(budgeted(5000, -4000, 3000, 20).build()).get(0)), is(3500.0));
        // and while it charges with more than that
        Decision lowered = priceAware().evaluate(budgeted(5000, -5000, 4000, 20).build()).get(0);
        assertThat(setpoint(lowered), is(3500.0));
        assertThat(lowered.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
    }

    @Test
    public void aGridChargeThatFitsTheBudgetIsLeftAsPlanned() {
        Decision decision = priceAware().evaluate(budgeted(9000, -1000, 0, 20).build()).get(0);

        assertThat(setpoint(decision), is(5000.0));
        assertThat(decision.kind(), is(DecisionKind.OPTIMIZATION));
    }

    @Test
    public void anEmptyBatteryDoesNotChargeOnTopOfAnImportOverTheLine() {
        Decision decision = priceAware().evaluate(budgeted(5000, -4800, 0, 0).build()).get(0);

        assertThat(setpoint(decision), is(0.0));
        assertThat(decision.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
    }

    /** What a capacity tariff leaves for this moment. */
    private static ImportAllowance allowing(double watts) {
        return new ImportAllowance() {
            @Override
            public OptionalDouble allowedImportWatts(EnergyContext context) {
                return OptionalDouble.of(watts);
            }

            @Override
            public OptionalDouble plannedImportWatts() {
                return OptionalDouble.of(watts);
            }
        };
    }

    private static Decision under(double allowance, BatteryAlgorithm algorithm, EnergyContext.Builder site) {
        algorithm.setImportAllowance(allowing(allowance));
        return algorithm.evaluate(site.build()).get(0);
    }

    @Test
    public void theCapacityAllowanceDoesNotLiftTheReserve() {
        Decision decision = under(3000, new BatteryAlgorithm(settings), site(-4800, 0, 10));

        assertThat(setpoint(decision), is(0.0));
        assertThat(decision.reason(), containsString("reserve"));
    }

    @Test
    public void theCapacityAllowanceDoesNotDischargeABatteryWhoseStateOfChargeCannotBeRead() {
        Decision decision = under(3000, new BatteryAlgorithm(settings), context(EnergyLevel.NORMAL).gridWatts(-4800)
                .batteryWatts(0).participant(ParticipantState.of(BATTERY).withMeasuredWatts(0)));

        assertThat(setpoint(decision), is(0.0));
    }

    @Test
    public void theCapacityAllowanceLiftsAPriceHoldAndHasItsMarginAlready() {
        Decision decision = under(3000, holding(), site(-4800, 0, 50));

        assertThat(setpoint(decision), is(-1800.0));
        assertThat(decision.kind(), is(DecisionKind.LEVEL_GATE));
        assertThat(decision.reason(), containsString("capacity tariff"));
        assertThat(decision.reasonCode(), is(ReasonCodes.BATTERY_PEAK_SHAVE));
        assertThat(decision.reasonParams(), hasEntry("limitW", (Object) 3000.0));
    }

    @Test
    public void theFuseStillLiftsTheReserveUnderACapacityAllowance() {
        // the fuse line is 4500 W and the allowance 3000 W
        Decision atReserve = under(3000, new BatteryAlgorithm(settings), budgeted(5000, -4800, 0, 10));
        assertThat(setpoint(atReserve), is(-300.0));
        assertThat(atReserve.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        assertThat(atReserve.reasonParams(), hasEntry("limitW", (Object) 5000.0));

        Decision above = under(3000, holding(), budgeted(5000, -4800, 0, 50));
        assertThat(setpoint(above), is(-1800.0));
        assertThat("the fuse needs a part of it", above.kind(), is(DecisionKind.ELECTRICAL_LIMIT));
        OverrideAlgorithm overrides = new OverrideAlgorithm();
        overrides.override("battery", ControlAction.watts(-1000), Duration.ofHours(1), "");
        BatteryAlgorithm overridden = holding();
        overridden.setEnergyOverrides(overrides);
        assertThat("the override already does what the fuse needs",
                under(3000, overridden, budgeted(5000, -3800, -1000, 50)).kind(), is(DecisionKind.LEVEL_GATE));
    }

    @Test
    public void aGridChargeStaysUnderTheCapacityAllowance() {
        // 1 kW of house load leaves 2 kW of the 3 kW
        Decision raised = under(3000, priceAware(), budgeted(9000, -1000, 0, 20));
        assertThat(setpoint(raised), is(2000.0));
        assertThat(raised.kind(), is(DecisionKind.OPTIMIZATION));
        assertThat(raised.reasonParams(), hasEntry("limitW", (Object) 3000.0));

        Decision lowered = under(3000, priceAware(), budgeted(9000, -5000, 4000, 20));
        assertThat(setpoint(lowered), is(2000.0));
        assertThat(lowered.kind(), is(DecisionKind.LEVEL_GATE));

        // 4 kW of charge is more than the 3.5 kW the fuse leaves
        assertThat(under(3000, priceAware(), budgeted(5000, -5000, 4000, 20)).kind(),
                is(DecisionKind.ELECTRICAL_LIMIT));
    }

    @Test
    public void theHouseLoadKeepsTheMeteredConsumersTheEngineLeavesAlone() {
        EnergyContext context = context(EnergyLevel.NORMAL).uncontrolledWatts(40)
                .participant(ParticipantState.of(simple("security", 90, 0).withHandsOff()).withMeasuredWatts(700))
                .participant(ParticipantState.of(simple("boiler", 50, 2000)).withMeasuredWatts(2000))
                .participant(ParticipantState.of(simple("lights", 90, 0).withHandsOff())).build();

        assertThat(BatteryAlgorithm.houseLoadWatts(context), is(closeTo(740, 0.001)));
    }

    @Test
    public void theGridChargeDecisionCarriesThePricesItIsMadeOn() {
        Decision decision = priceAware().evaluate(site(-1000, 0, 20).build()).get(0);

        assertThat(decision.reasonCode(), is(ReasonCodes.BATTERY_GRID_CHARGE));
        assertThat(decision.reasonParams(), hasEntry("priceNow", (Object) 0.05));
        assertThat((Double) decision.reasonParams().get("priceCovered"), is(greaterThan(0.05)));
        assertThat(decision.reasonParams(), hasEntry("setpointW", (Object) 5000.0));
        assertThat(decision.reasonParams(), hasEntry("soc", (Object) 20.0));
    }

    @Test
    public void aSelfConsumptionDecisionCarriesTheReadings() {
        Decision decision = run(site(1800, 1000, 50)).get(0);

        assertThat(decision.reasonCode(), is(ReasonCodes.BATTERY_SELF_CONSUMPTION));
        assertThat(decision.reasonParams(), hasEntry("gridW", (Object) 1800.0));
        assertThat(decision.reasonParams(), hasEntry("batteryW", (Object) 1000.0));
        assertThat(decision.reasonParams(), hasEntry("setpointW", (Object) 2800.0));
    }

    @Test
    public void thePricePlanIsReportedAsWindows() {
        BatteryAlgorithm priced = priceAware();
        priced.evaluate(site(-1000, 0, 20).build());

        EnergyPlanDTO plan = new EnergyPlanDTO();
        priced.contribute(T0, T0.plus(Duration.ofHours(36)), plan);

        assertThat(plan.batteries, hasSize(1));
        EnergyPlanDTO.BatteryPlan battery = plan.batteries.get(0);
        assertThat(battery.participantId, is("battery"));
        assertThat(battery.note, is(nullValue()));
        assertThat(battery.capacityKWh, is(10.0));
        assertThat(battery.windows.get(0).mode, is("GRID_CHARGE"));
        assertThat(battery.windows.get(0).start, is(T0.toString()));
        assertThat(battery.windows.get(0).pricePaid, is(0.05));
        assertThat(battery.windows.get(0).priceCovered, is(greaterThan(0.05)));
        assertThat(battery.windows.get(0).targetSoc, is(greaterThan(20.0)));
    }

    @Test
    public void withoutPricesThePlanSaysWhy() {
        BatteryAlgorithm noPrices = new BatteryAlgorithm(
                BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware", "batteryCapacity", "10")));
        noPrices.setLearning(BatteryTestFixtures.flatHouseLoad(1000), ZoneOffset.UTC);
        noPrices.evaluate(site(-1000, 0, 20).build());

        EnergyPlanDTO plan = new EnergyPlanDTO();
        noPrices.contribute(T0, T0.plus(Duration.ofHours(36)), plan);

        assertThat(plan.batteries.get(0).windows, is(empty()));
        assertThat(plan.batteries.get(0).note, is("there are no prices to plan against"));
    }
}
