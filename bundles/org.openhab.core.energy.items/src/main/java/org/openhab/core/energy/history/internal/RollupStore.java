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
package org.openhab.core.energy.history.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.storage.Storage;

/**
 * The rolled-up hours, in memory and in a {@link Storage} so that they survive a restart. A chunk is a whole UTC day,
 * so the storage holds a few hundred entries however many Items there are, and an entry is replaced as a whole.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RollupStore {

    static final String STORAGE_NAME = "org.openhab.core.energy.history.rollups";

    private final @Nullable Storage<RollupChunk> storage;
    private final Map<String, RollupChunk> cache = new ConcurrentHashMap<>();

    /** Creates a store; without a storage the hours are only kept in memory. */
    RollupStore(@Nullable Storage<RollupChunk> storage) {
        this.storage = storage;
    }

    private static String key(String serviceId, long epochDay) {
        return serviceId + "/" + epochDay;
    }

    /** Returns the chunk of a UTC day, or {@code null} if there is none. The chunk must not be changed. */
    @Nullable
    RollupChunk get(String serviceId, long epochDay) {
        String key = key(serviceId, epochDay);
        RollupChunk chunk = cache.get(key);
        Storage<RollupChunk> store = storage;
        if (chunk == null && store != null) {
            chunk = store.get(key);
            if (chunk != null) {
                cache.put(key, chunk);
            }
        }
        return chunk;
    }

    void put(String serviceId, long epochDay, RollupChunk chunk) {
        String key = key(serviceId, epochDay);
        cache.put(key, chunk);
        Storage<RollupChunk> store = storage;
        if (store != null) {
            store.put(key, chunk);
        }
    }

    /** Forgets the chunks of the days before the given one. */
    void purgeBefore(long epochDay) {
        List<String> stale = new ArrayList<>();
        Storage<RollupChunk> store = storage;
        List<String> keys = new ArrayList<>(cache.keySet());
        if (store != null) {
            keys.addAll(store.getKeys());
        }
        for (String key : keys) {
            int slash = key.lastIndexOf('/');
            try {
                if (slash >= 0 && Long.parseLong(key.substring(slash + 1)) < epochDay) {
                    stale.add(key);
                }
            } catch (NumberFormatException e) {
                // not ours
            }
        }
        for (String key : stale) {
            cache.remove(key);
            if (store != null) {
                store.remove(key);
            }
        }
    }
}
