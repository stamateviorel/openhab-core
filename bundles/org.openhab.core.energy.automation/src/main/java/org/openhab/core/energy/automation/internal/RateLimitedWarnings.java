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
package org.openhab.core.energy.automation.internal;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Lets a failing script algorithm say so once a minute rather than once a cycle; the caller logs when this says it is
 * due.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class RateLimitedWarnings {

    static final Duration INTERVAL = Duration.ofMinutes(1);

    private final Clock clock;
    private final Map<String, Long> lastLoggedAt = new HashMap<>();

    RateLimitedWarnings(Clock clock) {
        this.clock = clock;
    }

    /**
     * Tells whether a warning about a key is due, and counts it as given when it is.
     *
     * @param key what the warning is about
     * @return {@code true} unless one for the same key was due in the last minute
     */
    boolean due(String key) {
        long now = clock.millis();
        synchronized (lastLoggedAt) {
            Long previous = lastLoggedAt.get(key);
            if (previous != null && now - previous < INTERVAL.toMillis()) {
                return false;
            }
            lastLoggedAt.put(key, now);
            return true;
        }
    }

    /**
     * Forgets a key, for an algorithm that is gone.
     *
     * @param key the key
     */
    void forget(String key) {
        synchronized (lastLoggedAt) {
            lastLoggedAt.remove(key);
        }
    }
}
