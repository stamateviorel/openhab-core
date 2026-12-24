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
 * The billed maximum of fixed-size power buckets over a period, floored by the minimum billable demand.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class BucketPeakFee implements PeakFeeModel {

    private final double minimumBillableDemandW;

    private double periodPeakW;

    /**
     * Creates the model with its billing floor.
     *
     * @param minimumBillableDemandW the tariff's minimum billable demand as an unsigned magnitude in watts, zero for
     *            none
     * @throws IllegalArgumentException if the floor is negative or not finite
     */
    BucketPeakFee(double minimumBillableDemandW) {
        if (!Double.isFinite(minimumBillableDemandW) || minimumBillableDemandW < 0) {
            throw new IllegalArgumentException(
                    "minimumBillableDemandW must be a finite magnitude but was " + minimumBillableDemandW);
        }
        this.minimumBillableDemandW = minimumBillableDemandW;
    }

    @Override
    public double billedPeakW() {
        return Math.max(periodPeakW, minimumBillableDemandW);
    }

    @Override
    public double allowanceW() {
        return Math.max(periodPeakW, minimumBillableDemandW);
    }

    @Override
    public void commit(double slotAverageW) {
        if (!Double.isFinite(slotAverageW)) {
            return;
        }
        periodPeakW = Math.max(periodPeakW, Math.abs(slotAverageW));
    }

    @Override
    public void startPeriod() {
        periodPeakW = 0;
    }

    /** Returns the largest slot recorded this period, before the minimum billable demand is applied. */
    double recordedPeakW() {
        return periodPeakW;
    }
}
