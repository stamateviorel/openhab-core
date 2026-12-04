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
package org.openhab.core.io.rest.energy.internal;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The bucket width of the energy history. Buckets begin on a local hour, day or month, so a bucket on the day of a
 * clock change is 23 or 25 hours long.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
enum HistoryInterval {

    HOUR,
    DAY,
    MONTH;

    /** Returns the interval of the given name, case-insensitive. */
    static Optional<HistoryInterval> parse(String name) {
        for (HistoryInterval interval : values()) {
            if (interval.id().equals(name.trim().toLowerCase(Locale.ROOT))) {
                return Optional.of(interval);
            }
        }
        return Optional.empty();
    }

    /** Returns the interval used when the caller names none: hours up to two days, days up to 62, months beyond. */
    static HistoryInterval defaultFor(Duration span) {
        if (span.compareTo(Duration.ofDays(2)) <= 0) {
            return HOUR;
        }
        return span.compareTo(Duration.ofDays(62)) <= 0 ? DAY : MONTH;
    }

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Returns the start of the bucket the instant is in. */
    ZonedDateTime floor(ZonedDateTime time) {
        return switch (this) {
            case HOUR -> time.truncatedTo(ChronoUnit.HOURS);
            case DAY -> time.toLocalDate().atStartOfDay(time.getZone());
            case MONTH -> time.toLocalDate().withDayOfMonth(1).atStartOfDay(time.getZone());
        };
    }

    /** Returns the start of the bucket after the one starting at the given instant. */
    ZonedDateTime next(ZonedDateTime start) {
        return switch (this) {
            case HOUR -> start.plusHours(1);
            case DAY -> start.toLocalDate().plusDays(1).atStartOfDay(start.getZone());
            case MONTH -> start.toLocalDate().plusMonths(1).atStartOfDay(start.getZone());
        };
    }
}
