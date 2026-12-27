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
import org.openhab.core.library.unit.Units;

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
     * Tells whether a forecast is in a power or an energy unit, so that it says how much energy a slot holds. An
     * irradiance does not: where energy is asked for, such a forecast stands for no production forecast at all.
     *
     * @param forecast the forecast
     * @return {@code true} if the energy of its slots can be read
     */
    public static boolean carriesEnergy(ForecastSeries forecast) {
        return forecast.unit().isCompatible(Units.WATT) || forecast.unit().isCompatible(Units.KILOWATT_HOUR);
    }

    /**
     * Adds up the forecast energy between two instants, taking the share of a slot that overlaps.
     *
     * @param forecast a power or an energy forecast
     * @param from the start of the span
     * @param to the end of the span
     * @return the energy in kilowatt-hours; zero for a forecast that does not {@link #carriesEnergy carry energy},
     *         which is what a caller without a forecast counts with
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
     * @return the energy in kilowatt-hours; zero for a forecast that does not {@link #carriesEnergy carry energy}
     */
    public static double energyOf(ForecastSeries forecast, int index) {
        return carriesEnergy(forecast) ? forecast.energyKilowattHoursAt(index) : 0;
    }
}
