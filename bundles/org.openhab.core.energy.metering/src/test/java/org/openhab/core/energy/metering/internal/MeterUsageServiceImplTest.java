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
package org.openhab.core.energy.metering.internal;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.metering.MeteringUnavailableException;
import org.openhab.core.energy.metering.dto.MeterBucketDTO;
import org.openhab.core.energy.metering.dto.MeterHistoryDTO;
import org.openhab.core.energy.metering.dto.MeterOverviewDTO;
import org.openhab.core.energy.metering.dto.MeterSeriesDTO;
import org.openhab.core.energy.metering.dto.MeterSummaryDTO;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.types.State;

/**
 * Tests the meter figures as a client gets them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class MeterUsageServiceImplTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Brussels");

    /** A Tuesday noon in winter time: local midnight is 23:00 UTC the day before. */
    private static final Instant NOW = Instant.parse("2026-03-10T11:00:00Z");

    private final InMemoryPersistence store = new InMemoryPersistence();
    private final Map<String, Item> items = new HashMap<>();
    private final List<Metadata> metadata = new ArrayList<>();
    private final PersistenceServiceRegistry persistence = mock(PersistenceServiceRegistry.class);

    private final NumberItem gas = new NumberItem("Number:Volume", "Gas", new TestUnits());

    private MeterUsageServiceImpl service = service(NOW);

    private MeterUsageServiceImpl service(Instant now) {
        MetadataRegistry metadataRegistry = mock(MetadataRegistry.class);
        when(metadataRegistry.getAll()).thenAnswer(call -> List.copyOf(metadata));
        ItemRegistry itemRegistry = mock(ItemRegistry.class);
        when(itemRegistry.get(anyString())).thenAnswer(call -> items.get(call.getArgument(0)));
        TimeZoneProvider zone = mock(TimeZoneProvider.class);
        when(zone.getTimeZone()).thenReturn(ZONE);
        return new MeterUsageServiceImpl(metadataRegistry, itemRegistry, persistence, zone, Clock.fixed(now, ZONE));
    }

    private static State cubicMetres(double value) {
        return new QuantityType<>(value, SIUnits.CUBIC_METRE);
    }

    @BeforeEach
    public void setUp() {
        when(persistence.getDefaultId()).thenReturn(InMemoryPersistence.ID);
        when(persistence.get(InMemoryPersistence.ID)).thenReturn(store);
        gas.setLabel("Gas");
        gas.setState(cubicMetres(1012));
        items.put("Gas", gas);
        metadata.add(new Metadata(new MetadataKey("meter", "Gas"), "gas", Map.of("price", 2)));
        // 1000 at new year, 1005 on the first of March, 1010 last midnight, 1011 at ten this morning
        store.put("Gas", "2025-12-31T22:00:00Z", cubicMetres(1000))
                .put("Gas", "2026-01-31T22:00:00Z", cubicMetres(1002))
                .put("Gas", "2026-02-28T22:30:00Z", cubicMetres(1005))
                .put("Gas", "2026-03-09T22:59:00Z", cubicMetres(1010))
                .put("Gas", "2026-03-10T09:00:00Z", cubicMetres(1011));
    }

    @Test
    public void theOverviewAddsTodayIntoTheMonthAndTheMonthIntoTheYear() throws MeteringUnavailableException {
        MeterOverviewDTO overview = service.getOverview(null);

        MeterSummaryDTO gas = overview.meters.get(0);
        assertThat(gas.meter.id, is("Gas"));
        assertThat(gas.meter.unit, is("m³"));
        assertThat(gas.state, is(1012.0));
        assertThat(gas.today.usage, is(closeTo(2, 1e-9)));
        assertThat(gas.month.usage, is(closeTo(7, 1e-9)));
        assertThat(gas.year.usage, is(closeTo(12, 1e-9)));
        assertThat(gas.year.cost, is(closeTo(24, 1e-9)));
    }

    private void declareAFlowThatFellSilent(Map<String, Object> configuration) {
        items.put("Tap", new NumberItem("Number:VolumetricFlowRate", "Tap", new TestUnits()));
        metadata.clear();
        metadata.add(new Metadata(new MetadataKey("meter", "Tap"), "water", configuration));
        // 6 l/min at 08:55 and 09:05 UTC, then nothing until 10:50, when the tap is reported closed
        store.put("Tap", "2026-03-10T08:55:00Z", new QuantityType<>(6, Units.LITRE_PER_MINUTE))
                .put("Tap", "2026-03-10T09:05:00Z", new QuantityType<>(6, Units.LITRE_PER_MINUTE))
                .put("Tap", "2026-03-10T10:50:00Z", new QuantityType<>(0, Units.LITRE_PER_MINUTE));
    }

    private List<MeterBucketDTO> hoursFromNineToEleven() throws MeteringUnavailableException {
        return service.getHistory(Instant.parse("2026-03-10T09:00:00Z"), NOW, "hour", null).meters.get(0).buckets;
    }

    @Test
    public void aFlowHoldsAcrossAGapWhenNoMaxAgeIsDeclared() throws MeteringUnavailableException {
        declareAFlowThatFellSilent(Map.of("reading", "flow", "unit", "l"));

        List<MeterBucketDTO> hours = hoursFromNineToEleven();

        assertThat(hours.get(0).usage, is(closeTo(360, 1e-6)));
        assertThat(hours.get(1).usage, is(closeTo(300, 1e-6)));
    }

    @Test
    public void aFlowIsNotBookedPastItsMaxAge() throws MeteringUnavailableException {
        declareAFlowThatFellSilent(Map.of("reading", "flow", "unit", "l", "maxAge", "15 m"));

        List<MeterBucketDTO> hours = hoursFromNineToEleven();

        // 09:00 to 09:20, the 15 minutes the reading of 09:05 holds
        assertThat(hours.get(0).usage, is(closeTo(120, 1e-6)));
        // only the ten minutes from 10:50 are known, and nothing ran in them
        assertThat(hours.get(1).usage, is(closeTo(0, 1e-6)));
    }

    @Test
    public void aSpanNoReadingReachesTellsNothing() throws MeteringUnavailableException {
        declareAFlowThatFellSilent(Map.of("reading", "flow", "unit", "l", "maxAge", "15 m"));

        List<MeterBucketDTO> hour = service.getHistory(Instant.parse("2026-03-10T09:30:00Z"),
                Instant.parse("2026-03-10T10:00:00Z"), "hour", null).meters.get(0).buckets;

        assertThat(hour.get(0).usage, is(nullValue()));
    }

    @Test
    public void onNewYearsDayTheThreeFiguresAreTheSame() throws MeteringUnavailableException {
        service = service(Instant.parse("2026-01-01T09:00:00Z"));
        gas.setState(cubicMetres(1001.5));

        MeterSummaryDTO gas = service.getOverview(null).meters.get(0);

        assertThat(gas.today.usage, is(closeTo(1.5, 1e-9)));
        assertThat(gas.month.usage, is(closeTo(1.5, 1e-9)));
        assertThat(gas.year.usage, is(closeTo(1.5, 1e-9)));
    }

    @Test
    public void theYearIsPricedMonthByMonthLikeTheHistory() throws MeteringUnavailableException {
        NumberItem price = new NumberItem("Number", "Gas_Price", new TestUnits());
        price.setState(new DecimalType(4));
        items.put("Gas_Price", price);
        metadata.clear();
        metadata.add(new Metadata(new MetadataKey("meter", "Gas"), "gas", Map.of("priceItem", "Gas_Price")));
        // 1 from new year, 3 from the first of February, 4 from the first of March (local midnights)
        store.put("Gas_Price", "2025-12-31T23:00:00Z", new DecimalType(1))
                .put("Gas_Price", "2026-01-31T23:00:00Z", new DecimalType(3))
                .put("Gas_Price", "2026-02-28T23:00:00Z", new DecimalType(4));

        MeterSummaryDTO gas = service.getOverview(null).meters.get(0);
        MeterSeriesDTO months = service.getHistory(Instant.parse("2025-12-31T23:00:00Z"),
                Instant.parse("2026-03-31T22:00:00Z"), "month", null).meters.get(0);

        // January 2 at 1, February 3 at 3, March 7 at 4
        assertThat(gas.year.usage, is(closeTo(12, 1e-9)));
        assertThat(gas.year.cost, is(closeTo(2 + 9 + 28, 1e-9)));
        assertThat(gas.month.cost, is(closeTo(28, 1e-9)));
        assertThat(months.cost, is(closeTo(gas.year.cost, 1e-9)));
    }

    @Test
    public void onTheFirstOfAMonthTheMonthIsToday() throws MeteringUnavailableException {
        service = service(Instant.parse("2026-03-01T08:00:00Z"));
        gas.setState(cubicMetres(1006.5));

        MeterSummaryDTO gas = service.getOverview(null).meters.get(0);

        assertThat(gas.today.usage, is(closeTo(1.5, 1e-9)));
        assertThat(gas.month.usage, is(closeTo(1.5, 1e-9)));
        assertThat(gas.year.usage, is(closeTo(6.5, 1e-9)));
    }

    @Test
    public void aPriceItemThatDoesNotExistIsSaidWithTheFigures() throws MeteringUnavailableException {
        metadata.clear();
        metadata.add(new Metadata(new MetadataKey("meter", "Gas"), "gas", Map.of("priceItem", "Nowhere")));

        MeterOverviewDTO overview = service.getOverview(null);

        assertThat(overview.meters.get(0).year.cost, is(nullValue()));
        assertThat(overview.warnings, hasSize(1));
        assertThat(overview.warnings.get(0), containsString("Nowhere"));
    }

    @Test
    public void theHistoryHasOneBucketPerLocalDayAndCountsNothingAfterNow() throws MeteringUnavailableException {
        MeterHistoryDTO history = service.getHistory(Instant.parse("2026-03-08T23:00:00Z"),
                Instant.parse("2026-03-11T23:00:00Z"), "day", null);

        assertThat(history.interval, is("day"));
        assertThat(history.serviceId, is(InMemoryPersistence.ID));
        MeterSeriesDTO gas = history.meters.get(0);
        assertThat(gas.buckets, hasSize(3));
        assertThat(gas.buckets.get(0).start, is("2026-03-09T00:00+01:00"));
        assertThat(gas.buckets.get(0).usage, is(closeTo(5, 1e-9)));
        assertThat(gas.buckets.get(0).cost, is(closeTo(10, 1e-9)));
        assertThat(gas.buckets.get(0).partial, is(false));
        // today is still running, so its figure covers only the part up to now
        assertThat(gas.buckets.get(1).usage, is(closeTo(2, 1e-9)));
        assertThat(gas.buckets.get(1).partial, is(true));
        assertThat(gas.buckets.get(2).usage, is(nullValue()));
        assertThat(gas.usage, is(closeTo(7, 1e-9)));
        assertThat(gas.cost, is(closeTo(14, 1e-9)));
    }

    @Test
    public void theIntervalIsChosenFromTheLengthOfTheRange() throws MeteringUnavailableException {
        Instant from = Instant.parse("2026-03-09T23:00:00Z");

        assertThat(service.getHistory(from, from.plusSeconds(86_400), null, null).interval, is("hour"));
        assertThat(service.getHistory(from.minusSeconds(30 * 86_400), from, " ", null).interval, is("day"));
        assertThat(service.getHistory(from.minusSeconds(300 * 86_400), from, null, null).interval, is("month"));
    }

    @Test
    public void aWrongDeclarationIsSaidWithTheFigures() throws MeteringUnavailableException {
        metadata.add(new Metadata(new MetadataKey("meter", "Nowhere"), "water", null));

        MeterOverviewDTO overview = service.getOverview(null);

        assertThat(overview.meters, hasSize(1));
        assertThat(overview.warnings, hasSize(1));
        assertThat(overview.warnings.get(0), containsString("Nowhere"));
    }

    @Test
    public void aRangeThatIsEmptyOrTooLongOrAnUnknownIntervalIsRefused() {
        Instant from = Instant.parse("2026-03-09T23:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> service.getHistory(from, from, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> service.getHistory(from, from.plusSeconds(86_400), "week", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.getHistory(from.minusSeconds(400L * 86_400), from, "hour", null));
    }

    @Test
    public void withoutAPersistenceServiceThatCanBeQueriedThereAreNoFigures() {
        when(persistence.getDefaultId()).thenReturn(null);
        assertThrows(MeteringUnavailableException.class, () -> service.getOverview(null));

        when(persistence.get("writeonly")).thenReturn(mock(PersistenceService.class));
        assertThrows(MeteringUnavailableException.class, () -> service.getOverview("writeonly"));
        assertThrows(MeteringUnavailableException.class, () -> service.getOverview("unknown"));
    }

    @Test
    public void theMetersAreListedWithoutReadingAnything() {
        assertThat(service.getMeters(), hasSize(1));
        assertThat(service.getMeters().get(0).price, is(2.0));
        assertThat(store.queries, is(0));
    }
}
