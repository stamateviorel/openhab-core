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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.history.dto.EnergyHistoryBucketDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;
import org.openhab.core.storage.Storage;

import com.google.gson.Gson;

/**
 * Test class for {@link RolledHistory}: what it answers from kept hours is what the calculator computes from the
 * persisted values.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RolledHistoryTest {

    private static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");
    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");
    private static final String SERVICE = "influxdb";

    private final Map<String, List<PowerSample>> samples = new HashMap<>();
    private final Map<String, List<EnergySample>> meters = new HashMap<>();
    private final AtomicInteger reads = new AtomicInteger();
    private final List<Long> requestedDays = new ArrayList<>();
    private RollupStore store = new RollupStore(null);
    private @Nullable EnergyPriceRegistry prices;
    private @Nullable StoredForecast storedForecast;

    private final PowerHistory history = new PowerHistory() {
        @Override
        public List<PowerSample> read(String itemName, Instant from, Instant to) {
            reads.incrementAndGet();
            List<PowerSample> out = new ArrayList<>();
            PowerSample before = null;
            for (PowerSample sample : samples.getOrDefault(itemName, List.of())) {
                if (sample.time().isBefore(from)) {
                    before = sample;
                } else if (!sample.time().isAfter(to)) {
                    out.add(sample);
                }
            }
            if (before != null) {
                out.add(0, before);
            }
            return out;
        }

        @Override
        public List<EnergySample> readEnergy(String itemName, Instant from, Instant to) {
            reads.incrementAndGet();
            List<EnergySample> out = new ArrayList<>();
            EnergySample before = null;
            for (EnergySample sample : meters.getOrDefault(itemName, List.of())) {
                if (sample.time().isBefore(from)) {
                    before = sample;
                } else if (!sample.time().isAfter(to)) {
                    out.add(sample);
                }
            }
            if (before != null) {
                out.add(0, before);
            }
            return out;
        }
    };

    @BeforeEach
    public void setUp() {
        samples.clear();
        meters.clear();
        reads.set(0);
        requestedDays.clear();
        store = new RollupStore(null);
        prices = null;
        storedForecast = null;
    }

    private EnergyHistoryCalculator calculator() {
        return new EnergyHistoryCalculator(BRUSSELS, history, prices, null, storedForecast);
    }

    private RolledHistory rolled() {
        return new RolledHistory(calculator(), BRUSSELS, SERVICE, store, (service, days) -> requestedDays.addAll(days));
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

    private static EnergyConsumer car() {
        return EnergyConsumer.of("car", "Car_Switch", SimpleProfile.plain(), 5).withMeasurement("CarPower");
    }

    private static EnergyConsumer heater() {
        return EnergyConsumer.of("heater", "Heater_Switch", SimpleProfile.plain(), 5).withMeter("HeaterTotal");
    }

    private List<EnergyParticipant> house() {
        return List.of(grid(), pv(), battery(), car(), heater());
    }

    private static long day(String instant) {
        return Math.floorDiv(Instant.parse(instant).getEpochSecond(), 86_400L);
    }

    /** Changing values over the given days: the grid imports and exports, there is sun by day, the car sometimes. */
    private void fill(String from, int days) {
        Random random = new Random(7);
        Instant start = Instant.parse(from);
        double heater = 10;
        for (Instant at = start; at.isBefore(
                start.plus(Duration.ofDays(days))); at = at.plus(Duration.ofMinutes(5 + random.nextInt(40)))) {
            int hour = (int) (at.getEpochSecond() / 3600 % 24);
            boolean sun = hour >= 7 && hour <= 16;
            add("Grid", at, random.nextInt(20) == 0 ? null : (random.nextInt(4000) - 2000.0));
            add("Pv", at, sun ? random.nextInt(5000) * 1.0 : 0.0);
            add("Bat", at, random.nextInt(3000) - 1500.0);
            add("CarPower", at, random.nextInt(3) == 0 ? 7000.0 : 0.0);
            heater += random.nextDouble() * 0.3;
            meterList("HeaterTotal").add(new EnergySample(at, heater));
        }
    }

    private List<EnergySample> meterList(String item) {
        List<EnergySample> list = meters.get(item);
        if (list == null) {
            list = new ArrayList<>();
            meters.put(item, list);
        }
        return list;
    }

    private RollupChunk chunk(long day) {
        RollupChunk chunk = store.get(SERVICE, day);
        if (chunk == null) {
            throw new AssertionError("no chunk for day " + day);
        }
        return chunk;
    }

    private void add(String item, Instant at, @Nullable Double watts) {
        List<PowerSample> list = samples.get(item);
        if (list == null) {
            list = new ArrayList<>();
            samples.put(item, list);
        }
        list.add(new PowerSample(at, watts));
    }

    private void rollAll(Collection<EnergyParticipant> participants, String from, String to, Instant now) {
        RolledHistory.Rolling rolling = rolled().rolling(participants);
        for (long day = day(from); day <= day(to); day++) {
            rolling.roll(day, now);
        }
    }

    private void assertSameFigures(EnergyHistoryDTO expected, EnergyHistoryDTO actual) {
        assertThat(actual.buckets, hasSize(expected.buckets.size()));
        for (int i = 0; i < expected.buckets.size(); i++) {
            EnergyHistoryBucketDTO e = expected.buckets.get(i);
            EnergyHistoryBucketDTO a = actual.buckets.get(i);
            assertThat(a.start, is(e.start));
            assertThat(a.end, is(e.end));
            assertThat("partial " + e.start, a.partial, is(e.partial));
            assertThat("pending " + e.start, a.pending, is(false));
            same("gridImport " + e.start, e.gridImport, a.gridImport);
            same("gridExport " + e.start, e.gridExport, a.gridExport);
            same("solar " + e.start, e.solar, a.solar);
            same("charge " + e.start, e.batteryCharge, a.batteryCharge);
            same("discharge " + e.start, e.batteryDischarge, a.batteryDischarge);
            same("cost " + e.start, e.cost, a.cost);
            same("compensation " + e.start, e.compensation, a.compensation);
            assertThat(a.consumers.keySet(), is(e.consumers.keySet()));
            e.consumers.forEach((id, value) -> same(id + " " + e.start, value, a.consumers.get(id)));
        }
        same("total gridImport", expected.totals.gridImport, actual.totals.gridImport);
        same("total gridExport", expected.totals.gridExport, actual.totals.gridExport);
        same("total solar", expected.totals.solar, actual.totals.solar);
        same("total cost", expected.totals.cost, actual.totals.cost);
        same("total compensation", expected.totals.compensation, actual.totals.compensation);
        assertThat(actual.totals.currency, is(expected.totals.currency));
        assertThat(actual.totals.consumers.keySet(), is(expected.totals.consumers.keySet()));
        expected.totals.consumers.forEach((id, value) -> same("total " + id, value, actual.totals.consumers.get(id)));
        assertThat(actual.consumers.size(), is(expected.consumers.size()));
        assertThat(actual.interval, is(expected.interval));
    }

    private static void same(String what, @Nullable Double expected, @Nullable Double actual) {
        if (expected == null || actual == null) {
            assertThat(what, actual, is(expected));
        } else {
            // the hours are kept to a hundredth of a Wh, a few hundred of them add up to a few tenths of a Wh
            assertEquals(expected, actual, 0.005, what);
        }
    }

    private void assertEqualsDirect(Collection<EnergyParticipant> participants, String from, String to,
            HistoryInterval interval) {
        EnergyHistoryDTO direct = calculator().compute(participants, Instant.parse(from), Instant.parse(to), interval,
                NOW);
        reads.set(0);
        EnergyHistoryDTO viaRollups = rolled().compute(participants, Instant.parse(from), Instant.parse(to), interval,
                NOW);
        assertThat("answered from the kept hours", reads.get(), is(0));
        assertThat(viaRollups.incomplete, is(false));
        assertSameFigures(direct, viaRollups);
    }

    @Test
    public void anHourRolledBeforeTheForecastCouldBeReadGetsItOnceItCan() {
        add("Pv", Instant.parse("2026-12-04T00:00:00Z"), 1000.0);
        Instant now = Instant.parse("2026-12-04T12:00:00Z");
        List<EnergyParticipant> pv = List.of(pv());
        Instant from = Instant.parse("2026-12-04T09:00:00Z");
        Instant to = Instant.parse("2026-12-04T11:00:00Z");

        // the store was not bound yet: the hours are rolled up without a forecast
        storedForecast = (start, end) -> Optional.empty();
        assertThat(rolled().compute(pv, from, to, HistoryInterval.HOUR, now).buckets.get(0).solarForecast,
                is(nullValue()));

        storedForecast = (start, end) -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "item:F",
                Units.WATT, now, SlotSeries.hourly(from, 2000, 4000)));
        EnergyHistoryDTO dto = rolled().compute(pv, from, to, HistoryInterval.HOUR, now);

        assertThat(dto.buckets.get(0).solarForecast, is(2.0));
        assertThat(dto.buckets.get(1).solarForecast, is(4.0));
    }

    @Test
    public void whatAGeneratorDeliveredIsKeptWithTheRolledHours() {
        add("Grid", Instant.parse("2026-12-01T00:00:00Z"), -1000.0);
        add("Genset", Instant.parse("2026-12-01T00:00:00Z"), 2000.0);
        Instant now = Instant.parse("2026-12-04T12:00:00Z");
        Instant from = Instant.parse("2026-12-02T09:00:00Z");
        Instant to = Instant.parse("2026-12-02T11:00:00Z");
        List<EnergyParticipant> site = List.of(grid(), EnergyProvider.of("genset", "Genset", ProviderRole.GENERATOR));
        rolled().compute(site, from, to, HistoryInterval.HOUR, now);
        int before = reads.get();

        EnergyHistoryDTO stored = rolled().compute(site, from, to, HistoryInterval.HOUR, now);

        assertThat(reads.get(), is(before));
        assertThat(stored.buckets.get(0).production, is(2.0));
        assertThat(stored.buckets.get(0).home, is(3.0));
        assertThat(stored.totals.production, is(4.0));
    }

    @Test
    public void anOldHourWithoutAForecastIsNotIntegratedAgain() {
        add("Pv", Instant.parse("2026-12-01T00:00:00Z"), 1000.0);
        Instant now = Instant.parse("2026-12-04T12:00:00Z");
        Instant from = Instant.parse("2026-12-02T09:00:00Z");
        Instant to = Instant.parse("2026-12-02T11:00:00Z");
        storedForecast = (start, end) -> Optional.empty();
        rolled().compute(List.of(pv()), from, to, HistoryInterval.HOUR, now);
        int before = reads.get();

        rolled().compute(List.of(pv()), from, to, HistoryInterval.HOUR, now);

        assertThat(reads.get(), is(before));
    }

    @Test
    public void theForecastOfAClosedHourIsKeptWithItsFigures() {
        add("Pv", Instant.parse("2026-12-04T00:00:00Z"), 1000.0);
        storedForecast = (from, to) -> Optional.of(ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "item:F",
                Units.WATT, NOW, SlotSeries.hourly(Instant.parse("2026-12-04T09:00:00Z"), 2000, 4000)));

        EnergyHistoryDTO dto = rolled().compute(List.of(pv()), Instant.parse("2026-12-04T09:00:00Z"),
                Instant.parse("2026-12-04T11:00:00Z"), HistoryInterval.HOUR, NOW);
        assertThat(dto.buckets.get(0).solarForecast, is(2.0));
        assertThat(dto.buckets.get(1).solarForecast, is(4.0));

        // the figures of the second answer come from the kept hours: the forecast is gone from the store by now
        storedForecast = (from, to) -> Optional.empty();
        dto = rolled().compute(List.of(pv()), Instant.parse("2026-12-04T09:00:00Z"),
                Instant.parse("2026-12-04T11:00:00Z"), HistoryInterval.DAY, NOW);
        assertThat(dto.buckets.get(0).solarForecast, is(6.0));
        assertThat(dto.totals.solarForecast, is(6.0));
    }

    @Test
    public void aMonthByDayIsTheSumOfItsHoursAsTheCalculatorIntegratesThem() {
        fill("2026-10-25T00:00:00Z", 45);
        rollAll(house(), "2026-10-25T00:00:00Z", "2026-12-08T00:00:00Z", NOW);

        assertEqualsDirect(house(), "2026-11-01T00:00:00+01:00", "2026-12-01T00:00:00+01:00", HistoryInterval.DAY);
    }

    @Test
    public void aYearByMonthAndADayByHourAreToo() {
        fill("2026-10-25T00:00:00Z", 45);
        rollAll(house(), "2026-10-25T00:00:00Z", "2026-12-31T00:00:00Z", NOW);

        assertEqualsDirect(house(), "2026-11-01T00:00:00+01:00", "2027-01-01T00:00:00+01:00", HistoryInterval.MONTH);
        assertEqualsDirect(house(), "2026-11-10T00:00:00+01:00", "2026-11-11T00:00:00+01:00", HistoryInterval.HOUR);
    }

    @Test
    public void theDayOfTheSpringChangeHas23HoursAndTheDayOfTheAutumnChange25() {
        fill("2026-03-26T00:00:00Z", 8);
        fill("2026-10-23T00:00:00Z", 8);
        rollAll(house(), "2026-03-26T00:00:00Z", "2026-04-03T00:00:00Z", NOW);
        rollAll(house(), "2026-10-23T00:00:00Z", "2026-10-31T00:00:00Z", NOW);

        assertEqualsDirect(house(), "2026-03-27T00:00:00+01:00", "2026-04-01T00:00:00+02:00", HistoryInterval.DAY);
        assertEqualsDirect(house(), "2026-10-24T00:00:00+02:00", "2026-10-29T00:00:00+01:00", HistoryInterval.DAY);
        assertEqualsDirect(house(), "2026-03-29T00:00:00+01:00", "2026-03-30T00:00:00+02:00", HistoryInterval.HOUR);
        assertEqualsDirect(house(), "2026-10-25T00:00:00+02:00", "2026-10-26T00:00:00+01:00", HistoryInterval.HOUR);
        EnergyHistoryDTO spring = rolled().compute(house(), Instant.parse("2026-03-29T00:00:00+01:00"),
                Instant.parse("2026-03-30T00:00:00+02:00"), HistoryInterval.HOUR, NOW);
        assertThat(spring.buckets, hasSize(23));
    }

    @Test
    public void aRangeThatDoesNotStartOrEndOnAnHourIsCutLikeTheCalculatorCutsIt() {
        fill("2026-11-01T00:00:00Z", 5);
        rollAll(house(), "2026-11-01T00:00:00Z", "2026-11-06T00:00:00Z", NOW);
        Instant from = Instant.parse("2026-11-02T10:20:00Z");
        Instant to = Instant.parse("2026-11-04T14:50:30Z");

        EnergyHistoryDTO direct = calculator().compute(house(), from, to, HistoryInterval.DAY, NOW);
        EnergyHistoryDTO viaRollups = rolled().compute(house(), from, to, HistoryInterval.DAY, NOW);

        assertSameFigures(direct, viaRollups);
        assertThat(viaRollups.buckets.get(0).partial, is(true));
    }

    @Test
    public void gapsAndValuesThatAreNotKnownAreAsInTheCalculator() {
        add("Grid", Instant.parse("2026-11-03T05:30:00Z"), -1000.0);
        add("Grid", Instant.parse("2026-11-03T08:10:00Z"), null);
        add("Grid", Instant.parse("2026-11-03T09:40:00Z"), 2500.0);
        add("Pv", Instant.parse("2026-11-03T07:00:00Z"), 3000.0);
        List<EnergyParticipant> participants = List.of(grid(), pv());
        rollAll(participants, "2026-11-02T00:00:00Z", "2026-11-05T00:00:00Z", NOW);
        Instant from = Instant.parse("2026-11-02T00:00:00Z");
        Instant to = Instant.parse("2026-11-05T00:00:00Z");

        EnergyHistoryDTO direct = calculator().compute(participants, from, to, HistoryInterval.HOUR, NOW);
        EnergyHistoryDTO viaRollups = rolled().compute(participants, from, to, HistoryInterval.HOUR, NOW);

        assertSameFigures(direct, viaRollups);
        assertThat(viaRollups.warnings, hasItem("Grid: span(s) without a known value"));
        assertThat(viaRollups.buckets.get(0).gridImport, is(nullValue()));
        assertThat(viaRollups.buckets.get(30).gridImport, is(notNullValue()));
    }

    @Test
    public void importAndExportAreSplitFromTheSumOfTheGridPowerAndNotFromEachProvider() {
        add("GridA", Instant.parse("2026-11-03T00:00:00Z"), -3000.0);
        add("GridB", Instant.parse("2026-11-03T00:00:00Z"), 1000.0);
        add("GridB", Instant.parse("2026-11-03T00:30:00Z"), 4000.0);
        List<EnergyParticipant> participants = List.of(EnergyProvider.of("a", "GridA", ProviderRole.GRID),
                EnergyProvider.of("b", "GridB", ProviderRole.GRID));
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-04T00:00:00Z", NOW);

        EnergyHistoryDTO dto = rolled().compute(participants, Instant.parse("2026-11-03T00:00:00Z"),
                Instant.parse("2026-11-03T01:00:00Z"), HistoryInterval.HOUR, NOW);

        // first half hour: 2 kW in; the second: 1 kW out
        assertThat(dto.totals.gridImport, is(1.0));
        assertThat(dto.totals.gridExport, is(0.5));
    }

    @Test
    public void countersAreKeptToo() {
        for (int day = 1; day <= 3; day++) {
            for (int hour = 0; hour < 24; hour += 2) {
                String time = String.format("2026-11-%02dT%02d:10:00Z", day, hour);
                meterList("PvTotal").add(new EnergySample(Instant.parse(time), 100.0 + (day * 24 + hour) * 0.7));
            }
        }
        List<EnergyParticipant> participants = List.of(grid(), pv().withMeters("PvTotal", null));
        add("Grid", Instant.parse("2026-11-01T00:00:00Z"), -500.0);
        rollAll(participants, "2026-11-01T00:00:00Z", "2026-11-04T00:00:00Z", NOW);
        Instant from = Instant.parse("2026-11-01T00:00:00Z");
        Instant to = Instant.parse("2026-11-04T00:00:00Z");

        EnergyHistoryDTO direct = calculator().compute(participants, from, to, HistoryInterval.DAY, NOW);
        EnergyHistoryDTO viaRollups = rolled().compute(participants, from, to, HistoryInterval.DAY, NOW);

        assertSameFigures(direct, viaRollups);
        assertThat(viaRollups.totals.solar, is(greaterThan(0.0)));
    }

    private static EnergyPriceSeries price(Instant first, PriceDirection direction, double... values) {
        return EnergyPriceSeries.of(first, Duration.ofHours(1), EnergyPriceUnits.currency("EUR"), Units.KILOWATT_HOUR,
                BRUSSELS, direction, values);
    }

    @Test
    public void pricesAreKeptAndChangedPricesAreRolledUpAgain() throws PriceCompositionException {
        add("Grid", Instant.parse("2026-11-03T00:00:00Z"), -2000.0);
        add("Grid", Instant.parse("2026-11-03T06:00:00Z"), 3000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        Instant first = Instant.parse("2026-11-03T00:00:00Z");
        when(registry.effectiveConsumptionPrice())
                .thenReturn(price(first, PriceDirection.CONSUMPTION, 0.20, 0.40, 0.10, 0.25));
        when(registry.feedInPrice()).thenReturn(Optional.of(price(first, PriceDirection.FEED_IN, 0.05, 0.10)));
        prices = registry;
        List<EnergyParticipant> participants = List.of(grid());
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-03T00:00:00Z", NOW);

        assertEqualsDirect(participants, "2026-11-03T00:00:00Z", "2026-11-04T00:00:00Z", HistoryInterval.HOUR);

        when(registry.effectiveConsumptionPrice()).thenReturn(price(first, PriceDirection.CONSUMPTION, 0.50));
        Instant to = first.plus(Duration.ofDays(1));
        EnergyHistoryDTO direct = calculator().compute(participants, first, to, HistoryInterval.HOUR, NOW);
        EnergyHistoryDTO viaRollups = rolled().compute(participants, first, to, HistoryInterval.HOUR, NOW);

        assertThat("the dearer prices are not served from the old hours", viaRollups.totals.cost,
                is(direct.totals.cost));
        assertThat(viaRollups.totals.cost, is(greaterThan(0.0)));
    }

    @Test
    public void theHourThatIsGoingOnIsComputedAndNotKept() {
        fill("2026-12-01T00:00:00Z", 2);
        Instant now = Instant.parse("2026-12-02T10:20:00Z");
        rollAll(house(), "2026-12-01T00:00:00Z", "2026-12-02T00:00:00Z", now);
        Instant from = Instant.parse("2026-12-02T00:00:00Z");
        Instant to = Instant.parse("2026-12-03T00:00:00Z");

        EnergyHistoryDTO viaRollups = rolled().compute(house(), from, to, HistoryInterval.HOUR, now);
        EnergyHistoryDTO direct = calculator().compute(house(), from, to, HistoryInterval.HOUR, now);

        assertSameFigures(direct, viaRollups);
        RollupChunk chunk = chunk(day("2026-12-02T00:00:00Z"));
        assertThat(chunk.present[9], is(true));
        assertThat("the hour from 10:00 is not over", chunk.present[10], is(false));
        assertThat(viaRollups.buckets.get(10).partial, is(true));
    }

    @Test
    public void whenManyHoursAreMissingTheResponseSaysSoAndAsksForThem() {
        fill("2026-10-01T00:00:00Z", 90);
        EnergyHistoryDTO dto = rolled().compute(house(), Instant.parse("2026-10-01T00:00:00+02:00"),
                Instant.parse("2026-12-01T00:00:00+01:00"), HistoryInterval.MONTH, NOW);

        assertThat(dto.incomplete, is(true));
        assertThat(dto.buckets.get(0).pending, is(true));
        assertThat(dto.buckets.get(1).pending, is(true));
        assertThat(requestedDays, hasSize(greaterThan(55)));
        assertThat("nothing was integrated for it", reads.get(), is(0));
    }

    @Test
    public void aFewMissingHoursAreComputedForTheRequestAndKept() {
        fill("2026-11-01T00:00:00Z", 3);
        Instant from = Instant.parse("2026-11-02T00:00:00Z");
        Instant to = Instant.parse("2026-11-03T00:00:00Z");

        EnergyHistoryDTO first = rolled().compute(house(), from, to, HistoryInterval.HOUR, NOW);
        assertThat(first.incomplete, is(false));
        assertThat(reads.get(), is(greaterThan(0)));
        reads.set(0);

        EnergyHistoryDTO second = rolled().compute(house(), from, to, HistoryInterval.HOUR, NOW);

        assertThat(reads.get(), is(0));
        assertSameFigures(first, second);
    }

    private RollupWarmer.Source source() {
        return new RollupWarmer.Source() {
            @Override
            public @Nullable String defaultServiceId() {
                return SERVICE;
            }

            @Override
            public RollupWarmer.@Nullable Rolling rolling(String serviceId) {
                return rolled().rolling(house());
            }

            @Override
            public void purge(long beforeEpochDay) {
                store.purgeBefore(beforeEpochDay);
            }
        };
    }

    @Test
    public void theWarmerFillsTheHoursUntilTheResponseIsWhole() {
        fill("2026-10-01T00:00:00Z", 70);
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        RollupWarmer warmer = new RollupWarmer(source(), Clock.systemUTC());
        Instant from = Instant.parse("2026-10-01T00:00:00+02:00");
        Instant to = Instant.parse("2026-12-01T00:00:00+01:00");

        EnergyHistoryDTO partial = rolled().compute(house(), from, to, HistoryInterval.MONTH, now);
        assertThat(partial.incomplete, is(true));
        warmer.request(SERVICE, requestedDays);
        int steps = 0;
        while (warmer.step(now) && steps < 2000) {
            steps++;
        }

        EnergyHistoryDTO whole = rolled().compute(house(), from, to, HistoryInterval.MONTH, now);
        assertThat(whole.incomplete, is(false));
        assertThat(steps, is(lessThan(2000)));
        assertSameFigures(calculator().compute(house(), from, to, HistoryInterval.MONTH, now), whole);
        warmer.close();
    }

    @Test
    public void theWarmerDoesTheDaysAskedForFirstAndStopsWhereTheDataBegins() {
        fill("2026-11-20T00:00:00Z", 10);
        Instant now = Instant.parse("2026-12-05T12:00:00Z");
        RollupWarmer warmer = new RollupWarmer(source(), Clock.systemUTC());
        long asked = day("2026-11-22T00:00:00Z");

        warmer.request(SERVICE, List.of(asked));
        warmer.step(now);

        assertThat(store.get(SERVICE, asked), is(notNullValue()));
        assertThat(store.get(SERVICE, asked + 12), is(nullValue()));

        int steps = 1;
        while (warmer.step(now) && steps < 1000) {
            steps++;
        }
        assertThat("the sweep gave up after the empty days before the data", steps,
                is(lessThan(RollupWarmer.EMPTY_STREAK + 40)));
        long first = day("2026-11-20T00:00:00Z");
        assertThat(store.get(SERVICE, first - 1), is(notNullValue()));
        assertThat(store.get(SERVICE, first - RollupWarmer.EMPTY_STREAK - 5), is(nullValue()));
        warmer.close();
    }

    @Test
    public void whatWasRolledUpSurvivesARestart() {
        fill("2026-10-25T00:00:00Z", 45);
        Map<String, String> json = new HashMap<>();
        store = new RollupStore(new JsonStorage(json));
        rollAll(house(), "2026-10-25T00:00:00Z", "2026-12-08T00:00:00Z", NOW);
        assertThat(json.keySet(), hasSize(greaterThan(40)));
        assertThat("bounded: a day is a few kilobytes", json.values().iterator().next().length(), is(lessThan(8_000)));
        Instant from = Instant.parse("2026-11-01T00:00:00+01:00");
        Instant to = Instant.parse("2026-12-01T00:00:00+01:00");
        EnergyHistoryDTO before = rolled().compute(house(), from, to, HistoryInterval.DAY, NOW);

        store = new RollupStore(new JsonStorage(json));
        reads.set(0);
        EnergyHistoryDTO after = rolled().compute(house(), from, to, HistoryInterval.DAY, NOW);

        assertThat(reads.get(), is(0));
        assertThat(after.incomplete, is(false));
        assertSameFigures(before, after);
    }

    @Test
    public void changingTheDeclarationsOfTheParticipantsInvalidatesTheKeptHours() {
        fill("2026-11-01T00:00:00Z", 3);
        rollAll(house(), "2026-11-01T00:00:00Z", "2026-11-04T00:00:00Z", NOW);
        List<EnergyParticipant> inverted = List.of(grid().inverted(), pv(), battery(), car(), heater());
        Instant from = Instant.parse("2026-11-02T00:00:00Z");
        Instant to = Instant.parse("2026-11-03T00:00:00Z");

        EnergyHistoryDTO viaRollups = rolled().compute(inverted, from, to, HistoryInterval.HOUR, NOW);
        EnergyHistoryDTO direct = calculator().compute(inverted, from, to, HistoryInterval.HOUR, NOW);

        assertSameFigures(direct, viaRollups);
        assertThat(rolled().rolling(house()).isDue(day("2026-11-03T00:00:00Z"), NOW), is(false));

        List<EnergyParticipant> otherCar = List.of(grid(), pv(), battery(), car().withMeasurement("Other"), heater());
        reads.set(0);
        rolled().compute(otherCar, from, to, HistoryInterval.HOUR, NOW);
        assertThat(reads.get(), is(greaterThan(0)));
    }

    @Test
    public void warningsAboutTheDataAreKeptAndWarningsAboutThePricesAreNot() throws PriceCompositionException {
        add("Grid", Instant.parse("2026-11-03T00:00:00Z"), -2000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice())
                .thenThrow(new PriceCompositionException(PricePlaneCondition.COMPOSITION_UNCONFIGURED, "no tariff"));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;
        List<EnergyParticipant> participants = List.of(grid(), pv());
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-03T00:00:00Z", NOW);
        RollupChunk chunk = chunk(day("2026-11-03T00:00:00Z"));

        assertThat(List.of(chunk.warnings[0]), hasItem("Pv: no persisted values in the range"));
        assertThat(List.of(chunk.warnings[0]), not(hasItem(org.hamcrest.Matchers.startsWith("No import price"))));

        EnergyHistoryDTO dto = rolled().compute(participants, Instant.parse("2026-11-03T00:00:00Z"),
                Instant.parse("2026-11-04T00:00:00Z"), HistoryInterval.DAY, NOW);
        assertThat(dto.warnings, hasItem("No import price: no tariff"));
        assertThat(dto.warnings, hasItem("Pv: no persisted values in the range"));
    }

    @Test
    public void aWarningAboutOneHourIsNotReportedForTheOtherHoursOfTheDay() {
        add("Grid", Instant.parse("2026-11-03T00:00:00Z"), -2000.0);
        add("Pv", Instant.parse("2026-11-03T00:00:00Z"), 0.0);
        List<EnergyParticipant> participants = List.of(grid(), pv());
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-03T00:00:00Z", NOW);
        RollupChunk chunk = chunk(day("2026-11-03T00:00:00Z"));
        chunk.warnings[5] = new String[] { "Pv: no persisted values in the range" };

        EnergyHistoryDTO others = rolled().compute(participants, Instant.parse("2026-11-03T06:00:00Z"),
                Instant.parse("2026-11-03T12:00:00Z"), HistoryInterval.HOUR, NOW);
        EnergyHistoryDTO withIt = rolled().compute(participants, Instant.parse("2026-11-03T05:00:00Z"),
                Instant.parse("2026-11-03T06:00:00Z"), HistoryInterval.HOUR, NOW);

        assertThat(others.warnings, not(hasItem("Pv: no persisted values in the range")));
        assertThat(withIt.warnings, hasItem("Pv: no persisted values in the range"));
    }

    @Test
    public void aDayIsTheSumOfItsHoursWhenTheInverterDrawsAtNight() {
        add("Grid", Instant.parse("2026-11-03T00:00:00Z"), -1000.0);
        add("Pv", Instant.parse("2026-11-03T00:00:00Z"), -20.0);
        add("Pv", Instant.parse("2026-11-03T10:00:00Z"), 1500.0);
        add("Pv", Instant.parse("2026-11-03T14:00:00Z"), -20.0);
        List<EnergyParticipant> participants = List.of(grid(), pv());
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-03T00:00:00Z", NOW);
        Instant from = Instant.parse("2026-11-03T00:00:00Z");
        Instant to = Instant.parse("2026-11-04T00:00:00Z");

        EnergyHistoryDTO day = rolled().compute(participants, from, to, HistoryInterval.DAY, NOW);
        EnergyHistoryDTO hours = rolled().compute(participants, from, to, HistoryInterval.HOUR, NOW);

        double solar = hours.buckets.stream().mapToDouble(b -> b.solar == null ? 0 : b.solar).sum();
        double home = hours.buckets.stream().mapToDouble(b -> b.home == null ? 0 : b.home).sum();
        double daySolar = day.buckets.stream().mapToDouble(b -> b.solar == null ? 0 : b.solar).sum();
        double dayHome = day.buckets.stream().mapToDouble(b -> b.home == null ? 0 : b.home).sum();
        assertThat(solar, is(closeTo(6.0, 0.0001)));
        assertThat(daySolar, is(closeTo(solar, 0.0001)));
        assertThat(dayHome, is(closeTo(home, 0.0001)));
    }

    @Test
    public void daysOlderThanTheRetentionAreDropped() {
        fill("2026-11-01T00:00:00Z", 2);
        rollAll(house(), "2026-11-01T00:00:00Z", "2026-11-02T00:00:00Z", NOW);
        long day = day("2026-11-01T00:00:00Z");

        store.purgeBefore(day + 1);

        assertThat(store.get(SERVICE, day), is(nullValue()));
        assertThat(store.get(SERVICE, day + 1), is(notNullValue()));
    }

    /** A {@link Storage} that keeps JSON, as the storage of the site does. */
    private static final class JsonStorage implements Storage<RollupChunk> {

        private final Map<String, String> json;
        private final Gson gson = new Gson();

        JsonStorage(Map<String, String> json) {
            this.json = json;
        }

        @Override
        public @Nullable RollupChunk put(String key, @Nullable RollupChunk value) {
            json.put(key, gson.toJson(value));
            return null;
        }

        @Override
        public @Nullable RollupChunk remove(String key) {
            json.remove(key);
            return null;
        }

        @Override
        public boolean containsKey(String key) {
            return json.containsKey(key);
        }

        @Override
        public @Nullable RollupChunk get(String key) {
            String value = json.get(key);
            return value == null ? null : gson.fromJson(value, RollupChunk.class);
        }

        @Override
        public Collection<String> getKeys() {
            return new ArrayList<>(json.keySet());
        }

        @Override
        public Collection<@Nullable RollupChunk> getValues() {
            List<@Nullable RollupChunk> values = new ArrayList<>();
            json.keySet().forEach(key -> values.add(get(key)));
            return values;
        }
    }

    @Test
    public void aDayOfRolledHoursValuesItsSelfConsumedSolarHourByHour() throws PriceCompositionException {
        Instant first = Instant.parse("2026-11-03T10:00:00Z");
        add("Grid", first, 1000.0);
        add("Pv", first, 3000.0);
        add("Pv", first.plus(Duration.ofHours(2)), 0.0);
        add("Grid", first.plus(Duration.ofHours(2)), -1000.0);
        EnergyPriceRegistry registry = mock(EnergyPriceRegistry.class);
        when(registry.effectiveConsumptionPrice())
                .thenReturn(price(first, PriceDirection.CONSUMPTION, 0.20, 0.40, 0.30, 0.30));
        when(registry.feedInPrice()).thenReturn(Optional.empty());
        prices = registry;
        List<EnergyParticipant> participants = List.of(grid(), pv());
        rollAll(participants, "2026-11-03T00:00:00Z", "2026-11-03T00:00:00Z", NOW);
        Instant from = first;
        Instant to = first.plus(Duration.ofHours(4));

        EnergyHistoryDTO byDay = rolled().compute(participants, from, to, HistoryInterval.DAY, NOW);
        EnergyHistoryDTO byHour = rolled().compute(participants, from, to, HistoryInterval.HOUR, NOW);
        EnergyHistoryDTO direct = calculator().compute(participants, from, to, HistoryInterval.HOUR, NOW);

        assertThat(byDay.buckets.get(0).saved.selfConsumedSolar, is(4.0));
        assertThat(byDay.buckets.get(0).saved.selfConsumption, is(1.2));
        assertThat(byDay.totals.saved.selfConsumption, is(1.2));
        assertThat(byHour.totals.saved.selfConsumption, is(direct.totals.saved.selfConsumption));
        // 2 kWh bought at 0.30 against a mean of 0.30
        assertThat(byDay.totals.saved.loadShifting, is(0.0));
        assertThat(byHour.totals.saved.loadShifting, is(direct.totals.saved.loadShifting));
        assertThat(byDay.totals.saved.total, is(1.2));
    }
}
