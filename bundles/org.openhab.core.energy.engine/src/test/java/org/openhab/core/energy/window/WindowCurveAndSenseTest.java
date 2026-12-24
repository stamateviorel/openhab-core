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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.window.selection.CostWeights;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowCost;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * The shared window calculation's two extensions: a declared load curve as the costing weights, and a direction.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class WindowCurveAndSenseTest {

    private static final Instant MIDNIGHT = Instant.parse("2023-01-11T00:00:00Z");

    @Test
    public void aCurveIsCostedIntervalByIntervalAgainstEachSlotsOwnPrice() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 10);
        WindowSelection window = SelectionStrategy.consecutiveWindow().select(prices,
                WindowRequest.ofDuration(Duration.ofHours(2)));

        double flat = WindowCost.shared().cost(prices, window);
        double shaped = WindowCost.shared().cost(prices, window, CostWeights.ofCurve(LoadCurve.of(0.1, 1.0)));

        assertThat(flat, is(closeTo(11 * 3600, 1e-6)));
        assertThat(shaped, is(closeTo((0.1 * 1 + 1.0 * 10) * 3600, 1e-6)));
    }

    @Test
    public void aSingleSampleCurveIsExactlyTheFlatCase() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 3, 1, 4, 1, 5);
        WindowSelection window = SelectionStrategy.consecutiveWindow().select(prices,
                WindowRequest.ofDuration(Duration.ofHours(3)));

        assertThat(WindowCost.shared().cost(prices, window, CostWeights.ofCurve(LoadCurve.of(1.0))),
                is(closeTo(WindowCost.shared().cost(prices, window), 1e-9)));
    }

    @Test
    public void aCurveWhoseSamplesDoNotLineUpWithTheSlotsIsAveragedOverTheOverlap() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 1);
        WindowSelection window = SelectionStrategy.consecutiveWindow().select(prices,
                WindowRequest.ofDuration(Duration.ofHours(2)));

        // samples 0, 3 and 6 over two hours: hour one is sample 0 plus half of sample 1, hour two is the rest
        double cost = WindowCost.shared().cost(prices, window, CostWeights.ofCurve(LoadCurve.of(0, 3, 6)));

        // the total energy is the curve's own mean over the whole run, which is (0 + 3 + 6) / 3
        assertThat(cost, is(closeTo(3.0 * 2 * 3600, 1e-6)));
    }

    @Test
    public void aCurveMovesTheCheapestConsecutiveWindow() {
        // two candidate two-hour windows cost the same flat (2 + 8 = 8 + 2), and differently under a late-drawing load
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 2, 8, 2);
        CostWeights lateDrawer = CostWeights.ofCurve(LoadCurve.of(0.1, 1.0));

        WindowSelection first = WindowSelection.fillingInTimeOrder(WindowRequest.ofDuration(Duration.ofHours(2)),
                SlotSelection.of(0, 1), Duration.ofHours(2), prices);
        WindowSelection second = WindowSelection.fillingInTimeOrder(WindowRequest.ofDuration(Duration.ofHours(2)),
                SlotSelection.of(1, 2), Duration.ofHours(2), prices);

        assertThat(WindowCost.shared().cost(prices, first),
                is(closeTo(WindowCost.shared().cost(prices, second), 1e-9)));
        assertThat("a load that draws late prefers the window ending cheap",
                WindowCost.shared().cost(prices, second, lateDrawer),
                lessThan(WindowCost.shared().cost(prices, first, lateDrawer)));

        // and the search itself is run under those weights, which is what the scenario asks for: a rule asks for the
        // cheapest window "costing the curve as weights", not for the flat answer with a shaped price put on it
        WindowRequest request = WindowRequest.ofDuration(Duration.ofHours(2));
        assertThat("flat, the two windows tie and the earlier one keeps it",
                SelectionStrategy.consecutiveWindow().select(prices, request).indices(), is(List.of(0, 1)));
        assertThat("shaped, the later window wins outright",
                SelectionStrategy.consecutiveWindow().select(prices, request, lateDrawer).indices(), is(List.of(1, 2)));
    }

    @Test
    public void aWindowStartsOnASlotBoundaryEvenWhenACheaperOffsetStartExists() {
        // a cheap hour between two dear ones, and a load that draws almost everything in its middle third
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 5, 1, 6);
        CostWeights middleDrawer = CostWeights.ofCurve(LoadCurve.of(0.1, 1.0, 0.1));
        WindowRequest request = WindowRequest.ofDuration(Duration.ofHours(2));

        WindowSelection chosen = SelectionStrategy.consecutiveWindow().select(prices, request, middleDrawer);

        assertThat("the returned start is a slot boundary", chosen.indices(), is(List.of(0, 1)));
        assertThat(prices.slotAt(chosen.indices().getFirst()).start(), is(MIDNIGHT));

        // the same load started half an hour in puts its whole heavy third inside the cheap hour, and costs half
        double onTheBoundary = WindowCost.shared().cost(prices, chosen, middleDrawer);
        double halfAnHourIn = offsetCost(prices, Duration.ofMinutes(30), middleDrawer);
        assertThat("the boundary restriction has to bind, or this scenario proves nothing", halfAnHourIn,
                lessThan(onTheBoundary));
    }

    /**
     * Costs a two-hour run starting {@code offset} into the first slot, which is the placement the boundary restriction
     * forbids.
     */
    private static double offsetCost(SlotSeries prices, Duration offset, CostWeights weights) {
        Instant start = MIDNIGHT.plus(offset);
        SlotSeries shifted = new SlotSeries(List.of(new Slot(start, prices.slotAt(1).start(), prices.slotAt(0).value()),
                new Slot(prices.slotAt(1).start(), prices.slotAt(2).start(), prices.slotAt(1).value()),
                new Slot(prices.slotAt(2).start(), prices.slotAt(2).start().plus(offset), prices.slotAt(2).value())),
                prices.sense());
        WindowRequest request = WindowRequest.ofDuration(Duration.ofHours(2));
        return WindowCost.shared().cost(shifted,
                WindowSelection.fillingInTimeOrder(request, SlotSelection.of(0, 1, 2), Duration.ofHours(2), shifted),
                weights);
    }

    @Test
    public void aNonConsecutiveSelectionIsCostedAsTheStrategyAllocatedIt() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1, 100, 2);

        WindowSelection chosen = SelectionStrategy.cheapestSlots().select(prices,
                WindowRequest.ofDuration(Duration.ofMinutes(150)));

        assertThat("all three slots are taken, because 2.5 hours does not fit in two", chosen.indices(),
                is(List.of(0, 1, 2)));
        assertThat(chosen.granted(), is(Duration.ofMinutes(150)));
        assertThat("the part-used slot is the dearest one, not the last one in time", chosen.allocation(),
                is(List.of(Duration.ofHours(1), Duration.ofMinutes(30), Duration.ofHours(1))));
        // 1 x 3600 + 100 x 1800 + 2 x 3600 - and emphatically not 1 x 3600 + 100 x 3600 + 2 x 1800
        assertThat(WindowCost.shared().cost(prices, chosen), is(closeTo(1 * 3600 + 100 * 1800 + 2 * 3600.0, 1e-9)));
    }

    @Test
    public void theWorstSelectionIsTheMostExpensiveSlots() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 3, 1, 4, 1, 5);

        assertThat(SelectionStrategy.worstSlots().select(prices, 2).indices(), is(List.of(2, 4)));
        assertThat(SelectionStrategy.worstConsecutiveWindow().selectForDuration(prices, Duration.ofHours(2)).indices(),
                is(List.of(3, 4)));
    }

    @Test
    public void aHigherIsBetterSeriesRanksTheOtherWayRoundFromTheSameCall() {
        SlotSeries production = SlotSeries.hourly(MIDNIGHT, 0, 2, 9, 4, 1).withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(SelectionStrategy.bestSlots().select(production, 2).indices(), is(List.of(2, 3)));
        assertThat(SelectionStrategy.worstSlots().select(production, 2).indices(), is(List.of(0, 4)));
        assertThat("the sunniest three-hour run",
                SelectionStrategy.bestConsecutiveWindow().selectForDuration(production, Duration.ofHours(3)).indices(),
                is(List.of(1, 2, 3)));
    }

    @Test
    public void theEarlierSlotWinsATieUnderEverySenseAndDirection() {
        SlotSeries lowerIsBetter = SlotSeries.hourly(MIDNIGHT, 5, 1, 5, 1);
        SlotSeries higherIsBetter = lowerIsBetter.withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(SelectionStrategy.bestSlots().select(lowerIsBetter, 1).indices(), is(List.of(1)));
        assertThat(SelectionStrategy.worstSlots().select(lowerIsBetter, 1).indices(), is(List.of(0)));
        assertThat(SelectionStrategy.bestSlots().select(higherIsBetter, 1).indices(), is(List.of(0)));
        assertThat(SelectionStrategy.worstSlots().select(higherIsBetter, 1).indices(), is(List.of(1)));
    }

    @Test
    public void thePriceFlavoredNamesAreTheNeutralOnes() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 3, 1, 4);

        assertThat(SelectionStrategy.cheapestSlots().select(prices, 2),
                is(SelectionStrategy.bestSlots().select(prices, 2)));
        assertThat(SelectionStrategy.consecutiveWindow().selectForDuration(prices, Duration.ofHours(2)),
                is(SelectionStrategy.bestConsecutiveWindow().selectForDuration(prices, Duration.ofHours(2))));
    }

    @Test
    public void changingTheSenseChangesTheRankingAndNothingElse() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 3, 1, 4);

        SlotSeries flipped = prices.withSense(SeriesSense.HIGHER_IS_BETTER);

        assertThat(flipped.slots(), is(prices.slots()));
        assertThat(flipped.rankedIndices(), is(prices.worstRankedIndices()));
        assertThat(flipped.worstRankedIndices(), is(prices.rankedIndices()));
    }

    @Test
    public void aLaterWindowCheaperOnlyByNoiseDoesNotTakeTheTie() {
        SlotSeries prices = SlotSeries.hourly(MIDNIGHT, 1.0, 1.0, 1.0, 1.0, 1.0 - 1e-12);

        WindowSelection window = SelectionStrategy.consecutiveWindow().select(prices,
                WindowRequest.ofDuration(Duration.ofHours(3)));

        assertThat("noise in the last bits must not decide which hour a load runs in",
                prices.slotAt(window.indices().get(0)).start(), is(MIDNIGHT));
    }
}
