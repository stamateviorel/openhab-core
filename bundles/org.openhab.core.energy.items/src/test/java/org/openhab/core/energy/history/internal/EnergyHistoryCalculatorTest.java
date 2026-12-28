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
package org.openhab.core.energy.history.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.internal.ForecastRegistryImpl;
import org.openhab.core.energy.history.dto.EnergyHistoryBucketDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * Test class for {@link EnergyHistoryCalculator}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyHistoryCalculatorTest {

    private static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");
    private static final Instant NOW = Instant.parse("2030-01-01T00:00:00Z");
    private static final Instant NOON = Instant.parse("2026-12-04T11:00:00Z");

    private final Map<String, List<PowerSample>> samples = new HashMap<>();
    private final Map<String, List<EnergySample>> meters = new HashMap<>();
    private @Nullable EnergyPriceRegistry prices;
    private @Nullable ForecastRegistry forecasts;
    private @Nullable StoredForecast storedForecast;

    private void feed(String item, String time, @Nullable Double watts) {
        List<PowerSample> list = samples.getOrDefault(item, new ArrayList<>());
        list.add(new PowerSample(Instant.parse(time), watts));
        samples.put(item, list);
    }

    private void feedMeter(String item, String time, @Nullable Double kilowattHours) {
        List<EnergySample> list = meters.getOrDefault(item, new ArrayList<>());
        list.add(new EnergySample(Instant.parse(time), kilowattHours));
        meters.put(item, list);
    }

    private EnergyHistoryCalculator calculator() {
        PowerHistory history = new PowerHistory() {
            @Override
            public List<PowerSample> read(String itemName, Instant from, Instant to) {
                return samples.getOrDefault(itemName, List.of());
            }

            @Override
            public List<EnergySample> readEnergy(String itemName, Instant from, Instant to) {
                return meters.getOrDefault(itemName, List.of());
            }
        };
        return new EnergyHistoryCalculator(BRUSSELS, history, prices, forecasts, storedForecast);
    }

    private EnergyHistoryDTO compute(HistoryInterval interval, String from, String to,
            EnergyParticipant... participants) {
        return calculator().compute(List.of(participants), Instant.parse(from), Instant.parse(to), interval, NOW);
    }

    private static EnergyProvider grid() {
        return EnergyProvider.of("grid", "Grid", ProviderRole.GRID);
    }

    private static EnergyProvider pv() {
        return EnergyProvider.of("pv", "Pv", ProviderRole.PV);
    }

    private static EnergyProvider battery() {
        return EnergyProvider.of("bat", "Bat", ProviderRole.BATTERY);
    }

    @Test
    public void aValueHoldsUntilTheNextOne() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);
        feed("Grid", "2026-12-04T10:30:00Z", -3000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.buckets, hasSize(1));
        assertThat(dto.buckets.get(0).gridImport, is(2.0));
        assertThat(dto.buckets.get(0).gridExport, is(0.0));
        assertThat(dto.totals.gridImport, is(2.0));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void theLastValueBeforeTheRangeIsTheStartingState() {
        feed("Pv", "2026-12-04T09:50:00Z", 6000.0);
        feed("Pv", "2026-12-04T10:30:00Z", 0.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat(dto.totals.solar, is(3.0));
    }

    @Test
    public void aValueHoldsForAsLongAsItDoesNotChange() {
        feed("Pv", "2026-12-03T20:00:00Z", 0.0);
        feed("Pv", "2026-12-04T07:00:00Z", 6000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T00:00:00Z", "2026-12-04T08:00:00Z", pv());

        assertThat(dto.buckets, hasSize(8));
        assertThat(dto.buckets.get(0).solar, is(0.0));
        assertThat(dto.buckets.get(6).solar, is(0.0));
        assertThat(dto.buckets.get(7).solar, is(6.0));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void onlyTheTimeBeforeTheFirstValueIsUnknown() {
        feed("Pv", "2026-12-04T10:30:00Z", 2000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat(dto.totals.solar, is(1.0));
        assertThat(dto.warnings, org.hamcrest.Matchers
                .contains("Pv: 1 span(s) without a known value, the first from 2026-12-04T10:00:00Z"));
    }

    @Test
    public void anItemWithoutValuesHasNoFigureAndAWarning() {
        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv());

        assertThat(dto.buckets.get(0).gridImport, is(nullValue()));
        assertThat(dto.buckets.get(0).home, is(nullValue()));
        assertThat(dto.totals.selfSufficiency, is(nullValue()));
        assertThat(dto.warnings,
                contains("Grid: no persisted values in the range", "Pv: no persisted values in the range"));
    }

    @Test
    public void anUndefinedStateIsUnknownUntilTheNextValue() {
        feed("Pv", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv", "2026-12-04T10:20:00Z", null);
        feed("Pv", "2026-12-04T10:40:00Z", 1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat(dto.totals.solar, is(closeTo(1.0 / 3 + 1.0 / 3, 0.0001)));
        assertThat(dto.warnings, hasSize(1));
    }

    @Test
    public void whatAGeneratorDeliveredIsProductionAndPartOfTheHome() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);
        feed("Genset", "2026-12-04T10:00:00Z", 2000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                EnergyProvider.of("genset", "Genset", ProviderRole.GENERATOR));

        EnergyHistoryBucketDTO bucket = dto.buckets.get(0);
        assertThat(bucket.production, is(2.0));
        assertThat(bucket.solar, is(nullValue()));
        assertThat(bucket.home, is(3.0));
        assertThat(dto.totals.production, is(2.0));
    }

    @Test
    public void undeclaredSourcesHaveNoFigure() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        EnergyHistoryBucketDTO bucket = dto.buckets.get(0);
        assertThat(bucket.solar, is(nullValue()));
        assertThat(bucket.batteryCharge, is(nullValue()));
        assertThat(bucket.batteryDischarge, is(nullValue()));
        assertThat(bucket.production, is(nullValue()));
        assertThat(bucket.home, is(1.0));
        assertThat(dto.solarForecast, is(nullValue()));
    }

    @Test
    public void signsSplitIntoImportExportChargeAndDischarge() {
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Grid", "2026-12-04T10:30:00Z", -2000.0);
        feed("Bat", "2026-12-04T10:00:00Z", -500.0);
        feed("Bat", "2026-12-04T10:30:00Z", 1500.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                battery());

        EnergyHistoryBucketDTO bucket = dto.buckets.get(0);
        assertThat(bucket.gridExport, is(0.5));
        assertThat(bucket.gridImport, is(1.0));
        assertThat(bucket.batteryDischarge, is(0.25));
        assertThat(bucket.batteryCharge, is(0.75));
    }

    @Test
    public void anInvertedProviderCountsTheOtherWayRound() {
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                grid().inverted());

        assertThat(dto.totals.gridImport, is(1.0));
        assertThat(dto.totals.gridExport, is(0.0));
    }

    @Test
    public void homeIsWhatTheOtherSourcesLeave() {
        feed("Pv", "2026-12-04T10:00:00Z", 4000.0);
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Bat", "2026-12-04T10:00:00Z", 500.0);
        feed("Pv", "2026-12-04T10:30:00Z", 0.0);
        feed("Grid", "2026-12-04T10:30:00Z", -1000.0);
        feed("Bat", "2026-12-04T10:30:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv(), battery());

        EnergyHistoryBucketDTO b = dto.buckets.get(0);
        assertThat(b.home, is(1.25 + 1.0));
        assertThat(b.home,
                is(closeTo(b.solar - b.gridExport + b.gridImport - b.batteryCharge + b.batteryDischarge, 0.0002)));
    }

    @Test
    public void homeIsUnknownWhereASourceHasNoValueYet() {
        feed("Pv", "2026-12-04T11:30:00Z", 1000.0);
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid(),
                pv());

        assertThat(dto.buckets.get(0).gridImport, is(1.0));
        assertThat(dto.buckets.get(0).solar, is(nullValue()));
        assertThat(dto.buckets.get(0).home, is(nullValue()));
        assertThat(dto.buckets.get(1).home, is(1.5));
    }

    @Test
    public void providersOfARoleAddUp() {
        feed("Pv", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv2", "2026-12-04T10:00:00Z", 2000.0);
        feed("Grid", "2026-12-04T10:00:00Z", 500.0);
        feed("Grid2", "2026-12-04T10:00:00Z", -2000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv(),
                EnergyProvider.of("pv2", "Pv2", ProviderRole.PV), grid(),
                EnergyProvider.of("grid2", "Grid2", ProviderRole.GRID));

        assertThat(dto.totals.solar, is(3.0));
        assertThat(dto.totals.gridImport, is(1.5));
        assertThat(dto.totals.gridExport, is(0.0));
    }

    @Test
    public void theDayOfTheClockChangeToSummerTimeHas23Hours() {
        feed("Grid", "2026-03-28T23:00:00Z", -1000.0);

        EnergyHistoryDTO days = compute(HistoryInterval.DAY, "2026-03-28T23:00:00Z", "2026-03-29T22:00:00Z", grid());
        EnergyHistoryDTO hours = compute(HistoryInterval.HOUR, "2026-03-28T23:00:00Z", "2026-03-29T22:00:00Z", grid());

        assertThat(days.buckets, hasSize(1));
        assertThat(days.buckets.get(0).start, is("2026-03-29T00:00:00+01:00"));
        assertThat(days.buckets.get(0).end, is("2026-03-30T00:00:00+02:00"));
        assertThat(days.buckets.get(0).gridImport, is(23.0));
        assertThat(hours.buckets, hasSize(23));
    }

    @Test
    public void theDayOfTheClockChangeToWinterTimeHas25Hours() {
        feed("Grid", "2026-10-24T22:00:00Z", -1000.0);

        EnergyHistoryDTO days = compute(HistoryInterval.DAY, "2026-10-24T22:00:00Z", "2026-10-25T23:00:00Z", grid());
        EnergyHistoryDTO hours = compute(HistoryInterval.HOUR, "2026-10-24T22:00:00Z", "2026-10-25T23:00:00Z", grid());

        assertThat(days.buckets, hasSize(1));
        assertThat(days.buckets.get(0).gridImport, is(25.0));
        assertThat(hours.buckets, hasSize(25));
        assertThat(hours.buckets.get(2).start, is("2026-10-25T02:00:00+02:00"));
        assertThat(hours.buckets.get(3).start, is("2026-10-25T02:00:00+01:00"));
    }

    @Test
    public void monthsAreLocalCalendarMonthsAndTheFirstOneIsPartial() {
        feed("Grid", "2026-01-14T23:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.MONTH, "2026-01-14T23:00:00Z", "2026-03-10T00:00:00Z", grid());

        assertThat(dto.interval, is("month"));
        assertThat(dto.buckets, hasSize(3));
        assertThat(dto.buckets.get(0).start, is("2026-01-01T00:00:00+01:00"));
        assertThat(dto.buckets.get(0).gridImport, is(17 * 24.0));
        assertThat(dto.buckets.get(1).gridImport, is(28 * 24.0));
        assertThat(dto.buckets.get(2).start, is("2026-03-01T00:00:00+01:00"));
        assertThat(dto.totals.gridImport, is(17 * 24.0 + 28 * 24.0 + 217.0));
        assertThat(dto.buckets.get(2).gridImport, is(217.0));
    }

    @Test
    public void nothingAfterNowIsIntegrated() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);

        EnergyHistoryDTO dto = calculator().compute(List.of(grid()), Instant.parse("2026-12-04T10:00:00Z"),
                Instant.parse("2026-12-04T12:00:00Z"), HistoryInterval.HOUR, Instant.parse("2026-12-04T10:30:00Z"));

        assertThat(dto.buckets, hasSize(2));
        assertThat(dto.buckets.get(0).gridImport, is(0.5));
        assertThat(dto.buckets.get(1).gridImport, is(nullValue()));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void importIsPricedAtThePriceOfEachSlotAndExportAtTheFeedInPrice() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", -2000.0);
        feed("Grid", "2026-12-04T11:30:00Z", 4000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        Instant first = Instant.parse("2026-12-04T10:00:00Z");
        when(registry.effectiveConsumptionPrice())
                .thenReturn(EnergyPriceSeries.of(first, Duration.ofHours(1), EnergyPriceUnits.currency("EUR"),
                        Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.20, 0.40));
        when(registry.feedInPrice()).thenReturn(Optional.of(EnergyPriceSeries.of(first, Duration.ofHours(1),
                EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.FEED_IN, 0.05, 0.10)));
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid());

        assertThat(dto.buckets.get(0).cost, is(0.4));
        assertThat(dto.buckets.get(1).cost, is(0.4));
        assertThat(dto.buckets.get(1).compensation, is(0.2));
        assertThat(dto.totals.cost, is(0.8));
        assertThat(dto.totals.compensation, is(0.2));
        assertThat(dto.totals.currency, is("EUR"));
    }

    @Test
    public void flatPricesThatReachBackPriceTheWholeRange() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", -2000.0);
        feed("Grid", "2026-12-04T11:30:00Z", 4000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        Instant from = Instant.parse("2026-12-04T10:00:00Z").minus(Duration.ofDays(400));
        Duration width = Duration.ofDays(450);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(from, width,
                EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.30));
        when(registry.feedInPrice()).thenReturn(Optional.of(EnergyPriceSeries.of(from, width,
                EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.FEED_IN, 0.05)));
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid());

        assertThat(dto.totals.cost, is(0.9));
        assertThat(dto.totals.compensation, is(0.1));
        assertThat(dto.totals.currency, is("EUR"));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void aFeedInPriceCompensatesExportEvenWhenNoImportPriceIsConfigured() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", 4000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice())
                .thenThrow(new PriceCompositionException(PricePlaneCondition.COMPOSITION_UNCONFIGURED, "unconfigured"));
        when(registry.feedInPrice()).thenReturn(Optional.of(EnergyPriceSeries.of(Instant.parse("2026-12-04T10:00:00Z"),
                Duration.ofHours(1), EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR, BRUSSELS,
                PriceDirection.FEED_IN, 0.05)));
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.totals.compensation, is(0.2));
        assertThat(dto.totals.cost, is(nullValue()));
        assertThat(dto.totals.currency, is("EUR"));
    }

    @Test
    public void importOutsideThePriceSeriesIsNotPriced() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(
                Instant.parse("2026-12-04T10:30:00Z"), Duration.ofHours(1), EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.30));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.totals.cost, is(0.15));
        assertThat(dto.totals.compensation, is(nullValue()));
        assertThat(dto.totals.gridImport, is(1.0));
        assertThat(dto.totals.unpricedImport, is(0.5));
        assertThat(dto.buckets.get(0).unpricedImport, is(0.5));
        assertThat(dto.totals.unpricedExport, is(nullValue()));
        assertThat(dto.warnings, hasItem("0.50 kWh bought before prices were available has no cost"));
    }

    @Test
    public void aCounterPartlyOutsideThePriceSeriesReportsThatShareAsUnpriced() throws PriceCompositionException {
        feedMeter("GridIn", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("GridIn", "2026-12-04T10:30:00Z", 102.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(
                Instant.parse("2026-12-04T10:15:00Z"), Duration.ofHours(1), EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.40));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                EnergyProvider.of("grid", "Grid", ProviderRole.GRID).withMeters("GridIn", null));

        assertThat(dto.totals.gridImport, is(2.0));
        assertThat(dto.totals.cost, is(0.6));
        assertThat(dto.totals.unpricedImport, is(0.5));
    }

    @Test
    public void everythingPricedLeavesNoUnpricedEnergy() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(
                Instant.parse("2026-12-04T09:00:00Z"), Duration.ofHours(4), EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.30));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.totals.unpricedImport, is(nullValue()));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void withoutPricesThereIsNoCost() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.totals.cost, is(nullValue()));
        assertThat(dto.totals.compensation, is(nullValue()));
        assertThat(dto.totals.currency, is(nullValue()));
    }

    @Test
    public void selfSufficiencyAndSelfConsumptionAreSharesOfHomeAndSolar() {
        feed("Pv", "2026-12-04T10:00:00Z", 4000.0);
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv", "2026-12-04T10:30:00Z", 0.0);
        feed("Grid", "2026-12-04T10:30:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv());

        assertThat(dto.totals.home, is(1.5 + 0.5));
        assertThat(dto.totals.selfSufficiency, is(0.75));
        assertThat(dto.totals.selfConsumption, is(0.75));
    }

    @Test
    public void withoutSolarThereIsNoSelfConsumptionAndNothingIsSelfSupplied() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.totals.selfSufficiency, is(0.0));
        assertThat(dto.totals.selfConsumption, is(nullValue()));
    }

    @Test
    public void withoutImportTheHomeIsFullySelfSupplied() {
        feed("Pv", "2026-12-04T10:00:00Z", 3000.0);
        feed("Grid", "2026-12-04T10:00:00Z", 2000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv());

        assertThat(dto.totals.selfSufficiency, is(1.0));
        assertThat(dto.totals.selfConsumption, is(closeTo(1.0 / 3, 0.0001)));
    }

    @Test
    public void noSolarAndNoHomeLeaveTheSharesOut() {
        feed("Pv", "2026-12-04T10:00:00Z", 0.0);
        feed("Grid", "2026-12-04T10:00:00Z", 0.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv());

        assertThat(dto.totals.selfSufficiency, is(nullValue()));
        assertThat(dto.totals.selfConsumption, is(nullValue()));
    }

    @Test
    public void consumersWithAMeasurementItemGetTheirOwnFigures() {
        feed("Car_Power", "2026-12-04T10:00:00Z", 7000.0);
        EnergyConsumer car = EnergyConsumer.of("car", "Car_Switch", SimpleProfile.plain(), 5)
                .withMeasurement("Car_Power");
        EnergyConsumer heater = EnergyConsumer.of("heater", "Heater_Switch", SimpleProfile.plain(), 5);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", car,
                heater);

        assertThat(dto.buckets.get(0).consumers, is(Map.of("car", 7.0)));
        assertThat(dto.totals.consumers, is(Map.of("car", 7.0)));
        assertThat(dto.consumers, hasSize(1));
        assertThat(dto.consumers.get(0).id, is("car"));
        assertThat(dto.consumers.get(0).itemName, is("Car_Power"));
        assertThat(dto.consumers.get(0).label, is("Car_Switch"));
        assertThat(dto.consumers.get(0).equipmentName, is(nullValue()));
    }

    @Test
    public void aMeterGivesWhatTheCounterGainedInsteadOfTheIntegratedPower() {
        feedMeter("GridIn", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("GridIn", "2026-12-04T10:30:00Z", 101.5);
        feedMeter("GridIn", "2026-12-04T10:50:00Z", 102.0);
        feedMeter("GridOut", "2026-12-04T08:00:00Z", 50.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                EnergyProvider.of("grid", "Grid", ProviderRole.GRID).withMeters("GridIn", "GridOut"));

        assertThat(dto.buckets.get(0).gridImport, is(2.0));
        assertThat(dto.buckets.get(0).gridExport, is(0.0));
        assertThat(dto.buckets.get(0).home, is(2.0));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void everyBucketGetsTheGainBetweenItsOwnEdges() {
        feedMeter("PvTotal", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("PvTotal", "2026-12-04T10:30:00Z", 101.0);
        feedMeter("PvTotal", "2026-12-04T11:30:00Z", 103.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z",
                pv().withMeters("PvTotal", null));

        assertThat(dto.buckets.get(0).solar, is(1.0));
        assertThat(dto.buckets.get(1).solar, is(2.0));
        assertThat(dto.totals.solar, is(3.0));
    }

    @Test
    public void aCounterThatWasResetCountsOnlyWhatItGainedSince() {
        feedMeter("PvTotal", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("PvTotal", "2026-12-04T10:20:00Z", 100.5);
        feedMeter("PvTotal", "2026-12-04T10:40:00Z", 2.0);
        feedMeter("PvTotal", "2026-12-04T10:50:00Z", 3.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                pv().withMeters("PvTotal", null));

        assertThat(dto.totals.solar, is(3.5));
    }

    @Test
    public void aCounterWithoutAValueBeforeTheRangeCountsFromItsFirstReading() {
        feedMeter("PvTotal", "2026-12-04T10:20:00Z", 5.0);
        feedMeter("PvTotal", "2026-12-04T10:40:00Z", 6.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z",
                pv().withMeters("PvTotal", null));

        assertThat(dto.buckets.get(0).solar, is(1.0));
        assertThat(dto.buckets.get(1).solar, is(0.0));
        assertThat(dto.warnings, hasSize(1));
        assertThat(dto.warnings.get(0),
                org.hamcrest.Matchers.startsWith("PvTotal: no persisted value before the first reading"));
    }

    @Test
    public void aCounterWithoutValuesHasNoFigureAndAWarning() {
        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                pv().withMeters("PvTotal", null));

        assertThat(dto.buckets.get(0).solar, is(nullValue()));
        assertThat(dto.warnings, org.hamcrest.Matchers.contains("PvTotal: no persisted values in the range"));
    }

    @Test
    public void aMeteredQuantityAndAPowerQuantityMix() {
        feed("Grid", "2026-12-04T10:00:00Z", -1000.0);
        feedMeter("PvTotal", "2026-12-04T09:00:00Z", 10.0);
        feedMeter("PvTotal", "2026-12-04T10:30:00Z", 12.5);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv().withMeters("PvTotal", null));

        assertThat(dto.buckets.get(0).gridImport, is(1.0));
        assertThat(dto.buckets.get(0).solar, is(2.5));
        assertThat(dto.buckets.get(0).home, is(3.5));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void aMeterAndAPowerItemOfTheSameRoleAddUp() {
        feed("Pv", "2026-12-04T10:00:00Z", 1000.0);
        feedMeter("Pv2Total", "2026-12-04T09:00:00Z", 10.0);
        feedMeter("Pv2Total", "2026-12-04T10:30:00Z", 11.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv(),
                EnergyProvider.of("pv2", "Pv2", ProviderRole.PV).withMeters("Pv2Total", null));

        assertThat(dto.totals.solar, is(2.0));
    }

    @Test
    public void aConsumerMeterGivesTheConsumerItsFigures() {
        feedMeter("Dish_Total", "2026-12-04T09:00:00Z", 40.0);
        feedMeter("Dish_Total", "2026-12-04T10:40:00Z", 41.2);
        EnergyConsumer dishwasher = EnergyConsumer.of("dish", "Dish_Switch", SimpleProfile.plain(), 5)
                .withMeter("Dish_Total");

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                dishwasher);

        assertThat(dto.totals.consumers, is(Map.of("dish", 1.2)));
        assertThat(dto.consumers.get(0).itemName, is("Dish_Total"));
    }

    @Test
    public void meteredImportIsPricedAtTheMeanPriceOfItsBucket() throws PriceCompositionException {
        feedMeter("GridIn", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("GridIn", "2026-12-04T10:30:00Z", 102.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(
                Instant.parse("2026-12-04T10:00:00Z"), Duration.ofMinutes(30), EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, 0.20, 0.40));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                EnergyProvider.of("grid", "Grid", ProviderRole.GRID).withMeters("GridIn", null));

        assertThat(dto.totals.cost, is(0.6));
        assertThat(dto.totals.unpricedImport, is(nullValue()));
    }

    @Test
    public void theSolarForecastIsListedForTheRange() {
        ForecastRegistry registry = mock(ForecastRegistry.class);
        when(registry.getSeries(ForecastRole.SOLAR_PRODUCTION))
                .thenReturn(Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "met", Units.WATT, NOON,
                        SlotSeries.hourly(Instant.parse("2026-12-04T09:00:00Z"), 1000, 2000, 3000))));
        forecasts = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.solarForecast, hasSize(1));
        assertThat(dto.solarForecast.get(0).start, is("2026-12-04T10:00:00Z"));
        assertThat(dto.solarForecast.get(0).kWh, is(2.0));
    }

    @Test
    public void aForecastThatHasEndedIsStillListedForItsOwnHours() {
        ForecastSeries ended = watts("2026-12-04T09:00:00Z", 1000, 2000, 3000);
        ForecastRegistryImpl registry = ForecastRegistryImpl
                .withClock(Clock.fixed(Instant.parse("2026-12-04T18:00:00Z"), ZoneOffset.UTC), Map.of());
        registry.addForecastSeriesSource(new ForecastSeriesSource() {
            @Override
            public String getSourceId() {
                return ended.sourceId();
            }

            @Override
            public ForecastRole getRole() {
                return ForecastRole.SOLAR_PRODUCTION;
            }

            @Override
            public Optional<ForecastSeries> getSeries() {
                return Optional.of(ended);
            }
        });
        forecasts = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.solarForecast, hasSize(1));
        assertThat(dto.solarForecast.get(0).kWh, is(2.0));
    }

    @Test
    public void aForecastOutsideTheRangeIsOmitted() {
        ForecastRegistry registry = mock(ForecastRegistry.class);
        when(registry.getSeries(ForecastRole.SOLAR_PRODUCTION))
                .thenReturn(Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "met", Units.WATT, NOON,
                        SlotSeries.hourly(Instant.parse("2026-12-05T09:00:00Z"), 1000))));
        forecasts = registry;

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid());

        assertThat(dto.solarForecast, is(nullValue()));
    }

    private static ForecastSeries watts(String start, double... values) {
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "item:Forecast", Units.WATT, NOON,
                SlotSeries.hourly(Instant.parse(start), values));
    }

    @Test
    public void aPastDayGetsItsWholeForecastFromTheStore() {
        // 10:00 to 13:00 at 1 kW, 2 kW, 3 kW; the live forecast only starts after the range
        ForecastRegistry registry = mock(ForecastRegistry.class);
        when(registry.getSeries(ForecastRole.SOLAR_PRODUCTION))
                .thenReturn(Optional.of(watts("2026-12-05T10:00:00Z", 9000)));
        forecasts = registry;
        storedForecast = (from, to) -> Optional.of(watts("2026-12-04T10:00:00Z", 1000, 2000, 3000));

        EnergyHistoryDTO dto = compute(HistoryInterval.DAY, "2026-12-04T00:00:00Z", "2026-12-05T00:00:00Z", pv());

        assertThat(dto.solarForecast, hasSize(3));
        assertThat(dto.solarForecast.get(0).kWh, is(1.0));
        assertThat(dto.solarForecast.get(2).kWh, is(3.0));
        assertThat(dto.totals.solarForecast, is(6.0));
        assertThat(dto.buckets.get(0).solarForecast, is(6.0));
    }

    @Test
    public void todayTakesThePastFromTheStoreAndTheFutureFromTheLiveForecastOnce() {
        // stored 09:00-13:00 (1,2,3,4 kW); live from 11:00 says 5 kW, 6 kW: the live part wins from 11:00 on
        ForecastRegistry registry = mock(ForecastRegistry.class);
        when(registry.getSeries(ForecastRole.SOLAR_PRODUCTION))
                .thenReturn(Optional.of(watts("2026-12-04T11:00:00Z", 5000, 6000)));
        forecasts = registry;
        storedForecast = (from, to) -> Optional.of(watts("2026-12-04T09:00:00Z", 1000, 2000, 3000, 4000));

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T09:00:00Z", "2026-12-04T14:00:00Z", pv());

        assertThat(dto.solarForecast, hasSize(4));
        assertThat(dto.solarForecast.get(0).kWh, is(1.0));
        assertThat(dto.solarForecast.get(1).kWh, is(2.0));
        assertThat(dto.solarForecast.get(2).kWh, is(5.0));
        assertThat(dto.solarForecast.get(3).kWh, is(6.0));
    }

    @Test
    public void aPointAtAnOddMinuteMakesNoSlotOfItsOwn() {
        // a rule wrote 3 kW at 16:05:00.747 and 0 kW at 17:05:00.747
        storedForecast = (from,
                to) -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "item:Forecast", Units.WATT, NOON,
                        new SlotSeries(List.of(
                                new Slot(Instant.parse("2026-12-04T15:05:00.747Z"),
                                        Instant.parse("2026-12-04T16:05:00.747Z"), 0),
                                new Slot(Instant.parse("2026-12-04T16:05:00.747Z"),
                                        Instant.parse("2026-12-04T17:05:00.747Z"), 3000),
                                new Slot(Instant.parse("2026-12-04T17:05:00.747Z"),
                                        Instant.parse("2026-12-04T18:05:00.747Z"), 0)),
                                SeriesSense.HIGHER_IS_BETTER)));

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T15:00:00Z", "2026-12-04T18:00:00Z", pv());

        assertThat(dto.solarForecast.stream().map(slot -> slot.start).toList(),
                is(List.of("2026-12-04T15:00:00Z", "2026-12-04T16:00:00Z", "2026-12-04T17:00:00Z")));
        double sixteen = dto.solarForecast.get(1).kWh;
        double seventeen = dto.solarForecast.get(2).kWh;
        assertThat(sixteen + seventeen, closeTo(3.0, 0.001));
        assertThat(sixteen, closeTo(2.75, 0.001));
    }

    @Test
    public void aRangeWithNoForecastAnywhereHasNone() {
        storedForecast = (from, to) -> Optional.empty();

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat(dto.solarForecast, is(nullValue()));
        assertThat(dto.totals.solarForecast, is(nullValue()));
    }

    @Test
    public void aRangeOfMoreThan400DaysIsRefused() {
        EnergyHistoryCalculator calculator = calculator();
        Instant from = Instant.parse("2025-01-01T00:00:00Z");

        calculator.compute(List.of(grid()), from, from.plus(Duration.ofDays(400)), HistoryInterval.DAY, NOW);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> calculator
                .compute(List.of(grid()), from, from.plus(Duration.ofDays(401)), HistoryInterval.DAY, NOW));
        assertThat(e.getMessage(), containsString("400 days"));
    }

    @Test
    public void theIntervalDefaultsToTheSpan() {
        assertThat(HistoryInterval.defaultFor(Duration.ofDays(2)), is(HistoryInterval.HOUR));
        assertThat(HistoryInterval.defaultFor(Duration.ofDays(2).plusSeconds(1)), is(HistoryInterval.DAY));
        assertThat(HistoryInterval.defaultFor(Duration.ofDays(62)), is(HistoryInterval.DAY));
        assertThat(HistoryInterval.defaultFor(Duration.ofDays(63)), is(HistoryInterval.MONTH));
        assertThat(HistoryInterval.parse(" Day "), is(Optional.of(HistoryInterval.DAY)));
        assertThat(HistoryInterval.parse("week"), is(Optional.empty()));
    }

    @Test
    public void aSmallDropOfACounterIsAGlitchAndIsNotReadAsAReset() {
        feedMeter("PvTotal", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("PvTotal", "2026-12-04T10:20:00Z", 100.5);
        feedMeter("PvTotal", "2026-12-04T10:30:00Z", 99.0);
        feedMeter("PvTotal", "2026-12-04T10:40:00Z", 99.8);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                pv().withMeters("PvTotal", null));

        // 100 -> 100.5 gained 0.5, the drop to 99 counts nothing, 99 -> 99.8 gained 0.8; not 99 + 0.8 on top
        assertThat(dto.totals.solar, is(1.3));
        assertThat(dto.warnings, org.hamcrest.Matchers
                .contains("PvTotal: the counter went down without being reset, those drops are not counted"));
    }

    @Test
    public void aCounterThatFallsToNearZeroIsReset() {
        feedMeter("PvTotal", "2026-12-04T09:00:00Z", 100.0);
        feedMeter("PvTotal", "2026-12-04T10:40:00Z", 9.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z",
                pv().withMeters("PvTotal", null));

        assertThat(dto.totals.solar, is(9.0));
        assertThat(dto.warnings, is(empty()));
    }

    @Test
    public void solarPowerBelowZeroIsNotNegativeEnergy() {
        feed("Pv", "2026-12-04T10:00:00Z", -50.0);
        feed("Pv", "2026-12-04T10:30:00Z", 2000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat("what the inverter draws takes away from what it makes", dto.totals.solar, is(0.975));
    }

    @Test
    public void aNightDrawAloneLeavesSolarAtZeroAndCountsAsHome() {
        feed("Pv", "2026-12-04T00:00:00Z", -100.0);
        feed("Grid", "2026-12-04T00:00:00Z", -100.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T00:00:00Z", "2026-12-04T01:00:00Z", grid(),
                pv());

        EnergyHistoryBucketDTO b = dto.buckets.get(0);
        assertThat(b.solar, is(0.0));
        assertThat(b.home, is(0.1));
        assertThat(b.home, is(closeTo(b.solar - b.gridExport + b.gridImport, 0.0002)));
        assertThat(dto.totals.solar, is(0.0));
        assertThat(dto.totals.home, is(0.1));
    }

    @Test
    public void aDayBucketSumsTheSignedSolarBeforeItIsHeldAtZero() {
        feed("Pv", "2026-12-03T23:00:00Z", -100.0);
        feed("Pv", "2026-12-04T12:00:00Z", 3000.0);
        feed("Pv", "2026-12-04T13:00:00Z", -100.0);
        feed("Grid", "2026-12-03T23:00:00Z", -100.0);
        feed("Grid", "2026-12-04T12:00:00Z", 3000.0);
        feed("Grid", "2026-12-04T13:00:00Z", -100.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.DAY, "2026-12-03T23:00:00Z", "2026-12-04T23:00:00Z", grid(),
                pv());

        EnergyHistoryBucketDTO b = dto.buckets.get(0);
        assertThat(b.solar, is(0.7));
        assertThat(b.home, is(closeTo(b.solar - b.gridExport + b.gridImport, 0.0002)));
        assertThat(b.home, is(closeTo(2.3 - 3.0 + 0.7 + 0.0, 0.0002)));
    }

    @Test
    public void aBucketTheRangeCoversOnlyInPartIsMarked() {
        feed("Grid", "2026-12-04T09:00:00Z", -1000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:30:00Z", "2026-12-04T12:00:00Z", grid());

        assertThat(dto.buckets.get(0).partial, is(true));
        assertThat(dto.buckets.get(1).partial, is(false));
    }

    @Test
    public void theLastBucketIsPartialWhenTheRangeReachesPastNow() {
        feed("Grid", "2026-12-04T09:00:00Z", -1000.0);

        EnergyHistoryDTO dto = calculator().compute(List.of(grid()), Instant.parse("2026-12-04T10:00:00Z"),
                Instant.parse("2026-12-04T12:00:00Z"), HistoryInterval.HOUR, Instant.parse("2026-12-04T10:30:00Z"));

        assertThat(dto.buckets.get(0).partial, is(true));
        assertThat(dto.buckets.get(1).partial, is(true));
    }

    @Test
    public void hourlyBucketsOverMoreThanSixtyTwoDaysAreRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> compute(HistoryInterval.HOUR, "2026-06-01T00:00:00Z", "2026-09-01T00:00:00Z", grid()));
        assertThat(compute(HistoryInterval.DAY, "2026-06-01T00:00:00Z", "2026-09-01T00:00:00Z", grid()).buckets,
                hasSize(greaterThan(80)));
    }

    private void hourlyPrices(double... values) throws PriceCompositionException {
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice()).thenReturn(EnergyPriceSeries.of(
                Instant.parse("2026-12-04T10:00:00Z"), Duration.ofHours(1), EnergyPriceUnits.currency("EUR"),
                Units.KILOWATT_HOUR, BRUSSELS, PriceDirection.CONSUMPTION, values));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;
    }

    @Test
    public void importBoughtInTheCheapHourSavesAgainstTheMeanPrice() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", -3000.0);
        feed("Grid", "2026-12-04T11:00:00Z", -1000.0);
        hourlyPrices(0.20, 0.40);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid());

        // 4 kWh at the mean of 0.30 is 1.20; it cost 0.60 + 0.40
        assertThat(dto.totals.cost, is(1.0));
        assertThat(dto.totals.saved.averageImportPrice, is(0.3));
        assertThat(dto.totals.saved.pricedImport, is(4.0));
        assertThat(dto.totals.saved.loadShifting, is(0.2));
        // within an hour of one price nothing can be shifted
        assertThat(dto.buckets.get(0).saved.loadShifting, is(0.0));
        assertThat(dto.buckets.get(1).saved.loadShifting, is(0.0));
        assertThat(dto.totals.saved.selfConsumption, is(nullValue()));
        assertThat(dto.totals.saved.total, is(nullValue()));
        assertThat(dto.savingsBasis.keySet(), contains("loadShifting", "selfConsumption", "total"));
    }

    @Test
    public void selfConsumedSolarIsValuedAtThePriceOfItsHour() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv", "2026-12-04T10:00:00Z", 3000.0);
        hourlyPrices(0.20, 0.40);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid(),
                pv());

        assertThat(dto.buckets.get(0).saved.selfConsumedSolar, is(2.0));
        assertThat(dto.buckets.get(0).saved.selfConsumption, is(0.4));
        assertThat(dto.buckets.get(1).saved.selfConsumption, is(0.8));
        assertThat(dto.totals.saved.selfConsumedSolar, is(4.0));
        assertThat(dto.totals.saved.selfConsumption, is(1.2));
        assertThat(dto.totals.saved.loadShifting, is(0.0));
        assertThat(dto.totals.saved.total, is(1.2));
    }

    @Test
    public void aLongBucketWithChangingPricesIsNotGuessedAt() throws PriceCompositionException {
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv", "2026-12-04T10:00:00Z", 3000.0);
        feed("Pv", "2026-12-04T12:00:00Z", 0.0);
        hourlyPrices(0.20, 0.40);

        EnergyHistoryDTO dto = compute(HistoryInterval.DAY, "2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", grid(),
                pv());

        assertThat(dto.buckets.get(0).saved.selfConsumedSolar, is(4.0));
        assertThat(dto.buckets.get(0).saved.selfConsumption, is(nullValue()));
        assertThat(dto.totals.saved.selfConsumption, is(nullValue()));
    }

    @Test
    public void withoutPricesOnlyTheSelfConsumedEnergyIsThere() {
        feed("Grid", "2026-12-04T10:00:00Z", 1000.0);
        feed("Pv", "2026-12-04T10:00:00Z", 3000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", grid(),
                pv());

        assertThat(dto.totals.saved.selfConsumedSolar, is(2.0));
        assertThat(dto.totals.saved.selfConsumption, is(nullValue()));
        assertThat(dto.totals.saved.loadShifting, is(nullValue()));
    }

    @Test
    public void withoutAGridNothingIsSaid() {
        feed("Pv", "2026-12-04T10:00:00Z", 3000.0);

        EnergyHistoryDTO dto = compute(HistoryInterval.HOUR, "2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", pv());

        assertThat(dto.totals.saved, is(nullValue()));
        assertThat(dto.buckets.get(0).saved, is(nullValue()));
    }
}
