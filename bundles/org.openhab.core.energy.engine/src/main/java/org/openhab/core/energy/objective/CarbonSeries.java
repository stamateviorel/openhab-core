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
package org.openhab.core.energy.objective;

import java.time.Instant;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The carbon content of grid electricity per future slot: a CO<sub>2</sub> intensity, or a renewable share standing
 * in for one.
 *
 * @param sourceId the source that published this series
 * @param unit the unit of the values, {@code g/kWh} for an intensity, a percentage or ratio for a share
 * @param generatedAt when the source produced the values
 * @param values the values with their slot geometry and sense
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record CarbonSeries(String sourceId, Unit<?> unit, Instant generatedAt, SlotSeries values) {

    /**
     * Validates the series.
     *
     * @throws IllegalArgumentException if the source id is blank
     */
    public CarbonSeries {
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
    }

    /**
     * Creates an emission-intensity series in g/kWh; lower is better.
     *
     * @param sourceId the source that published it
     * @param generatedAt when it was produced
     * @param values the values and their slot geometry
     * @return the series, read as lower-is-better
     */
    public static CarbonSeries intensity(String sourceId, Instant generatedAt, SlotSeries values) {
        return new CarbonSeries(sourceId, Units.GRAM_PER_KILOWATT_HOUR, generatedAt,
                values.withSense(SeriesSense.LOWER_IS_BETTER));
    }

    /**
     * Creates a renewable-share series as a percentage; higher is better.
     *
     * @param sourceId the source that published it
     * @param generatedAt when it was produced
     * @param values the values and their slot geometry
     * @return the series, read as higher-is-better
     */
    public static CarbonSeries renewableShare(String sourceId, Instant generatedAt, SlotSeries values) {
        return new CarbonSeries(sourceId, Units.PERCENT, generatedAt, values.withSense(SeriesSense.HIGHER_IS_BETTER));
    }

    /**
     * Returns whether this series is an emission intensity rather than a share.
     *
     * @return {@code true} if the unit is compatible with {@code g/kWh}
     */
    public boolean isEmissionIntensity() {
        return unit.isCompatible(Units.GRAM_PER_KILOWATT_HOUR);
    }

    /**
     * Returns which end of this series is the good end.
     *
     * @return the sense
     */
    public SeriesSense sense() {
        return values.sense();
    }

    /**
     * Returns the number of slots.
     *
     * @return the slot count
     */
    public int size() {
        return values.size();
    }

    /**
     * Returns one slot.
     *
     * @param index the slot index
     * @return the slot
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public Slot slotAt(int index) {
        return values.slotAt(index);
    }

    /**
     * Returns one value in this series' unit.
     *
     * @param index the slot index
     * @return the value
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public double valueAt(int index) {
        return values.valueAt(index);
    }

    /**
     * Returns one value as a quantity.
     *
     * @param index the slot index
     * @return the value with its unit
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public QuantityType<?> quantityAt(int index) {
        return new QuantityType<>(valueAt(index), unit);
    }

    /**
     * Returns the same series carrying different values, keeping identity, unit and sense.
     *
     * @param derived the derived values
     * @return the derived series
     * @throws IllegalArgumentException if the derived series has a different number of slots
     */
    public CarbonSeries withValues(SlotSeries derived) {
        if (derived.size() != values.size()) {
            throw new IllegalArgumentException("a derived carbon series must keep the slot geometry: expected "
                    + values.size() + " slots but got " + derived.size());
        }
        return new CarbonSeries(sourceId, unit, generatedAt, derived.withSense(values.sense()));
    }
}
