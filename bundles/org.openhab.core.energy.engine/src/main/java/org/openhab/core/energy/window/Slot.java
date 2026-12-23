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
package org.openhab.core.energy.window;

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * One slot of a series: a half-open time interval {@code [start, end)} and the value that applies inside it.
 * Slots carry their own end, so a series may mix slot widths. The value has no unit of its own; the typed series
 * wrapping it defines unit and meaning, together with {@link SlotSeries#sense()}.
 *
 * @param start the inclusive start of the slot
 * @param end the exclusive end of the slot
 * @param value the value that applies inside the slot, in whatever unit the whole series shares
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record Slot(Instant start, Instant end, double value) {

    /**
     * Validates the slot.
     *
     * @throws IllegalArgumentException if the slot does not end after it starts, or the value is not a finite number
     */
    public Slot {
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("end (" + end + ") must be after start (" + start + ")");
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("value must be a finite number but was " + value);
        }
    }

    /**
     * Creates a slot from its start and width.
     *
     * @param start the inclusive start of the slot
     * @param width the slot width
     * @param value the value that applies inside the slot
     * @return the slot
     */
    public static Slot of(Instant start, Duration width, double value) {
        return new Slot(start, start.plus(width), value);
    }

    /**
     * Returns the width of this slot.
     *
     * @return the slot width, always positive
     */
    public Duration duration() {
        return Duration.between(start, end);
    }

    /**
     * Tests whether this slot ends exactly where the given slot starts.
     *
     * @param next the slot that would follow this one
     * @return {@code true} if the two slots touch without a gap
     */
    public boolean abuts(Slot next) {
        return end.equals(next.start);
    }

    /**
     * Tests whether the given instant falls inside this slot, start inclusive and end exclusive.
     *
     * @param instant the instant to test
     * @return {@code true} if the slot covers the instant
     */
    public boolean covers(Instant instant) {
        return !instant.isBefore(start) && instant.isBefore(end);
    }
}
