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
package org.openhab.core.energy.window.selection;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSeries;

/**
 * The costing calculation shared by all window selections: {@code cost(window, weights)}. The result is in the
 * series' own unit times energy and is only meaningful when compared with another cost over the same series.
 * A non-flat curve over a non-consecutive selection assumes the load resumes where it left off, in time order.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
@FunctionalInterface
public interface WindowCost {

    /**
     * Returns the cost of running a load through the given window. Only the granted running time is costed.
     *
     * @param series the series the window's slot indices refer to
     * @param window the chosen window
     * @param weights the load's shape over its own running time
     * @return the cost, in the series' own price unit times energy
     */
    double cost(SlotSeries series, WindowSelection window, CostWeights weights);

    /**
     * Returns the cost of a window under flat weights.
     *
     * @param series the series the window's slot indices refer to
     * @param window the chosen window
     * @return the cost under flat weights
     */
    default double cost(SlotSeries series, WindowSelection window) {
        return cost(series, window, CostWeights.flat());
    }

    /**
     * Returns the shared calculation, integrating LEFT-Riemann over the slots the window occupies.
     *
     * @return the shared costing function
     */
    static WindowCost shared() {
        return new LeftRiemannWindowCost();
    }
}
