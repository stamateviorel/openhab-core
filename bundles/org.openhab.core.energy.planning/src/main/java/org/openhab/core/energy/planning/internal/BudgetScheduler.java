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
package org.openhab.core.energy.planning.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * Places consumers on the best slots under a shared power budget. Loads are scheduled by priority (lower first), then
 * participant id; a slot is closed to a load when it would push the booked power over the budget.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BudgetScheduler {

    private final SelectionStrategy strategy;

    /** Creates a scheduler placing each load on its best consecutive window. */
    public BudgetScheduler() {
        this(SelectionStrategy.consecutiveWindow());
    }

    public BudgetScheduler(SelectionStrategy strategy) {
        this.strategy = strategy;
    }

    /**
     * Schedules the loads under one total power budget.
     *
     * @param series the ranked series to place them on, cheapest-first by its own sense
     * @param budgetW the total the slots may carry at once, as an unsigned magnitude in watts
     * @param loads the loads competing for them, in any order
     * @return the plan, with one assignment per load offered
     * @throws IllegalArgumentException if the budget is not a finite magnitude
     */
    public BudgetPlan schedule(SlotSeries series, double budgetW, List<BudgetedLoad> loads) {
        requireMagnitude(budgetW);
        List<BudgetedLoad> ordered = new ArrayList<>(loads);
        ordered.sort(Comparator.comparingInt(BudgetedLoad::priority).thenComparing(BudgetedLoad::participantId));

        double[] booked = new double[series.size()];
        List<BudgetPlan.Assignment> assignments = new ArrayList<>();
        List<String> gaps = new ArrayList<>();

        for (BudgetedLoad load : ordered) {
            WindowSelection window = place(series, budgetW, load, booked);
            for (int index : window.indices()) {
                booked[index] += load.powerW();
            }
            assignments.add(new BudgetPlan.Assignment(load, window));
            if (load.isBorrowed()) {
                gaps.add(load.participantId());
            }
        }
        return new BudgetPlan(assignments, gaps);
    }

    /**
     * Places one load on the slots that still have room for it.
     *
     * @param series the ranked series to place it on, cheapest-first by its own sense
     * @param budgetW the total the slots may carry at once, as an unsigned magnitude in watts
     * @param load the load to place
     * @param bookedW what each slot of the series already carries, in watts
     * @return the window, incomplete when no window with room covers the request
     * @throws IllegalArgumentException if the budget is not a finite magnitude, or the bookings are not one per slot
     */
    public WindowSelection place(SlotSeries series, double budgetW, BudgetedLoad load, double[] bookedW) {
        requireMagnitude(budgetW);
        if (bookedW.length != series.size()) {
            throw new IllegalArgumentException(
                    "bookedW must have one figure per slot (" + series.size() + ") but has " + bookedW.length);
        }
        return strategy.select(series, load.request(), slotsThatCannotCarry(bookedW, load.powerW(), budgetW),
                load.weights());
    }

    private static void requireMagnitude(double budgetW) {
        if (!Double.isFinite(budgetW) || budgetW < 0) {
            throw new IllegalArgumentException("budgetW must be a finite magnitude but was " + budgetW);
        }
    }

    private static SlotSelection slotsThatCannotCarry(double[] booked, double powerW, double budgetW) {
        List<Integer> closed = new ArrayList<>();
        for (int i = 0; i < booked.length; i++) {
            if (booked[i] + powerW > budgetW) {
                closed.add(i);
            }
        }
        return closed.isEmpty() ? SlotSelection.empty() : new SlotSelection(List.copyOf(closed));
    }
}
