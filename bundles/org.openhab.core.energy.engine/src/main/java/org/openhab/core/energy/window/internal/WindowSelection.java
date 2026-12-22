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
package org.openhab.core.energy.window.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;

/**
 * What a {@link SelectionStrategy} answered: the slots it chose, what was asked for, how much of it was granted and
 * how the granted time is spread over the slots. A request that cannot be met in full yields a partial answer.
 *
 * @param request what the caller asked for
 * @param slots the slots the strategy chose, ascending and distinct
 * @param granted how much of the requested running time those slots actually cover - for a slot-count request, the
 *            total duration of the chosen slots
 * @param allocation how much of the granted time the load spends in each chosen slot, positionally aligned with
 *            {@link SlotSelection#indices()} and summing to {@code granted}
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record WindowSelection(WindowRequest request, SlotSelection slots, Duration granted, List<Duration> allocation) {

    /**
     * Validates the answer and makes the allocation immutable.
     *
     * @throws IllegalArgumentException if the granted time is negative, or the allocation does not describe exactly
     *             the chosen slots and exactly the granted time
     */
    public WindowSelection {
        if (granted.isNegative()) {
            throw new IllegalArgumentException("granted must not be negative but was " + granted);
        }
        if (allocation.size() != slots.size()) {
            throw new IllegalArgumentException(
                    "the allocation holds " + allocation.size() + " entries for " + slots.size() + " chosen slots");
        }
        Duration total = Duration.ZERO;
        for (Duration spent : allocation) {
            if (spent.isNegative()) {
                throw new IllegalArgumentException("a slot cannot be allocated negative time but one was " + spent);
            }
            total = total.plus(spent);
        }
        if (!total.equals(granted)) {
            throw new IllegalArgumentException("the allocation sums to " + total + " but " + granted + " was granted");
        }
        allocation = List.copyOf(allocation);
    }

    /**
     * Returns the answer to a request nothing could be found for.
     *
     * @param request what the caller asked for
     * @return an answer holding no slot and granting no time
     */
    public static WindowSelection none(WindowRequest request) {
        return new WindowSelection(request, SlotSelection.empty(), Duration.ZERO, List.of());
    }

    /**
     * Returns an answer whose granted time fills the chosen slots in time order, as an uninterrupted run does.
     *
     * @param request what the caller asked for
     * @param slots the chosen slots
     * @param granted how much running time those slots grant
     * @param series the series the indices refer to, which is where the slot widths come from
     * @return the answer
     */
    public static WindowSelection fillingInTimeOrder(WindowRequest request, SlotSelection slots, Duration granted,
            SlotSeries series) {
        List<Duration> allocation = new ArrayList<>(slots.size());
        Duration remaining = granted;
        for (Integer index : slots.indices()) {
            Duration width = series.slotAt(index).duration();
            Duration used = remaining.compareTo(width) <= 0 ? remaining : width;
            if (used.isNegative()) {
                used = Duration.ZERO;
            }
            allocation.add(used);
            remaining = remaining.minus(used);
        }
        return new WindowSelection(request, slots, granted.minus(remaining), allocation);
    }

    /**
     * Returns how much of the granted running time the load spends in a chosen slot.
     *
     * @param index the slot index
     * @return the allocated time, or {@link Duration#ZERO} when the slot is not part of this answer
     */
    public Duration allocatedTo(int index) {
        int position = slots.indices().indexOf(index);
        return position < 0 ? Duration.ZERO : allocation.get(position);
    }

    /**
     * Returns the chosen slot indices.
     *
     * @return the indices, ascending and distinct
     */
    public List<Integer> indices() {
        return slots.indices();
    }

    /**
     * Returns the number of chosen slots.
     *
     * @return the selection size
     */
    public int size() {
        return slots.size();
    }

    /**
     * Tests whether nothing was chosen.
     *
     * @return {@code true} if no slot is chosen
     */
    public boolean isEmpty() {
        return slots.isEmpty();
    }

    /**
     * Tests whether a slot is part of this answer.
     *
     * @param index the slot index to test
     * @return {@code true} if the slot is chosen
     */
    public boolean contains(int index) {
        return slots.contains(index);
    }

    /**
     * Tells whether the request was met in full.
     *
     * @return {@code true} if the whole requested running time, or the whole requested number of slots, was granted
     */
    public boolean isComplete() {
        return switch (request) {
            case WindowRequest.ForDuration forDuration -> granted.compareTo(forDuration.runningTime()) >= 0;
            case WindowRequest.ForSlots forSlots -> slots.size() >= forSlots.slotCount();
        };
    }

    /**
     * Tells whether this is a best-effort answer to a request that could not be met in full.
     *
     * @return {@code true} if less was granted than was requested
     */
    public boolean isPartial() {
        return !isComplete();
    }
}
