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
package org.openhab.core.energy.engine.support;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Writes a duration the way a person reads it, for decision reasons, status notes and log lines, instead of the
 * ISO-8601 form {@link Duration#toString()} produces.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class Durations {

    private static final long SECONDS_PER_MINUTE = 60;
    private static final long SECONDS_PER_HOUR = 3600;
    private static final long SECONDS_PER_DAY = 86400;

    private Durations() {
    }

    /**
     * Describes a duration in whole seconds, largest units first and zero units left out: {@code 13 min 45 s},
     * {@code 15 min}, {@code 54 s}, {@code 2 h 5 min}, {@code 1 d 3 h}. Fractions of a second are rounded to the
     * nearest second and a zero duration is {@code 0 s}.
     */
    public static String describe(Duration duration) {
        long total = Math.round(duration.getSeconds() + duration.getNano() / 1e9);
        if (total == 0) {
            return "0 s";
        }
        StringBuilder text = new StringBuilder();
        long remaining = total;
        if (total < 0) {
            text.append('-');
            remaining = -total;
        }
        long start = text.length();
        remaining = append(text, start, remaining, SECONDS_PER_DAY, "d");
        remaining = append(text, start, remaining, SECONDS_PER_HOUR, "h");
        remaining = append(text, start, remaining, SECONDS_PER_MINUTE, "min");
        append(text, start, remaining, 1, "s");
        return text.toString();
    }

    private static long append(StringBuilder text, long start, long remaining, long unitSeconds, String unit) {
        long count = remaining / unitSeconds;
        if (count > 0) {
            if (text.length() > start) {
                text.append(' ');
            }
            text.append(count).append(' ').append(unit);
        }
        return remaining % unitSeconds;
    }
}
