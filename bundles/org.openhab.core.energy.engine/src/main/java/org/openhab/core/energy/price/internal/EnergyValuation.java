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
package org.openhab.core.energy.price.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceDirection;

/**
 * Values energy in both directions with one expression: {@code cost = direction.costSign() * price * energy}. An
 * export costs the negative of its feed-in price, so a negative feed-in price yields a positive cost.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EnergyValuation {

    private EnergyValuation() {
    }

    /**
     * Returns the cost of moving energy in a direction at a price.
     *
     * @param direction whether the energy is imported or exported
     * @param price the price per unit of energy
     * @param energy the amount of energy, in the unit the price is per
     * @return the cost; positive is money leaving, negative is money arriving
     */
    public static double cost(PriceDirection direction, double price, double energy) {
        return direction.costSign() * price * energy;
    }

    /**
     * Returns the cost of moving energy through one slot of a series.
     *
     * @param series the price series, whose direction decides the sign
     * @param slotIndex the slot
     * @param energy the amount of energy, in the series' energy unit
     * @return the cost
     * @throws IndexOutOfBoundsException if the slot index is out of range
     */
    public static double cost(EnergyPriceSeries series, int slotIndex, double energy) {
        return cost(series.direction(), series.values().valueAt(slotIndex), energy);
    }

    /**
     * Returns what consuming energy locally is worth compared with importing it and exporting an equal amount.
     *
     * @param consumptionPrice the consumption price for the slot
     * @param feedInPrice the feed-in price for the same slot
     * @param energy the amount of energy
     * @return the benefit; positive when local consumption is worth more than exporting
     */
    public static double selfConsumptionBenefit(double consumptionPrice, double feedInPrice, double energy) {
        return cost(PriceDirection.CONSUMPTION, consumptionPrice, energy)
                + cost(PriceDirection.FEED_IN, feedInPrice, energy);
    }

    /**
     * Returns the self-consumption benefit in one slot of a matched pair of series.
     *
     * @param consumption the consumption price series
     * @param feedIn the feed-in price series, sharing the consumption series' geometry
     * @param slotIndex the slot
     * @param energy the amount of energy
     * @return the benefit
     * @throws IllegalArgumentException if the series are not a consumption and a feed-in series, or do not share the
     *             slot
     * @throws IndexOutOfBoundsException if the slot index is out of range
     */
    public static double selfConsumptionBenefit(EnergyPriceSeries consumption, EnergyPriceSeries feedIn, int slotIndex,
            double energy) {
        if (consumption.direction() != PriceDirection.CONSUMPTION || feedIn.direction() != PriceDirection.FEED_IN) {
            throw new IllegalArgumentException("self-consumption is valued against a consumption series and a feed-in "
                    + "series, but was given " + consumption.direction() + " and " + feedIn.direction());
        }
        if (!consumption.slotAt(slotIndex).start().equals(feedIn.slotAt(slotIndex).start())
                || !consumption.slotAt(slotIndex).end().equals(feedIn.slotAt(slotIndex).end())) {
            throw new IllegalArgumentException("the consumption and feed-in series must share slot " + slotIndex
                    + ", but one runs " + consumption.slotAt(slotIndex).start() + " to "
                    + consumption.slotAt(slotIndex).end() + " and the other " + feedIn.slotAt(slotIndex).start()
                    + " to " + feedIn.slotAt(slotIndex).end());
        }
        double feedInPrice = feedIn.toEnergyUnit(consumption.energyUnit()).values().valueAt(slotIndex);
        return selfConsumptionBenefit(consumption.values().valueAt(slotIndex), feedInPrice, energy);
    }
}
