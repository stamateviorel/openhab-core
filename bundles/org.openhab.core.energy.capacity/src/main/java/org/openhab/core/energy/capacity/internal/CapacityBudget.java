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
record CapacityBudget(PeakFeeModel fee, double shedMarginW) {

    /**
     * Validates the margin.
     *
     * @throws IllegalArgumentException if the margin is negative or not finite
     */
    CapacityBudget {
        if (!Double.isFinite(shedMarginW) || shedMarginW < 0) {
            throw new IllegalArgumentException("shedMarginW must be a finite magnitude but was " + shedMarginW);
        }
    }

    /**
     * Returns the draw above which a planner should shed, in watts. Never negative.
     *
     * @return the threshold
     */
    double shedThresholdW() {
        return Math.max(fee.allowanceW() - shedMarginW, 0);
    }
}
