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
package org.openhab.core.energy.engine;

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * One input that made a cycle's measurements stale: the Item, whose participant it belongs to and in what role, when it
 * last changed and how old it may be.
 *
 * @param itemName the Item that is too old or holds no usable value
 * @param participantId the participant the Item was declared for
 * @param role what the site uses the Item for
 * @param phase the phase of a per-phase reading, {@code null} for any other role
 * @param lastUpdate when the Item last received a state, {@code null} when it never has
 * @param allowedAge how old the reading may be, {@code null} when no age applies and the reading is missing outright
 * @param noValue whether the Item holds no usable value at all, as opposed to a value that is merely old
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record StaleReading(String itemName, String participantId, Role role, @Nullable Integer phase,
        @Nullable Instant lastUpdate, @Nullable Duration allowedAge, boolean noValue) {

    /** What the site uses a stale Item for. */
    public enum Role {
        /** The grid power reading. */
        GRID,
        /** The PV power reading. */
        PV,
        /** The battery power reading. */
        BATTERY,
        /** The power reading of a producer other than PV. */
        PRODUCTION,
        /** The grid power of one phase. */
        GRID_PHASE,
        /** The current drawn on one phase. */
        PHASE_CURRENT
    }

    /** Tells whether the Item never received a state. */
    public boolean neverUpdated() {
        return lastUpdate == null;
    }
}
