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

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Since when the surplus offered to each setpoint consumer has been short of its minimum, or has covered it, so that
 * a consumer declared to stop below its minimum is stopped and started again only after the configured delays.
 * <p>
 * It is kept in memory only: after a restart a shortfall or a cover is timed from the first cycle that sees it again,
 * which delays a stop or a start by at most one delay.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class SetpointMemory {

    private final Map<String, Instant> shortSince;
    private final Map<String, Instant> coveredSince;

    SetpointMemory() {
        this(new HashMap<>(), new HashMap<>());
    }

    private SetpointMemory(Map<String, Instant> shortSince, Map<String, Instant> coveredSince) {
        this.shortSince = shortSince;
        this.coveredSince = coveredSince;
    }

    /**
     * Returns a copy that can be walked without changing this memory.
     *
     * @return the copy
     */
    SetpointMemory copy() {
        return new SetpointMemory(new HashMap<>(shortSince), new HashMap<>(coveredSince));
    }

    /**
     * Notes that the surplus offered to a consumer is short of its minimum.
     *
     * @param id the consumer id
     * @param now the moment of the cycle
     * @return how long it has been short
     */
    Duration shortFor(String id, Instant now) {
        coveredSince.remove(id);
        return elapsed(shortSince, id, now);
    }

    /**
     * Notes that the surplus offered to a consumer covers its minimum.
     *
     * @param id the consumer id
     * @param now the moment of the cycle
     * @return how long it has covered it
     */
    Duration coveredFor(String id, Instant now) {
        shortSince.remove(id);
        return elapsed(coveredSince, id, now);
    }

    /**
     * Forgets a consumer, whose next shortfall or cover is timed afresh.
     *
     * @param id the consumer id
     */
    void forget(String id) {
        shortSince.remove(id);
        coveredSince.remove(id);
    }

    /**
     * Forgets every consumer but the given ones.
     *
     * @param ids the consumers to remember
     */
    void retain(Set<String> ids) {
        shortSince.keySet().retainAll(ids);
        coveredSince.keySet().retainAll(ids);
    }

    private static Duration elapsed(Map<String, Instant> since, String id, Instant now) {
        @Nullable
        Instant first = since.putIfAbsent(id, now);
        return first == null || first.isAfter(now) ? Duration.ZERO : Duration.between(first, now);
    }
}
