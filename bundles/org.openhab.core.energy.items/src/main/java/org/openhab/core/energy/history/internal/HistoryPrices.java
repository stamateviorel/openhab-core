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

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.window.Slot;

/**
 * The prices of the grid in kWh; the feed-in price is absent when it is in another currency than the import.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record HistoryPrices(Optional<EnergyPriceSeries> consumption, Optional<EnergyPriceSeries> feedIn,
        @Nullable String currency) {

    /**
     * Returns the time-weighted mean price over the priced part of a span and the priced hours, the latter 0 when no
     * part of it has a price.
     */
    static double[] pricedMean(List<Slot> slots, Instant lo, Instant hi) {
        double weighted = 0;
        double pricedHours = 0;
        for (Slot slot : slots) {
            Instant start = HistoryMath.max(slot.start(), lo);
            Instant end = HistoryMath.min(slot.end(), hi);
            if (end.isAfter(start)) {
                double hours = HistoryMath.hours(start, end);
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
        if (Math.abs(mean[1] - HistoryMath.hours(lo, hi)) > 1e-9) {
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
}
