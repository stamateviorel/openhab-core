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
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * {@code grid-constraints} <em>Load balancing under a power budget</em>.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BudgetSchedulerTest {

    private static final Instant MIDNIGHT = Instant.parse("2026-09-25T00:00:00Z");

    @Test
    public void aLowerPriorityNumberTakesTheBestWindowAndTheOtherIsSerialized() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2, 9, 4);
        BudgetPlan plan = new BudgetScheduler().schedule(prices, 10_000,
                List.of(BudgetedLoad.declared("boiler", 3_000, 2, WindowRequest.ofSlots(1)),
                        BudgetedLoad.declared("heating", 9_000, 1, WindowRequest.ofSlots(1))));

        WindowSelection heating = plan.windowFor("heating").orElseThrow();
        WindowSelection boiler = plan.windowFor("boiler").orElseThrow();

        assertThat(heating.indices(), is(List.of(1)));
        assertThat(boiler.indices(), is(List.of(2)));
        assertThat(heating.indices(), not(hasItem(boiler.indices().get(0))));
        assertThat(plan.isComplete(), is(true));
    }

    @Test
    public void aBorrowedPowerFigureIsScheduledAndReported() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2);
        BudgetPlan plan = new BudgetScheduler().schedule(prices, 10_000,
                List.of(BudgetedLoad.borrowed("fridge", 150, 3, WindowRequest.ofSlots(1))));

        assertThat(plan.windowFor("fridge").orElseThrow().isEmpty(), is(false));
        assertThat(plan.declarationGaps(), is(List.of("fridge")));
    }

    @Test
    public void loadsThatFitTogetherAreNotSerializedForNoReason() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 9, 9, 9);
        BudgetPlan plan = new BudgetScheduler().schedule(prices, 10_000,
                List.of(BudgetedLoad.declared("car", 4_000, 1, WindowRequest.ofSlots(1)),
                        BudgetedLoad.declared("boiler", 3_000, 2, WindowRequest.ofSlots(1))));

        assertThat(plan.windowFor("car").orElseThrow().indices(), is(List.of(0)));
        assertThat(plan.windowFor("boiler").orElseThrow().indices(), is(List.of(0)));
    }

    @Test
    public void equalPrioritiesBreakOnParticipantId() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 2, 3);
        BudgetPlan plan = new BudgetScheduler().schedule(prices, 9_000,
                List.of(BudgetedLoad.declared("zebra", 5_000, 1, WindowRequest.ofSlots(1)),
                        BudgetedLoad.declared("aardvark", 5_000, 1, WindowRequest.ofSlots(1))));

        assertThat(plan.windowFor("aardvark").orElseThrow().indices(), is(List.of(0)));
        assertThat(plan.windowFor("zebra").orElseThrow().indices(), is(List.of(1)));
    }

    @Test
    public void aLoadThatCannotFitIsAnsweredRatherThanDropped() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 2);
        BudgetPlan plan = new BudgetScheduler().schedule(prices, 1_000,
                List.of(BudgetedLoad.declared("furnace", 20_000, 1, WindowRequest.ofSlots(1))));

        assertThat(plan.assignments(), hasSize(1));
        assertThat(plan.windowFor("furnace").orElseThrow().isEmpty(), is(true));
        assertThat(plan.isComplete(), is(false));
    }

    /** One load is placed around what other loads already hold: on the best slot with room, not on the best slot. */
    @Test
    public void aSingleLoadIsPlacedAroundWhatIsAlreadyBooked() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2);
        BudgetedLoad boiler = BudgetedLoad.declared("boiler", 3_000, 1, WindowRequest.ofSlots(1));
        BudgetScheduler scheduler = new BudgetScheduler();

        assertThat(scheduler.place(prices, 10_000, boiler, new double[] { 0, 9_000, 0 }).indices(), is(List.of(2)));
        assertThat(scheduler.place(prices, 10_000, boiler, new double[] { 0, 6_000, 0 }).indices(), is(List.of(1)));
    }

    @Test
    public void theBookingsHaveToBeOnePerSlot() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 2);
        BudgetedLoad boiler = BudgetedLoad.declared("boiler", 3_000, 1, WindowRequest.ofSlots(1));

        assertThrows(IllegalArgumentException.class,
                () -> new BudgetScheduler().place(prices, 10_000, boiler, new double[] { 0, 0 }));
    }
}
