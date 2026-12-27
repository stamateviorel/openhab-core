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
package org.openhab.core.energy.level.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.engine.internal.EnergyConfigStatus;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.internal.ForecastRegistryImpl;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrection;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.objective.CarbonSeries;
import org.openhab.core.energy.objective.CarbonSeriesSource;
import org.openhab.core.energy.objective.internal.ObjectivePlane;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.energy.price.internal.EnergyPriceRegistryImpl;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * The loop closing: three data planes, one level plan, and nothing written anywhere.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyPlanCoordinatorTest {

    private static final ZoneId HELSINKI = ZoneId.of("Europe/Helsinki");
    private static final Instant MIDNIGHT = LocalDate.of(2023, 1, 11).atStartOfDay(HELSINKI).toInstant();

    /** A day whose value climbs every hour, so the cheapest and dearest hours are unambiguous and far apart. */
    private static double[] rising() {
        double[] day = new double[24];
        for (int hour = 0; hour < day.length; hour++) {
            day[hour] = 10 + hour;
        }
        return day;
    }

    /** The same day the other way up, which is what makes price and carbon disagree about every hour. */
    private static double[] falling() {
        double[] day = new double[24];
        for (int hour = 0; hour < day.length; hour++) {
            day[hour] = 400 - hour * 10;
        }
        return day;
    }

    @Test
    public void anInstalledPriceSourceBecomesALevelPlan() {
        Harness harness = new Harness();
        harness.withSpotPrices(10, 20, 30, 40);

        Optional<PlannedLevelSchedule> plan = harness.coordinator().derive();

        assertThat(plan.isPresent(), is(true));
        assertThat(plan.get().size(), is(4));
        // the level plane installed it, so the plan the engine would consult is the plan just derived
        assertThat(harness.levelPlane().getPlan().size(), is(4));
    }

    @Test
    public void aPlanWithNoPricesYetIsRetriedSoonRatherThanAtTheNextRefresh() throws InterruptedException {
        Harness harness = new Harness(Map.of("refreshInterval", "900"));
        harness.coordinator().setRetryDelay(Duration.ofMillis(50));
        assertThat(harness.coordinator().derive().isPresent(), is(false));

        harness.withSpotPrices(10, 20, 30, 40);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (harness.levelPlane().getPlan().size() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        assertThat(harness.levelPlane().getPlan().size(), is(4));
    }

    @Test
    public void noRetryWithoutARefreshInterval() throws InterruptedException {
        Harness harness = new Harness(Map.of("refreshInterval", "0"));
        harness.coordinator().setRetryDelay(Duration.ofMillis(20));
        harness.coordinator().derive();

        harness.withSpotPrices(10, 20, 30, 40);
        Thread.sleep(200);

        assertThat(harness.levelPlane().getPlan().size(), is(0));
    }

    @Test
    public void theDerivedPlanRanksTheCheapHoursBest() {
        Harness harness = new Harness();
        // a full day, because the shipped derivation cuts fixed-size bands and a four-slot series is entirely one band
        harness.withSpotPrices(rising());

        harness.coordinator().derive();
        PlannedLevelSchedule plan = harness.levelPlane().getPlan();

        // BLOCKED(0) < NORMAL(1) < ENCOURAGED(2) < OVERCAPACITY(3), so a cheap hour carries the higher level
        EnergyLevel cheapest = plan.levelAt(MIDNIGHT).orElseThrow();
        EnergyLevel dearest = plan.levelAt(MIDNIGHT.plus(Duration.ofHours(23))).orElseThrow();
        assertThat(cheapest.code(), is(greaterThan(dearest.code())));
    }

    @Test
    public void theObjectiveRankingIsKeptForPlacingLoads() {
        Harness harness = new Harness();
        assertThat(harness.coordinator().ranking().isEmpty(), is(true));
        harness.withSpotPrices(30, 10, 20);

        harness.coordinator().derive();

        SlotSeries ranking = harness.coordinator().ranking().orElseThrow();
        assertThat(ranking.size(), is(3));
        assertThat(ranking.rankedIndices().getFirst(), is(1));
    }

    @Test
    public void aSiteWithNoPriceSourceDerivesNothingAndSaysSo() {
        Harness harness = new Harness();

        Optional<PlannedLevelSchedule> plan = harness.coordinator().derive();

        assertThat(plan.isEmpty(), is(true));
        assertThat(harness.coordinator().getConditions(), hasItems(PlanDerivationCondition.NO_SERIES_TO_DERIVE_FROM,
                PlanDerivationCondition.PRICE_COMPOSITION_FAILED));
        assertThat(harness.levelPlane().getPlan().size(), is(0));
    }

    @Test
    public void anUnsetRefreshIntervalRefreshesEveryFifteenMinutes() {
        Harness harness = new Harness();
        harness.withSpotPrices(10, 20);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getRefreshInterval(), is(Duration.ofSeconds(900)));
        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED)));
    }

    @Test
    public void anExplicitZeroRefreshIntervalTurnsTheRefreshOffAndIsReported() {
        Harness harness = new Harness(Map.of("refreshInterval", "0"));
        harness.withSpotPrices(10, 20);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getRefreshInterval(), is(nullValue()));
        assertThat(harness.coordinator().getConditions(),
                hasItem(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED));
    }

    @Test
    public void anExplicitRefreshIntervalWinsOverTheDefault() {
        Harness harness = new Harness(Map.of("refreshInterval", "3600"));

        assertThat(harness.coordinator().getRefreshInterval(), is(Duration.ofHours(1)));
    }

    @Test
    public void aConfiguredRefreshIntervalIsNotReported() {
        Harness harness = new Harness(Map.of("refreshInterval", "900"));
        harness.withSpotPrices(10, 20);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED)));
    }

    @Test
    public void aSurplusForecastWithoutADemandForecastIsReportedAsProductionOnly() {
        Harness harness = new Harness(Map.of("surplusForecast", "true"));
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                hasItem(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY));
    }

    @Test
    public void anUnconfiguredSiteWithNoDemandForecastWithholdsTheSurplusForecast() {
        Harness harness = new Harness();
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(), hasItem(PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD));
        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY)));
    }

    @Test
    public void anUnconfiguredSiteWithADemandForecastUsesTheSurplusForecast() {
        Harness harness = new Harness();
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);
        harness.withHeatingDemand(Duration.ofHours(1), 1, 1, 1);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD)));
    }

    @Test
    public void askingForTheSurplusForecastExplicitlyStillGivesTheUpperBound() {
        Harness harness = new Harness(Map.of("surplusForecast", "true"));
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                hasItem(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY));
        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD)));
    }

    @Test
    public void switchingTheSurplusForecastOffReportsNothingAboutIt() {
        Harness harness = new Harness(Map.of("surplusForecast", "false"));
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD)));
        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY)));
    }

    @Test
    public void aMisalignedDemandForecastIsReportedRatherThanResampled() {
        Harness harness = new Harness(Map.of("surplusForecast", "true"));
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);
        harness.withHeatingDemand(Duration.ofMinutes(30), 1, 1, 1);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(), hasItem(PlanDerivationCondition.SURPLUS_FORECAST_UNALIGNED));
    }

    @Test
    public void theSurplusForecastIsTheCorrectedSolarForecast() {
        Harness harness = new Harness(Map.of("surplusForecast", "true"));
        harness.withSolarForecast(0, 2000, 4000);
        SolarForecastCorrection.State learned = new SolarForecastCorrection.State();
        learned.learned = 0.25;
        SolarForecastCorrector corrector = new SolarForecastCorrector(new SolarForecastCorrection(learned));
        corrector.setSources(Optional::empty, () -> HELSINKI);

        harness.coordinator().setSolarForecastCorrector(corrector);
        SlotSeries surplus = harness.coordinator().surplusForecast(EnumSet.noneOf(PlanDerivationCondition.class))
                .orElseThrow();

        assertThat(surplus.valueAt(2), is(closeTo(1000, 0.01)));
    }

    @Test
    public void anAlignedDemandForecastIsNettedOff() {
        Harness harness = new Harness(Map.of("surplusForecast", "true"));
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);
        harness.withHeatingDemand(Duration.ofHours(1), 1, 1, 1);

        harness.coordinator().derive();

        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY)));
        assertThat(harness.coordinator().getConditions(),
                not(hasItem(PlanDerivationCondition.SURPLUS_FORECAST_UNALIGNED)));
    }

    @Test
    public void theSelectedObjectiveReachesTheDerivedPlan() {
        // prices rise through the day; carbon intensity falls, so the two disagree about which hour is best
        Harness priceLevels = new Harness(Map.of());
        priceLevels.withSpotPrices(rising());
        priceLevels.withCarbon(falling());
        priceLevels.coordinator().derive();
        EnergyLevel firstHourOnPrice = priceLevels.levelPlane().getPlan().levelAt(MIDNIGHT).orElseThrow();

        Harness objectiveLevels = new Harness(Map.of(), Map.of("objective", "carbon", "levelInput", "objective"));
        objectiveLevels.withSpotPrices(rising());
        objectiveLevels.withCarbon(falling());
        objectiveLevels.coordinator().derive();
        EnergyLevel firstHourOnCarbon = objectiveLevels.levelPlane().getPlan().levelAt(MIDNIGHT).orElseThrow();

        // the cheapest hour is the dirtiest, so switching the objective moves the first hour from best to worst
        assertThat(firstHourOnPrice.code(), is(greaterThan(firstHourOnCarbon.code())));
    }

    @Test
    public void aThrowingSourceDoesNotStopTheCoordinator() {
        Harness harness = new Harness();
        harness.withThrowingSpotSource();

        Optional<PlannedLevelSchedule> plan = harness.coordinator().derive();

        assertThat(plan.isEmpty(), is(true));
        // and it still answers afterwards
        assertThat(harness.coordinator().getConditions(), is(notNullValue()));
    }

    @Test
    public void aWithheldSurplusForecastIsANoteNotAWarning() {
        EnergyConfigStatus status = new EnergyConfigStatus();
        Harness harness = new Harness(Map.of(), Map.of(), status);
        harness.withSpotPrices(10, 20, 30);
        harness.withSolarForecast(0, 2000, 4000);

        harness.coordinator().derive();

        ConfigStatusMessage withheld = status.getConfigStatus().stream()
                .filter(m -> PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD.name().equals(m.parameterName))
                .findFirst().orElseThrow();
        assertThat(withheld.type, is(ConfigStatusMessage.Type.INFORMATION));
        assertThat(withheld.toString(), containsString(EnergyConfigStatus.KEY_PLAN_NOTE));
    }

    @Test
    public void whatTheCoordinatorConcludesReachesTheReportAsASentence() throws Exception {
        EnergyConfigStatus status = new EnergyConfigStatus();
        Harness harness = new Harness(Map.of("refreshInterval", "0"), Map.of(), status);
        harness.withSpotPrices(10, 20);

        harness.coordinator().derive();

        List<ConfigStatusMessage> reported = List.copyOf(status.getConfigStatus());
        assertThat(reported, hasSize(1));
        ConfigStatusMessage message = reported.getFirst();
        assertThat(message.type, is(ConfigStatusMessage.Type.WARNING));
        assertThat(message.parameterName, is(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED.name()));
        assertThat("the message has to be keyed on something the translations bundle carries", message.toString(),
                containsString(EnergyConfigStatus.KEY_PLAN_CONDITION));

        String description = describedBy(message);
        assertThat("the description must not be the constant's own name a second time", description,
                is(not(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED.name())));
        assertThat(description, containsString("refresh interval"));

        Properties translations = new Properties();
        try (var reader = Files.newBufferedReader(
                Path.of("src", "main", "resources", "OH-INF", "i18n", "energy.properties"), StandardCharsets.UTF_8)) {
            translations.load(reader);
        }
        assertThat("without this key the whole message renders as nothing", translations,
                hasKey("config-status.warning." + EnergyConfigStatus.KEY_PLAN_CONDITION));
    }

    @Test
    public void aPlanConditionThatStopsApplyingDisappears() {
        EnergyConfigStatus status = new EnergyConfigStatus();
        Harness harness = new Harness(Map.of("refreshInterval", "900"), Map.of(), status);

        harness.coordinator().derive();
        assertThat("nothing is installed yet, so the plan cannot be derived", status.getConfigStatus().toString(),
                containsString(PlanDerivationCondition.NO_SERIES_TO_DERIVE_FROM.name()));

        harness.withSpotPrices(10, 20);
        harness.coordinator().derive();

        assertThat(status.getConfigStatus(), is(empty()));
    }

    /**
     * Reads the second argument of a status message - its description - out of the only rendering the framework offers
     * a test.
     */
    private static String describedBy(ConfigStatusMessage message) {
        String rendered = message.toString();
        String arguments = rendered.substring(rendered.indexOf("arguments=[") + "arguments=[".length(),
                rendered.indexOf("], message="));
        return arguments.substring(arguments.indexOf(", ") + 2);
    }

    /** A small assembly of the real components, so that every assertion above runs against production code paths. */
    private static final class Harness {

        private final EnergyPriceRegistryImpl prices;
        private final ForecastRegistryImpl forecasts;
        private final ObjectivePlane objectives;
        private final EnergyLevelPlane levels;
        private final EnergyPlanCoordinator coordinator;

        private Harness() {
            this(Map.of());
        }

        private Harness(Map<String, Object> planConfig) {
            this(planConfig, Map.of());
        }

        private Harness(Map<String, Object> planConfig, Map<String, Object> objectiveConfig) {
            this(planConfig, objectiveConfig, null);
        }

        private Harness(Map<String, Object> planConfig, Map<String, Object> objectiveConfig,
                @Nullable EnergyConfigStatus configStatus) {
            prices = new EnergyPriceRegistryImpl(Map.of("components", "spot"));
            forecasts = new ForecastRegistryImpl(Map.of());
            objectives = new ObjectivePlane(objectiveConfig);
            objectives.registerObjective(new org.openhab.core.energy.objective.internal.CostObjective());
            objectives.registerObjective(new org.openhab.core.energy.objective.internal.CarbonObjective());
            levels = new EnergyLevelPlane(Map.of());
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
            coordinator = new EnergyPlanCoordinator(prices, forecasts, objectives, levels, configStatus, scheduler,
                    planConfig);
        }

        private EnergyPlanCoordinator coordinator() {
            return coordinator;
        }

        private EnergyLevelPlane levelPlane() {
            return levels;
        }

        private void withSpotPrices(double... values) {
            EnergyPriceSeries series = EnergyPriceSeries.of(MIDNIGHT, Duration.ofHours(1),
                    EnergyPriceUnits.currency("EUR"), EnergyPriceUnits.defaultEnergyUnit(), HELSINKI,
                    PriceDirection.CONSUMPTION, values);
            prices.addSource(priceSource("spot", series));
        }

        private void withThrowingSpotSource() {
            prices.addSource(new EnergyPriceSource() {
                @Override
                public String getSourceId() {
                    return "broken";
                }

                @Override
                public PriceRole getRole() {
                    return PriceRole.SPOT;
                }

                @Override
                public Optional<EnergyPriceSeries> getSeries() {
                    throw new IllegalStateException("this contribution is broken");
                }
            });
        }

        private void withSolarForecast(double... watts) {
            forecasts.addForecastSeriesSource(forecastSource(ForecastRole.SOLAR_PRODUCTION, Units.WATT,
                    SlotSeries.uniform(MIDNIGHT, Duration.ofHours(1), watts)));
        }

        private void withHeatingDemand(Duration width, double... kilowattHours) {
            forecasts.addForecastSeriesSource(forecastSource(ForecastRole.HEATING_DEMAND, Units.KILOWATT_HOUR,
                    SlotSeries.uniform(MIDNIGHT, width, kilowattHours)));
        }

        private void withCarbon(double... gramsPerKilowattHour) {
            CarbonSeries series = CarbonSeries.intensity("grid", MIDNIGHT,
                    SlotSeries.uniform(MIDNIGHT, Duration.ofHours(1), gramsPerKilowattHour));
            objectives.addCarbonSource(new CarbonSeriesSource() {
                @Override
                public String getSourceId() {
                    return "grid";
                }

                @Override
                public Optional<CarbonSeries> getSeries() {
                    return Optional.of(series);
                }
            });
        }

        private static EnergyPriceSource priceSource(String id, EnergyPriceSeries series) {
            return new EnergyPriceSource() {
                @Override
                public String getSourceId() {
                    return id;
                }

                @Override
                public PriceRole getRole() {
                    return PriceRole.SPOT;
                }

                @Override
                public Optional<EnergyPriceSeries> getSeries() {
                    return Optional.of(series);
                }
            };
        }

        private static ForecastSeriesSource forecastSource(ForecastRole role, javax.measure.Unit<?> unit,
                SlotSeries values) {
            ForecastSeries series = ForecastSeries.of(role, role.id(), unit, Instant.now(), values);
            return new ForecastSeriesSource() {
                @Override
                public String getSourceId() {
                    return role.id();
                }

                @Override
                public ForecastRole getRole() {
                    return role;
                }

                @Override
                public Optional<ForecastSeries> getSeries() {
                    return Optional.of(series);
                }
            };
        }
    }
}
