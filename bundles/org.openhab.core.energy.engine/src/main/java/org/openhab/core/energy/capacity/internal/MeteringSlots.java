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
package org.openhab.core.energy.capacity.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The supplier's metering intervals as wall-clock boundaries in the site's zone, for example :00, :15, :30 and :45.
 * Alignment is done in local time so daylight-saving changes keep the boundaries on the clock. There is no rolling
 * form, because a rolling average never matches a bill.
 *
 * @param zone the site's zone, as core's {@code TimeZoneProvider} reports it
 * @param slotLength the supplier's metering interval
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record MeteringSlots(ZoneId zone, Duration slotLength) {

    private static final Duration HOUR = Duration.ofHours(1);

    /**
     * Validates the geometry.
     *
     * @throws IllegalArgumentException if the slot length is not a positive whole number of minutes that divides an
     *             hour exactly
     */
    public MeteringSlots {
        if (slotLength.isZero() || slotLength.isNegative()) {
            throw new IllegalArgumentException("slotLength must be positive but was " + slotLength);
        }
        if (slotLength.toSecondsPart() != 0 || slotLength.toNanosPart() != 0) {
            throw new IllegalArgumentException("slotLength must be a whole number of minutes but was " + slotLength);
        }
        if (HOUR.toMinutes() % slotLength.toMinutes() != 0) {
            throw new IllegalArgumentException(
                    "slotLength must divide an hour exactly but was " + slotLength.toMinutes() + " minutes");
        }
    }

    /** Returns 15-minute slots in the given zone. */
    public static MeteringSlots quarterHourly(ZoneId zone) {
        return new MeteringSlots(zone, Duration.ofMinutes(15));
    }

    /** Returns the inclusive start of the metering interval containing {@code at}. */
    public Instant startOf(Instant at) {
        ZonedDateTime local = at.atZone(zone).truncatedTo(ChronoUnit.MINUTES);
        long minutes = slotLength.toMinutes();
        return local.withMinute((int) (local.getMinute() / minutes * minutes)).toInstant();
    }

    /** Returns the exclusive end of the metering interval containing {@code at}. */
    public Instant endOf(Instant at) {
        return startOf(at).plus(slotLength);
    }

    /** Returns whether two instants fall in the same metering interval. */
    public boolean sameSlot(Instant a, Instant b) {
        return startOf(a).equals(startOf(b));
    }
}
