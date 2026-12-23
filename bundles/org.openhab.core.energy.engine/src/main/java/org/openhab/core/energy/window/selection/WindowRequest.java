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

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What a caller asked a {@link SelectionStrategy} for: either a running time or a number of slots.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface WindowRequest {

    /**
     * A request for a running time.
     *
     * @param runningTime how long the load needs to run
     *
     * @author Stamate Viorel - Initial contribution
     */
    record ForDuration(Duration runningTime) implements WindowRequest {

        /**
         * Validates the request.
         *
         * @throws IllegalArgumentException if the running time is negative
         */
        public ForDuration {
            if (runningTime.isNegative()) {
                throw new IllegalArgumentException("runningTime must not be negative but was " + runningTime);
            }
        }
    }

    /**
     * A request for a number of slots.
     *
     * @param slotCount how many slots the load needs
     *
     * @author Stamate Viorel - Initial contribution
     */
    record ForSlots(int slotCount) implements WindowRequest {

        /**
         * Validates the request.
         *
         * @throws IllegalArgumentException if the slot count is negative
         */
        public ForSlots {
            if (slotCount < 0) {
                throw new IllegalArgumentException("slotCount must not be negative but was " + slotCount);
            }
        }
    }

    /**
     * Creates a request for a running time.
     *
     * @param runningTime how long the load needs to run
     * @return the request
     */
    static WindowRequest ofDuration(Duration runningTime) {
        return new ForDuration(runningTime);
    }

    /**
     * Creates a request for a number of slots.
     *
     * @param slotCount how many slots the load needs
     * @return the request
     */
    static WindowRequest ofSlots(int slotCount) {
        return new ForSlots(slotCount);
    }
}
