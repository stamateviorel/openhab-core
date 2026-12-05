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
package org.openhab.core.energy.engine.internal;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.types.State;

/**
 * Keeping it this narrow means the snapshot builder can be unit-tested with a map, and it makes
 * visible exactly how little of openHAB the engine spine needs. {@link RegistryItemStateReader} is
 * the production implementation.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface ItemStateReader {

    /**
     * @author Stamate Viorel - Initial contribution
     */
    enum HistoryRetention {

        /**
         * Some persistence service is configured to restore this Item on startup, so its last state
         * change survives.
         */
        KEPT,

        NOT_KEPT,

        /** The persistence configuration cannot be seen, so neither answer can be given. */
        UNKNOWN
    }

    /** Reads the current state of an Item. */
    @Nullable
    State readState(String itemName);

    /**
     * Returns when the Item last received a state update, used to decide whether a safety-relevant
     * measurement has gone stale.
     */
    default @Nullable Instant lastUpdate(String itemName) {
        return null;
    }

    /**
     * Returns when the Item last changed state, which is where every protection duration is
     * measured from: the engine keeps no timers of its own, so a compressor's cooldown survives a
     * restart exactly where the site persists that Item with {@code restoreOnStartup}, and an
     * uncommanded OFF&rarr;ON transition starts the minimum runtime without the engine having to
     * recognise who caused it.
     */
    default @Nullable Instant lastChange(String itemName) {
        return null;
    }

    default HistoryRetention retentionOf(String itemName) {
        return HistoryRetention.UNKNOWN;
    }

    /** Returns the type of an Item, for example {@code Number:ElectricCurrent}. */
    default @Nullable String itemType(String itemName) {
        return null;
    }
}
