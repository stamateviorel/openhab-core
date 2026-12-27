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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.metering.MeterUsageService;
import org.openhab.core.energy.metering.MeteringUnavailableException;
import org.openhab.core.energy.metering.dto.MeterBucketDTO;
import org.openhab.core.energy.metering.dto.MeterDTO;
import org.openhab.core.energy.metering.dto.MeterFiguresDTO;
import org.openhab.core.energy.metering.dto.MeterHistoryDTO;
import org.openhab.core.energy.metering.dto.MeterOverviewDTO;
import org.openhab.core.energy.metering.dto.MeterSeriesDTO;
import org.openhab.core.energy.metering.dto.MeterSummaryDTO;
import org.openhab.core.energy.metering.internal.MeterUsageCalculator.Span;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.MetadataRegistry;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Reads the meters from the Item metadata on every request and works their figures out of the persisted readings.
 * Nothing is kept between two requests.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = MeterUsageService.class)
public class MeterUsageServiceImpl implements MeterUsageService {

    /** The most buckets one request may ask for. */
    static final int MAX_BUCKETS = 1500;

    private final MetadataRegistry metadataRegistry;
    private final ItemRegistry itemRegistry;
    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final TimeZoneProvider timeZoneProvider;
    private final Clock clock;

    /** Creates the service as OSGi activates it. */
    @Activate
    public MeterUsageServiceImpl(final @Reference MetadataRegistry metadataRegistry,
            final @Reference ItemRegistry itemRegistry,
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry,
            final @Reference TimeZoneProvider timeZoneProvider) {
        this(metadataRegistry, itemRegistry, persistenceServiceRegistry, timeZoneProvider, Clock.systemUTC());
    }

    MeterUsageServiceImpl(MetadataRegistry metadataRegistry, ItemRegistry itemRegistry,
            PersistenceServiceRegistry persistenceServiceRegistry, TimeZoneProvider timeZoneProvider, Clock clock) {
        this.metadataRegistry = metadataRegistry;
        this.itemRegistry = itemRegistry;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.timeZoneProvider = timeZoneProvider;
        this.clock = clock;
    }

    @Override
    public List<MeterDTO> getMeters() {
        return declarations().meters().stream().map(MeterDeclaration::toDTO).toList();
    }

    @Override
    public MeterHistoryDTO getHistory(Instant from, Instant to, @Nullable String interval, @Nullable String serviceId)
            throws MeteringUnavailableException {
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException("'to' must be after 'from'");
        }
        MeterInterval width;
        if (interval == null || interval.isBlank()) {
            width = MeterInterval.defaultFor(Duration.between(from, to));
        } else {
            width = MeterInterval.parse(interval).orElse(null);
            if (width == null) {
                throw new IllegalArgumentException("'interval' must be hour, day or month");
            }
        }
        ZoneId zone = timeZoneProvider.getTimeZone();
        Instant now = clock.instant();
        Instant last = to.isBefore(now) ? to : now;
        List<MeterBucketDTO> frame = new ArrayList<>();
        List<Span> spans = new ArrayList<>();
        List<Integer> bucketOfSpan = new ArrayList<>();
        for (ZonedDateTime start = width.floor(from.atZone(zone)); start.toInstant().isBefore(to);) {
            ZonedDateTime end = width.next(start);
            if (frame.size() == MAX_BUCKETS) {
                throw new IllegalArgumentException("the range is too long for the interval '" + width.id() + "'");
            }
            Instant spanStart = start.toInstant().isBefore(from) ? from : start.toInstant();
            Instant spanEnd = end.toInstant().isAfter(last) ? last : end.toInstant();
            MeterBucketDTO bucket = new MeterBucketDTO();
            bucket.start = start.toOffsetDateTime().toString();
            bucket.end = end.toOffsetDateTime().toString();
            bucket.partial = !spanStart.equals(start.toInstant()) || !spanEnd.equals(end.toInstant());
            if (spanEnd.isAfter(spanStart)) {
                bucketOfSpan.add(frame.size());
                spans.add(new Span(spanStart, spanEnd));
            }
            frame.add(bucket);
            start = end;
        }
        ReadingSource source = source(serviceId, zone);
        MeterDeclarations.Result declared = declarations();
        MeterUsageCalculator calculator = new MeterUsageCalculator(source.readings(), this::stateOf);
        MeterHistoryDTO history = new MeterHistoryDTO();
        history.from = from.atZone(zone).toOffsetDateTime().toString();
        history.to = to.atZone(zone).toOffsetDateTime().toString();
        history.interval = width.id();
        history.serviceId = source.serviceId();
        history.warnings.addAll(declared.warnings());
        for (MeterDeclaration meter : declared.meters()) {
            MeterSeriesDTO series = new MeterSeriesDTO();
            series.meter = meter.toDTO();
            for (MeterBucketDTO bucket : frame) {
                MeterBucketDTO copy = new MeterBucketDTO();
                copy.start = bucket.start;
                copy.end = bucket.end;
                copy.partial = bucket.partial;
                series.buckets.add(copy);
            }
            Figures total = new Figures();
            try {
                double[] usage = calculator.usage(meter, spans, now);
                double[] prices = calculator.prices(meter, spans);
                for (int i = 0; i < usage.length; i++) {
                    Figures figures = new Figures();
                    figures.add(usage[i], prices[i]);
                    figures.writeTo(series.buckets.get(bucketOfSpan.get(i)));
                    total.add(figures);
                }
            } catch (IllegalArgumentException e) {
                history.warnings.add(String.valueOf(e.getMessage()));
            }
            total.writeTo(series);
            history.meters.add(series);
        }
        return history;
    }

    @Override
    public MeterOverviewDTO getOverview(@Nullable String serviceId) throws MeteringUnavailableException {
        ZoneId zone = timeZoneProvider.getTimeZone();
        Instant now = clock.instant();
        ZonedDateTime local = now.atZone(zone);
        Instant day = local.toLocalDate().atStartOfDay(zone).toInstant();
        Instant month = local.toLocalDate().withDayOfMonth(1).atStartOfDay(zone).toInstant();
        Instant year = local.toLocalDate().withDayOfYear(1).atStartOfDay(zone).toInstant();
        // each earlier month of the year on its own, so that each is priced at its own start, then this month up to
        // today, then today: the spans are read once and added up
        List<Span> spans = new ArrayList<>();
        Instant monthStart = year;
        for (LocalDate first = local.toLocalDate().withDayOfYear(1); monthStart.isBefore(month);) {
            first = first.plusMonths(1);
            Instant next = first.atStartOfDay(zone).toInstant();
            spans.add(new Span(monthStart, next));
            monthStart = next;
        }
        Instant from = month;
        for (Instant edge : List.of(day, now)) {
            if (edge.isAfter(from)) {
                spans.add(new Span(from, edge));
            }
            from = edge;
        }
        ReadingSource source = source(serviceId, zone);
        MeterDeclarations.Result declared = declarations();
        MeterUsageCalculator calculator = new MeterUsageCalculator(source.readings(), this::stateOf);
        MeterOverviewDTO overview = new MeterOverviewDTO();
        overview.warnings.addAll(declared.warnings());
        for (MeterDeclaration meter : declared.meters()) {
            MeterSummaryDTO summary = new MeterSummaryDTO();
            summary.meter = meter.toDTO();
            summary.state = rounded(calculator.shown(meter), 1_000_000);
            Figures today = new Figures();
            Figures thisMonth = new Figures();
            Figures thisYear = new Figures();
            try {
                double[] usage = calculator.usage(meter, spans, now);
                double[] prices = calculator.prices(meter, spans);
                for (int i = 0; i < usage.length; i++) {
                    Instant start = spans.get(i).start();
                    Figures figures = new Figures();
                    figures.add(usage[i], prices[i]);
                    thisYear.add(figures);
                    if (!start.isBefore(month)) {
                        thisMonth.add(figures);
                    }
                    if (!start.isBefore(day)) {
                        today.add(figures);
                    }
                }
            } catch (IllegalArgumentException e) {
                overview.warnings.add(String.valueOf(e.getMessage()));
            }
            today.writeTo(summary.today);
            thisMonth.writeTo(summary.month);
            thisYear.writeTo(summary.year);
            overview.meters.add(summary);
        }
        return overview;
    }

    private MeterDeclarations.Result declarations() {
        return MeterDeclarations.read(metadataRegistry.getAll(), itemRegistry::get);
    }

    private @Nullable State stateOf(String itemName) {
        Item item = itemRegistry.get(itemName);
        return item == null ? null : item.getState();
    }

    private ReadingSource source(@Nullable String serviceId, ZoneId zone) throws MeteringUnavailableException {
        String id = serviceId == null || serviceId.isBlank() ? persistenceServiceRegistry.getDefaultId() : serviceId;
        PersistenceService service = id == null ? null : persistenceServiceRegistry.get(id);
        if (id == null || !(service instanceof QueryablePersistenceService queryable)) {
            throw new MeteringUnavailableException(id == null ? "There is no default persistence service"
                    : "Persistence service '" + id + "' does not exist or cannot be queried");
        }
        return new ReadingSource(id, new PersistenceMeterReadings(queryable, zone));
    }

    private static @Nullable Double rounded(double value, double scale) {
        return Double.isFinite(value) ? Math.round(value * scale) / scale : null;
    }

    /**
     * The persistence service a request reads.
     *
     * @param serviceId the id of the service
     * @param readings the readings it holds
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record ReadingSource(String serviceId, MeterReadings readings) {
    }

    /**
     * Adds use and cost up, each only over the parts that are known.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class Figures {

        private double usage = Double.NaN;
        private double cost = Double.NaN;

        void add(double used, double price) {
            if (Double.isNaN(used)) {
                return;
            }
            usage = Double.isNaN(usage) ? used : usage + used;
            if (!Double.isNaN(price)) {
                cost = Double.isNaN(cost) ? used * price : cost + used * price;
            }
        }

        void add(Figures other) {
            if (!Double.isNaN(other.usage)) {
                usage = Double.isNaN(usage) ? other.usage : usage + other.usage;
            }
            if (!Double.isNaN(other.cost)) {
                cost = Double.isNaN(cost) ? other.cost : cost + other.cost;
            }
        }

        void writeTo(MeterFiguresDTO dto) {
            dto.usage = rounded(usage, 1_000_000);
            dto.cost = rounded(cost, 10_000);
        }
    }
}
