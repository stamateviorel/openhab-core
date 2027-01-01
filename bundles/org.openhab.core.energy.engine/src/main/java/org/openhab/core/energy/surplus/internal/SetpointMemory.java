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
package org.openhab.core.energy.surplus.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Since when the surplus offered to each setpoint consumer has been short of its minimum, or has
 * covered it, so that a consumer declared to stop below its minimum is stopped and started again
 * only after the configured delays. It is kept in memory only: after a restart a shortfall or a
 * cover is timed from the first cycle that sees it again, which delays a stop or a start by at most
 * one delay. An on/off consumer seen switched since the last cycle that reported its state, by anyone, is timed
 * afresh.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class SetpointMemory {

    private final Map<String, Instant> shortSince = new HashMap<>();
    private final Map<String, Instant> coveredSince = new HashMap<>();
    private final Map<String, Boolean> switchedOn = new HashMap<>();

    /** Notes whether an on/off consumer is on, and forgets its timing when it has been switched since the last note. */
    public void seen(String id, boolean on) {
        @Nullable
        Boolean before = switchedOn.put(id, on);
        if (before != null && before != on) {
            forget(id);
        }
    }

    /** Notes that the surplus offered to a consumer is short of its minimum. */
    public Duration shortFor(String id, Instant now) {
        coveredSince.remove(id);
        return elapsed(shortSince, id, now);
    }

    /** Notes that the surplus offered to a consumer covers its minimum. */
    public Duration coveredFor(String id, Instant now) {
        shortSince.remove(id);
        return elapsed(coveredSince, id, now);
    }

    /** Forgets a consumer, whose next shortfall or cover is timed afresh. */
    public void forget(String id) {
        shortSince.remove(id);
        coveredSince.remove(id);
    }

    /** Forgets every consumer but the given ones. */
    public void retain(Set<String> ids) {
        shortSince.keySet().retainAll(ids);
        coveredSince.keySet().retainAll(ids);
        switchedOn.keySet().retainAll(ids);
    }

    private static Duration elapsed(Map<String, Instant> since, String id, Instant now) {
        @Nullable
        Instant first = since.putIfAbsent(id, now);
        return first == null || first.isAfter(now) ? Duration.ZERO : Duration.between(first, now);
    }
}
