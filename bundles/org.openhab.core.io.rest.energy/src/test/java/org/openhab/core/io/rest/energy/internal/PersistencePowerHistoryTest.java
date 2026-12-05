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
package org.openhab.core.io.rest.energy.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.MetricPrefix;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.FilterCriteria.Ordering;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

/**
 * Test class for {@link PersistencePowerHistory}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PersistencePowerHistoryTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Brussels");
    private static final Instant FROM = Instant.parse("2026-12-04T10:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-04T11:00:00Z");

    /** A reading without the cost of a mock, for the tests that need hundreds of thousands. */
    private record Plain(Instant instant, State state) implements HistoricItem {

        @Override
        public ZonedDateTime getTimestamp() {
            return ZonedDateTime.ofInstant(instant, ZONE);
        }

        @Override
        public State getState() {
            return state;
        }

        @Override
        public String getName() {
            return "Grid";
        }
    }

    private final QueryablePersistenceService service = mock(QueryablePersistenceService.class);

    private static HistoricItem historic(String time, State state) {
        HistoricItem item = mock(HistoricItem.class);
        when(item.getInstant()).thenReturn(Instant.parse(time));
        when(item.getTimestamp()).thenReturn(ZonedDateTime.ofInstant(Instant.parse(time), ZONE));
        when(item.getState()).thenReturn(state);
        return item;
    }

    private void answer(List<HistoricItem> descending, List<HistoricItem> ascending) {
        when(service.query(org.mockito.ArgumentMatchers.any(FilterCriteria.class))).thenAnswer(
                call -> call.<FilterCriteria> getArgument(0).getOrdering() == Ordering.DESCENDING ? descending
                        : ascending);
    }

    private static @Nullable Instant endOf(FilterCriteria filter) {
        ZonedDateTime end = filter.getEndDate();
        return end == null ? null : end.toInstant();
    }

    @Test
    public void theLastValueBeforeTheRangeComesFirstAndPowersAreInWatts() {
        HistoricItem before = historic("2026-12-04T09:30:00Z", new QuantityType<>(2, MetricPrefix.KILO(Units.WATT)));
        HistoricItem first = historic("2026-12-04T10:00:00Z", new DecimalType(300));
        HistoricItem undefined = historic("2026-12-04T10:10:00Z", UnDefType.UNDEF);
        answer(List.of(before), List.of(first, undefined));

        List<PowerSample> samples = new PersistencePowerHistory(service, ZONE).read("Grid", FROM, TO);

        assertThat(samples, contains(new PowerSample(Instant.parse("2026-12-04T09:30:00Z"), 2000.0),
                new PowerSample(FROM, 300.0), new PowerSample(Instant.parse("2026-12-04T10:10:00Z"), null)));
        verify(service).query(
                org.mockito.ArgumentMatchers.argThat((FilterCriteria filter) -> "Grid".equals(filter.getItemName())
                        && filter.getPageSize() == 1 && FROM.equals(endOf(filter))));
    }

    @Test
    public void aServiceThatAnswersWithTheValueAtTheStartDoesNotCountItTwice() {
        HistoricItem atStart = historic("2026-12-04T10:00:00Z", new DecimalType(300));
        answer(List.of(atStart), List.of(atStart));

        assertThat(new PersistencePowerHistory(service, ZONE).read("Grid", FROM, TO), hasSize(1));
    }

    @Test
    public void energyCountersAreInKilowattHoursAndAPlainNumberIsTaken_asIs() {
        HistoricItem before = historic("2026-12-04T09:30:00Z", new QuantityType<>(12_500, Units.WATT_HOUR));
        HistoricItem plain = historic("2026-12-04T10:00:00Z", new DecimalType(14));
        HistoricItem power = historic("2026-12-04T10:10:00Z", new QuantityType<>(2, Units.WATT));
        answer(List.of(before), List.of(plain, power));

        List<EnergySample> samples = new PersistencePowerHistory(service, ZONE).readEnergy("Total", FROM, TO);

        assertThat(samples, contains(new EnergySample(Instant.parse("2026-12-04T09:30:00Z"), 12.5),
                new EnergySample(FROM, 14.0), new EnergySample(Instant.parse("2026-12-04T10:10:00Z"), null)));
    }

    /** A service that honours the page size and page number, over readings one second apart. */
    private void pagedService(int count) {
        when(service.query(org.mockito.ArgumentMatchers.any(FilterCriteria.class))).thenAnswer(call -> {
            FilterCriteria filter = call.getArgument(0);
            if (filter.getOrdering() == Ordering.DESCENDING) {
                return List.of();
            }
            List<HistoricItem> page = new java.util.ArrayList<>();
            int first = filter.getPageNumber() * filter.getPageSize();
            for (int i = first; i < Math.min(count, first + filter.getPageSize()); i++) {
                page.add(new Plain(FROM.plusSeconds(i), new DecimalType(i % 2 == 0 ? 100 : 300)));
            }
            return page;
        });
    }

    @Test
    public void everyPageOfALongSeriesIsRead() {
        pagedService(25_000);

        List<PowerSample> samples = new PersistencePowerHistory(service, ZONE).read("Grid", FROM,
                FROM.plusSeconds(25_000));

        assertThat(samples, hasSize(25_000));
        assertThat(samples.get(24_999).time(), is(FROM.plusSeconds(24_999)));
    }

    @Test
    public void aLongRangeIsMergedIntoBinsThatKeepTheEnergy() {
        int seconds = 400_000;
        pagedService(seconds);

        List<PowerSample> samples = new PersistencePowerHistory(service, ZONE).read("Grid", FROM,
                FROM.plusSeconds(seconds));

        assertThat("merged, not one sample per reading", samples.size(), is(lessThan(seconds / 4)));
        double wattSeconds = 0;
        for (int i = 0; i < samples.size(); i++) {
            Instant next = i + 1 < samples.size() ? samples.get(i + 1).time() : FROM.plusSeconds(seconds);
            wattSeconds += Objects.requireNonNull(samples.get(i).watts())
                    * (next.getEpochSecond() - samples.get(i).time().getEpochSecond());
        }
        assertThat(wattSeconds, is(closeTo(200.0 * seconds, 200.0 * seconds * 1e-4)));
    }

    @Test
    public void aServiceThatIgnoresThePageNumberIsNotReadForever() {
        List<HistoricItem> all = new java.util.ArrayList<>();
        for (int i = 0; i < PersistencePowerHistory.PAGE_SIZE; i++) {
            all.add(historic("2026-12-04T10:00:00Z", new DecimalType(1)));
        }
        HistoricItem later = historic("2026-12-04T10:30:00Z", new DecimalType(1));
        all.set(PersistencePowerHistory.PAGE_SIZE - 1, later);
        answer(List.of(), all);

        List<PowerSample> samples = new PersistencePowerHistory(service, ZONE).read("Grid", FROM, TO);

        assertThat(samples, hasSize(PersistencePowerHistory.PAGE_SIZE));
    }

    @Test
    public void aCounterResetSurvivesTheMerging() {
        int seconds = 400_000;
        when(service.query(org.mockito.ArgumentMatchers.any(FilterCriteria.class))).thenAnswer(call -> {
            FilterCriteria filter = call.getArgument(0);
            List<HistoricItem> page = new java.util.ArrayList<>();
            if (filter.getOrdering() == Ordering.DESCENDING) {
                return page;
            }
            int first = filter.getPageNumber() * filter.getPageSize();
            for (int i = first; i < Math.min(seconds, first + filter.getPageSize()); i++) {
                page.add(new Plain(FROM.plusSeconds(i), new DecimalType(i < 200_000 ? i : i - 200_000)));
            }
            return page;
        });

        List<EnergySample> readings = new PersistencePowerHistory(service, ZONE).readEnergy("Total", FROM,
                FROM.plusSeconds(seconds));

        assertThat(readings.size(), is(lessThan(seconds / 4)));
        boolean dropSeen = false;
        for (int i = 1; i < readings.size(); i++) {
            dropSeen |= Objects.requireNonNull(readings.get(i).kilowattHours()) < Objects
                    .requireNonNull(readings.get(i - 1).kilowattHours());
        }
        assertThat(dropSeen, is(true));
    }
}
