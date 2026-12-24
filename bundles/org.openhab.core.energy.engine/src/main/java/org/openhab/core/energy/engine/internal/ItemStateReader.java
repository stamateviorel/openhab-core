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
 * The engine's whole view of the Item world: a state, optionally its age, and whether the site keeps
 * the Item's history. Keeping it this narrow lets the snapshot builder be tested with a map.
 * {@link RegistryItemStateReader} is the production implementation.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface ItemStateReader {

    /**
     * Whether the site keeps an Item's state history across a restart.
     *
     * @author Stamate Viorel - Initial contribution
     */
    enum HistoryRetention {

        /** Some persistence service restores this Item on startup, so its last state change survives. */
        KEPT,

        /** No persistence service restores this Item on startup, so its history starts over on a restart. */
        NOT_KEPT,

        /** The persistence configuration cannot be seen, so neither answer can be given. */
        UNKNOWN
    }

    @Nullable
    State readState(String itemName);

    /** Returns when the Item last received a state update, to tell whether a safety-relevant measurement is stale. */
    default @Nullable Instant lastUpdate(String itemName) {
        return null;
    }

    /**
     * Returns when the Item last changed state, from which every protection duration is measured. The engine keeps
     * no timers of its own, so a cooldown survives a restart where the Item is persisted with
     * {@code restoreOnStartup}, and an uncommanded OFF&rarr;ON transition starts the minimum runtime.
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
