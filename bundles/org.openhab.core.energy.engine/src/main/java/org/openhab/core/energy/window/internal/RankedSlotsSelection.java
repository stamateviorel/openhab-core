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
import org.openhab.core.energy.window.CostWeights;
import org.openhab.core.energy.window.SelectionStrategy;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.WindowRequest;
import org.openhab.core.energy.window.WindowSelection;

/**
 * The non-consecutive window strategy: takes the best (or worst) available slots by rank, wherever they sit. A request
 * for more than is available yields every available slot.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RankedSlotsSelection implements SelectionStrategy {

    private final boolean worst;

    /**
     * Creates the strategy.
     *
     * @param worst {@code true} to take the worst slots rather than the best ones
     */
    public RankedSlotsSelection(boolean worst) {
        this.worst = worst;
    }

    /**
     * {@inheritDoc}
     * <p>
     * The weights are not used: the answer is a ranking of individual slots.
     */
    @Override
    public WindowSelection select(SlotSeries series, WindowRequest request, SlotSelection excluded,
            CostWeights weights) {
        return switch (request) {
            case WindowRequest.ForSlots forSlots -> bySlotCount(series, forSlots, excluded);
            case WindowRequest.ForDuration forDuration -> byRunningTime(series, forDuration, excluded);
        };
    }

    private List<Integer> order(SlotSeries series) {
        return worst ? series.worstRankedIndices() : series.rankedIndices();
    }

    private WindowSelection bySlotCount(SlotSeries series, WindowRequest.ForSlots request, SlotSelection excluded) {
        List<Integer> chosen = new ArrayList<>(request.slotCount());
        for (Integer index : order(series)) {
            if (chosen.size() >= request.slotCount()) {
                break;
            }
            if (!excluded.contains(index)) {
                chosen.add(index);
            }
        }
        SlotSelection slots = new SlotSelection(chosen);
        // every chosen slot is used whole, so the allocation is simply each slot's own width
        List<Duration> allocation = new ArrayList<>(slots.size());
        for (Integer index : slots.indices()) {
            allocation.add(series.slotAt(index).duration());
        }
        return new WindowSelection(request, slots, slots.coveredDuration(series), allocation);
    }

    /**
     * Takes slots in rank order until the requested running time is covered. The slot used only partly is the last
     * one taken, which may sit anywhere in time.
     *
     * @param series the series to choose from
     * @param request the requested running time
     * @param excluded slots that are not available
     * @return the answer, carrying its own allocation
     */
    private WindowSelection byRunningTime(SlotSeries series, WindowRequest.ForDuration request,
            SlotSelection excluded) {
        List<Integer> chosen = new ArrayList<>();
        List<Duration> used = new ArrayList<>();
        Duration remaining = request.runningTime();
        for (Integer index : order(series)) {
            if (!remaining.isPositive()) {
                break;
            }
            if (excluded.contains(index)) {
                continue;
            }
            Duration width = series.slotAt(index).duration();
            chosen.add(index);
            used.add(remaining.compareTo(width) <= 0 ? remaining : width);
            remaining = remaining.minus(width);
        }
        Duration granted = remaining.isNegative() ? request.runningTime() : request.runningTime().minus(remaining);
        SlotSelection slots = new SlotSelection(chosen);
        // SlotSelection normalizes to ascending time, so the rank-ordered allocation has to be reordered with it
        List<Duration> allocation = new ArrayList<>(slots.size());
        for (Integer index : slots.indices()) {
            allocation.add(used.get(chosen.indexOf(index)));
        }
        return new WindowSelection(request, slots, granted, allocation);
    }

    @Override
    public String toString() {
        return worst ? "RankedSlotsSelection[worst]" : "RankedSlotsSelection[best]";
    }
}
