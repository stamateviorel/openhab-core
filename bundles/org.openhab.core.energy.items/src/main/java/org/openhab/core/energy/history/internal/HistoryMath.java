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

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The arithmetic the history is worked out with.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class HistoryMath {

    private static final double MILLIS_PER_HOUR = 3_600_000.0;

    private HistoryMath() {
    }

    static double hours(Instant start, Instant end) {
        return Duration.between(start, end).toMillis() / MILLIS_PER_HOUR;
    }

    static Instant max(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }
}
