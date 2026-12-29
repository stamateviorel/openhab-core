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

import java.time.Instant;
import java.time.YearMonth;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Integrates the metering slot in progress, projects where it will close, and commits each closed slot's average to
 * the fee model. Only closed slots are committed; the projection is recomputed on every call. A slot whose start was
 * not seen, as after a restart, is projected with its first reading standing in for the part before it, and is not
 * committed: what the site drew before that reading is not known. Not thread-safe.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class CapacityTracker {

    private final MeteringSlots slots;
    private final PeakFeeModel fee;

    private @Nullable Instant slotStart;
    private @Nullable Instant lastAt;
    private @Nullable YearMonth period;
    private double lastW;
    /** What is drawn once {@link #lastW} has held for a while. */
    private double laterW;
    private double lastHoldsSeconds;
    private double accumulatedWattSeconds;
    private boolean startSeen;

    CapacityTracker(MeteringSlots slots, PeakFeeModel fee) {
        this.slots = slots;
        this.fee = fee;
    }

    /**
     * Takes one grid reading.
     *
     * @param at when it was read
     * @param importW the import at that moment in watts; the sign is discarded
     */
    void observe(Instant at, double importW) {
        if (!Double.isFinite(importW)) {
            return;
        }
        double magnitude = Math.abs(importW);
        YearMonth nowPeriod = YearMonth.from(at.atZone(slots.zone()));
        Instant start = slotStart;
        Instant previous = lastAt;
        boolean tracking = start != null && previous != null;
        if (!nowPeriod.equals(period)) {
            // the slot in progress belongs to the period that ends here
            if (start != null && previous != null) {
                closeSlot(start, previous);
            }
            fee.startPeriod();
            period = nowPeriod;
            beginSlot(at, magnitude, tracking && follows(at, start));
            return;
        }
        if (start == null || previous == null) {
            beginSlot(at, magnitude, false);
            return;
        }
        if (!slots.sameSlot(at, start)) {
            // slots skipped entirely between readings are not invented
            closeSlot(start, previous);
            beginSlot(at, magnitude, follows(at, start));
            return;
        }
        accumulatedWattSeconds += drawnSince(previous, at);
        lastAt = at;
        expect(magnitude);
    }

    /**
     * Counts with another import than was read last until the next reading, since a load has just been released.
     *
     * @param watts the import from now on in watts, negative for an export
     */
    void expect(double watts) {
        lastW = Math.max(0, watts);
        laterW = lastW;
    }

    /**
     * Counts with less import than was read last until the next reading, since a load has just been limited.
     *
     * @param watts the import in watts once the limit has taken effect
     * @param seconds how long that may take
     */
    void expectAfter(double watts, double seconds) {
        laterW = Math.max(0, watts);
        lastHoldsSeconds = seconds;
    }

    private double drawnSince(Instant previous, Instant at) {
        double seconds = secondsBetween(previous, at);
        double holds = Math.min(seconds, lastHoldsSeconds);
        return lastW * holds + laterW * (seconds - holds);
    }

    /** Commits the slot in progress as it ends, its last reading held until then, unless its start was not seen. */
    private void closeSlot(Instant start, Instant previous) {
        if (!startSeen) {
            return;
        }
        accumulatedWattSeconds += drawnSince(previous, start.plus(slots.slotLength()));
        fee.commit(accumulatedWattSeconds / slots.slotLength().toSeconds());
    }

    /** Tells whether a reading falls in the slot right after the one that began at the given moment. */
    private boolean follows(Instant at, @Nullable Instant start) {
        return start != null && slots.startOf(at).equals(start.plus(slots.slotLength()));
    }

    /**
     * Returns where the slot in progress will close if the current draw holds, in watts.
     *
     * @return the projection, or the last reading itself when no slot has begun
     */
    double projectionW() {
        Instant start = slotStart;
        Instant previous = lastAt;
        if (start == null || previous == null) {
            return lastW;
        }
        Instant end = start.plus(slots.slotLength());
        return (accumulatedWattSeconds + drawnSince(previous, end)) / slots.slotLength().toSeconds();
    }

    /**
     * Returns the draw that, held until the slot in progress closes, lands the slot on the given average.
     *
     * @param targetAverageW the slot average to land on, in watts
     * @return the draw in watts, never negative; infinite before the first reading or when the slot is closing
     */
    double allowedDrawW(double targetAverageW) {
        Instant start = slotStart;
        Instant previous = lastAt;
        if (start == null || previous == null) {
            return Double.POSITIVE_INFINITY;
        }
        double remaining = secondsBetween(previous, start.plus(slots.slotLength()));
        if (remaining < 1) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(0, (targetAverageW * slots.slotLength().toSeconds() - accumulatedWattSeconds) / remaining);
    }

    /**
     * Continues a billing period whose closed slots were already committed to the fee model, so the first reading
     * does not start the period over. Has no effect once a reading was taken.
     *
     * @param kept the period the fee model holds
     */
    void resumePeriod(YearMonth kept) {
        if (period == null) {
            period = kept;
        }
    }

    /** Returns the billing period of the last reading, or null before the first reading. */
    @Nullable
    YearMonth period() {
        return period;
    }

    /** Returns the fee model this tracker commits closed slots to. */
    PeakFeeModel fee() {
        return fee;
    }

    /** Returns the start of the slot being integrated, or null before the first reading. */
    @Nullable
    Instant slotStart() {
        return slotStart;
    }

    /**
     * Begins the slot a reading falls in.
     *
     * @param continued whether the slot before it was tracked up to its end, so that this one is seen from its start
     */
    private void beginSlot(Instant at, double magnitude, boolean continued) {
        Instant start = slots.startOf(at);
        slotStart = start;
        lastAt = at;
        expect(magnitude);
        accumulatedWattSeconds = magnitude * secondsBetween(start, at);
        startSeen = continued || !at.isAfter(start);
    }

    private static double secondsBetween(Instant from, Instant to) {
        double seconds = (to.toEpochMilli() - from.toEpochMilli()) / 1000.0;
        return seconds > 0 ? seconds : 0;
    }
}
