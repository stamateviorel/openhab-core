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
 * A grid fee that depends on demand peaks rather than on energy taken. All values are unsigned import magnitudes in
 * watts.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface PeakFeeModel {

    /**
     * Returns what this period would be billed on if it ended now.
     *
     * @return the billed peak in watts
     */
    double billedPeakW();

    /**
     * Returns the largest average the next metering slot may draw without increasing the billed peak. Never below
     * the minimum billable demand.
     *
     * @return the allowance in watts
     */
    double allowanceW();

    /**
     * Takes a closed metering slot into the period.
     *
     * @param slotAverageW the slot's metered average, an unsigned import magnitude in watts
     */
    void commit(double slotAverageW);

    /** Starts a new billing period, discarding what the previous one accumulated. */
    void startPeriod();
}
