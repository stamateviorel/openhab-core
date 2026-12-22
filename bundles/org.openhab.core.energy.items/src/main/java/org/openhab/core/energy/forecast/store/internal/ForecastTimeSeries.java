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
package org.openhab.core.energy.forecast.store.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.types.State;
import org.openhab.core.types.TimeSeries;

/**
 * Converts between core's {@link TimeSeries} and the {@link SlotSeries} used for calculations. A value is held from
 * its own timestamp until the next entry's.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class ForecastTimeSeries {

    private ForecastTimeSeries() {
    }

    /**
     * Converts a core {@link TimeSeries} into slots, holding each value until the next entry.
     *
     * @param series the transported series
     * @param unit the unit the values are read in; a typed entry is converted into it, an untyped one is taken as
     *            already being in it
     * @param sense whether a lower or a higher value is the better one
     * @param lastEntryWidth how long the final entry applies for
     * @return the slots
     * @throws IllegalArgumentException if the series is empty, an entry cannot be read as a number in the given unit,
     *             or the final width is not positive
     */
    public static SlotSeries toSlots(TimeSeries series, Unit<?> unit, SeriesSense sense, Duration lastEntryWidth) {
        if (lastEntryWidth.isZero() || lastEntryWidth.isNegative()) {
            throw new IllegalArgumentException("lastEntryWidth must be positive but was " + lastEntryWidth);
        }
        List<TimeSeries.Entry> entries = series.getStates().toList();
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("a time series with no entry carries no forecast");
        }
        List<Slot> slots = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            TimeSeries.Entry entry = entries.get(i);
            Instant end = i + 1 < entries.size() ? entries.get(i + 1).timestamp()
                    : entry.timestamp().plus(lastEntryWidth);
            slots.add(new Slot(entry.timestamp(), end, value(entry.state(), unit)));
        }
        return new SlotSeries(slots, sense);
    }

    /**
     * Converts a core {@link TimeSeries} into slots, assuming the final entry is as wide as the one before it.
     *
     * @param series the transported series
     * @param unit the unit the values are read in
     * @param sense whether a lower or a higher value is the better one
     * @return the slots
     * @throws IllegalArgumentException if the series holds fewer than two entries, in which case the final width
     *             cannot be assumed and has to be given
     */
    public static SlotSeries toSlots(TimeSeries series, Unit<?> unit, SeriesSense sense) {
        List<TimeSeries.Entry> entries = series.getStates().toList();
        if (entries.size() < 2) {
            throw new IllegalArgumentException("the width of the last entry cannot be assumed from a series of "
                    + entries.size() + " entries; state it explicitly");
        }
        Duration lastWidth = Duration.between(entries.get(entries.size() - 2).timestamp(),
                entries.getLast().timestamp());
        return toSlots(series, unit, sense, lastWidth);
    }

    /**
     * Converts a forecast into a core {@link TimeSeries} for transport or publication.
     * <p>
     * Each slot becomes one quantity entry at its start; slot ends are not transported, so a round trip through
     * {@link #toSlots(TimeSeries, Unit, SeriesSense, Duration)} needs the final width again. With
     * {@link TimeSeries.Policy#REPLACE} the receiver deletes everything between the first and last timestamp,
     * including entries in gaps of a sparse series.
     *
     * @param forecast the forecast to transport
     * @param policy what the receiving side should do with entries it already has
     * @return the transported series
     */
    public static TimeSeries toTimeSeries(ForecastSeries forecast, TimeSeries.Policy policy) {
        TimeSeries series = new TimeSeries(policy);
        for (Slot slot : forecast.values().slots()) {
            series.add(slot.start(), new QuantityType<>(slot.value(), forecast.unit()));
        }
        return series;
    }

    private static double value(State state, Unit<?> unit) {
        if (state instanceof QuantityType<?> quantity) {
            @Nullable
            QuantityType<?> converted = quantity.toUnit(unit);
            if (converted == null) {
                throw new IllegalArgumentException("a value in " + quantity.getUnit() + " is not a " + unit);
            }
            return converted.doubleValue();
        }
        if (state instanceof DecimalType decimal) {
            return decimal.doubleValue();
        }
        throw new IllegalArgumentException("a " + state.getClass().getSimpleName() + " carries no forecast value");
    }

    /**
     * Reads a single state as a number in a unit.
     *
     * @param state the state to read
     * @param unit the unit to read it in
     * @return the value, or {@code null} when the state carries no number in that unit
     */
    public static @Nullable Double valueOf(State state, Unit<?> unit) {
        try {
            return value(state, unit);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
