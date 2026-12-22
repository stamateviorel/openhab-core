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
package org.openhab.core.energy.capacity.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.support.CapacitySettings;

/**
 * What the next metering slot may draw before a planner should start shedding: the fee model's allowance less a
 * margin.
 *
 * @param fee the period's fee model, which owns the free budget and its floor
 * @param shedMarginW how far below that budget to act, as an unsigned magnitude in watts
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record CapacityBudget(PeakFeeModel fee, double shedMarginW) {

    /** The margin used when a site configures none, in watts. */
    public static final double DEFAULT_SHED_MARGIN_W = CapacitySettings.DEFAULT_SHED_MARGIN_W;

    /**
     * Validates the margin.
     *
     * @throws IllegalArgumentException if the margin is negative or not finite
     */
    public CapacityBudget {
        if (!Double.isFinite(shedMarginW) || shedMarginW < 0) {
            throw new IllegalArgumentException("shedMarginW must be a finite magnitude but was " + shedMarginW);
        }
    }

    /** Creates a budget with the default margin. */
    public static CapacityBudget withDefaultMargin(PeakFeeModel fee) {
        return new CapacityBudget(fee, DEFAULT_SHED_MARGIN_W);
    }

    /**
     * Returns the draw above which a planner should shed, in watts. Never negative.
     *
     * @return the threshold
     */
    public double shedThresholdW() {
        return Math.max(fee.allowanceW() - shedMarginW, 0);
    }

    /**
     * Returns whether a projected slot average has crossed the threshold.
     *
     * @param projectionW the projection from {@link CapacityTracker#projectionW()}
     * @return {@code true} if it exceeds the threshold
     */
    public boolean shouldShed(double projectionW) {
        return Double.isFinite(projectionW) && Math.abs(projectionW) > shedThresholdW();
    }

    /** Returns how far over the threshold a projection sits, or zero when it is under. */
    public double overshootW(double projectionW) {
        if (!Double.isFinite(projectionW)) {
            return 0;
        }
        return Math.max(Math.abs(projectionW) - shedThresholdW(), 0);
    }
}
