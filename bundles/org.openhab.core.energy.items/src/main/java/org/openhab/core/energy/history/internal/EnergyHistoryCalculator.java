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
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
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
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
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

    private final ZoneId zone;
    private final PowerHistory history;
    private final @Nullable EnergyPriceRegistry prices;
    private final HistoryForecast forecast;
    private final HistoryResponse response;

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts) {
        this(zone, history, prices, forecasts, null);
    }

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts, @Nullable StoredForecast storedForecast) {
        this.zone = zone;
        this.history = history;
        this.prices = prices;
        this.forecast = new HistoryForecast(zone, forecasts, storedForecast);
        this.response = new HistoryResponse(forecast);
    }

    /**
     * Computes the history of a range. Nothing after {@code now} is integrated.
     *
     * @throws IllegalArgumentException if the range is not positive, spans over {@link #MAX_SPAN}, needs more than
     *             {@link #MAX_BUCKETS} buckets or asks for hours over more than {@link #MAX_HOURLY_SPAN}
     */
    EnergyHistoryDTO compute(Collection<EnergyParticipant> participants, Instant from, Instant to,
            HistoryInterval interval, Instant now) {
        validate(from, to, interval);
        List<HistoryBucket> buckets = buckets(from, to, interval);
        Instant end = to.isAfter(now) ? now : to;
        HistoryWarnings warnings = new HistoryWarnings();
        HistoryFigures figures = figures(participants, buckets, from, end, warnings);
        return response.toDto(participants, figures, buckets, from, to, end, interval, warnings);
    }

    /**
     * Checks a range.
     *
     * @throws IllegalArgumentException if the range is not positive, spans over {@link #MAX_SPAN} or asks for hours
     *             over more than {@link #MAX_HOURLY_SPAN}
     */
    static void validate(Instant from, Instant to, HistoryInterval interval) {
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
    }

    /**
     * Integrates the persisted data of the participants over the given buckets, which must be in time order. Only
     * what lies within {@code from} and {@code end} is counted.
     */
    HistoryFigures figures(Collection<EnergyParticipant> participants, List<HistoryBucket> buckets, Instant from,
            Instant end, HistoryWarnings warnings) {
        Run run = new Run(buckets, from, end, warnings);

        Map<ProviderRole, List<EnergyProvider>> providers = new EnumMap<>(ProviderRole.class);
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyProvider provider) {
                List<EnergyProvider> list = providers.getOrDefault(provider.role(), new ArrayList<>());
                list.add(provider);
                providers.put(provider.role(), list);
            }
        }

        List<EnergyProvider> gridProviders = providers.get(ProviderRole.GRID);
        List<EnergyProvider> pvProviders = providers.get(ProviderRole.PV);
        List<EnergyProvider> batteryProviders = providers.get(ProviderRole.BATTERY);
        List<EnergyProvider> otherProducers = providers.entrySet().stream()
                .filter(entry -> entry.getKey().isProduction() && entry.getKey() != ProviderRole.PV)
                .flatMap(entry -> entry.getValue().stream()).toList();
        Quantity gridImport = run.quantity(gridProviders, EnergyProvider::meterItemName, watts -> Math.max(-watts, 0));
        Quantity gridExport = run.quantity(gridProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(watts, 0));
        // signed: what the inverter draws at night takes away from what it produced; only a bucket's total is held at
        // zero
        Quantity solarEnergy = run.quantity(pvProviders, EnergyProvider::meterItemName, watts -> watts);
        Quantity charge = run.quantity(batteryProviders, EnergyProvider::meterItemName, watts -> Math.max(watts, 0));
        Quantity discharge = run.quantity(batteryProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(-watts, 0));
        Quantity production = run.quantity(otherProducers, EnergyProvider::meterItemName, watts -> Math.max(watts, 0));
        BucketSeries gridImportSeries = gridImport.series();
        BucketSeries gridExportSeries = gridExport.series();
        BucketSeries solar = solarEnergy.series();
        BucketSeries home = new BucketSeries(buckets.size());
        BucketSeries cost = new BucketSeries(buckets.size());
        BucketSeries compensation = new BucketSeries(buckets.size());
        HistoryFigures figures = new HistoryFigures(gridImportSeries, gridExportSeries, solar, charge.series(),
                discharge.series(), home, cost, compensation);
        figures.unpricedImport = new BucketSeries(buckets.size());
        figures.unpricedExport = new BucketSeries(buckets.size());
        figures.solarForecast = forecast.forecastFigures(buckets, from, end);
        figures.production = production.series();

        if (gridProviders != null) {
            for (int i = 0; i < buckets.size(); i++) {
                boolean known = gridImportSeries.has(i) && gridExportSeries.has(i)
                        && (pvProviders == null || solar.has(i))
                        && (batteryProviders == null || charge.series().has(i) && discharge.series().has(i))
                        && (otherProducers.isEmpty() || production.series().has(i));
                if (known) {
                    home.add(i, gridImportSeries.raw(i) - gridExportSeries.raw(i) + solar.raw(i)
                            + production.series().raw(i) - charge.series().raw(i) + discharge.series().raw(i));
                }
            }
            HistoryPrices setup = priceSetup(warnings);
            figures.prices = setup;
            figures.currency = priceFigures(gridImport, gridExport, run, figures, setup);
            for (int i = 0; i < buckets.size(); i++) {
                Instant lo = HistoryMath.max(buckets.get(i).start().toInstant(), from);
                Instant hi = HistoryMath.min(buckets.get(i).end().toInstant(), end);
                if (hi.isAfter(lo)) {
                    figures.selfConsumed(i, pvProviders == null || !solar.has(i) ? null : solar.raw(i),
                            gridExportSeries.has(i) ? gridExportSeries.raw(i) : null, lo, hi,
                            HistoryMath.hours(lo, hi) <= 1 + 1e-9);
                }
            }
        }

        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer) {
                String meter = consumer.meterItemName();
                String measure = consumer.measureItemName();
                if (meter != null || measure != null) {
                    BucketSeries series = new BucketSeries(buckets.size());
                    if (meter != null) {
                        run.meterDeltas(meter, series);
                    } else if (measure != null) {
                        integrate(run.segments(measure, false), buckets, series, watts -> watts);
                    }
                    figures.consumers.put(consumer.id(), series);
                }
            }
        }
        return figures;
    }

    private static double sum(double[] values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum;
    }

    List<HistoryBucket> buckets(Instant from, Instant to, HistoryInterval interval) {
        List<HistoryBucket> buckets = new ArrayList<>();
        ZonedDateTime start = interval.floor(from.atZone(zone));
        while (start.toInstant().isBefore(to)) {
            if (buckets.size() >= MAX_BUCKETS) {
                throw new IllegalArgumentException("The range needs more than " + MAX_BUCKETS + " buckets");
            }
            ZonedDateTime next = interval.next(start);
            buckets.add(new HistoryBucket(start, next));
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
    private static void integrate(List<Segment> segments, List<HistoryBucket> buckets, BucketSeries series,
            DoubleUnaryOperator transform) {
        forEachPiece(segments, buckets, (index, start, end, watts) -> series.add(index,
                transform.applyAsDouble(watts) * HistoryMath.hours(start, end) / 1000));
    }

    /**
     * Returns the prices of the grid in kWh, or {@code null} when there is no price registry. What is wrong with them
     * is
     * added to the warnings.
     */
    @Nullable
    HistoryPrices priceSetup(HistoryWarnings warnings) {
        EnergyPriceRegistry registry = prices;
        if (registry == null) {
            return null;
        }
        Optional<EnergyPriceSeries> consumption = Optional.empty();
        try {
            consumption = Optional.of(registry.effectiveConsumptionPrice().toEnergyUnit(Units.KILOWATT_HOUR));
        } catch (PriceCompositionException e) {
            warnings.addSetup("No import price: " + e.getMessage());
        }
        Optional<EnergyPriceSeries> feedIn = registry.feedInPrice().map(s -> s.toEnergyUnit(Units.KILOWATT_HOUR));
        String currency = consumption.map(s -> s.currency().getName()).orElse(null);
        if (feedIn.isPresent()) {
            if (consumption.isEmpty()) {
                currency = feedIn.get().currency().getName();
            } else if (!EnergyPriceUnits.isSameCurrency(consumption.get().currency(), feedIn.get().currency())) {
                warnings.addSetup("The feed-in price is in another currency than the import price and was left out");
                feedIn = Optional.empty();
            }
        }
        return new HistoryPrices(consumption, feedIn, currency);
    }

    /** Prices the grid energy and returns the currency of the prices, or {@code null} if there is none. */
    private static @Nullable String priceFigures(Quantity gridImport, Quantity gridExport, Run run,
            HistoryFigures figures, @Nullable HistoryPrices setup) {
        if (setup == null) {
            return null;
        }
        if (setup.consumption().isPresent()) {
            price(gridImport, run, figures.cost, figures.unpricedImport, setup.consumption().get(),
                    watts -> Math.max(-watts, 0));
        }
        if (setup.feedIn().isPresent()) {
            price(gridExport, run, figures.compensation, figures.unpricedExport, setup.feedIn().get(),
                    watts -> Math.max(watts, 0));
        }
        return setup.currency();
    }

    private static void price(Quantity quantity, Run run, BucketSeries series, BucketSeries unpriced,
            EnergyPriceSeries prices, DoubleUnaryOperator transform) {
        List<Segment> power = quantity.power();
        if (power != null) {
            price(power, run.buckets, series, unpriced, prices, transform);
        }
        priceMetered(quantity.metered(), run, series, unpriced, prices);
    }

    /**
     * Prices what a counter measured in each bucket at the mean price over the bucket: the counter does not say when in
     * the bucket the energy flowed. Where the price changes within a bucket this is an approximation; it is exact for
     * a flat tariff, and for dynamic prices it is the more accurate the shorter the bucket.
     *
     * The share of a bucket that falls where there is no price is added to {@code unpriced} as energy.
     */
    private static void priceMetered(BucketSeries metered, Run run, BucketSeries series, BucketSeries unpriced,
            EnergyPriceSeries prices) {
        List<Slot> slots = prices.values().slots();
        for (int i = 0; i < run.buckets.size(); i++) {
            Instant lo = HistoryMath.max(run.buckets.get(i).start().toInstant(), run.from);
            Instant hi = HistoryMath.min(run.buckets.get(i).end().toInstant(), run.end);
            if (!metered.has(i) || !hi.isAfter(lo)) {
                continue;
            }
            double weighted = 0;
            double unpricedHours = 0;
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
                    weighted += covering.value() * HistoryMath.hours(at, stop);
                } else {
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                    unpricedHours += HistoryMath.hours(at, stop);
                }
                at = stop;
            }
            series.add(i, metered.raw(i) * weighted / HistoryMath.hours(lo, hi));
            if (unpricedHours > 0 && metered.raw(i) > 0) {
                unpriced.add(i, metered.raw(i) * unpricedHours / HistoryMath.hours(lo, hi));
            }
        }
    }

    /**
     * Adds the energy of each span times the price in force to the buckets, and the energy that falls where there is no
     * price to {@code unpriced}.
     */
    private static void price(List<Segment> segments, List<HistoryBucket> buckets, BucketSeries series,
            BucketSeries unpriced, EnergyPriceSeries prices, DoubleUnaryOperator transform) {
        List<Slot> slots = prices.values().slots();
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
                    series.add(index, power * HistoryMath.hours(at, stop) / 1000 * covering.value());
                } else {
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                    if (power > 0) {
                        unpriced.add(index, power * HistoryMath.hours(at, stop) / 1000);
                    }
                }
                at = stop;
            }
        });
    }

    private static void forEachPiece(List<Segment> segments, List<HistoryBucket> buckets, PieceConsumer consumer) {
        int first = 0;
        for (Segment segment : segments) {
            while (first < buckets.size() && !buckets.get(first).end().toInstant().isAfter(segment.start)) {
                first++;
            }
            for (int i = first; i < buckets.size() && buckets.get(i).start().toInstant().isBefore(segment.end); i++) {
                Instant start = HistoryMath.max(segment.start, buckets.get(i).start().toInstant());
                Instant end = HistoryMath.min(segment.end, buckets.get(i).end().toInstant());
                if (end.isAfter(start)) {
                    consumer.accept(i, start, end, segment.watts);
                }
            }
        }
    }

    @FunctionalInterface
    private interface PieceConsumer {
        void accept(int bucket, Instant start, Instant end, double watts);
    }

    private record Segment(Instant start, Instant end, double watts) {
    }

    private record Reading(Instant time, double value) {
    }

    /**
     * One kind of energy over the buckets: its figures, the power spans the providers without a counter were
     * integrated from, and the part the counters gave.
     */
    private record Quantity(BucketSeries series, @Nullable List<Segment> power, BucketSeries metered) {
    }

    /** The state of one computation. */
    private final class Run {

        final List<HistoryBucket> buckets;
        final Instant from;
        final Instant end;
        final HistoryWarnings warnings;
        private final Map<String, List<Segment>> power = new HashMap<>();

        Run(List<HistoryBucket> buckets, Instant from, Instant end, HistoryWarnings warnings) {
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
            BucketSeries series = new BucketSeries(buckets.size());
            BucketSeries metered = new BucketSeries(buckets.size());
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
                Instant next = i + 1 < samples.size() ? HistoryMath.min(samples.get(i + 1).time(), end) : end;
                Instant start = HistoryMath.max(sample.time(), from);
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
        void meterDeltas(String itemName, BucketSeries series) {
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
                Instant lo = HistoryMath.max(buckets.get(i).start().toInstant(), from);
                Instant hi = HistoryMath.min(buckets.get(i).end().toInstant(), end);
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

    /** Tells whether an hour that has no forecast figure should have one, so that it is worth integrating again. */
    boolean expectsForecast() {
        return forecast.expectsForecast();
    }

    /** Builds the response from the figures of the buckets of a range. */
    EnergyHistoryDTO toDto(Collection<EnergyParticipant> participants, HistoryFigures figures,
            List<HistoryBucket> buckets, Instant from, Instant to, Instant end, HistoryInterval interval,
            HistoryWarnings warnings) {
        return response.toDto(participants, figures, buckets, from, to, end, interval, warnings);
    }
}
