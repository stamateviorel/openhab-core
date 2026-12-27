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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.CostWeights;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * {@code grid-constraints} <em>Load balancing under a power budget</em>: one load placed around what the loads ranked
 * before it already hold.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BudgetSchedulerTest {

    private static final Instant MIDNIGHT = Instant.parse("2026-09-25T00:00:00Z");

    private final BudgetScheduler scheduler = new BudgetScheduler(SelectionStrategy.consecutiveWindow());

    private static BudgetedLoad load(double watts) {
        return new BudgetedLoad(watts, WindowRequest.ofSlots(1), CostWeights.flat());
    }

    /**
     * "Boiler and heater never together": with 9 kW of heating on the best slot, the 3 kW boiler takes the next best
     * one, because 9 + 3 crosses the 10 kW budget.
     */
    @Test
    public void aLoadIsPlacedAroundWhatIsAlreadyBooked() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2, 9, 4);

        assertThat(scheduler.place(prices, 10_000, load(3_000), new double[] { 0, 9_000, 0, 0, 0 }).indices(),
                is(List.of(2)));
    }

    /**
     * Two loads that fit together share a slot: the budget is a limit, not a rule that a slot holds one load only.
     */
    @Test
    public void loadsThatFitTogetherAreNotSerializedForNoReason() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 9, 9, 9);

        assertThat(scheduler.place(prices, 10_000, load(3_000), new double[] { 4_000, 0, 0, 0 }).indices(),
                is(List.of(0)));
        assertThat(scheduler.place(prices, 10_000, load(3_000), new double[] { 7_000, 0, 0, 0 }).indices(),
                is(List.of(0)));
        assertThat(scheduler.place(prices, 10_000, load(3_000), new double[] { 7_001, 0, 0, 0 }).indices(),
                is(not(List.of(0))));
    }

    /** A load too large for the budget at all gets no window, and no exception. */
    @Test
    public void aLoadThatCannotFitGetsNoWindow() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 2);

        WindowSelection window = scheduler.place(prices, 1_000, load(20_000), new double[] { 0, 0 });

        assertThat(window.isEmpty(), is(true));
        assertThat(window.isComplete(), is(false));
    }

    @Test
    public void theBookingsHaveToBeOnePerSlot() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2);

        assertThrows(IllegalArgumentException.class,
                () -> scheduler.place(prices, 10_000, load(3_000), new double[] { 0, 0 }));
    }

    @Test
    public void theBudgetAndThePowerOfALoadAreMagnitudes() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2);

        assertThrows(IllegalArgumentException.class,
                () -> scheduler.place(prices, -1, load(3_000), new double[] { 0, 0, 0 }));
        assertThrows(IllegalArgumentException.class, () -> load(-1));
    }
}
