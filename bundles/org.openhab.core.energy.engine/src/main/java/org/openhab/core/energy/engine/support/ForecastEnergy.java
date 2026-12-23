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
package org.openhab.core.energy.engine.support;

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.Slot;

/**
 * Adds up the energy of a forecast.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class ForecastEnergy {

    private ForecastEnergy() {
    }

    /**
     * Adds up the forecast energy between two instants, taking the share of a slot that overlaps.
     *
     * @param forecast a power or an energy forecast
     * @param from the start of the span
     * @param to the end of the span
     * @return the energy in kilowatt-hours, zero for a forecast in a unit that carries no energy
     */
    public static double kilowattHours(ForecastSeries forecast, Instant from, Instant to) {
        double total = 0;
        for (int i = 0; i < forecast.size(); i++) {
            Slot slot = forecast.slotAt(i);
            Instant start = slot.start().isAfter(from) ? slot.start() : from;
            Instant end = slot.end().isBefore(to) ? slot.end() : to;
            if (end.isAfter(start)) {
                total += energyOf(forecast, i) * Duration.between(start, end).toMillis()
                        / (double) slot.duration().toMillis();
            }
        }
        return total;
    }

    /**
     * Returns the energy of one slot of a forecast.
     *
     * @param forecast a power or an energy forecast
     * @param index the zero-based slot index
     * @return the energy in kilowatt-hours, zero for a forecast in a unit that carries no energy
     */
    public static double energyOf(ForecastSeries forecast, int index) {
        try {
            return forecast.energyKilowattHoursAt(index);
        } catch (IllegalStateException e) {
            // a forecast in a unit that carries no energy says nothing about how much the sun gives
            return 0;
        }
    }
}
