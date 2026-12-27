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
package org.openhab.core.energy.level;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;

/**
 * The behaviors the requirements demand but no scenario spells out: non-uniform and gapped series, the tie-break, and
 * what happens when a request does not fit the data.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SlotSpacingAndTieBreakTest {

    private static final Instant MIDNIGHT = Instant.parse("2026-01-15T00:00:00Z");

    @Test
    public void tiesGoToTheEarlierSlot() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 5, 3, 3, 4, 3);

        assertThat(series.rankedIndices(), is(List.of(1, 2, 4, 3, 0)));
        assertThat(SelectionStrategy.cheapestSlots().select(series, 1).indices(), is(List.of(1)));
        assertThat(SelectionStrategy.cheapestSlots().select(series, 2).indices(), is(List.of(1, 2)));
    }

    @Test
    public void tiedPricesSplitTheTwoDerivations() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 1, 1, 1, 1, 9, 9, 9, 9);

        PlannedLevelSchedule byCount = LevelDerivation.fixedCounts(LevelCounts.of(2, 0, 0)).derive(series);
        PlannedLevelSchedule byPercentile = LevelDerivation.percentiles(LevelPercentiles.of(0.25, 0, 0)).derive(series);

        assertThat("a count cuts the ranking wherever it lands", byCount.slotsAt(EnergyLevel.OVERCAPACITY).indices(),
                is(List.of(0, 1)));
        assertThat("a price threshold takes every slot at that price",
                byPercentile.slotsAt(EnergyLevel.OVERCAPACITY).indices(), is(List.of(0, 1, 2, 3)));
    }

    @Test
    public void countsLargerThanTheSeriesAreClampedCheapBandsFirst() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 1, 2, 3, 4);

        PlannedLevelSchedule schedule = LevelDerivation.fixedCounts(LevelCounts.of(3, 3, 3)).derive(series);

        assertThat(schedule.codes(), is(List.of(3, 3, 3, 2)));
    }

    @Test
    public void consecutiveWindowHandlesMixedSlotWidths() {
        SlotSeries series = new SlotSeries(
                List.of(slot(0, 60, 5), slot(60, 30, 1), slot(90, 30, 1), slot(120, 60, 4), slot(240, 60, 6)));

        SlotSelection anHour = SelectionStrategy.consecutiveWindow().selectForDuration(series, Duration.ofHours(1));

        assertThat(anHour.indices(), is(List.of(1, 2)));
        assertThat(anHour.coveredDuration(series), is(Duration.ofHours(1)));
    }

    @Test
    public void aGapBreaksAConsecutiveWindow() {
        SlotSeries series = new SlotSeries(
                List.of(slot(0, 60, 5), slot(60, 30, 1), slot(90, 30, 1), slot(120, 60, 4), slot(240, 60, 1)));

        assertThat(series.isContiguous(0, 3), is(true));
        assertThat(series.isContiguous(3, 4), is(false));

        SlotSelection twoHours = SelectionStrategy.consecutiveWindow().selectForDuration(series, Duration.ofHours(2));
        assertThat("the cheapest gap-free two hours", twoHours.indices(), is(List.of(1, 2, 3)));

        SlotSelection threeHours = SelectionStrategy.consecutiveWindow().selectForDuration(series, Duration.ofHours(3));
        assertThat("the whole gap-free stretch is exactly three hours", threeHours.indices(), is(List.of(0, 1, 2, 3)));

        WindowSelection tooLong = SelectionStrategy.consecutiveWindow().select(series,
                WindowRequest.ofDuration(Duration.ofMinutes(210)));
        assertThat("no gap-free run covers three and a half hours, so the longest one that fits is the answer",
                tooLong.indices(), is(List.of(0, 1, 2, 3)));
        assertThat("and it never jumps the gap to reach the requested length", tooLong.contains(4), is(false));
        assertThat(tooLong.granted(), is(Duration.ofHours(3)));
        assertThat(tooLong.isPartial(), is(true));
    }

    @Test
    public void aPartiallyUsedFinalSlotStillCounts() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 9, 2, 3, 9);

        SlotSelection ninetyMinutes = SelectionStrategy.consecutiveWindow().selectForDuration(series,
                Duration.ofMinutes(90));
        SlotSelection halfAnHour = SelectionStrategy.cheapestSlots().selectForDuration(series, Duration.ofMinutes(30));

        assertThat(ninetyMinutes.indices(), is(List.of(1, 2)));
        assertThat(halfAnHour.indices(), is(List.of(1)));
    }

    @Test
    public void impossibleRequestsDegradeIdenticallyPerStrategy() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 3, 1, 2);
        WindowRequest tenSlots = WindowRequest.ofSlots(10);

        WindowSelection interruptible = SelectionStrategy.cheapestSlots().select(series, tenSlots);
        WindowSelection uninterruptible = SelectionStrategy.consecutiveWindow().select(series, tenSlots);

        assertThat(interruptible.indices(), is(List.of(0, 1, 2)));
        assertThat(uninterruptible.indices(), is(List.of(0, 1, 2)));
        assertThat(interruptible.isPartial(), is(true));
        assertThat(uninterruptible.isPartial(), is(true));
        assertThat(uninterruptible.granted(), is(Duration.ofHours(3)));

        assertThat(SelectionStrategy.cheapestSlots().select(series, 0).isEmpty(), is(true));
        assertThat(SelectionStrategy.consecutiveWindow().select(series, 0).isEmpty(), is(true));
        assertThat("asking for nothing is met in full",
                SelectionStrategy.consecutiveWindow().select(series, WindowRequest.ofSlots(0)).isComplete(), is(true));
    }

    @Test
    public void negativeRequestsAreRefused() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 3, 1, 2);

        assertThrows(IllegalArgumentException.class, () -> WindowRequest.ofSlots(-1));
        assertThrows(IllegalArgumentException.class, () -> WindowRequest.ofDuration(Duration.ofHours(-1)));
        assertThrows(IllegalArgumentException.class, () -> SelectionStrategy.cheapestSlots().select(series, -1));
        assertThrows(IllegalArgumentException.class,
                () -> SelectionStrategy.consecutiveWindow().selectForDuration(series, Duration.ofMinutes(-30)));
    }

    @Test
    public void exclusionsAreHonoredByBothStrategies() {
        SlotSeries series = SlotSeries.hourly(MIDNIGHT, 1, 1, 5, 2, 2);
        SlotSelection taken = SlotSelection.of(0, 1);

        assertThat(SelectionStrategy.cheapestSlots().select(series, 2, taken).indices(), is(List.of(3, 4)));
        assertThat(SelectionStrategy.consecutiveWindow().select(series, 2, taken).indices(), is(List.of(3, 4)));
    }

    @Test
    public void durationToSlotCountConversionRefusesToGuess() {
        SlotSeries hourly = SlotSeries.hourly(MIDNIGHT, 1, 2, 3, 4, 5, 6);
        SlotSeries quarterly = SlotSeries.uniform(MIDNIGHT, Duration.ofMinutes(15), 1, 2, 3, 4, 5, 6, 7, 8);
        SlotSeries mixed = new SlotSeries(List.of(slot(0, 60, 5), slot(60, 30, 1)));

        assertThat(LevelCounts.ofDurations(hourly, Duration.ofHours(2), Duration.ofHours(1), Duration.ofHours(1)),
                is(LevelCounts.of(2, 1, 1)));
        assertThat(LevelCounts.ofDurations(quarterly, Duration.ofHours(1), Duration.ZERO, Duration.ZERO),
                is(LevelCounts.of(4, 0, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> LevelCounts.ofDurations(mixed, Duration.ofHours(1), Duration.ZERO, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> LevelCounts.ofDurations(hourly, Duration.ofMinutes(90), Duration.ZERO, Duration.ZERO));
    }

    @Test
    public void malformedSeriesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new SlotSeries(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SlotSeries(List.of(slot(0, 60, 1), slot(30, 60, 2))));
        assertThrows(IllegalArgumentException.class, () -> new Slot(MIDNIGHT, MIDNIGHT, 1));
        assertThrows(IllegalArgumentException.class, () -> LevelCounts.of(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> LevelPercentiles.of(0.5, 0.5, 0.5));
    }

    private static Slot slot(int startMinute, int widthMinutes, double price) {
        Instant start = MIDNIGHT.plus(Duration.ofMinutes(startMinute));
        return new Slot(start, start.plus(Duration.ofMinutes(widthMinutes)), price);
    }
}
