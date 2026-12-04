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

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.DoubleUnaryOperator;
import java.util.function.ToDoubleFunction;
import java.util.function.UnaryOperator;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.library.unit.Units;

/**
 * Integrates the persisted power of the participants into kWh per bucket.
 * <p>
 * A persisted value holds until the next one, for at most {@link #MAX_HOLD}; what lies beyond is unknown, counts for
 * nothing and is reported as a warning.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class EnergyHistoryCalculator {

    static final Duration MAX_HOLD = Duration.ofMinutes(15);
    static final Duration MAX_SPAN = Duration.ofDays(400);
    static final int MAX_BUCKETS = 10_000;

    private static final double MILLIS_PER_HOUR = 3_600_000.0;

    private final ZoneId zone;
    private final PowerHistory history;
    private final UnaryOperator<String> labelOf;
    private final @Nullable EnergyPriceRegistry prices;
    private final @Nullable ForecastRegistry forecasts;
    private final Duration maxHold;

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, UnaryOperator<String> labelOf,
            @Nullable EnergyPriceRegistry prices, @Nullable ForecastRegistry forecasts) {
        this(zone, history, labelOf, prices, forecasts, MAX_HOLD);
    }

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, UnaryOperator<String> labelOf,
            @Nullable EnergyPriceRegistry prices, @Nullable ForecastRegistry forecasts, Duration maxHold) {
        this.zone = zone;
        this.history = history;
        this.labelOf = labelOf;
        this.prices = prices;
        this.forecasts = forecasts;
        this.maxHold = maxHold;
    }

    /**
     * Computes the history of a range. Nothing after {@code now} is integrated.
     *
     * @throws IllegalArgumentException if the range is not positive, spans over {@link #MAX_SPAN} or needs more than
     *             {@link #MAX_BUCKETS} buckets
     */
    EnergyHistoryDTO compute(Collection<EnergyParticipant> participants, Instant from, Instant to,
            HistoryInterval interval, Instant now) {
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException("'to' must be after 'from'");
        }
        if (Duration.between(from, to).compareTo(MAX_SPAN) > 0) {
            throw new IllegalArgumentException("The range must not exceed " + MAX_SPAN.toDays() + " days");
        }
        List<Bucket> buckets = buckets(from, to, interval);
        Instant end = to.isAfter(now) ? now : to;
        Warnings warnings = new Warnings();

        Map<ProviderRole, List<List<Segment>>> perRole = new EnumMap<>(ProviderRole.class);
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyProvider provider) {
                List<List<Segment>> lists = perRole.get(provider.role());
                if (lists == null) {
                    lists = new ArrayList<>();
                    perRole.put(provider.role(), lists);
                }
                lists.add(segments(provider.itemName(), provider.invert(), from, end, warnings));
            }
        }
        Map<ProviderRole, List<Segment>> roles = new EnumMap<>(ProviderRole.class);
        perRole.forEach(
                (role, lists) -> roles.put(role, lists.size() == 1 ? lists.get(0) : combine(lists, v -> sum(v))));

        EnergyHistoryDTO dto = new EnergyHistoryDTO();
        dto.interval = interval.id();
        Series gridImport = new Series(buckets.size());
        Series gridExport = new Series(buckets.size());
        Series solar = new Series(buckets.size());
        Series charge = new Series(buckets.size());
        Series discharge = new Series(buckets.size());
        Series home = new Series(buckets.size());
        Series cost = new Series(buckets.size());
        Series compensation = new Series(buckets.size());

        List<Segment> grid = roles.get(ProviderRole.GRID);
        List<Segment> pv = roles.get(ProviderRole.PV);
        List<Segment> battery = roles.get(ProviderRole.BATTERY);
        if (grid != null) {
            integrate(grid, buckets, gridImport, watts -> Math.max(-watts, 0));
            integrate(grid, buckets, gridExport, watts -> Math.max(watts, 0));
        }
        if (pv != null) {
            integrate(pv, buckets, solar, watts -> watts);
        }
        if (battery != null) {
            integrate(battery, buckets, charge, watts -> Math.max(watts, 0));
            integrate(battery, buckets, discharge, watts -> Math.max(-watts, 0));
        }
        if (grid != null) {
            List<List<Segment>> parts = new ArrayList<>();
            parts.add(grid);
            int pvAt = pv == null ? -1 : addTo(parts, pv);
            int batteryAt = battery == null ? -1 : addTo(parts, battery);
            List<Segment> load = combine(parts,
                    v -> SignConvention.siteLoadWatts(pvAt < 0 ? 0 : v[pvAt], batteryAt < 0 ? 0 : v[batteryAt], v[0]));
            integrate(load, buckets, home, watts -> watts);
            priceFigures(grid, buckets, cost, compensation, dto, warnings);
        }

        Map<String, Series> consumerSeries = new LinkedHashMap<>();
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer && consumer.measureItemName() != null) {
                String itemName = consumer.measureItemName();
                if (itemName != null) {
                    Series series = new Series(buckets.size());
                    integrate(segments(itemName, false, from, end, warnings), buckets, series, watts -> watts);
                    consumerSeries.put(consumer.id(), series);
                    EnergyHistoryConsumerDTO info = new EnergyHistoryConsumerDTO();
                    info.id = consumer.id();
                    info.itemName = itemName;
                    info.label = labelOf.apply(itemName);
                    dto.consumers.add(info);
                }
            }
        }

        for (int i = 0; i < buckets.size(); i++) {
            Bucket bucket = buckets.get(i);
            EnergyHistoryBucketDTO out = new EnergyHistoryBucketDTO();
            out.start = iso(bucket.start);
            out.end = iso(bucket.end);
            out.gridImport = gridImport.at(i);
            out.gridExport = gridExport.at(i);
            out.solar = solar.at(i);
            out.batteryCharge = charge.at(i);
            out.batteryDischarge = discharge.at(i);
            out.home = home.at(i);
            out.cost = cost.at(i);
            out.compensation = compensation.at(i);
            final int index = i;
            consumerSeries.forEach((id, series) -> {
                Double value = series.at(index);
                if (value != null) {
                    out.consumers.put(id, value);
                }
            });
            dto.buckets.add(out);
        }

        EnergyHistoryTotalsDTO totals = dto.totals;
        totals.gridImport = gridImport.total();
        totals.gridExport = gridExport.total();
        totals.solar = solar.total();
        totals.batteryCharge = charge.total();
        totals.batteryDischarge = discharge.total();
        totals.home = home.total();
        totals.cost = cost.total();
        totals.compensation = compensation.total();
        consumerSeries.forEach((id, series) -> {
            Double value = series.total();
            if (value != null) {
                totals.consumers.put(id, value);
            }
        });
        totals.selfSufficiency = share(totals.home, totals.gridImport);
        totals.selfConsumption = share(totals.solar, totals.gridExport);

        dto.solarForecast = solarForecast(from, to);
        dto.warnings = warnings.messages;
        return dto;
    }

    private static int addTo(List<List<Segment>> parts, List<Segment> part) {
        parts.add(part);
        return parts.size() - 1;
    }

    /** Returns the share of the total that did not come from or go to the grid, or {@code null} if undefined. */
    private static @Nullable Double share(@Nullable Double total, @Nullable Double viaGrid) {
        if (total == null || viaGrid == null || total <= 0) {
            return null;
        }
        return round(Math.min(1, Math.max(0, 1 - viaGrid / total)));
    }

    private static double sum(double[] values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum;
    }

    private List<Bucket> buckets(Instant from, Instant to, HistoryInterval interval) {
        List<Bucket> buckets = new ArrayList<>();
        ZonedDateTime start = interval.floor(from.atZone(zone));
        while (start.toInstant().isBefore(to)) {
            if (buckets.size() >= MAX_BUCKETS) {
                throw new IllegalArgumentException("The range needs more than " + MAX_BUCKETS + " buckets");
            }
            ZonedDateTime next = interval.next(start);
            buckets.add(new Bucket(start, next));
            start = next;
        }
        return buckets;
    }

    /**
     * Returns the spans in which the Item had a usable value, the value of a sample held until the next one or for
     * {@link #maxHold}. Whatever lies between is reported once for the Item.
     */
    private List<Segment> segments(String itemName, boolean invert, Instant from, Instant end, Warnings warnings) {
        List<Segment> segments = new ArrayList<>();
        if (!end.isAfter(from)) {
            return segments;
        }
        List<PowerSample> samples = history.read(itemName, from, end);
        int unknownSpans = 0;
        Instant firstUnknown = from;
        if (samples.isEmpty() || samples.get(0).time().isAfter(from)) {
            unknownSpans++;
        }
        for (int i = 0; i < samples.size() && samples.get(i).time().isBefore(end); i++) {
            PowerSample sample = samples.get(i);
            Instant next = i + 1 < samples.size() ? min(samples.get(i + 1).time(), end) : end;
            Instant start = max(sample.time(), from);
            Double watts = sample.watts();
            Instant knownUntil = watts == null ? start : min(sample.time().plus(maxHold), next);
            if (knownUntil.isAfter(start)) {
                segments.add(
                        new Segment(start, knownUntil, SignConvention.normalise(watts == null ? 0 : watts, invert)));
            }
            Instant gapStart = max(knownUntil, start);
            if (next.isAfter(gapStart)) {
                firstUnknown = unknownSpans == 0 ? gapStart : firstUnknown;
                unknownSpans++;
            }
        }
        if (unknownSpans > 0) {
            warnings.add(itemName + ": "
                    + (samples.isEmpty() ? "no persisted values in the range"
                            : unknownSpans + " span(s) without a value held for at most " + maxHold.toMinutes()
                                    + " minutes, the first from " + firstUnknown));
        }
        return segments;
    }

    /** Combines the spans in which every list has a value; a list that is empty leaves nothing known. */
    private static List<Segment> combine(List<List<Segment>> lists, ToDoubleFunction<double[]> function) {
        List<Segment> combined = new ArrayList<>();
        TreeSet<Instant> points = new TreeSet<>();
        for (List<Segment> list : lists) {
            for (Segment segment : list) {
                points.add(segment.start);
                points.add(segment.end);
            }
        }
        int[] at = new int[lists.size()];
        double[] values = new double[lists.size()];
        Instant previous = null;
        for (Instant point : points) {
            if (previous != null) {
                boolean known = true;
                for (int i = 0; i < at.length && known; i++) {
                    List<Segment> list = lists.get(i);
                    while (at[i] < list.size() && !list.get(at[i]).end.isAfter(previous)) {
                        at[i]++;
                    }
                    known = at[i] < list.size() && !list.get(at[i]).start.isAfter(previous);
                    if (known) {
                        values[i] = list.get(at[i]).watts;
                    }
                }
                if (known) {
                    combined.add(new Segment(previous, point, function.applyAsDouble(values)));
                }
            }
            previous = point;
        }
        return combined;
    }

    /**
     * Adds the energy of each span to the buckets it overlaps, after {@code transform} has been applied to its power.
     */
    private static void integrate(List<Segment> segments, List<Bucket> buckets, Series series,
            DoubleUnaryOperator transform) {
        forEachPiece(segments, buckets, (index, start, end, watts) -> series.add(index,
                transform.applyAsDouble(watts) * hours(start, end) / 1000));
    }

    private void priceFigures(List<Segment> grid, List<Bucket> buckets, Series cost, Series compensation,
            EnergyHistoryDTO dto, Warnings warnings) {
        EnergyPriceRegistry registry = prices;
        if (registry == null) {
            return;
        }
        Optional<EnergyPriceSeries> consumption = Optional.empty();
        try {
            consumption = Optional.of(registry.effectiveConsumptionPrice());
        } catch (PriceCompositionException e) {
            warnings.add("No import price: " + e.getMessage());
        }
        Optional<EnergyPriceSeries> feedIn = registry.feedInPrice();
        if (consumption.isPresent()) {
            EnergyPriceSeries series = consumption.get().toEnergyUnit(Units.KILOWATT_HOUR);
            dto.totals.currency = series.currency().getName();
            price(grid, buckets, cost, series, watts -> Math.max(-watts, 0), "import", warnings);
        }
        if (feedIn.isPresent()) {
            EnergyPriceSeries series = feedIn.get().toEnergyUnit(Units.KILOWATT_HOUR);
            String currency = dto.totals.currency;
            if (currency == null) {
                dto.totals.currency = series.currency().getName();
            } else if (!EnergyPriceUnits.isSameCurrency(consumption.get().currency(), series.currency())) {
                warnings.add("The feed-in price is in another currency than the import price and was left out");
                return;
            }
            price(grid, buckets, compensation, series, watts -> Math.max(watts, 0), "export", warnings);
        }
    }

    /** Adds the energy of each span times the price in force to the buckets; time without a price is reported. */
    private static void price(List<Segment> segments, List<Bucket> buckets, Series series, EnergyPriceSeries prices,
            DoubleUnaryOperator transform, String what, Warnings warnings) {
        List<Slot> slots = prices.values().slots();
        boolean[] unpriced = new boolean[1];
        forEachPiece(segments, buckets, (index, start, end, watts) -> {
            double power = transform.applyAsDouble(watts);
            Instant at = start;
            while (at.isBefore(end)) {
                Instant stop = end;
                Slot covering = null;
                for (Slot slot : slots) {
                    if (slot.covers(at)) {
                        covering = slot;
                        break;
                    }
                }
                if (covering != null) {
                    stop = covering.end().isBefore(end) ? covering.end() : end;
                    series.add(index, power * hours(at, stop) / 1000 * covering.value());
                } else {
                    unpriced[0] = power > 0 || unpriced[0];
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                }
                at = stop;
            }
        });
        if (unpriced[0]) {
            warnings.add("Part of the " + what + " energy has no price and is not in the " + what + " figures");
        }
    }

    private static void forEachPiece(List<Segment> segments, List<Bucket> buckets, PieceConsumer consumer) {
        int first = 0;
        for (Segment segment : segments) {
            while (first < buckets.size() && !buckets.get(first).end.toInstant().isAfter(segment.start)) {
                first++;
            }
            for (int i = first; i < buckets.size() && buckets.get(i).start.toInstant().isBefore(segment.end); i++) {
                Instant start = max(segment.start, buckets.get(i).start.toInstant());
                Instant end = min(segment.end, buckets.get(i).end.toInstant());
                if (end.isAfter(start)) {
                    consumer.accept(i, start, end, segment.watts);
                }
            }
        }
    }

    private @Nullable List<SolarForecastSlotDTO> solarForecast(Instant from, Instant to) {
        ForecastRegistry registry = forecasts;
        Optional<ForecastSeries> series = registry == null ? Optional.empty()
                : registry.getSeries(ForecastRole.SOLAR_PRODUCTION);
        if (series.isEmpty()) {
            return null;
        }
        List<SolarForecastSlotDTO> slots = new ArrayList<>();
        for (int i = 0; i < series.get().size(); i++) {
            Slot slot = series.get().slotAt(i);
            if (slot.end().isAfter(from) && slot.start().isBefore(to)) {
                SolarForecastSlotDTO out = new SolarForecastSlotDTO();
                out.start = slot.start().toString();
                out.kWh = round(series.get().energyKilowattHoursAt(i));
                slots.add(out);
            }
        }
        return slots.isEmpty() ? null : slots;
    }

    private static double hours(Instant start, Instant end) {
        return Duration.between(start, end).toMillis() / MILLIS_PER_HOUR;
    }

    private static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    static String iso(ZonedDateTime time) {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(time);
    }

    static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    @FunctionalInterface
    private interface PieceConsumer {
        void accept(int bucket, Instant start, Instant end, double watts);
    }

    private record Segment(Instant start, Instant end, double watts) {
    }

    private record Bucket(ZonedDateTime start, ZonedDateTime end) {
    }

    /** The figure of every bucket; a bucket that no span reached has none. */
    private static class Series {

        private final double[] values;
        private final boolean[] known;

        Series(int size) {
            values = new double[size];
            known = new boolean[size];
        }

        void add(int index, double value) {
            values[index] += value;
            known[index] = true;
        }

        @Nullable
        Double at(int index) {
            return known[index] ? round(values[index]) : null;
        }

        @Nullable
        Double total() {
            double total = 0;
            boolean any = false;
            for (int i = 0; i < values.length; i++) {
                total += values[i];
                any |= known[i];
            }
            return any ? round(total) : null;
        }
    }

    private static class Warnings {

        final List<String> messages = new ArrayList<>();

        void add(String message) {
            if (!messages.contains(message)) {
                messages.add(message);
            }
        }
    }
}
