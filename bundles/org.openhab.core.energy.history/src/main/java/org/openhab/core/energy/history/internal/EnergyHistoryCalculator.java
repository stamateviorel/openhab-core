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

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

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
import org.openhab.core.energy.history.dto.EnergyHistoryBucketDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryConsumerDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryTotalsDTO;
import org.openhab.core.energy.history.dto.SolarForecastSlotDTO;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.library.unit.Units;

/**
 * Turns the persisted data of the participants into kWh per bucket: the difference of a declared cumulative energy
 * counter over the bucket, else the integral of the persisted power.
 * <p>
 * A persisted value holds until the next one, however long that takes: with {@code everyChange} persistence an Item
 * that has not changed is not written again. Only what lies before an Item's first value is unknown, counts for nothing
 * and is reported as a warning.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class EnergyHistoryCalculator {

    static final Duration MAX_SPAN = Duration.ofDays(400);
    static final int MAX_BUCKETS = 10_000;

    /** The longest range that may be read in hours: a longer one asks for day or month buckets. */
    static final Duration MAX_HOURLY_SPAN = Duration.ofDays(62);

    /** A counter that falls to this share of its previous value or less has been reset, any other fall is a glitch. */
    static final double RESET_FRACTION = 0.1;

    private static final double MILLIS_PER_HOUR = 3_600_000.0;

    private final ZoneId zone;
    private final PowerHistory history;
    private final @Nullable EnergyPriceRegistry prices;
    private final @Nullable ForecastRegistry forecasts;

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts) {
        this.zone = zone;
        this.history = history;
        this.prices = prices;
        this.forecasts = forecasts;
    }

    /**
     * Computes the history of a range. Nothing after {@code now} is integrated.
     *
     * @throws IllegalArgumentException if the range is not positive, spans over {@link #MAX_SPAN}, needs more than
     *             {@link #MAX_BUCKETS} buckets or asks for hours over more than {@link #MAX_HOURLY_SPAN}
     */
    EnergyHistoryDTO compute(Collection<EnergyParticipant> participants, Instant from, Instant to,
            HistoryInterval interval, Instant now) {
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException("'to' must be after 'from'");
        }
        if (Duration.between(from, to).compareTo(MAX_SPAN) > 0) {
            throw new IllegalArgumentException("The range must not exceed " + MAX_SPAN.toDays() + " days");
        }
        if (interval == HistoryInterval.HOUR && Duration.between(from, to).compareTo(MAX_HOURLY_SPAN) > 0) {
            throw new IllegalArgumentException(
                    "Hourly buckets are limited to " + MAX_HOURLY_SPAN.toDays() + " days, use day or month");
        }
        List<Bucket> buckets = buckets(from, to, interval);
        Instant end = to.isAfter(now) ? now : to;
        Warnings warnings = new Warnings();
        Run run = new Run(buckets, from, end, warnings);

        Map<ProviderRole, List<EnergyProvider>> providers = new EnumMap<>(ProviderRole.class);
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyProvider provider) {
                List<EnergyProvider> list = providers.getOrDefault(provider.role(), new ArrayList<>());
                list.add(provider);
                providers.put(provider.role(), list);
            }
        }

        EnergyHistoryDTO dto = new EnergyHistoryDTO();
        dto.interval = interval.id();
        List<EnergyProvider> gridProviders = providers.get(ProviderRole.GRID);
        List<EnergyProvider> pvProviders = providers.get(ProviderRole.PV);
        List<EnergyProvider> batteryProviders = providers.get(ProviderRole.BATTERY);
        Quantity gridImport = run.quantity(gridProviders, EnergyProvider::meterItemName, watts -> Math.max(-watts, 0));
        Quantity gridExport = run.quantity(gridProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(watts, 0));
        Quantity solarEnergy = run.quantity(pvProviders, EnergyProvider::meterItemName, watts -> Math.max(watts, 0));
        Quantity charge = run.quantity(batteryProviders, EnergyProvider::meterItemName, watts -> Math.max(watts, 0));
        Quantity discharge = run.quantity(batteryProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(-watts, 0));
        Series gridImportSeries = gridImport.series();
        Series gridExportSeries = gridExport.series();
        Series solar = solarEnergy.series();
        Series home = new Series(buckets.size());
        Series cost = new Series(buckets.size());
        Series compensation = new Series(buckets.size());

        if (gridProviders != null) {
            for (int i = 0; i < buckets.size(); i++) {
                boolean known = gridImportSeries.has(i) && gridExportSeries.has(i)
                        && (pvProviders == null || solar.has(i))
                        && (batteryProviders == null || charge.series().has(i) && discharge.series().has(i));
                if (known) {
                    home.add(i, gridImportSeries.raw(i) - gridExportSeries.raw(i) + solar.raw(i)
                            - charge.series().raw(i) + discharge.series().raw(i));
                }
            }
            priceFigures(gridImport, gridExport, run, cost, compensation, dto);
        }

        Map<String, Series> consumerSeries = new LinkedHashMap<>();
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer) {
                String meter = consumer.meterItemName();
                String measure = consumer.measureItemName();
                if (meter != null || measure != null) {
                    Series series = new Series(buckets.size());
                    if (meter != null) {
                        run.meterDeltas(meter, series);
                    } else if (measure != null) {
                        integrate(run.segments(measure, false), buckets, series, watts -> watts);
                    }
                    consumerSeries.put(consumer.id(), series);
                    EnergyHistoryConsumerDTO info = new EnergyHistoryConsumerDTO();
                    info.id = consumer.id();
                    info.itemName = measure != null && meter == null ? measure : String.valueOf(meter);
                    info.label = consumer.itemName();
                    dto.consumers.add(info);
                }
            }
        }

        for (int i = 0; i < buckets.size(); i++) {
            Bucket bucket = buckets.get(i);
            EnergyHistoryBucketDTO out = new EnergyHistoryBucketDTO();
            out.start = iso(bucket.start);
            out.end = iso(bucket.end);
            out.partial = bucket.start.toInstant().isBefore(from) || bucket.end.toInstant().isAfter(end);
            out.gridImport = gridImportSeries.at(i);
            out.gridExport = gridExportSeries.at(i);
            out.solar = solar.at(i);
            out.batteryCharge = charge.series().at(i);
            out.batteryDischarge = discharge.series().at(i);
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
        totals.gridImport = gridImportSeries.total();
        totals.gridExport = gridExportSeries.total();
        totals.solar = solar.total();
        totals.batteryCharge = charge.series().total();
        totals.batteryDischarge = discharge.series().total();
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

    private void priceFigures(Quantity gridImport, Quantity gridExport, Run run, Series cost, Series compensation,
            EnergyHistoryDTO dto) {
        EnergyPriceRegistry registry = prices;
        if (registry == null) {
            return;
        }
        Warnings warnings = run.warnings;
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
            price(gridImport, run, cost, series, watts -> Math.max(-watts, 0), "import");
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
            price(gridExport, run, compensation, series, watts -> Math.max(watts, 0), "export");
        }
    }

    private static void price(Quantity quantity, Run run, Series series, EnergyPriceSeries prices,
            DoubleUnaryOperator transform, String what) {
        List<Segment> power = quantity.power();
        boolean unpriced = power != null && price(power, run.buckets, series, prices, transform);
        unpriced |= priceMetered(quantity.metered(), run, series, prices);
        if (unpriced) {
            run.warnings.add("Part of the " + what + " energy has no price and is not in the " + what + " figures");
        }
    }

    /**
     * Prices what a counter measured in each bucket at the mean price over the bucket: the counter does not say when in
     * the bucket the energy flowed. Where the price changes within a bucket this is an approximation; it is exact for
     * a flat tariff, and for dynamic prices it is the more accurate the shorter the bucket.
     *
     * @return whether some energy fell where there is no price
     */
    private static boolean priceMetered(Series metered, Run run, Series series, EnergyPriceSeries prices) {
        List<Slot> slots = prices.values().slots();
        boolean unpriced = false;
        for (int i = 0; i < run.buckets.size(); i++) {
            Instant lo = max(run.buckets.get(i).start.toInstant(), run.from);
            Instant hi = min(run.buckets.get(i).end.toInstant(), run.end);
            if (!metered.has(i) || !hi.isAfter(lo)) {
                continue;
            }
            double weighted = 0;
            Instant at = lo;
            while (at.isBefore(hi)) {
                Instant stop = hi;
                Slot covering = null;
                for (Slot slot : slots) {
                    if (slot.covers(at)) {
                        covering = slot;
                        break;
                    }
                }
                if (covering != null) {
                    stop = covering.end().isBefore(hi) ? covering.end() : hi;
                    weighted += covering.value() * hours(at, stop);
                } else {
                    unpriced |= metered.raw(i) > 0;
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                }
                at = stop;
            }
            series.add(i, metered.raw(i) * weighted / hours(lo, hi));
        }
        return unpriced;
    }

    /**
     * Adds the energy of each span times the price in force to the buckets.
     *
     * @return whether some energy fell where there is no price
     */
    private static boolean price(List<Segment> segments, List<Bucket> buckets, Series series, EnergyPriceSeries prices,
            DoubleUnaryOperator transform) {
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
        return unpriced[0];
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

    private record Reading(Instant time, double value) {
    }

    /**
     * One kind of energy over the buckets: its figures, the power spans the providers without a counter were
     * integrated from, and the part the counters gave.
     */
    private record Quantity(Series series, @Nullable List<Segment> power, Series metered) {
    }

    /** The state of one computation. */
    private final class Run {

        final List<Bucket> buckets;
        final Instant from;
        final Instant end;
        final Warnings warnings;
        private final Map<String, List<Segment>> power = new HashMap<>();

        Run(List<Bucket> buckets, Instant from, Instant end, Warnings warnings) {
            this.buckets = buckets;
            this.from = from;
            this.end = end;
            this.warnings = warnings;
        }

        /**
         * Returns the energy the providers had over the buckets: from the counter a provider declares for it, else
         * from its integrated power.
         */
        Quantity quantity(@Nullable List<EnergyProvider> providers, Function<EnergyProvider, @Nullable String> meterOf,
                DoubleUnaryOperator transform) {
            Series series = new Series(buckets.size());
            Series metered = new Series(buckets.size());
            List<List<Segment>> plain = new ArrayList<>();
            if (providers != null) {
                for (EnergyProvider provider : providers) {
                    String meter = meterOf.apply(provider);
                    if (meter != null) {
                        meterDeltas(meter, metered);
                    } else {
                        List<Segment> spans = power.get(provider.id());
                        if (spans == null) {
                            spans = segments(provider.itemName(), provider.invert());
                            power.put(provider.id(), spans);
                        }
                        plain.add(spans);
                    }
                }
            }
            List<Segment> combined = plain.isEmpty() ? null
                    : plain.size() == 1 ? plain.get(0) : combine(plain, v -> sum(v));
            if (combined != null) {
                integrate(combined, buckets, series, transform);
            }
            series.merge(metered);
            return new Quantity(series, combined, metered);
        }

        /**
         * Returns the spans in which the Item had a usable value: each value holds until the next one, the last until
         * the end. What precedes the first value or follows an unreadable one is reported once for the Item.
         */
        List<Segment> segments(String itemName, boolean invert) {
            List<Segment> segments = new ArrayList<>();
            if (!end.isAfter(from)) {
                return segments;
            }
            List<PowerSample> samples = history.read(itemName, from, end);
            if (samples.isEmpty()) {
                warnings.add(itemName + ": no persisted values in the range");
                return segments;
            }
            int unknownSpans = 0;
            Instant firstUnknown = from;
            if (samples.get(0).time().isAfter(from)) {
                unknownSpans++;
            }
            for (int i = 0; i < samples.size() && samples.get(i).time().isBefore(end); i++) {
                PowerSample sample = samples.get(i);
                Instant next = i + 1 < samples.size() ? min(samples.get(i + 1).time(), end) : end;
                Instant start = max(sample.time(), from);
                Double watts = sample.watts();
                if (watts != null) {
                    if (next.isAfter(start)) {
                        segments.add(new Segment(start, next, SignConvention.normalise(watts, invert)));
                    }
                } else if (next.isAfter(start)) {
                    firstUnknown = unknownSpans == 0 ? start : firstUnknown;
                    unknownSpans++;
                }
            }
            if (unknownSpans > 0) {
                warnings.add(itemName + ": " + unknownSpans + " span(s) without a known value, the first from "
                        + firstUnknown);
            }
            return segments;
        }

        /**
         * Adds to the series what a cumulative counter gained in each bucket: its last value at or before the end of
         * the bucket less its last value at or before the start, summed over the readings in between so that a
         * counter that was reset counts only what it gained since, from zero. A bucket for which the counter had no
         * value yet is taken from its first reading on.
         */
        void meterDeltas(String itemName, Series series) {
            List<Reading> readings = new ArrayList<>();
            for (EnergySample sample : end.isAfter(from) ? history.readEnergy(itemName, from, end)
                    : List.<EnergySample> of()) {
                Double value = sample.kilowattHours();
                if (value != null) {
                    readings.add(new Reading(sample.time(), value));
                }
            }
            if (readings.isEmpty()) {
                warnings.add(itemName + ": no persisted values in the range");
                return;
            }
            boolean startMissing = false;
            int first = 0;
            for (int i = 0; i < buckets.size(); i++) {
                Instant lo = max(buckets.get(i).start.toInstant(), from);
                Instant hi = min(buckets.get(i).end.toInstant(), end);
                if (!hi.isAfter(lo)) {
                    continue;
                }
                while (first < readings.size() && !readings.get(first).time().isAfter(lo)) {
                    first++;
                }
                Double previous = first > 0 ? readings.get(first - 1).value() : null;
                boolean known = previous != null;
                double gained = 0;
                for (int j = first; j < readings.size() && !readings.get(j).time().isAfter(hi); j++) {
                    double value = readings.get(j).value();
                    if (previous == null) {
                        startMissing = true;
                        known = true;
                    } else if (value >= previous) {
                        gained += value - previous;
                    } else if (value <= previous * RESET_FRACTION) {
                        gained += value;
                    } else {
                        warnings.add(itemName + ": the counter went down without being reset, those drops are not "
                                + "counted");
                    }
                    previous = value;
                }
                if (known) {
                    series.add(i, gained);
                }
            }
            if (startMissing) {
                warnings.add(
                        itemName + ": no persisted value before the first reading, what came before it is not counted");
            }
        }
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

        boolean has(int index) {
            return known[index];
        }

        double raw(int index) {
            return values[index];
        }

        void merge(Series other) {
            for (int i = 0; i < values.length; i++) {
                if (other.known[i]) {
                    add(i, other.values[i]);
                }
            }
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
