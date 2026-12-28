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

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Function;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.metering.internal.MeterDeclaration.Reading;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;

/**
 * Works out what a meter counted in each of a row of spans. A figure that the readings do not tell is
 * {@link Double#NaN}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class MeterUsageCalculator {

    /**
     * How far a counter has to fall before it is taken to have begun again from zero. A smaller fall is a correction
     * of the reading and counts as no use.
     */
    static final double RESET_FRACTION = 0.9;

    private final MeterReadings readings;
    private final Function<String, @Nullable State> current;

    /**
     * Creates the calculator.
     *
     * @param readings the persisted readings
     * @param current gives the state an Item has now
     */
    MeterUsageCalculator(MeterReadings readings, Function<String, @Nullable State> current) {
        this.readings = readings;
        this.current = current;
    }

    /**
     * A span of time, the end exclusive.
     *
     * @param start the start
     * @param end the end, after the start
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Span(Instant start, Instant end) {
    }

    /**
     * Returns what the meter counted in each span, in its unit.
     *
     * @param meter the meter
     * @param spans spans in time order that do not overlap and do not reach past {@code now}
     * @param now the present
     * @return one figure per span
     * @throws IllegalArgumentException if the spans are not in time order or overlap, or if a flow meter has more
     *             readings in the spans than can be taken in
     */
    double[] usage(MeterDeclaration meter, List<Span> spans, Instant now) {
        requireInOrder(spans);
        if (spans.isEmpty()) {
            return new double[0];
        }
        return meter.reading() == Reading.FLOW ? flow(meter, spans) : counter(meter, spans, now);
    }

    /**
     * Returns the price of one unit at the start of each span. The price Item is read in one pass, however many
     * spans there are.
     *
     * @param meter the meter
     * @param spans spans in time order that do not overlap
     * @return one price per span, {@link Double#NaN} when the meter has none
     * @throws IllegalArgumentException if the spans are not in time order or overlap, or if the price Item has more
     *             readings in the spans than can be taken in
     */
    double[] prices(MeterDeclaration meter, List<Span> spans) {
        requireInOrder(spans);
        double[] prices = new double[spans.size()];
        Double fixed = meter.price();
        String priceItem = meter.priceItem();
        if (fixed != null || priceItem == null || spans.isEmpty()) {
            Arrays.fill(prices, fixed != null ? fixed : Double.NaN);
            return prices;
        }
        NavigableMap<Instant, Double> changes = new TreeMap<>();
        readings.forEach(priceItem, spans.get(0).start(), spans.get(spans.size() - 1).end(), (time, state) -> {
            double price = plain(state);
            if (!Double.isNaN(price)) {
                changes.put(time, price);
            }
        });
        // before the first persisted price the price of now is the best there is
        double now = plain(current.apply(priceItem));
        for (int i = 0; i < prices.length; i++) {
            Map.Entry<Instant, Double> then = changes.floorEntry(spans.get(i).start());
            prices[i] = then != null ? then.getValue() : now;
        }
        return prices;
    }

    /**
     * Returns what the Item of the meter shows now: the total of a counter in the unit of the meter, the rate of a
     * flow as the Item gives it.
     */
    double shown(MeterDeclaration meter) {
        State state = current.apply(meter.itemName());
        return meter.reading() == Reading.FLOW ? plain(state) : amount(meter, state);
    }

    private static void requireInOrder(List<Span> spans) {
        Instant previousEnd = null;
        for (Span span : spans) {
            if (previousEnd != null && span.start().isBefore(previousEnd)) {
                throw new IllegalArgumentException("the spans must be in time order and must not overlap");
            }
            previousEnd = span.end();
        }
    }

    private double[] counter(MeterDeclaration meter, List<Span> spans, Instant now) {
        Map<Instant, Double> totals = new HashMap<>();
        double[] usage = new double[spans.size()];
        for (int i = 0; i < usage.length; i++) {
            Span span = spans.get(i);
            double start = total(meter, span.start(), now, totals);
            if (Double.isNaN(start)) {
                // a meter that was added inside the span counts from its first reading
                start = amount(meter, readings.firstIn(meter.itemName(), span.start(), span.end()));
            }
            double end = total(meter, span.end(), now, totals);
            if (Double.isNaN(start) || Double.isNaN(end)) {
                usage[i] = Double.NaN;
            } else if (end >= start) {
                usage[i] = end - start;
            } else {
                usage[i] = end < start * RESET_FRACTION ? end : 0;
            }
        }
        return usage;
    }

    private double total(MeterDeclaration meter, Instant moment, Instant now, Map<Instant, Double> known) {
        Double cached = known.get(moment);
        if (cached != null) {
            return cached;
        }
        double total = Double.NaN;
        if (!moment.isBefore(now)) {
            total = amount(meter, current.apply(meter.itemName()));
        }
        if (Double.isNaN(total)) {
            total = amount(meter, readings.at(meter.itemName(), moment));
        }
        known.put(moment, total);
        return total;
    }

    private double[] flow(MeterDeclaration meter, List<Span> spans) {
        Instant from = spans.get(0).start();
        Instant to = spans.get(spans.size() - 1).end();
        FlowSum sum = new FlowSum(meter, spans);
        readings.forEach(meter.itemName(), from, to, sum::reading);
        return sum.finish(to);
    }

    /** Returns a counter state in the unit of the meter. */
    private static double amount(MeterDeclaration meter, @Nullable State state) {
        Unit<?> unit = meter.unit();
        Double amount = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = unit == null ? quantity : quantity.toUnit(unit);
            amount = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            Unit<?> itemUnit = meter.itemUnit();
            if (unit != null && itemUnit != null && !unit.equals(itemUnit)) {
                QuantityType<?> converted = new QuantityType<>(decimal.toBigDecimal(), itemUnit).toUnit(unit);
                amount = converted == null ? null : converted.doubleValue();
            } else {
                amount = decimal.doubleValue();
            }
        }
        return amount == null || !Double.isFinite(amount) ? Double.NaN : amount;
    }

    /** Returns a state as the number it shows, whatever its unit. */
    private static double plain(@Nullable State state) {
        Double value = null;
        if (state instanceof QuantityType<?> quantity) {
            value = quantity.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            value = decimal.doubleValue();
        }
        return value == null || !Double.isFinite(value) ? Double.NaN : value;
    }

    /**
     * Adds a rate up over the spans: each reading holds until the next one, but no longer than the meter declares.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private static final class FlowSum {

        private final MeterDeclaration meter;
        private final List<Span> spans;
        private final double[] sums;
        private final boolean[] covered;
        private final Map<Unit<?>, Double> perSecond = new HashMap<>();

        /** Spans before this index end before the last reading, and readings only move on in time. */
        private int first;

        private @Nullable Instant since;
        private double rate = Double.NaN;

        FlowSum(MeterDeclaration meter, List<Span> spans) {
            this.meter = meter;
            this.spans = spans;
            this.sums = new double[spans.size()];
            this.covered = new boolean[spans.size()];
        }

        void reading(Instant time, State state) {
            add(time);
            since = time;
            rate = ratePerSecond(state);
        }

        double[] finish(Instant end) {
            add(end);
            for (int i = 0; i < sums.length; i++) {
                if (!covered[i]) {
                    sums[i] = Double.NaN;
                }
            }
            return sums;
        }

        /** Books the rate in force from the last reading up to a moment. */
        private void add(Instant next) {
            Instant from = since;
            if (from == null || Double.isNaN(rate) || !next.isAfter(from)) {
                return;
            }
            Duration maxAge = meter.maxAge();
            Instant until = maxAge != null && Duration.between(from, next).compareTo(maxAge) > 0 ? from.plus(maxAge)
                    : next;
            while (first < sums.length && !spans.get(first).end().isAfter(from)) {
                first++;
            }
            for (int i = first; i < sums.length && spans.get(i).start().isBefore(until); i++) {
                Span span = spans.get(i);
                Instant start = span.start().isAfter(from) ? span.start() : from;
                Instant end = span.end().isBefore(until) ? span.end() : until;
                if (end.isAfter(start)) {
                    sums[i] += rate * Duration.between(start, end).toMillis() / 1000.0;
                    covered[i] = true;
                }
            }
        }

        /** Returns what one second at this rate adds, in the unit of the meter. */
        private double ratePerSecond(State state) {
            Unit<?> stateUnit;
            double value;
            if (state instanceof QuantityType<?> quantity) {
                stateUnit = quantity.getUnit();
                value = quantity.doubleValue();
            } else if (state instanceof DecimalType decimal && meter.itemUnit() != null) {
                stateUnit = meter.itemUnit();
                value = decimal.doubleValue();
            } else {
                return Double.NaN;
            }
            Unit<?> unit = meter.unit();
            if (stateUnit == null || unit == null || !Double.isFinite(value)) {
                return Double.NaN;
            }
            Double factor = perSecond.computeIfAbsent(stateUnit, rateUnit -> {
                QuantityType<?> one = new QuantityType<>(1, rateUnit).multiply(new QuantityType<>(1, Units.SECOND))
                        .toUnit(unit);
                return one == null ? Double.NaN : one.doubleValue();
            });
            return factor == null ? Double.NaN : value * factor;
        }
    }
}
