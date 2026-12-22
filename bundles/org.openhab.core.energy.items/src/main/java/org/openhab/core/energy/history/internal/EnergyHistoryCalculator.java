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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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
import org.openhab.core.energy.history.dto.EnergyHistorySavingsDTO;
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
    private final @Nullable StoredForecast storedForecast;

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts) {
        this(zone, history, prices, forecasts, null);
    }

    EnergyHistoryCalculator(ZoneId zone, PowerHistory history, @Nullable EnergyPriceRegistry prices,
            @Nullable ForecastRegistry forecasts, @Nullable StoredForecast storedForecast) {
        this.zone = zone;
        this.history = history;
        this.prices = prices;
        this.forecasts = forecasts;
        this.storedForecast = storedForecast;
    }

    static final String LOAD_SHIFTING_BASIS = "pricedImport x averageImportPrice - cost: the imported energy that has a "
            + "price, at the time-weighted mean import price over the priced part of the period, less what it cost. "
            + "Positive when the import was bought in cheaper than average slots.";
    static final String SELF_CONSUMPTION_BASIS = "selfConsumedSolar x the import price of the hour: per hour, the solar "
            + "production (held at zero) less the grid export, at the mean effective import price of that hour. "
            + "Solar stored in the battery counts in the hour it was produced. Absent for a period in which an hour "
            + "with self-consumed solar has no price, or no solar or export figure.";
    static final String TOTAL_BASIS = "loadShifting + selfConsumption; absent unless both are there.";

    /** Reads the solar forecast as it was stored, for a range that may lie in the past. */
    @FunctionalInterface
    interface StoredForecast {

        /** Returns the stored series over the range, with the value in force at {@code from}, or empty. */
        Optional<ForecastSeries> read(Instant from, Instant to);

        /** Tells whether a forecast should be there to read, which is when the site named an Item for it. */
        default boolean expected() {
            return true;
        }
    }

    /** Tells whether an hour that has no forecast figure should have one, so that it is worth integrating again. */
    boolean expectsForecast() {
        StoredForecast reader = storedForecast;
        return reader != null && reader.expected();
    }

    /** The forecast energy of a stretch of time, in kWh. */
    record ForecastPiece(Instant start, Instant end, double kilowattHours) {

        /** Returns the part of this piece that lies within the range, its energy in proportion. */
        @Nullable
        ForecastPiece within(Instant lo, Instant hi) {
            Instant from = start.isBefore(lo) ? lo : start;
            Instant to = end.isAfter(hi) ? hi : end;
            if (!to.isAfter(from)) {
                return null;
            }
            double share = (double) Duration.between(from, to).toNanos() / Duration.between(start, end).toNanos();
            return new ForecastPiece(from, to, kilowattHours * share);
        }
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
        List<Bucket> buckets = buckets(from, to, interval);
        Instant end = to.isAfter(now) ? now : to;
        Warnings warnings = new Warnings();
        Figures figures = figures(participants, buckets, from, end, warnings);
        return toDto(participants, figures, buckets, from, to, end, interval, warnings);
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
    Figures figures(Collection<EnergyParticipant> participants, List<Bucket> buckets, Instant from, Instant end,
            Warnings warnings) {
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
        Quantity gridImport = run.quantity(gridProviders, EnergyProvider::meterItemName, watts -> Math.max(-watts, 0));
        Quantity gridExport = run.quantity(gridProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(watts, 0));
        // signed: what the inverter draws at night takes away from what it produced; only a bucket's total is held at
        // zero
        Quantity solarEnergy = run.quantity(pvProviders, EnergyProvider::meterItemName, watts -> watts);
        Quantity charge = run.quantity(batteryProviders, EnergyProvider::meterItemName, watts -> Math.max(watts, 0));
        Quantity discharge = run.quantity(batteryProviders, EnergyProvider::returnMeterItemName,
                watts -> Math.max(-watts, 0));
        Series gridImportSeries = gridImport.series();
        Series gridExportSeries = gridExport.series();
        Series solar = solarEnergy.series();
        Series home = new Series(buckets.size());
        Series cost = new Series(buckets.size());
        Series compensation = new Series(buckets.size());
        Figures figures = new Figures(gridImportSeries, gridExportSeries, solar, charge.series(), discharge.series(),
                home, cost, compensation);
        figures.unpricedImport = new Series(buckets.size());
        figures.unpricedExport = new Series(buckets.size());
        figures.solarForecast = forecastFigures(buckets, from, end);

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
            PriceSetup setup = priceSetup(warnings);
            figures.prices = setup;
            figures.currency = priceFigures(gridImport, gridExport, run, figures, setup);
            for (int i = 0; i < buckets.size(); i++) {
                Instant lo = max(buckets.get(i).start.toInstant(), from);
                Instant hi = min(buckets.get(i).end.toInstant(), end);
                if (hi.isAfter(lo)) {
                    figures.selfConsumed(i, pvProviders == null || !solar.has(i) ? null : solar.raw(i),
                            gridExportSeries.has(i) ? gridExportSeries.raw(i) : null, lo, hi,
                            hours(lo, hi) <= 1 + 1e-9);
                }
            }
        }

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
                    figures.consumers.put(consumer.id(), series);
                }
            }
        }
        return figures;
    }

    /** Returns the consumers that have a measurement Item or a counter, in the order of the participants. */
    static List<EnergyHistoryConsumerDTO> consumerInfos(Collection<EnergyParticipant> participants) {
        List<EnergyHistoryConsumerDTO> infos = new ArrayList<>();
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer) {
                String meter = consumer.meterItemName();
                String measure = consumer.measureItemName();
                if (meter != null || measure != null) {
                    EnergyHistoryConsumerDTO info = new EnergyHistoryConsumerDTO();
                    info.id = consumer.id();
                    info.itemName = measure != null && meter == null ? measure : String.valueOf(meter);
                    info.label = consumer.itemName();
                    infos.add(info);
                }
            }
        }
        return infos;
    }

    /** Builds the response from the figures of the buckets of a range. */
    EnergyHistoryDTO toDto(Collection<EnergyParticipant> participants, Figures figures, List<Bucket> buckets,
            Instant from, Instant to, Instant end, HistoryInterval interval, Warnings warnings) {
        EnergyHistoryDTO dto = new EnergyHistoryDTO();
        dto.interval = interval.id();
        dto.consumers.addAll(consumerInfos(participants));
        dto.totals.currency = figures.currency;
        for (int i = 0; i < buckets.size(); i++) {
            Bucket bucket = buckets.get(i);
            EnergyHistoryBucketDTO out = new EnergyHistoryBucketDTO();
            out.start = iso(bucket.start);
            out.end = iso(bucket.end);
            out.partial = bucket.start.toInstant().isBefore(from) || bucket.end.toInstant().isAfter(end);
            out.gridImport = figures.gridImport.at(i);
            out.gridExport = figures.gridExport.at(i);
            Double solar = figures.solar.at(i);
            out.solar = heldAtZero(solar);
            out.batteryCharge = figures.charge.at(i);
            out.batteryDischarge = figures.discharge.at(i);
            out.home = withSolarHeldAtZero(figures.home.at(i), solar);
            out.cost = figures.cost.at(i);
            out.compensation = figures.compensation.at(i);
            out.unpricedImport = positive(figures.unpricedImport.at(i));
            out.unpricedExport = positive(figures.unpricedExport.at(i));
            out.solarForecast = figures.solarForecast.at(i);
            Instant lo = max(bucket.start.toInstant(), from);
            Instant hi = min(bucket.end.toInstant(), end);
            out.saved = hi.isAfter(lo)
                    ? savings(figures, out.gridImport, out.unpricedImport, out.cost, figures.selfConsumedSolar.at(i),
                            figures.selfConsumedValue.at(i, figures.selfConsumedUnknown[i]), lo, hi)
                    : null;
            final int index = i;
            figures.consumers.forEach((id, series) -> {
                Double value = series.at(index);
                if (value != null) {
                    out.consumers.put(id, value);
                }
            });
            dto.buckets.add(out);
        }

        EnergyHistoryTotalsDTO totals = dto.totals;
        totals.gridImport = figures.gridImport.total();
        totals.gridExport = figures.gridExport.total();
        Double solarTotal = figures.solar.total();
        totals.solar = heldAtZero(solarTotal);
        totals.batteryCharge = figures.charge.total();
        totals.batteryDischarge = figures.discharge.total();
        totals.home = withSolarHeldAtZero(figures.home.total(), solarTotal);
        totals.unpricedImport = positive(figures.unpricedImport.total());
        totals.unpricedExport = positive(figures.unpricedExport.total());
        if (totals.unpricedImport != null) {
            warnings.add(kilowattHours(totals.unpricedImport) + " bought before prices were available has no cost");
        }
        if (totals.unpricedExport != null) {
            warnings.add(
                    kilowattHours(totals.unpricedExport) + " sold before prices were available has no compensation");
        }
        totals.solarForecast = figures.solarForecast.total();
        totals.cost = figures.cost.total();
        totals.compensation = figures.compensation.total();
        figures.consumers.forEach((id, series) -> {
            Double value = series.total();
            if (value != null) {
                totals.consumers.put(id, value);
            }
        });
        boolean anyUnknown = false;
        for (boolean unknown : figures.selfConsumedUnknown) {
            anyUnknown |= unknown;
        }
        totals.saved = end.isAfter(from) ? savings(figures, totals.gridImport, totals.unpricedImport, totals.cost,
                figures.selfConsumedSolar.total(), anyUnknown ? null : figures.selfConsumedValue.total(), from, end)
                : null;
        dto.savingsBasis.put(EnergyHistorySavingsDTO.LOAD_SHIFTING, LOAD_SHIFTING_BASIS);
        dto.savingsBasis.put(EnergyHistorySavingsDTO.SELF_CONSUMPTION, SELF_CONSUMPTION_BASIS);
        dto.savingsBasis.put(EnergyHistorySavingsDTO.TOTAL, TOTAL_BASIS);
        totals.selfSufficiency = share(totals.home, totals.gridImport);
        totals.selfConsumption = share(totals.solar, totals.gridExport);

        dto.solarForecast = solarForecast(from, to);
        dto.warnings = warnings.messages;
        return dto;
    }

    /**
     * Works out what a period saved, or {@code null} when nothing can be: load shifting needs the cost, the import and
     * a price for part of the period, the self-consumption value comes worked out per hour.
     */
    static @Nullable EnergyHistorySavingsDTO savings(Figures figures, @Nullable Double gridImport,
            @Nullable Double unpricedImport, @Nullable Double cost, @Nullable Double selfConsumedSolar,
            @Nullable Double selfConsumedValue, Instant lo, Instant hi) {
        EnergyHistorySavingsDTO saved = new EnergyHistorySavingsDTO();
        PriceSetup setup = figures.prices;
        if (setup != null && setup.consumption().isPresent() && gridImport != null && cost != null) {
            double[] mean = pricedMean(setup.consumption().get().values().slots(), lo, hi);
            if (mean[1] > 0) {
                double priced = Math.max(0, gridImport - (unpricedImport == null ? 0 : unpricedImport));
                saved.averageImportPrice = round(mean[0]);
                saved.pricedImport = round(priced);
                saved.loadShifting = round(mean[0] * priced - cost);
            }
        }
        saved.selfConsumedSolar = selfConsumedSolar;
        saved.selfConsumption = selfConsumedValue;
        if (saved.loadShifting != null && saved.selfConsumption != null) {
            saved.total = round(saved.loadShifting + saved.selfConsumption);
        }
        if (saved.loadShifting == null && saved.selfConsumption == null && saved.selfConsumedSolar == null) {
            return null;
        }
        return saved;
    }

    /**
     * Returns the time-weighted mean price over the priced part of a span and the priced hours, the latter 0 when no
     * part of it has a price.
     */
    static double[] pricedMean(List<Slot> slots, Instant lo, Instant hi) {
        double weighted = 0;
        double pricedHours = 0;
        for (Slot slot : slots) {
            Instant start = max(slot.start(), lo);
            Instant end = min(slot.end(), hi);
            if (end.isAfter(start)) {
                double hours = hours(start, end);
                weighted += slot.value() * hours;
                pricedHours += hours;
            }
        }
        return new double[] { pricedHours > 0 ? weighted / pricedHours : 0, pricedHours };
    }

    /**
     * Returns the one price in force over the whole of a span, or NaN when part of it has none or, unless
     * {@code anyMean}, the price changes within it.
     */
    static double priceOver(List<Slot> slots, Instant lo, Instant hi, boolean anyMean) {
        double[] mean = pricedMean(slots, lo, hi);
        if (Math.abs(mean[1] - hours(lo, hi)) > 1e-9) {
            return Double.NaN;
        }
        if (!anyMean) {
            for (Slot slot : slots) {
                if (slot.end().isAfter(lo) && slot.start().isBefore(hi) && Math.abs(slot.value() - mean[0]) > 1e-12) {
                    return Double.NaN;
                }
            }
        }
        return mean[0];
    }

    /** Holds a solar figure at zero: the inverter's own draw can take a bucket below it, the energy cannot. */
    private static @Nullable Double heldAtZero(@Nullable Double solar) {
        if (solar == null) {
            return null;
        }
        return Math.max(0, solar);
    }

    /**
     * Returns the home load for a bucket whose solar figure is held at zero. The load is made of the other sources and
     * the signed solar; what the inverter drew beyond what it produced is load too, so that the figures shown add up.
     */
    private static @Nullable Double withSolarHeldAtZero(@Nullable Double home, @Nullable Double solar) {
        if (home == null || solar == null || solar >= 0) {
            return home;
        }
        return round(home - solar);
    }

    private static @Nullable Double positive(@Nullable Double value) {
        if (value == null || value <= 0) {
            return null;
        }
        return value;
    }

    private static String kilowattHours(double value) {
        return String.format(Locale.ROOT, "%.2f kWh", value);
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

    List<Bucket> buckets(Instant from, Instant to, HistoryInterval interval) {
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

    /**
     * Returns the prices of the grid in kWh, or {@code null} when there is no price registry. What is wrong with them
     * is
     * added to the warnings.
     */
    @Nullable
    PriceSetup priceSetup(Warnings warnings) {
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
        return new PriceSetup(consumption, feedIn, currency);
    }

    /** Prices the grid energy and returns the currency of the prices, or {@code null} if there is none. */
    private static @Nullable String priceFigures(Quantity gridImport, Quantity gridExport, Run run, Figures figures,
            @Nullable PriceSetup setup) {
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

    private static void price(Quantity quantity, Run run, Series series, Series unpriced, EnergyPriceSeries prices,
            DoubleUnaryOperator transform) {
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
    private static void priceMetered(Series metered, Run run, Series series, Series unpriced,
            EnergyPriceSeries prices) {
        List<Slot> slots = prices.values().slots();
        for (int i = 0; i < run.buckets.size(); i++) {
            Instant lo = max(run.buckets.get(i).start.toInstant(), run.from);
            Instant hi = min(run.buckets.get(i).end.toInstant(), run.end);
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
                    weighted += covering.value() * hours(at, stop);
                } else {
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                    unpricedHours += hours(at, stop);
                }
                at = stop;
            }
            series.add(i, metered.raw(i) * weighted / hours(lo, hi));
            if (unpricedHours > 0 && metered.raw(i) > 0) {
                unpriced.add(i, metered.raw(i) * unpricedHours / hours(lo, hi));
            }
        }
    }

    /**
     * Adds the energy of each span times the price in force to the buckets, and the energy that falls where there is no
     * price to {@code unpriced}.
     */
    private static void price(List<Segment> segments, List<Bucket> buckets, Series series, Series unpriced,
            EnergyPriceSeries prices, DoubleUnaryOperator transform) {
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
                    series.add(index, power * hours(at, stop) / 1000 * covering.value());
                } else {
                    for (Slot slot : slots) {
                        if (slot.start().isAfter(at) && slot.start().isBefore(stop)) {
                            stop = slot.start();
                        }
                    }
                    if (power > 0) {
                        unpriced.add(index, power * hours(at, stop) / 1000);
                    }
                }
                at = stop;
            }
        });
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

    /** Lists the forecast PV production of the range by local hour. */
    private @Nullable List<SolarForecastSlotDTO> solarForecast(Instant from, Instant to) {
        TreeMap<Instant, Double> hours = new TreeMap<>();
        for (ForecastPiece piece : forecastPieces(from, to)) {
            Instant at = piece.start();
            while (at.isBefore(piece.end())) {
                Instant hourStart = at.atZone(zone).truncatedTo(ChronoUnit.HOURS).toInstant();
                Instant hourEnd = hourStart.atZone(zone).plusHours(1).toInstant();
                ForecastPiece part = piece.within(at, hourEnd);
                if (part != null) {
                    hours.merge(hourStart, part.kilowattHours(), Double::sum);
                }
                at = hourEnd;
            }
        }
        if (hours.isEmpty()) {
            return null;
        }
        List<SolarForecastSlotDTO> slots = new ArrayList<>(hours.size());
        hours.forEach((start, kilowattHours) -> {
            SolarForecastSlotDTO out = new SolarForecastSlotDTO();
            out.start = start.toString();
            out.kWh = round(kilowattHours);
            slots.add(out);
        });
        return slots;
    }

    /**
     * Returns the forecast PV production over the range as stretches that do not overlap. What is stored supplies the
     * past; the forecast in force now supplies what it covers, and what is stored fills in whatever lies outside it, so
     * no stretch is counted twice.
     */
    List<ForecastPiece> forecastPieces(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            return List.of();
        }
        ForecastRegistry registry = forecasts;
        @Nullable
        ForecastSeries live = registry == null ? null : registry.getSeries(ForecastRole.SOLAR_PRODUCTION).orElse(null);
        StoredForecast reader = storedForecast;
        @Nullable
        ForecastSeries stored = null;
        if (reader != null) {
            try {
                stored = reader.read(from, to).orElse(null);
            } catch (RuntimeException e) {
                stored = null;
            }
        }
        List<ForecastPiece> pieces = new ArrayList<>();
        if (live != null) {
            pieces.addAll(pieces(live, from, to, null, null));
        }
        if (stored != null) {
            pieces.addAll(
                    pieces(stored, from, to, live == null ? null : live.start(), live == null ? null : live.end()));
        }
        pieces.sort((a, b) -> a.start().compareTo(b.start()));
        return pieces;
    }

    /**
     * The energy of a series within the range, leaving out what lies in the {@code skipFrom} to {@code skipTo} span.
     */
    private static List<ForecastPiece> pieces(ForecastSeries series, Instant from, Instant to,
            @Nullable Instant skipFrom, @Nullable Instant skipTo) {
        List<ForecastPiece> pieces = new ArrayList<>();
        for (int i = 0; i < series.size(); i++) {
            Slot slot = series.slotAt(i);
            if (!slot.end().isAfter(from) || !slot.start().isBefore(to)) {
                continue;
            }
            double kilowattHours;
            try {
                kilowattHours = series.energyKilowattHoursAt(i);
            } catch (IllegalStateException e) {
                return List.of();
            }
            ForecastPiece whole = new ForecastPiece(slot.start(), slot.end(), kilowattHours);
            if (skipFrom == null || skipTo == null) {
                add(pieces, whole.within(from, to));
            } else {
                add(pieces, whole.within(from, min(to, skipFrom)));
                add(pieces, whole.within(max(from, skipTo), to));
            }
        }
        return pieces;
    }

    private static void add(List<ForecastPiece> pieces, @Nullable ForecastPiece piece) {
        if (piece != null) {
            pieces.add(piece);
        }
    }

    /**
     * Returns the forecast energy in each bucket within {@code from} and {@code end}; a bucket without any has none.
     */
    private Series forecastFigures(List<Bucket> buckets, Instant from, Instant end) {
        Series series = new Series(buckets.size());
        if (!end.isAfter(from)) {
            return series;
        }
        List<ForecastPiece> pieces = forecastPieces(from, end);
        int first = 0;
        for (int i = 0; i < buckets.size(); i++) {
            Instant lo = max(buckets.get(i).start.toInstant(), from);
            Instant hi = min(buckets.get(i).end.toInstant(), end);
            if (!hi.isAfter(lo)) {
                continue;
            }
            while (first < pieces.size() && !pieces.get(first).end().isAfter(lo)) {
                first++;
            }
            boolean any = false;
            double sum = 0;
            for (int j = first; j < pieces.size() && pieces.get(j).start().isBefore(hi); j++) {
                ForecastPiece part = pieces.get(j).within(lo, hi);
                if (part != null) {
                    sum += part.kilowattHours();
                    any = true;
                }
            }
            if (any) {
                series.add(i, sum);
            }
        }
        return series;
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

    record Bucket(ZonedDateTime start, ZonedDateTime end) {
    }

    /** The prices of the grid in kWh; the feed-in price is absent when it is in another currency than the import. */
    record PriceSetup(Optional<EnergyPriceSeries> consumption, Optional<EnergyPriceSeries> feedIn,
            @Nullable String currency) {
    }

    /** The figures of a list of buckets: each series has one value per bucket. */
    static final class Figures {

        final Series gridImport;
        final Series gridExport;
        final Series solar;
        final Series charge;
        final Series discharge;
        final Series home;
        final Series cost;
        final Series compensation;
        Series unpricedImport;
        Series unpricedExport;
        Series solarForecast;
        final Series selfConsumedSolar;
        final Series selfConsumedValue;
        final boolean[] selfConsumedUnknown;
        final Map<String, Series> consumers = new LinkedHashMap<>();
        @Nullable
        String currency;
        @Nullable
        PriceSetup prices;

        Figures(Series gridImport, Series gridExport, Series solar, Series charge, Series discharge, Series home,
                Series cost, Series compensation) {
            this.gridImport = gridImport;
            this.gridExport = gridExport;
            this.solar = solar;
            this.charge = charge;
            this.discharge = discharge;
            this.home = home;
            this.cost = cost;
            this.compensation = compensation;
            this.unpricedImport = new Series(cost.size());
            this.unpricedExport = new Series(cost.size());
            this.solarForecast = new Series(cost.size());
            this.selfConsumedSolar = new Series(cost.size());
            this.selfConsumedValue = new Series(cost.size());
            this.selfConsumedUnknown = new boolean[cost.size()];
        }

        /**
         * Books the solar a stretch of a bucket used on site and what it would have cost to import. Without the solar
         * or the export figure, or a price where solar was used, the bucket's value is unknown. A stretch longer than
         * one price slot is only valued when the price is the same all through, unless {@code anyMean}.
         */
        void selfConsumed(int bucket, @Nullable Double solar, @Nullable Double export, Instant lo, Instant hi,
                boolean anyMean) {
            if (solar == null || export == null) {
                selfConsumedUnknown[bucket] = true;
                return;
            }
            double used = Math.max(0, Math.max(0, solar) - export);
            selfConsumedSolar.add(bucket, used);
            if (used <= 0) {
                selfConsumedValue.add(bucket, 0);
                return;
            }
            PriceSetup setup = prices;
            double price = setup == null || setup.consumption().isEmpty() ? Double.NaN
                    : priceOver(setup.consumption().get().values().slots(), lo, hi, anyMean);
            if (Double.isNaN(price)) {
                selfConsumedUnknown[bucket] = true;
            } else {
                selfConsumedValue.add(bucket, used * price);
            }
        }

        static Figures blank(int size) {
            return new Figures(new Series(size), new Series(size), new Series(size), new Series(size), new Series(size),
                    new Series(size), new Series(size), new Series(size));
        }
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
    static class Series {

        private final double[] values;
        private final boolean[] known;

        Series(int size) {
            values = new double[size];
            known = new boolean[size];
        }

        int size() {
            return values.length;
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
        Double at(int index, boolean unknown) {
            return unknown ? null : at(index);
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

    static class Warnings {

        final List<String> messages = new ArrayList<>();
        final List<String> setup = new ArrayList<>();

        /** Adds a message about the state of the prices rather than about the data of a range. */
        void addSetup(String message) {
            add(message);
            setup.add(message);
        }

        void add(String message) {
            if (!messages.contains(message)) {
                messages.add(message);
            }
        }
    }
}
