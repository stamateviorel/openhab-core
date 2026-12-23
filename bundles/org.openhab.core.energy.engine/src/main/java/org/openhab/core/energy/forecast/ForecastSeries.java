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
package org.openhab.core.energy.forecast;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.function.DoubleUnaryOperator;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * One forecast: the values of a {@link ForecastRole} in a unit, as produced by a source at a given time.
 * Values are held in a {@link SlotSeries}, so slot geometry and ordering are those of that type.
 *
 * @param role what the series is about
 * @param sourceId the id of the source that produced it
 * @param unit the unit every value is in
 * @param generatedAt when the run that produced these values was made
 * @param values the values and their slots
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ForecastSeries(ForecastRole role, String sourceId, Unit<?> unit, Instant generatedAt, SlotSeries values) {

    /**
     * Validates the series.
     *
     * @throws IllegalArgumentException if the source id is blank
     */
    public ForecastSeries {
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
    }

    /**
     * Creates a series, taking the sense the role falls back to.
     *
     * @param role what the series is about
     * @param sourceId the id of the source that produced it
     * @param unit the unit every value is in
     * @param generatedAt when the run was made
     * @param values the numbers and their slot geometry
     * @return the series, carrying the role's default sense
     */
    public static ForecastSeries of(ForecastRole role, String sourceId, Unit<?> unit, Instant generatedAt,
            SlotSeries values) {
        return new ForecastSeries(role, sourceId, unit, generatedAt, values.withSense(role.defaultSense()));
    }

    /**
     * Returns the number of slots.
     *
     * @return the slot count, always at least one
     */
    public int size() {
        return values.size();
    }

    /**
     * Returns the start of the first slot.
     *
     * @return the first instant the forecast covers
     */
    public Instant start() {
        return values.start();
    }

    /**
     * Returns the end of the last slot.
     *
     * @return the first instant after the forecast
     */
    public Instant end() {
        return values.end();
    }

    /**
     * Returns the sense of the series.
     *
     * @return the sense the series carries
     */
    public SeriesSense sense() {
        return values.sense();
    }

    /**
     * Returns one slot.
     *
     * @param index the zero-based slot index
     * @return the slot
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public Slot slotAt(int index) {
        return values.slotAt(index);
    }

    /**
     * Returns the value covering an instant.
     *
     * @param instant the instant to look up
     * @return the value, or empty when the instant falls outside the forecast or into a gap
     */
    public OptionalDouble valueAt(Instant instant) {
        OptionalInt index = values.indexAt(instant);
        return index.isPresent() ? OptionalDouble.of(values.valueAt(index.getAsInt())) : OptionalDouble.empty();
    }

    /**
     * Returns one value as a typed quantity.
     *
     * @param index the zero-based slot index
     * @return the value with its unit
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public QuantityType<?> quantityAt(int index) {
        return new QuantityType<>(values.valueAt(index), unit);
    }

    /**
     * Returns the energy of one slot in kilowatt-hours: a power value is integrated over the slot width, an energy
     * value is converted.
     *
     * @param index the zero-based slot index
     * @return the energy in the slot, in kilowatt-hours
     * @throws IllegalStateException if the series is in neither a power nor an energy unit
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public double energyKilowattHoursAt(int index) {
        Slot slot = values.slotAt(index);
        if (unit.isCompatible(Units.KILOWATT_HOUR)) {
            return converted(slot.value(), Units.KILOWATT_HOUR);
        }
        if (unit.isCompatible(Units.WATT)) {
            return converted(slot.value(), Units.WATT) * hours(slot.duration()) / 1000;
        }
        throw new IllegalStateException(
                "a series in " + unit + " carries no energy; only power and energy series can be integrated");
    }

    private double converted(double value, Unit<?> target) {
        @Nullable
        QuantityType<?> converted = new QuantityType<>(value, unit).toUnit(target);
        if (converted == null) {
            throw new IllegalStateException("a value in " + unit + " cannot be converted to " + target);
        }
        return converted.doubleValue();
    }

    /**
     * Returns this series normalized onto the site's {@link SignConvention}.
     *
     * @param invert whether the source counts the opposite way round
     * @return the normalized series, or this one when nothing has to change
     */
    public ForecastSeries normalized(boolean invert) {
        return invert ? mapValues(value -> SignConvention.normalize(value, true)) : this;
    }

    /**
     * Returns this series with every value passed through a function, keeping everything else.
     *
     * @param function what to do to each value
     * @return the mapped series
     */
    public ForecastSeries mapValues(DoubleUnaryOperator function) {
        List<Slot> mapped = new ArrayList<>(values.size());
        for (Slot slot : values.slots()) {
            mapped.add(new Slot(slot.start(), slot.end(), function.applyAsDouble(slot.value())));
        }
        return new ForecastSeries(role, sourceId, unit, generatedAt, new SlotSeries(mapped, values.sense()));
    }

    /**
     * Returns this series with different values and the same identity.
     *
     * @param newValues the numbers to carry instead
     * @return the series carrying the given numbers
     */
    public ForecastSeries withValues(SlotSeries newValues) {
        return new ForecastSeries(role, sourceId, unit, generatedAt, newValues);
    }

    /**
     * Tells whether this series is older than a given age.
     *
     * @param now the moment to measure from
     * @param maximumAge how old a run may be before it counts as stale
     * @return {@code true} if the run is older than the given age
     */
    public boolean isStale(Instant now, Duration maximumAge) {
        return generatedAt.plus(maximumAge).isBefore(now);
    }

    private static double hours(Duration duration) {
        return duration.toNanos() / (double) Duration.ofHours(1).toNanos();
    }
}
