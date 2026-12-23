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
import org.openhab.core.energy.LoadCurve;

/**
 * The weights a window is costed under: the relative draw of a load over its own running time, where {@code 0} is
 * the start of the run and {@code 1} its end.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
@FunctionalInterface
public interface CostWeights {

    /**
     * Returns the load's mean relative draw over a slice of its running time, where {@code 1} is the nominal draw.
     * The slice is half-open.
     *
     * @param fromFraction the inclusive start of the slice, 0..1 of the running time
     * @param toFraction the exclusive end of the slice, 0..1 of the running time
     * @return the mean relative draw over that slice, never negative
     */
    double meanDrawOver(double fromFraction, double toFraction);

    /**
     * Returns the flat weights: the load draws its nominal power throughout.
     *
     * @return the flat weights
     */
    static CostWeights flat() {
        return (fromFraction, toFraction) -> 1;
    }

    /**
     * Returns the weights of a declared {@link LoadCurve}. Each sample covers an equal share of the running time and
     * a slice's mean is the sample values weighted by their overlap with it.
     *
     * @param curve the load's declared shape over its own running time
     * @return weights reading that curve
     */
    static CostWeights ofCurve(LoadCurve curve) {
        return (fromFraction, toFraction) -> {
            double from = Math.max(0, Math.min(1, fromFraction));
            double to = Math.max(0, Math.min(1, toFraction));
            if (to <= from) {
                return curve.sampleAt(Math.min(curve.size() - 1, (int) (from * curve.size())));
            }
            double width = 1d / curve.size();
            double weighted = 0;
            for (int sample = 0; sample < curve.size(); sample++) {
                double overlap = Math.min(to, (sample + 1) * width) - Math.max(from, sample * width);
                if (overlap > 0) {
                    weighted += curve.sampleAt(sample) * overlap;
                }
            }
            return weighted / (to - from);
        };
    }
}
