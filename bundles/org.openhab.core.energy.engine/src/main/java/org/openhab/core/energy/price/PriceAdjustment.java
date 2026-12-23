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

import java.util.List;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSeries;

/**
 * One step of the grid-price provider's pipeline: a function from a price series to a price series. A site lists the
 * steps in the order its bill applies them.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface PriceAdjustment {

    /**
     * Applies this step.
     *
     * @param series the series as the previous step left it
     * @return the adjusted series
     * @throws PriceCompositionException if this step cannot be carried out on this series
     */
    EnergyPriceSeries apply(EnergyPriceSeries series) throws PriceCompositionException;

    /**
     * Returns a short description of this step.
     *
     * @return the description
     */
    String describe();

    /**
     * Multiplies every price by a factor.
     *
     * @param factor the multiplier
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Scale(double factor) implements PriceAdjustment {

        /**
         * Validates the step.
         *
         * @throws IllegalArgumentException if the factor is not finite
         */
        public Scale {
            if (!Double.isFinite(factor)) {
                throw new IllegalArgumentException("a scale factor must be a finite number but was " + factor);
            }
        }

        @Override
        public EnergyPriceSeries apply(EnergyPriceSeries series) {
            return series.scaledBy(factor);
        }

        @Override
        public String describe() {
            return "x" + factor;
        }
    }

    /**
     * Adds value-added tax at a percentage, as read off a bill (24 for 24 %).
     *
     * @param percent the tax rate in percent
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Vat(double percent) implements PriceAdjustment {

        /**
         * Validates the step.
         *
         * @throws IllegalArgumentException if the rate is not finite or is at or below -100 percent
         */
        public Vat {
            if (!Double.isFinite(percent) || percent <= -100) {
                throw new IllegalArgumentException(
                        "a VAT rate must be a finite percentage above -100 but was " + percent);
            }
        }

        @Override
        public EnergyPriceSeries apply(EnergyPriceSeries series) {
            return series.scaledBy(1 + percent / 100);
        }

        @Override
        public String describe() {
            return "VAT " + percent + "%";
        }
    }

    /**
     * Adds a fixed amount to every slot. The amount is stated per its own unit of energy and converted to the series'.
     *
     * @param amount the amount to add
     * @param per the unit of energy the amount is per
     *
     * @author Stamate Viorel - Initial contribution
     */
    record FixedFee(double amount, Unit<Energy> per) implements PriceAdjustment {

        /**
         * Validates the step.
         *
         * @throws IllegalArgumentException if the amount is not finite
         */
        public FixedFee {
            if (!Double.isFinite(amount)) {
                throw new IllegalArgumentException("a fixed fee must be a finite number but was " + amount);
            }
        }

        @Override
        public EnergyPriceSeries apply(EnergyPriceSeries series) {
            return series.plus(amount * EnergyPriceUnits.energyDenominatorFactor(per, series.energyUnit()));
        }

        @Override
        public String describe() {
            return "+" + amount + "/" + per;
        }
    }

    /**
     * Restates the prices per a different unit of energy.
     *
     * @param target the unit of energy the prices should be per
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Denomination(Unit<Energy> target) implements PriceAdjustment {

        @Override
        public EnergyPriceSeries apply(EnergyPriceSeries series) {
            return series.toEnergyUnit(target);
        }

        @Override
        public String describe() {
            return "per " + target;
        }
    }

    /**
     * Adds a conditional tariff to the series. A tariff change inside a price slot splits that slot.
     *
     * @param calendar the tariff calendar
     * @param alignment how the tariff's boundaries and the prices' are brought together
     *
     * @author Stamate Viorel - Initial contribution
     */
    record ConditionalTariff(TariffCalendar calendar, SeriesAlignment alignment) implements PriceAdjustment {

        /**
         * Creates the step with the default alignment.
         *
         * @param calendar the tariff calendar
         */
        public ConditionalTariff(TariffCalendar calendar) {
            this(calendar, SeriesAlignment.unionOfBoundaries());
        }

        @Override
        public EnergyPriceSeries apply(EnergyPriceSeries series) throws PriceCompositionException {
            SlotSeries tariff = calendar.toSeries(series.start(), series.end());
            List<SlotSeries> aligned = alignment.align(List.of(series.values(), tariff));
            SlotSeries prices = aligned.get(0);
            SlotSeries amounts = aligned.get(1);
            List<org.openhab.core.energy.window.Slot> slots = new java.util.ArrayList<>(prices.size());
            for (int slot = 0; slot < prices.size(); slot++) {
                slots.add(new org.openhab.core.energy.window.Slot(prices.slotAt(slot).start(),
                        prices.slotAt(slot).end(), prices.valueAt(slot) + amounts.valueAt(slot)));
            }
            return series.withValues(new SlotSeries(slots, series.values().sense()));
        }

        @Override
        public String describe() {
            return "tariff calendar of " + calendar.periods().size() + " periods in " + calendar.zone();
        }
    }
}
