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
package org.openhab.core.energy.price;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.dimension.Currency;
import org.openhab.core.library.dimension.EnergyPrice;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.types.TimeSeries;

/**
 * A future-timestamped series of energy prices. The {@link SlotSeries} carries geometry and numbers; this record adds
 * the currency, the unit of energy the prices are per, the market's time zone and the direction. Slots may have
 * differing widths.
 *
 * @param values the prices and their slots, in {@code currency} per {@code energyUnit}
 * @param currency the currency the prices are denominated in
 * @param energyUnit the unit of energy the prices are per
 * @param marketZone the time zone of the market that produced the series, which names its delivery day
 * @param direction whether the prices value an imported or an exported kilowatt-hour
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record EnergyPriceSeries(SlotSeries values, Unit<Currency> currency, Unit<Energy> energyUnit, ZoneId marketZone,
        PriceDirection direction) {

    /**
     * Builds a series of equally wide slots; the sense follows the direction.
     *
     * @param firstStart the start of the first slot
     * @param width the width of every slot
     * @param currency the currency
     * @param energyUnit the unit of energy the prices are per
     * @param marketZone the market's time zone
     * @param direction the direction these prices value
     * @param prices the price of each slot, in chronological order
     * @return the series
     */
    public static EnergyPriceSeries of(Instant firstStart, Duration width, Unit<Currency> currency,
            Unit<Energy> energyUnit, ZoneId marketZone, PriceDirection direction, double... prices) {
        return new EnergyPriceSeries(SlotSeries.uniform(firstStart, width, prices).withSense(direction.sense()),
                currency, energyUnit, marketZone, direction);
    }

    /**
     * Returns the typed price unit.
     *
     * @return the price unit, for example {@code EUR/kWh}
     */
    public Unit<EnergyPrice> priceUnit() {
        return EnergyPriceUnits.priceUnit(currency, energyUnit);
    }

    /**
     * Returns the number of slots.
     *
     * @return the slot count, at least one
     */
    public int size() {
        return values.size();
    }

    /**
     * Returns one slot's time interval.
     *
     * @param index the zero-based slot index
     * @return the slot
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public Slot slotAt(int index) {
        return values.slotAt(index);
    }

    /**
     * Returns one slot's price as a quantity.
     *
     * @param index the zero-based slot index
     * @return the price, in {@link #priceUnit()}
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public QuantityType<EnergyPrice> priceAt(int index) {
        return new QuantityType<>(values.valueAt(index), priceUnit());
    }

    /**
     * Returns the start of the first slot.
     *
     * @return the first instant the series covers
     */
    public Instant start() {
        return values.start();
    }

    /**
     * Returns the end of the last slot.
     *
     * @return the first instant after the series
     */
    public Instant end() {
        return values.end();
    }

    /**
     * Returns the delivery day, the calendar date the series starts on in the market's zone (not the site's zone or
     * UTC).
     *
     * @return the market-zone calendar date
     */
    public LocalDate deliveryDay() {
        return start().atZone(marketZone).toLocalDate();
    }

    /**
     * Tells whether this series covers exactly one whole delivery day in the market's zone; the day may be 23 or 25
     * hours
     * long.
     *
     * @return {@code true} if the series runs from the start of its delivery day to the start of the next
     */
    public boolean coversWholeDeliveryDay() {
        LocalDate day = deliveryDay();
        Instant dayStart = day.atStartOfDay(marketZone).toInstant();
        Instant nextDayStart = day.plusDays(1).atStartOfDay(marketZone).toInstant();
        return start().equals(dayStart) && end().equals(nextDayStart);
    }

    /**
     * Returns the same prices denominated per a different unit of energy. The currency is untouched.
     *
     * @param target the unit of energy the prices should be per
     * @return the converted series, or this one when the unit already matches
     */
    public EnergyPriceSeries toEnergyUnit(Unit<Energy> target) {
        if (target.equals(energyUnit)) {
            return this;
        }
        double factor = EnergyPriceUnits.energyDenominatorFactor(energyUnit, target);
        return withValues(scaled(values, factor)).withEnergyUnit(target);
    }

    /**
     * Returns this series with the prices multiplied by a factor.
     *
     * @param factor the multiplier
     * @return the scaled series
     */
    public EnergyPriceSeries scaledBy(double factor) {
        return withValues(scaled(values, factor));
    }

    /**
     * Returns this series with an amount added to every slot. The result is not clamped and may be negative.
     *
     * @param amount the amount to add, in this series' currency per its unit of energy
     * @return the shifted series
     */
    public EnergyPriceSeries plus(double amount) {
        List<Slot> shifted = new ArrayList<>(values.size());
        for (Slot slot : values.slots()) {
            shifted.add(new Slot(slot.start(), slot.end(), slot.value() + amount));
        }
        return withValues(new SlotSeries(shifted, values.sense()));
    }

    /**
     * Returns this series with other numbers and every other property kept.
     *
     * @param newValues the new numbers
     * @return the series
     */
    public EnergyPriceSeries withValues(SlotSeries newValues) {
        return new EnergyPriceSeries(newValues, currency, energyUnit, marketZone, direction);
    }

    /**
     * Returns this series relabeled as per another unit of energy, without touching the numbers.
     *
     * @param newEnergyUnit the unit of energy the prices are per
     * @return the relabeled series
     */
    public EnergyPriceSeries withEnergyUnit(Unit<Energy> newEnergyUnit) {
        return new EnergyPriceSeries(values, currency, newEnergyUnit, marketZone, direction);
    }

    /**
     * Returns this series read as valuing another direction, keeping the numbers.
     *
     * @param newDirection the direction
     * @return the series
     */
    public EnergyPriceSeries withDirection(PriceDirection newDirection) {
        return new EnergyPriceSeries(values.withSense(newDirection.sense()), currency, energyUnit, marketZone,
                newDirection);
    }

    /**
     * Returns this series with a newer publication laid over it. Every slot of {@code newer} is kept; a slot of this
     * series survives only if no slot of {@code newer} overlaps it.
     *
     * @param newer the newer publication
     * @return the merged series
     * @throws IllegalArgumentException if the currency, energy unit, market zone or direction differ
     */
    public EnergyPriceSeries overwriteWith(EnergyPriceSeries newer) {
        if (!EnergyPriceUnits.isSameCurrency(currency, newer.currency) || !energyUnit.equals(newer.energyUnit)
                || !marketZone.equals(newer.marketZone) || direction != newer.direction) {
            throw new IllegalArgumentException("a newer publication must describe the same prices: " + describe()
                    + " cannot be overwritten by " + newer.describe());
        }
        List<Slot> merged = new ArrayList<>(newer.values.slots());
        for (Slot existing : values.slots()) {
            boolean overlapped = false;
            for (Slot replacement : newer.values.slots()) {
                if (existing.start().isBefore(replacement.end()) && replacement.start().isBefore(existing.end())) {
                    overlapped = true;
                    break;
                }
            }
            if (!overlapped) {
                merged.add(existing);
            }
        }
        merged.sort((first, second) -> first.start().compareTo(second.start()));
        return withValues(new SlotSeries(merged, values.sense()));
    }

    /**
     * Renders this series as a {@link TimeSeries} of {@code Number:EnergyPrice} states, one entry per slot start. The
     * policy has no default: {@link TimeSeries.Policy#REPLACE} clears the whole span between the first and last entry.
     *
     * @param policy how a persistence service should treat the entries
     * @return the time series
     */
    public TimeSeries toTimeSeries(TimeSeries.Policy policy) {
        TimeSeries series = new TimeSeries(policy);
        Unit<EnergyPrice> unit = priceUnit();
        for (Slot slot : values.slots()) {
            series.add(slot.start(), new QuantityType<>(slot.value(), unit));
        }
        return series;
    }

    /**
     * Returns a short description of the denomination, for messages.
     *
     * @return the description, for example {@code EUR/kWh CONSUMPTION in Europe/Paris}
     */
    public String describe() {
        return currency.getName() + "/" + energyUnit + " " + direction + " in " + marketZone;
    }

    private static SlotSeries scaled(SlotSeries series, double factor) {
        List<Slot> result = new ArrayList<>(series.size());
        for (Slot slot : series.slots()) {
            result.add(new Slot(slot.start(), slot.end(), slot.value() * factor));
        }
        SeriesSense sense = factor < 0 ? opposite(series.sense()) : series.sense();
        return new SlotSeries(result, sense);
    }

    private static SeriesSense opposite(SeriesSense sense) {
        return sense == SeriesSense.LOWER_IS_BETTER ? SeriesSense.HIGHER_IS_BETTER : SeriesSense.LOWER_IS_BETTER;
    }
}
