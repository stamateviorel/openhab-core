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
package org.openhab.core.energy.series.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.Item;
import org.openhab.core.library.dimension.Currency;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.PersistenceItemInfo;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;

/**
 * The Item-and-persistence edge of the price plane without OSGi: a future price series read back, slot
 * reconstruction, refusals and the configured pipeline.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class GridPriceSourceTest {

    private static final ZoneId HELSINKI = ZoneId.of("Europe/Helsinki");
    private static final Instant NOW = LocalDate.of(2023, 1, 10).atStartOfDay(HELSINKI).toInstant();
    private static final Instant TOMORROW = LocalDate.of(2023, 1, 11).atStartOfDay(HELSINKI).toInstant();

    private record Entry(String name, Instant instant, State state) implements HistoricItem {

        @Override
        public ZonedDateTime getTimestamp() {
            return ZonedDateTime.ofInstant(instant, HELSINKI);
        }

        @Override
        public State getState() {
            return state;
        }

        @Override
        public String getName() {
            return name;
        }
    }

    private static final class FakeStore implements QueryablePersistenceService {

        private final List<HistoricItem> entries = new ArrayList<>();

        void put(String item, Instant instant, State state) {
            entries.add(new Entry(item, instant, state));
        }

        @Override
        public String getId() {
            return "fake";
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return "Fake";
        }

        @Override
        public void store(Item item) {
        }

        @Override
        public void store(Item item, @Nullable String alias) {
        }

        @Override
        public Set<PersistenceItemInfo> getItemInfo() {
            return Set.of();
        }

        @Override
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            List<HistoricItem> found = new ArrayList<>();
            for (HistoricItem entry : entries) {
                String filtered = filter.getItemName();
                boolean matchesItem = filtered == null || filtered.equals(entry.getName());
                ZonedDateTime begin = filter.getBeginDate();
                ZonedDateTime end = filter.getEndDate();
                boolean afterBegin = begin == null || !entry.getInstant().isBefore(begin.toInstant());
                boolean beforeEnd = end == null || entry.getInstant().isBefore(end.toInstant());
                if (matchesItem && afterBegin && beforeEnd) {
                    found.add(entry);
                }
            }
            found.sort((first, second) -> first.getInstant().compareTo(second.getInstant()));
            return found;
        }
    }

    private record SingleService(@Nullable PersistenceService service) implements PersistenceServiceRegistry {

        @Override
        public @Nullable PersistenceService getDefault() {
            return service;
        }

        @Override
        public @Nullable PersistenceService get(@Nullable String serviceId) {
            PersistenceService held = service;
            return held != null && held.getId().equals(serviceId) ? held : null;
        }

        @Override
        public @Nullable String getDefaultId() {
            PersistenceService held = service;
            return held == null ? null : held.getId();
        }

        @Override
        public Set<PersistenceService> getAll() {
            PersistenceService held = service;
            return held == null ? Set.of() : Set.of(held);
        }
    }

    private record WriteOnlyStore() implements PersistenceService {

        @Override
        public String getId() {
            return "writeonly";
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return "Write only";
        }

        @Override
        public void store(Item item) {
        }

        @Override
        public void store(Item item, @Nullable String alias) {
        }
    }

    private static final String ITEM = "Spot_Price";

    private static FakeStore aDayOfHourlyPrices(State... prices) {
        FakeStore store = new FakeStore();
        for (int hour = 0; hour < prices.length; hour++) {
            store.put(ITEM, TOMORROW.plus(Duration.ofHours(hour)), prices[hour]);
        }
        return store;
    }

    private static GridPriceSource source(@Nullable PersistenceService store, Map<String, Object> configuration) {
        Map<String, Object> properties = new LinkedHashMap<>(configuration);
        properties.putIfAbsent(GridPriceSource.CONFIG_CURRENCY, "EUR");
        properties.putIfAbsent(GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki");
        return new GridPriceSource(new ItemPriceSeriesReader(new SingleService(store)), () -> HELSINKI,
                Clock.fixed(NOW, HELSINKI), properties);
    }

    @Test
    public void anUnconfiguredProviderReadsNothingAndSaysNothing() {
        GridPriceSource provider = source(new FakeStore(), Map.of());

        assertThat(provider.getSeries().isPresent(), is(false));
        assertThat(provider.getServiceRanking(), is(GridPriceSource.CORE_DEFAULT_RANKING));
        assertThat(provider.getRole(), is(PriceRole.SPOT));
    }

    private static GridPriceSource flat(Map<String, Object> configuration) {
        return new GridPriceSource(new ItemPriceSeriesReader(new SingleService(null)), () -> HELSINKI,
                Clock.fixed(NOW, HELSINKI), configuration);
    }

    private static GridPriceSource flat(Map<String, Object> configuration, Optional<Unit<Currency>> baseCurrency) {
        return new GridPriceSource(new ItemPriceSeriesReader(new SingleService(null)), () -> HELSINKI,
                Clock.fixed(NOW, HELSINKI), configuration, false, () -> baseCurrency);
    }

    @Test
    public void anAbsentCurrencyFallsBackToTheBaseCurrency() {
        Unit<Currency> euro = EnergyPriceUnits.currency("EUR");

        EnergyPriceSeries series = flat(Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30), Optional.of(euro)).getSeries()
                .orElseThrow();
        EnergyPriceSeries blank = flat(
                Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30, GridPriceSource.CONFIG_CURRENCY, " "),
                Optional.of(euro)).getSeries().orElseThrow();

        assertThat(series.currency(), is(euro));
        assertThat(blank.currency(), is(euro));
    }

    @Test
    public void aConfiguredCurrencyWinsOverTheBaseCurrency() {
        EnergyPriceSeries series = flat(
                Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30, GridPriceSource.CONFIG_CURRENCY, "CHF"),
                Optional.of(EnergyPriceUnits.currency("EUR"))).getSeries().orElseThrow();

        assertThat(series.currency(), is(EnergyPriceUnits.currency("CHF")));
    }

    private static GridFeedInPriceSource feedIn(Map<String, Object> configuration) {
        return new GridFeedInPriceSource(new ItemPriceSeriesReader(new SingleService(null)), () -> HELSINKI,
                Clock.fixed(NOW, HELSINKI), configuration);
    }

    @Test
    public void aFixedPriceIsAFlatCompleteImportPriceWithNoItemAndNoMarketZone() {
        GridPriceSource provider = flat(
                Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30, GridPriceSource.CONFIG_CURRENCY, "EUR"));

        EnergyPriceSeries series = provider.getSeries().orElseThrow();

        assertThat(provider.getRole(), is(PriceRole.CONSUMPTION));
        assertThat(series.size(), is(1));
        assertThat(series.values().valueAt(0), is(0.30));
        assertThat(series.start(), is(NOW.minus(GridPriceSource.FLAT_LOOKBACK)));
        assertThat(series.end(), is(NOW.plus(Duration.ofHours(48))));
        assertThat(series.direction(), is(PriceDirection.CONSUMPTION));
        assertThat(series.currency(), is(EnergyPriceUnits.currency("EUR")));
    }

    @Test
    public void aFixedPriceStillNeedsACurrencyAndTakesTheAdjustments() {
        assertThat(flat(Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30), Optional.empty()).getSeries().isPresent(),
                is(false));

        EnergyPriceSeries series = flat(
                Map.of(GridPriceSource.CONFIG_FIXED_PRICE, "0,10", GridPriceSource.CONFIG_CURRENCY, "EUR",
                        GridPriceSource.CONFIG_VAT_PERCENT, 21, GridPriceSource.CONFIG_ROLE, "spot"))
                .getSeries().orElseThrow();

        assertThat(series.values().valueAt(0), closeTo(0.121, 1e-9));
    }

    @Test
    public void anUnreadableFixedPriceIsIgnored() {
        List<String> warnings = new ArrayList<>();
        GridPriceSource.GridPriceConfiguration parsed = GridPriceSource.GridPriceConfiguration
                .fromProperties(Map.of(GridPriceSource.CONFIG_FIXED_PRICE, "cheap"), warnings::add);

        assertThat(parsed.fixedPrice(), is(nullValue()));
        assertThat(warnings, hasSize(1));
    }

    @Test
    public void anItemWinsOverAFixedPrice() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50), new DecimalType(80));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_FIXED_PRICE, 9.0)).getSeries()
                .orElseThrow();

        assertThat(series.size(), is(2));
        assertThat(series.values().valueAt(0), is(50.0));
    }

    @Test
    public void theFeedInPriceIsASecondSeriesOfTheSameConfiguration() {
        Map<String, Object> configuration = Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30,
                GridPriceSource.CONFIG_FEED_IN_FIXED_PRICE, 0.05, GridPriceSource.CONFIG_CURRENCY, "EUR");

        GridFeedInPriceSource provider = feedIn(configuration);
        EnergyPriceSeries series = provider.getSeries().orElseThrow();

        assertThat(provider.getRole(), is(PriceRole.FEED_IN));
        assertThat(provider.getSourceId(), is("gridprice-feedin"));
        assertThat(provider.getServiceRanking(), is(GridPriceSource.CORE_DEFAULT_RANKING));
        assertThat(series.direction(), is(PriceDirection.FEED_IN));
        assertThat(series.values().valueAt(0), is(0.05));
        assertThat(flat(configuration).getSeries().orElseThrow().values().valueAt(0), is(0.30));
    }

    @Test
    public void theFeedInPriceKeepsItsOwnAdjustmentsAndNoneOfTheImportOnes() {
        EnergyPriceSeries series = feedIn(
                Map.of(GridPriceSource.CONFIG_FEED_IN_FIXED_PRICE, 0.10, GridPriceSource.CONFIG_CURRENCY, "EUR",
                        GridPriceSource.CONFIG_FEED_IN_SCALE, 0.5, GridPriceSource.CONFIG_VAT_PERCENT, 21,
                        GridPriceSource.CONFIG_FIXED_FEE, 1.0, GridPriceSource.CONFIG_TARIFF_DEFAULT, 3))
                .getSeries().orElseThrow();

        assertThat(series.values().valueAt(0), closeTo(0.05, 1e-9));
    }

    @Test
    public void theFeedInPriceIsReadFromItsOwnItem() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(0.04), new DecimalType(0.06));

        EnergyPriceSeries series = new GridFeedInPriceSource(new ItemPriceSeriesReader(new SingleService(store)),
                () -> HELSINKI, Clock.fixed(NOW, HELSINKI), Map.of(GridPriceSource.CONFIG_FEED_IN_ITEM, ITEM,
                        GridPriceSource.CONFIG_CURRENCY, "EUR", GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki"))
                .getSeries().orElseThrow();

        assertThat(series.size(), is(2));
        assertThat(series.direction(), is(PriceDirection.FEED_IN));
    }

    @Test
    public void withNoFeedInKeysTheFeedInPriceIsAbsentAndTheImportPriceIsUntouched() {
        Map<String, Object> configuration = Map.of(GridPriceSource.CONFIG_FIXED_PRICE, 0.30,
                GridPriceSource.CONFIG_CURRENCY, "EUR");

        assertThat(feedIn(configuration).getSeries().isPresent(), is(false));
        assertThat(flat(configuration).getSeries().isPresent(), is(true));
    }

    @Test
    public void theMarketZoneHasNoDefaultAndNothingIsReadWithoutIt() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50), new DecimalType(80));

        GridPriceSource without = new GridPriceSource(new ItemPriceSeriesReader(new SingleService(store)),
                () -> HELSINKI, Clock.fixed(NOW, HELSINKI),
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_CURRENCY, "EUR"));

        assertThat("an inferred delivery day is the one thing the requirement forbids", without.getSeries().isPresent(),
                is(false));
        assertThat(source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().isPresent(), is(true));
    }

    @Test
    public void theCurrencyHasNoDefaultAndNothingIsReadWithoutIt() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50), new DecimalType(80));

        GridPriceSource without = new GridPriceSource(new ItemPriceSeriesReader(new SingleService(store)),
                () -> HELSINKI, Clock.fixed(NOW, HELSINKI),
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki"));

        assertThat(without.getSeries().isPresent(), is(false));
    }

    @Test
    public void aFutureSeriesStoredUnderItsOwnTimestampsIsReadBackAsAPriceSeries() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50), new DecimalType(80), new DecimalType(30));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki"))
                .getSeries().orElseThrow();

        assertThat(series.size(), is(3));
        assertThat(series.start(), is(TOMORROW));
        assertThat(series.slotAt(0).end(), is(series.slotAt(1).start()));
        assertThat("the last slot's width is inferred from the one before it", series.slotAt(2).duration(),
                is(Duration.ofHours(1)));
        assertThat(series.deliveryDay(), is(LocalDate.of(2023, 1, 11)));
        assertThat(series.values().valueAt(1), is(80.0));
    }

    @Test
    public void bothATypedPriceAndABareNumberAreAccepted() {
        FakeStore typed = new FakeStore();
        // built from the unit rather than parsed from text: an unregistered currency has no format alias, which is
        // the same finding the engine bundle's PriceModelingLimitsTest pins
        typed.put(ITEM, TOMORROW, new QuantityType<>(0.10,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR)));
        typed.put(ITEM, TOMORROW.plus(Duration.ofHours(1)), new QuantityType<>(0.20,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR)));

        EnergyPriceSeries series = source(typed, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().orElseThrow();

        assertThat(series.values().valueAt(0), is(closeTo(0.10, 1e-9)));
        assertThat(series.values().valueAt(1), is(closeTo(0.20, 1e-9)));
    }

    @Test
    public void aTypedStateInAnotherEnergyUnitIsConvertedRatherThanRead() {
        FakeStore store = new FakeStore();
        store.put(ITEM, TOMORROW, new QuantityType<>(50,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("EUR"), Units.MEGAWATT_HOUR)));
        store.put(ITEM, TOMORROW.plus(Duration.ofHours(1)), new QuantityType<>(80,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("EUR"), Units.MEGAWATT_HOUR)));

        EnergyPriceSeries series = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().orElseThrow();

        assertThat(series.energyUnit().toString(), is("kWh"));
        assertThat(series.values().valueAt(0), is(closeTo(0.05, 1e-12)));
        assertThat(series.values().valueAt(1), is(closeTo(0.08, 1e-12)));
    }

    @Test
    public void aTypedStateInAnotherCurrencyRefusesTheWholeSeries() {
        FakeStore store = new FakeStore();
        store.put(ITEM, TOMORROW, new QuantityType<>(0.10,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("DKK"), Units.KILOWATT_HOUR)));
        store.put(ITEM, TOMORROW.plus(Duration.ofHours(1)), new QuantityType<>(0.20,
                EnergyPriceUnits.priceUnit(EnergyPriceUnits.currency("DKK"), Units.KILOWATT_HOUR)));

        assertThat(source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().isPresent(), is(false));
    }

    @Test
    public void aTypoInThePipelineIsDroppedRatherThanThrownOnEveryRead() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(0.10), new DecimalType(0.10));

        GridPriceSource provider = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                GridPriceSource.CONFIG_PIPELINE, List.of("vat=24%", "fee=0.05")));

        EnergyPriceSeries series = provider.getSeries().orElseThrow();
        assertThat("the unparseable step is gone and the sound one still applies", series.values().valueAt(0),
                is(closeTo(0.15, 1e-9)));
        assertThat(provider.describe(), not(containsString("VAT")));
    }

    @Test
    public void onlyTheTwoNamedDenominationsAreAccepted() {
        List<String> warnings = new ArrayList<>();
        GridPriceSource.GridPriceConfiguration parsed = GridPriceSource.GridPriceConfiguration.fromProperties(
                Map.of(GridPriceSource.CONFIG_PIPELINE,
                        List.of("denomination=1", "denomination=1000", "denomination=7", "denomination")),
                warnings::add);

        assertThat(parsed.adjustments(), hasSize(2));
        assertThat(warnings, hasSize(2));
        assertThat(warnings.get(0), containsString("denomination=7"));
    }

    @Test
    public void anUnknownPipelineStepIsDropped() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(0.10), new DecimalType(0.10));

        EnergyPriceSeries series = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                GridPriceSource.CONFIG_PIPELINE, List.of("levy=0.03", "fee=0.05"))).getSeries().orElseThrow();

        assertThat(series.values().valueAt(0), is(closeTo(0.15, 1e-9)));
    }

    @Test
    public void aRawMegawattHourItemBecomesAConsumerPricePerKilowattHour() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50), new DecimalType(80));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_ENERGY_UNIT, "MWh",
                        GridPriceSource.CONFIG_PIPELINE, List.of("vat=24", "denomination=1")))
                .getSeries().orElseThrow();

        assertThat(series.energyUnit().toString(), is("kWh"));
        assertThat(series.values().valueAt(0), is(closeTo(0.062, 1e-9)));
        assertThat(series.values().valueAt(1), is(closeTo(0.0992, 1e-9)));
    }

    @Test
    public void theConfiguredPipelineOrderIsTheOrderApplied() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(0.10), new DecimalType(0.10));

        double feeBearsVat = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_PIPELINE,
                List.of("fee=0.05", "vat=24"))).getSeries().orElseThrow().values().valueAt(0);
        double feeAfterVat = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_PIPELINE,
                List.of("vat=24", "fee=0.05"))).getSeries().orElseThrow().values().valueAt(0);

        assertThat(feeBearsVat, is(closeTo(0.186, 1e-9)));
        assertThat(feeAfterVat, is(closeTo(0.174, 1e-9)));
    }

    @Test
    public void aTariffWindowConfiguredAsTextIsAppliedInTheSitesOwnZone() {
        State[] flat = new State[24];
        java.util.Arrays.fill(flat, new DecimalType(0.10));
        FakeStore store = aDayOfHourlyPrices(flat);

        EnergyPriceSeries series = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki", GridPriceSource.CONFIG_TARIFF_PERIODS,
                List.of("winter-day;DEC,JAN,FEB;MON,TUE,WED,THU,FRI,SAT;07:00;22:00;0.06"),
                GridPriceSource.CONFIG_TARIFF_DEFAULT, 0.02, GridPriceSource.CONFIG_PIPELINE, List.of("tariff")))
                .getSeries().orElseThrow();

        assertThat(series.values().valueAt(6), is(closeTo(0.12, 1e-9)));
        assertThat(series.values().valueAt(7), is(closeTo(0.16, 1e-9)));
        assertThat(series.values().valueAt(22), is(closeTo(0.12, 1e-9)));
    }

    @Test
    public void aTariffWindowMayListMonthsAndDaysWithSlashes() {
        State[] flat = new State[24];
        java.util.Arrays.fill(flat, new DecimalType(0.10));
        FakeStore store = aDayOfHourlyPrices(flat);

        EnergyPriceSeries series = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki", GridPriceSource.CONFIG_TARIFF_PERIODS,
                "winter-day;DEC/JAN/FEB;MON/TUE/WED/THU/FRI/SAT;07:00;22:00;0.06",
                GridPriceSource.CONFIG_TARIFF_DEFAULT, 0.02, GridPriceSource.CONFIG_PIPELINE, List.of("tariff")))
                .getSeries().orElseThrow();

        assertThat(series.values().valueAt(6), is(closeTo(0.12, 1e-9)));
        assertThat(series.values().valueAt(7), is(closeTo(0.16, 1e-9)));
    }

    @Test
    public void theFeedInRoleProducesAFeedInSeries() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(-0.05), new DecimalType(-0.02));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_ROLE, "feedIn")).getSeries()
                .orElseThrow();

        assertThat(series.direction(), is(PriceDirection.FEED_IN));
        assertThat(series.values().valueAt(0), is(closeTo(-0.05, 1e-9)));
    }

    @Test
    public void onlyEntriesInsideTheHorizonAreRead() {
        FakeStore store = new FakeStore();
        store.put(ITEM, NOW.minus(Duration.ofDays(1)), new DecimalType(99));
        store.put(ITEM, TOMORROW, new DecimalType(1));
        store.put(ITEM, TOMORROW.plus(Duration.ofHours(1)), new DecimalType(2));
        store.put(ITEM, NOW.plus(Duration.ofDays(30)), new DecimalType(3));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_HORIZON_HOURS, 48)).getSeries()
                .orElseThrow();

        assertThat(series.size(), is(2));
        assertThat(series.values().valueAt(0), is(1.0));
        assertThat(series.values().valueAt(1), is(2.0));
    }

    @Test
    public void aSingleFutureEntryIsRefusedRatherThanGivenAGuessedWidth() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(50));

        assertThat(source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().isPresent(), is(false));
    }

    @Test
    public void aNonNumericEntryRefusesTheWholeSeries() {
        FakeStore store = new FakeStore();
        store.put(ITEM, TOMORROW, new DecimalType(1));
        store.put(ITEM, TOMORROW.plus(Duration.ofHours(1)), new StringType("cheap"));
        store.put(ITEM, TOMORROW.plus(Duration.ofHours(2)), new DecimalType(3));

        assertThat(source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().isPresent(), is(false));
    }

    @Test
    public void anUnqueryableOrMissingPersistenceServiceIsAnsweredWithNothing() {
        Map<String, Object> configuration = Map.of(GridPriceSource.CONFIG_ITEM, ITEM);

        assertThat(source(new WriteOnlyStore(), configuration).getSeries().isPresent(), is(false));
        assertThat(source(null, configuration).getSeries().isPresent(), is(false));
    }

    @Test
    public void anUnknownRoleFallsBackToSpotRatherThanBeingInvented() {
        GridPriceSource provider = source(new FakeStore(),
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_ROLE, "feedin-tarrif"));

        assertThat(provider.getRole(), is(PriceRole.SPOT));
    }

    @Test
    public void thePipelineIsDescribable() {
        GridPriceSource provider = source(new FakeStore(), Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                GridPriceSource.CONFIG_PIPELINE, List.of("vat=24", "fee=0.0279")));

        assertThat(provider.describe(), allOf(containsString("VAT 24"), containsString("0.0279")));
    }

    @Test
    public void theSiteZoneComesFromTheTimeZoneProviderAndNotFromTheSeries() {
        State[] flat = new State[24];
        java.util.Arrays.fill(flat, new DecimalType(0.10));
        FakeStore store = aDayOfHourlyPrices(flat);
        TimeZoneProvider paris = () -> ZoneId.of("Europe/Paris");

        GridPriceSource provider = new GridPriceSource(new ItemPriceSeriesReader(new SingleService(store)), paris,
                Clock.fixed(NOW, HELSINKI),
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_CURRENCY, "EUR",
                        GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki", GridPriceSource.CONFIG_TARIFF_PERIODS,
                        List.of("night;;;22:00;06:00;0.01"), GridPriceSource.CONFIG_TARIFF_DEFAULT, 0.05,
                        GridPriceSource.CONFIG_PIPELINE, List.of("tariff")));

        Optional<EnergyPriceSeries> series = provider.getSeries();

        // Paris is an hour behind Helsinki, so the Paris night rate ends at 07:00 Helsinki - the eighth slot
        assertThat(series.orElseThrow().values().valueAt(6), is(closeTo(0.11, 1e-9)));
        assertThat(series.orElseThrow().values().valueAt(7), is(closeTo(0.15, 1e-9)));
    }

    @Test
    public void theSlotRunningNowIsIncludedWhenNowIsMidSlot() {
        FakeStore store = new FakeStore();
        store.put(ITEM, NOW.plus(Duration.ofHours(10)), new DecimalType(1));
        store.put(ITEM, NOW.plus(Duration.ofHours(11)), new DecimalType(2));
        store.put(ITEM, NOW.plus(Duration.ofHours(12)), new DecimalType(3));
        Instant midSlot = NOW.plus(Duration.ofMinutes(10 * 60 + 30));
        GridPriceSource provider = new GridPriceSource(new ItemPriceSeriesReader(new SingleService(store)),
                () -> HELSINKI, Clock.fixed(midSlot, HELSINKI), Map.of(GridPriceSource.CONFIG_ITEM, ITEM,
                        GridPriceSource.CONFIG_CURRENCY, "EUR", GridPriceSource.CONFIG_MARKET_ZONE, "Europe/Helsinki"));

        EnergyPriceSeries series = provider.getSeries().orElseThrow();

        assertThat(series.size(), is(3));
        assertThat(series.values().valueAt(0), is(1.0));
        assertThat(series.values().slots().getFirst().start(), is(NOW.plus(Duration.ofHours(10))));
    }

    @Test
    public void aPriceTooOldToBeInForceIsNotTakenAsTheRunningSlot() {
        FakeStore store = new FakeStore();
        store.put(ITEM, NOW.minus(Duration.ofDays(3)), new DecimalType(99));
        store.put(ITEM, NOW.plus(Duration.ofHours(1)), new DecimalType(1));
        store.put(ITEM, NOW.plus(Duration.ofHours(2)), new DecimalType(2));

        EnergyPriceSeries series = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries().orElseThrow();

        assertThat(series.size(), is(2));
        assertThat(series.values().valueAt(0), is(1.0));
    }

    @Test
    public void historyDaysReadsThePastSoItsCostCanBePriced() {
        FakeStore store = new FakeStore();
        store.put(ITEM, NOW.minus(Duration.ofHours(2)), new DecimalType(5));
        store.put(ITEM, NOW.minus(Duration.ofHours(1)), new DecimalType(6));
        store.put(ITEM, NOW, new DecimalType(7));
        store.put(ITEM, NOW.plus(Duration.ofHours(1)), new DecimalType(8));

        EnergyPriceSeries withoutHistory = source(store, Map.of(GridPriceSource.CONFIG_ITEM, ITEM)).getSeries()
                .orElseThrow();
        EnergyPriceSeries withHistory = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_HISTORY_DAYS, 1)).getSeries()
                .orElseThrow();

        assertThat(withoutHistory.size(), is(2));
        assertThat(withHistory.size(), is(4));
        assertThat(withHistory.values().valueAt(0), is(5.0));
    }

    @Test
    public void nonFiniteAndHexConfigurationNumbersAreIgnored() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(1), new DecimalType(2));

        for (String bad : new String[] { "NaN", "Infinity", "0x10" }) {
            Optional<EnergyPriceSeries> series = source(store,
                    Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_PIPELINE, List.of("scale=" + bad)))
                    .getSeries();
            assertThat(bad, series.orElseThrow().values().valueAt(0), is(1.0));
            assertThat(bad,
                    flat(Map.of(GridPriceSource.CONFIG_FIXED_PRICE, bad, GridPriceSource.CONFIG_CURRENCY, "EUR"))
                            .getSeries().isPresent(),
                    is(false));
        }
    }

    @Test
    public void aBlankConfigurationValueDoesNotCountAsSet() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(1), new DecimalType(2));

        EnergyPriceSeries series = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_SCALE, "",
                        GridPriceSource.CONFIG_VAT_PERCENT, " ", GridPriceSource.CONFIG_TARIFF_PERIODS, List.of(),
                        GridPriceSource.CONFIG_FIXED_FEE, ""))
                .getSeries().orElseThrow();

        assertThat(series.values().valueAt(0), is(1.0));
    }

    @Test
    public void anInvalidPipelineIsReportedAsNoSeriesInsteadOfAnException() {
        FakeStore store = aDayOfHourlyPrices(new DecimalType(1), new DecimalType(2));

        GridPriceSource provider = source(store,
                Map.of(GridPriceSource.CONFIG_ITEM, ITEM, GridPriceSource.CONFIG_PIPELINE, List.of("vat=-200")));

        assertThat(provider.getSeries().isPresent(), is(false));
    }

    @Test
    public void theOrderOfFeeAndVatIsAskedForOnlyWhenItChangesThePrice() {
        List<String> warnings = new ArrayList<>();
        GridPriceSource.GridPriceConfiguration.fromProperties(
                Map.of(GridPriceSource.CONFIG_VAT_PERCENT, "0", GridPriceSource.CONFIG_FIXED_FEE, "0.14"),
                warnings::add);
        assertThat(warnings, is(empty()));

        GridPriceSource.GridPriceConfiguration.fromProperties(
                Map.of(GridPriceSource.CONFIG_VAT_PERCENT, "21", GridPriceSource.CONFIG_FIXED_FEE, "0.14"),
                warnings::add);
        assertThat(warnings, hasSize(1));
        assertThat(warnings.get(0), containsString("order"));
    }
}
