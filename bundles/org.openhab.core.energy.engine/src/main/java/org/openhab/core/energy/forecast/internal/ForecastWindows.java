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
package org.openhab.core.energy.forecast.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * Window searches over a {@link ForecastSeries}, delegating to the shared {@link SelectionStrategy}.
 * The series' {@link SeriesSense} decides whether the best window is the highest or the lowest.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class ForecastWindows {

    private ForecastWindows() {
    }

    /**
     * Returns the best uninterrupted window of a forecast.
     *
     * @param series the forecast to search
     * @param request how much running time, or how many slots, the caller needs
     * @param excluded slots that are not available
     * @return the chosen slots, with the request and how much of it was granted; the best partial answer when the
     *         horizon is shorter than the request
     */
    public static WindowSelection bestWindow(ForecastSeries series, WindowRequest request, SlotSelection excluded) {
        return SelectionStrategy.consecutiveWindow().select(series.values(), request, excluded);
    }

    /**
     * Returns the best uninterrupted window of a forecast, with nothing excluded.
     *
     * @param series the forecast to search
     * @param request how much running time, or how many slots, the caller needs
     * @return the chosen slots, with the request and how much of it was granted
     */
    public static WindowSelection bestWindow(ForecastSeries series, WindowRequest request) {
        return bestWindow(series, request, SlotSelection.empty());
    }

    /**
     * Returns the best slots of a forecast wherever they are, for an interruptible load.
     *
     * @param series the forecast to search
     * @param request how much running time, or how many slots, the caller needs
     * @param excluded slots that are not available
     * @return the chosen slots, with the request and how much of it was granted
     */
    public static WindowSelection bestSlots(ForecastSeries series, WindowRequest request, SlotSelection excluded) {
        return SelectionStrategy.cheapestSlots().select(series.values(), request, excluded);
    }

    /**
     * Returns the best slots of a forecast wherever they are, with nothing excluded.
     *
     * @param series the forecast to search
     * @param request how much running time, or how many slots, the caller needs
     * @return the chosen slots, with the request and how much of it was granted
     */
    public static WindowSelection bestSlots(ForecastSeries series, WindowRequest request) {
        return bestSlots(series, request, SlotSelection.empty());
    }

    /**
     * Returns the energy a window covers.
     *
     * @param series the forecast the window's slot indices refer to
     * @param window the chosen window
     * @return the summed energy of the chosen slots, in kilowatt-hours
     * @throws IllegalStateException if the series is in neither a power nor an energy unit
     */
    public static double energyKilowattHours(ForecastSeries series, WindowSelection window) {
        double total = 0;
        for (Integer index : window.indices()) {
            total += series.energyKilowattHoursAt(index);
        }
        return total;
    }
}
