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
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.WindowRequest;
import org.openhab.core.energy.window.WindowSelection;

/**
 * The consecutive window strategy: finds the best (or worst) uninterrupted run of slots. Candidates start on slot
 * boundaries and are ranked by how much of the request they grant, then by cost, then by earlier start. When no run
 * covers the request, the longest run that fits is returned.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ConsecutiveWindowSelection implements SelectionStrategy {

    /**
     * Relative tolerance under which two window figures count as equal, to keep rounding noise from deciding.
     */
    private static final double TIE_TOLERANCE = 1e-9;

    private final LeftRiemannWindowCost cost = new LeftRiemannWindowCost();
    private final boolean worst;

    /**
     * Creates the strategy.
     *
     * @param worst {@code true} to look for the worst uninterrupted run rather than the best one
     */
    public ConsecutiveWindowSelection(boolean worst) {
        this.worst = worst;
    }

    @Override
    public WindowSelection select(SlotSeries series, WindowRequest request, SlotSelection excluded,
            CostWeights weights) {
        return switch (request) {
            case WindowRequest.ForSlots forSlots -> bySlotCount(series, forSlots, excluded, weights);
            case WindowRequest.ForDuration forDuration -> byRunningTime(series, forDuration, excluded, weights);
        };
    }

    /**
     * Tells whether a larger integral is the better one for this series and this direction.
     *
     * @param series the series being searched
     * @return {@code true} when a window with the higher cost wins
     */
    private boolean prefersHigher(SlotSeries series) {
        return (series.sense() == SeriesSense.HIGHER_IS_BETTER) != worst;
    }

    private WindowSelection bySlotCount(SlotSeries series, WindowRequest.ForSlots request, SlotSelection excluded,
            CostWeights weights) {
        WindowSelection best = WindowSelection.none(request);
        if (request.slotCount() == 0) {
            return best;
        }
        for (int start = 0; start < series.size(); start++) {
            List<Integer> run = runFrom(series, excluded, start, request.slotCount());
            if (run.isEmpty()) {
                continue;
            }
            SlotSelection slots = new SlotSelection(run);
            WindowSelection candidate = WindowSelection.fillingInTimeOrder(request, slots,
                    slots.coveredDuration(series), series);
            if (isBetterBySlotCount(series, candidate, best, weights)) {
                best = candidate;
            }
        }
        return best;
    }

    private WindowSelection byRunningTime(SlotSeries series, WindowRequest.ForDuration request, SlotSelection excluded,
            CostWeights weights) {
        WindowSelection best = WindowSelection.none(request);
        if (!request.runningTime().isPositive()) {
            return best;
        }
        for (int start = 0; start < series.size(); start++) {
            List<Integer> run = new ArrayList<>();
            Duration remaining = request.runningTime();
            int index = start;
            while (remaining.isPositive() && index < series.size() && isUsable(series, excluded, start, index)) {
                Slot slot = series.slotAt(index);
                remaining = remaining.minus(min(slot.duration(), remaining));
                run.add(index);
                index++;
            }
            if (run.isEmpty()) {
                continue;
            }
            WindowSelection candidate = WindowSelection.fillingInTimeOrder(request, new SlotSelection(run),
                    request.runningTime().minus(remaining), series);
            if (isBetterByRunningTime(series, candidate, best, weights)) {
                best = candidate;
            }
        }
        return best;
    }

    /**
     * Returns the longest uninterrupted, unexcluded run starting at {@code start}, capped at {@code maximumSlots}.
     *
     * @param series the series to walk
     * @param excluded slots that are not available
     * @param start the slot the run starts at
     * @param maximumSlots the most slots the run may hold
     * @return the slot indices of the run, empty if the starting slot itself is unavailable
     */
    private static List<Integer> runFrom(SlotSeries series, SlotSelection excluded, int start, int maximumSlots) {
        List<Integer> run = new ArrayList<>(maximumSlots);
        for (int index = start; index < series.size() && run.size() < maximumSlots; index++) {
            if (!isUsable(series, excluded, start, index)) {
                break;
            }
            run.add(index);
        }
        return run;
    }

    private static boolean isUsable(SlotSeries series, SlotSelection excluded, int start, int index) {
        if (excluded.contains(index)) {
            return false;
        }
        return index == start || series.slotAt(index - 1).abuts(series.slotAt(index));
    }

    private boolean isBetterBySlotCount(SlotSeries series, WindowSelection candidate, WindowSelection best,
            CostWeights weights) {
        if (candidate.size() != best.size()) {
            return candidate.size() > best.size();
        }
        return wins(cost.meanValue(series, candidate, weights), cost.meanValue(series, best, weights), series);
    }

    private boolean isBetterByRunningTime(SlotSeries series, WindowSelection candidate, WindowSelection best,
            CostWeights weights) {
        int byGranted = candidate.granted().compareTo(best.granted());
        if (byGranted != 0) {
            return byGranted > 0;
        }
        return wins(cost.cost(series, candidate, weights), cost.cost(series, best, weights), series);
    }

    /**
     * Compares two figures under the direction this search is running in. A tie keeps the earlier window.
     *
     * @param candidate the candidate's figure
     * @param incumbent the incumbent's figure
     * @param series the series being searched
     * @return {@code true} if the candidate beats the incumbent outright
     */
    private boolean wins(double candidate, double incumbent, SlotSeries series) {
        if (tied(candidate, incumbent)) {
            return false;
        }
        return prefersHigher(series) ? candidate > incumbent : candidate < incumbent;
    }

    /**
     * Whether two window figures differ only by floating-point noise.
     *
     * @param first one figure
     * @param second the other
     * @return {@code true} where the difference is arithmetic noise rather than a price difference
     */
    private static boolean tied(double first, double second) {
        double magnitude = Math.max(1.0, Math.max(Math.abs(first), Math.abs(second)));
        return Math.abs(first - second) <= TIE_TOLERANCE * magnitude;
    }

    private static Duration min(Duration first, Duration second) {
        return first.compareTo(second) <= 0 ? first : second;
    }

    @Override
    public String toString() {
        return worst ? "ConsecutiveWindowSelection[worst]" : "ConsecutiveWindowSelection[best]";
    }
}
