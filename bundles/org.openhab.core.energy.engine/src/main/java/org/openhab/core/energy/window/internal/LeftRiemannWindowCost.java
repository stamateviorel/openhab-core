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
package org.openhab.core.energy.window.internal;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.CostWeights;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.WindowCost;
import org.openhab.core.energy.window.WindowSelection;

/**
 * Costs a window by charging each slot for the time {@link WindowSelection#allocation()} assigns to it, weighted by
 * the load's draw over that slice of its run, integrated LEFT-Riemann.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class LeftRiemannWindowCost implements WindowCost {

    @Override
    public double cost(SlotSeries series, WindowSelection window, CostWeights weights) {
        double totalSeconds = toSeconds(window.granted());
        if (totalSeconds <= 0) {
            return 0;
        }
        double cost = 0;
        double elapsed = 0;
        for (int position = 0; position < window.indices().size(); position++) {
            double used = toSeconds(window.allocation().get(position));
            if (used <= 0) {
                continue;
            }
            Slot slot = series.slotAt(window.indices().get(position));
            double draw = weights.meanDrawOver(elapsed / totalSeconds, (elapsed + used) / totalSeconds);
            cost += slot.value() * used * draw;
            elapsed += used;
        }
        return cost;
    }

    /**
     * Returns the duration-weighted mean value of a window.
     *
     * @param series the series the window's slot indices refer to
     * @param window the chosen window
     * @return the duration-weighted mean value, or {@link Double#NaN} for a window covering no time
     */
    public double meanValue(SlotSeries series, WindowSelection window) {
        return meanValue(series, window, CostWeights.flat());
    }

    /**
     * Returns the duration-weighted mean value of a window under the load's own shape.
     *
     * @param series the series the window's slot indices refer to
     * @param window the chosen window
     * @param weights the load's shape over its own running time
     * @return the duration-weighted mean value, or {@link Double#NaN} for a window covering no time
     */
    public double meanValue(SlotSeries series, WindowSelection window, CostWeights weights) {
        double seconds = toSeconds(window.granted());
        return seconds <= 0 ? Double.NaN : cost(series, window, weights) / seconds;
    }

    private static double toSeconds(Duration duration) {
        return duration.toNanos() / 1_000_000_000d;
    }

    @Override
    public String toString() {
        return "LeftRiemannWindowCost";
    }
}
