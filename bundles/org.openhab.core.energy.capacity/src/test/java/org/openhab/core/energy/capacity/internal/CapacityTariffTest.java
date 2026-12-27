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
package org.openhab.core.energy.capacity.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Instant;
import java.time.ZoneId;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * {@code grid-constraints} <em>Peak-based fee models</em> and <em>Capacity budget denominated in the billed
 * quantity</em>, one test per scenario.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CapacityTariffTest {

    private static final ZoneId BRUSSELS = ZoneId.of("Europe/Brussels");

    /** Belgium: quarter-hour buckets, 2.5 kW minimum billable demand. */
    private static CapacityTracker belgianTracker(double minimumBillableW) {
        return new CapacityTracker(MeteringSlots.quarterHourly(BRUSSELS), new BucketPeakFee(minimumBillableW));
    }

    @Test
    public void amonthToDatePeakIsFreeBudgetForTheRestOfTheMonth() {
        BucketPeakFee fee = new BucketPeakFee(2500);
        fee.commit(4200);

        assertThat(fee.billedPeakW(), is(4200.0));
        assertThat(fee.allowanceW(), is(4200.0));
    }

    @Test
    public void underTheFloorTheAnswerIsTheFloor() {
        BucketPeakFee fee = new BucketPeakFee(2500);
        fee.commit(1800);

        assertThat(fee.recordedPeakW(), is(1800.0));
        assertThat(fee.allowanceW(), is(2500.0));
    }

    @Test
    public void theFreeBudgetIsTheLargerOfPeakAndFloorBothWays() {
        BucketPeakFee established = new BucketPeakFee(2500);
        established.commit(4200);
        assertThat(established.allowanceW(), is(4200.0));

        BucketPeakFee quietMonth = new BucketPeakFee(2500);
        quietMonth.commit(1800);
        assertThat(quietMonth.allowanceW(), is(2500.0));
    }

    @Test
    public void theSlotInProgressIsExtrapolatedToItsEnd() {
        CapacityTracker tracker = belgianTracker(2500);
        tracker.observe(Instant.parse("2026-09-25T05:00:00Z"), 0);
        tracker.observe(Instant.parse("2026-09-25T05:04:00Z"), -6800);

        assertThat(tracker.projectionW(), closeTo(6800.0 * 660 / 900, 0.5));
    }

    @Test
    public void onlyTheMeteredAverageIsEverCommitted() {
        CapacityTracker tracker = belgianTracker(2500);
        tracker.observe(Instant.parse("2026-09-25T05:00:00Z"), -12000);
        assertThat(tracker.projectionW(), closeTo(12000, 0.5));

        tracker.observe(Instant.parse("2026-09-25T05:05:00Z"), 0);
        tracker.observe(Instant.parse("2026-09-25T05:15:30Z"), 0);

        assertThat(tracker.fee().billedPeakW(), closeTo(4000, 1.0));
    }

    @Test
    public void crossingTheBoundaryCommitsAndStartsAgain() {
        CapacityTracker tracker = belgianTracker(0);
        tracker.observe(Instant.parse("2026-09-25T05:00:00Z"), -8000);
        tracker.observe(Instant.parse("2026-09-25T05:16:00Z"), -1000);

        assertThat(tracker.fee().billedPeakW(), closeTo(8000, 1.0));
        assertThat(tracker.slotStart(), is(Instant.parse("2026-09-25T05:15:00Z")));
        assertThat(tracker.projectionW(), closeTo(1000, 1.0));
    }

    @Test
    public void aNewMonthStartsItsOwnPeak() {
        CapacityTracker tracker = belgianTracker(2500);
        tracker.observe(Instant.parse("2026-09-25T05:00:00Z"), -22600);
        tracker.observe(Instant.parse("2026-09-25T05:16:00Z"), -1000);
        assertThat(tracker.fee().billedPeakW(), closeTo(22600, 1.0));

        tracker.observe(Instant.parse("2026-10-01T05:00:00Z"), -1000);
        assertThat(tracker.fee().billedPeakW(), is(2500.0));
    }

    @Test
    public void theShippedMarginIsThreeHundredWatts() {
        BucketPeakFee fee = new BucketPeakFee(2500);
        fee.commit(4200);

        assertThat(CapacityBudget.DEFAULT_SHED_MARGIN_W, is(300.0));
        assertThat(CapacityBudget.withDefaultMargin(fee).shedThresholdW(), is(3900.0));
    }

    @Test
    public void aConfiguredMarginIsTheOneApplied() {
        BucketPeakFee fee = new BucketPeakFee(2500);
        fee.commit(4200);

        CapacityBudget budget = new CapacityBudget(fee, 800);
        assertThat(budget.shedThresholdW(), is(3400.0));
        assertThat(budget.shouldShed(3500), is(true));
        assertThat(budget.shouldShed(3300), is(false));
        assertThat(budget.overshootW(3500), closeTo(100, 1e-9));
        assertThat(budget.overshootW(3300), is(0.0));
    }

    @Test
    public void underATopNFeeOnlySlotsAboveTheNthHighestCost() {
        TopNAverageFee fee = new TopNAverageFee(3, 0);
        fee.commit(9000);
        fee.commit(7000);
        fee.commit(5000);

        assertThat(fee.billedPeakW(), closeTo(7000, 1e-9));
        assertThat(fee.allowanceW(), closeTo(5000, 1e-9));

        fee.commit(4000);
        assertThat(fee.billedPeakW(), closeTo(7000, 1e-9));

        fee.commit(6000);
        assertThat(fee.billedPeakW(), closeTo((9000 + 7000 + 6000) / 3.0, 1e-9));
    }

    @Test
    public void aTopNFeeOffersNoFreeBudgetBeforeItHasNSlots() {
        TopNAverageFee fee = new TopNAverageFee(3, 2500);
        fee.commit(9000);
        fee.commit(7000);

        assertThat(fee.allowanceW(), is(2500.0));
        fee.commit(5000);
        assertThat(fee.allowanceW(), is(5000.0));
    }

    @Test
    public void theSignOfAReadingIsNotTheSignOfABill() {
        CapacityTracker importNegative = belgianTracker(0);
        importNegative.observe(Instant.parse("2026-09-25T05:00:00Z"), -5000);

        CapacityTracker importPositive = belgianTracker(0);
        importPositive.observe(Instant.parse("2026-09-25T05:00:00Z"), 5000);

        assertThat(importNegative.projectionW(), is(importPositive.projectionW()));
        assertThat(importNegative.projectionW(), closeTo(5000, 1e-9));
    }
}
