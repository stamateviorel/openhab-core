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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * An ordered, non-overlapping series of {@link Slot}s. Gaps between slots are allowed; use
 * {@link #isContiguous(int, int)} where contiguity matters. The series carries its {@link SeriesSense}, which defaults
 * to {@link SeriesSense#LOWER_IS_BETTER}.
 *
 * @param slots the slots, ordered by start and non-overlapping
 * @param sense whether a lower or a higher value is the better one
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record SlotSeries(List<Slot> slots, SeriesSense sense) {

    /**
     * Validates the series and takes a defensive immutable copy.
     *
     * @throws IllegalArgumentException if the series is empty, or two slots overlap or are out of order
     */
    public SlotSeries {
        if (slots.isEmpty()) {
            throw new IllegalArgumentException("slots must not be empty");
        }
        for (int i = 1; i < slots.size(); i++) {
            Slot previous = slots.get(i - 1);
            Slot current = slots.get(i);
            if (current.start().isBefore(previous.end())) {
                throw new IllegalArgumentException("slot " + i + " (" + current.start()
                        + ") must start at or after the end of slot " + (i - 1) + " (" + previous.end() + ")");
            }
        }
        slots = List.copyOf(slots);
    }

    /**
     * Creates a series whose lower values are the better ones, which is what a price series is.
     */
    public SlotSeries(List<Slot> slots) {
        this(slots, SeriesSense.LOWER_IS_BETTER);
    }

    /**
     * Returns the same slots read under a different sense.
     */
    public SlotSeries withSense(SeriesSense newSense) {
        return new SlotSeries(slots, newSense);
    }

    /**
     * Creates a series of equally wide slots starting back to back at the given instant.
     *
     * @param values the value of each slot, in chronological order
     * @throws IllegalArgumentException if no value is given or the width is not positive
     */
    public static SlotSeries uniform(Instant firstStart, Duration width, double... values) {
        if (values.length == 0) {
            throw new IllegalArgumentException("values must not be empty");
        }
        if (width.isZero() || width.isNegative()) {
            throw new IllegalArgumentException("width must be positive but was " + width);
        }
        List<Slot> built = new ArrayList<>(values.length);
        Instant cursor = firstStart;
        for (double value : values) {
            built.add(Slot.of(cursor, width, value));
            cursor = cursor.plus(width);
        }
        return new SlotSeries(built);
    }

    /**
     * Creates a series of hourly slots starting back to back at the given instant.
     *
     * @param values the value of each hour, in chronological order
     */
    public static SlotSeries hourly(Instant firstStart, double... values) {
        return uniform(firstStart, Duration.ofHours(1), values);
    }

    /**
     * Returns the number of slots, always at least one.
     */
    public int size() {
        return slots.size();
    }

    /**
     * Returns one slot.
     *
     * @param index the zero-based slot index
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public Slot slotAt(int index) {
        return slots.get(index);
    }

    /**
     * Returns the start of the first slot, the first instant the series covers.
     */
    public Instant start() {
        return slots.getFirst().start();
    }

    /**
     * Returns the end of the last slot, the first instant after the series.
     */
    public Instant end() {
        return slots.getLast().end();
    }

    /**
     * Returns every slot index exactly once, best first according to {@link #sense()}. Equal values are ordered by the
     * earlier slot start.
     */
    public List<Integer> rankedIndices() {
        return ranked(sense == SeriesSense.LOWER_IS_BETTER);
    }

    /**
     * Returns every slot index exactly once, worst first. Equal values are still ordered by the earlier slot start, so
     * this is not {@link #rankedIndices()} reversed.
     */
    public List<Integer> worstRankedIndices() {
        return ranked(sense != SeriesSense.LOWER_IS_BETTER);
    }

    private List<Integer> ranked(boolean ascending) {
        List<Integer> order = new ArrayList<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            order.add(i);
        }
        Comparator<Integer> byValue = Comparator.comparingDouble(index -> slots.get(index).value());
        Comparator<Integer> byValueThenStart = (ascending ? byValue : byValue.reversed())
                .thenComparing(index -> slots.get(index).start());
        order.sort(byValueThenStart);
        return List.copyOf(order);
    }

    /**
     * Tests whether the slots in the given inclusive index range touch each other without a gap.
     *
     * @throws IndexOutOfBoundsException if either index is out of range
     */
    public boolean isContiguous(int fromIndex, int toIndexInclusive) {
        if (fromIndex < 0 || toIndexInclusive >= slots.size() || fromIndex > toIndexInclusive) {
            throw new IndexOutOfBoundsException(
                    "range " + fromIndex + ".." + toIndexInclusive + " is not inside 0.." + (slots.size() - 1));
        }
        for (int i = fromIndex; i < toIndexInclusive; i++) {
            if (!slots.get(i).abuts(slots.get(i + 1))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the slot width if every slot in the series is equally wide, otherwise {@link Optional#empty()}.
     */
    public Optional<Duration> uniformSlotDuration() {
        Duration first = slots.getFirst().duration();
        for (Slot slot : slots) {
            if (!slot.duration().equals(first)) {
                return Optional.empty();
            }
        }
        return Optional.of(first);
    }

    /**
     * Returns the index of the slot covering the given instant, or {@link OptionalInt#empty()} if the instant falls
     * outside the series or into a gap.
     */
    public OptionalInt indexAt(Instant instant) {
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).covers(instant)) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    /**
     * Returns the value of one slot.
     *
     * @param index the zero-based slot index
     * @throws IndexOutOfBoundsException if the index is out of range
     */
    public double valueAt(int index) {
        return slots.get(index).value();
    }

    /**
     * Returns the total time the slots of this series cover, gaps excluded.
     */
    public Duration coveredDuration() {
        Duration total = Duration.ZERO;
        for (Slot slot : slots) {
            total = total.plus(slot.duration());
        }
        return total;
    }
}
