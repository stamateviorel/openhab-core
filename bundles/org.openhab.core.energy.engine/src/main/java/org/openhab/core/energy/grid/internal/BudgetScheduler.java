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
package org.openhab.core.energy.grid.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.internal.SelectionStrategy;
import org.openhab.core.energy.window.internal.WindowSelection;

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
        if (!Double.isFinite(budgetW) || budgetW < 0) {
            throw new IllegalArgumentException("budgetW must be a finite magnitude but was " + budgetW);
        }
        List<BudgetedLoad> ordered = new ArrayList<>(loads);
        ordered.sort(Comparator.comparingInt(BudgetedLoad::priority).thenComparing(BudgetedLoad::participantId));

        double[] booked = new double[series.size()];
        List<BudgetPlan.Assignment> assignments = new ArrayList<>();
        List<String> gaps = new ArrayList<>();

        for (BudgetedLoad load : ordered) {
            SlotSelection closed = slotsThatCannotCarry(booked, load.powerW(), budgetW);
            WindowSelection window = strategy.select(series, load.request(), closed, load.weights());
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
