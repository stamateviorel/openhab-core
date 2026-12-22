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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.ToDoubleBiFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Tests {@link BatteryFillPlanner}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class BatteryFillPlannerTest {

    private static final Instant START = Instant.parse("2026-12-14T00:00:00Z");
    private static final Duration DAY = Duration.ofHours(36);

    /** An hourly profile in kWh per hour, starting at {@link #START}, as energy between two instants. */
    private static ToDoubleBiFunction<Instant, Instant> hourly(double... kwh) {
        return (from, to) -> {
            double total = 0;
            for (int h = 0; h < kwh.length; h++) {
                Instant start = START.plus(Duration.ofHours(h));
                Instant end = start.plus(Duration.ofHours(1));
                Instant a = from.isAfter(start) ? from : start;
                Instant b = to.isBefore(end) ? to : end;
                if (b.isAfter(a)) {
                    total += kwh[h] * Duration.between(a, b).toMillis() / 3_600_000.0;
                }
            }
            return total;
        };
    }

    private static double[] constant(int hours, double value) {
        double[] values = new double[hours];
        java.util.Arrays.fill(values, value);
        return values;
    }

    private static double[] prices(double night, double day, double evening) {
        double[] values = new double[24];
        for (int h = 0; h < 24; h++) {
            values[h] = h < 6 ? night : h >= 17 && h < 21 ? evening : day;
        }
        return values;
    }

    private static BatteryFillPlanner.Battery battery(double soc) {
        return new BatteryFillPlanner.Battery(10, soc, 10, 100, 90, 3000, 3000, 0.03);
    }

    private static BatteryFillPlanner.Now plan(Instant now, double[] prices, double[] solar, double[] load,
            BatteryFillPlanner.Battery battery) {
        return new BatteryFillPlanner(now, SlotSeries.hourly(START, prices), DAY, hourly(solar), hourly(load), battery)
                .plan();
    }

    @Test
    public void anEmptyBatteryIsChargedInTheLastCheapHoursOfTheNight() {
        // of hours that cost the same the later ones are used first, when the forecast is surer
        double[] load = constant(24, 0.5);
        BatteryFillPlanner.Now now = plan(START.plus(Duration.ofHours(5)), prices(0.10, 0.25, 0.40), constant(24, 0),
                load, battery(10));

        assertThat(now.chargeWatts(), is(greaterThan(0.0)));
        assertThat(now.chargeWatts(), is(lessThanOrEqualTo(3000.0)));
    }

    @Test
    public void withGridChargingSwitchedOffTheNightIsNeverBought() {
        BatteryFillPlanner.Battery noGrid = new BatteryFillPlanner.Battery(10, 10, 10, 100, 90, 3000, 3000, 0.03,
                false);
        BatteryFillPlanner planner = new BatteryFillPlanner(START.plus(Duration.ofHours(5)),
                SlotSeries.hourly(START, prices(0.10, 0.25, 0.40)), DAY, hourly(constant(24, 0)),
                hourly(constant(24, 0.5)), noGrid);

        assertThat(planner.plan().chargeWatts(), is(0.0));
        assertThat(planner.slots().stream().noneMatch(slot -> slot.mode() == BatteryFillPlanner.Mode.GRID_CHARGE),
                is(true));
    }

    @Test
    public void withGridChargingSwitchedOffTheBatteryIsStillHeldForTheDearHours() {
        BatteryFillPlanner.Battery noGrid = new BatteryFillPlanner.Battery(10, 60, 10, 100, 90, 3000, 3000, 0.03,
                false);
        BatteryFillPlanner planner = new BatteryFillPlanner(START, SlotSeries.hourly(START, prices(0.10, 0.25, 0.40)),
                DAY, hourly(constant(24, 0)), hourly(constant(24, 0.5)), noGrid);
        planner.plan();

        assertThat(planner.slots().stream().anyMatch(slot -> slot.mode() == BatteryFillPlanner.Mode.HOLD), is(true));
    }

    @Test
    public void theNightChargeStopsWhenTheBatteryHoldsWhatTheDayNeeds() {
        // full enough for the dear evening and the day between: nothing to buy
        double[] load = constant(24, 0.3);
        BatteryFillPlanner.Now now = plan(START, prices(0.10, 0.12, 0.40), constant(24, 0), load, battery(90));

        assertThat(now.chargeWatts(), is(0.0));
    }

    @Test
    public void noGridChargeWhenTheSunWillFillTheBatteryBeforeTheDearHours() {
        double[] solar = new double[24];
        for (int h = 9; h < 16; h++) {
            solar[h] = 4;
        }
        BatteryFillPlanner.Now now = plan(START, prices(0.10, 0.25, 0.40), solar, constant(24, 0.5), battery(10));

        assertThat(now.chargeWatts(), is(0.0));
    }

    @Test
    public void theHoldLastsToTheEndOfTheSlot() {
        // four minutes before 03:00 what is left of the slot is less than the plan used to count as anything at all
        BatteryFillPlanner.Now now = plan(START.plus(Duration.ofMinutes(176)), prices(0.10, 0.25, 0.40),
                constant(24, 0), constant(24, 0.5),
                new BatteryFillPlanner.Battery(4, 100, 10, 100, 90, 3000, 3000, 0.03));

        assertThat(now.dischargeLimitWatts(), is(closeTo(0, 1)));
        assertThat(now.reason(), containsString("saving"));
    }

    @Test
    public void aFullBatteryIsHeldThroughACheapHourForADearOne() {
        // 02:00, cheap, the house draws 0.5 kWh an hour and the battery could cover the night but not the evening too
        BatteryFillPlanner.Now now = plan(START.plus(Duration.ofHours(2)), prices(0.10, 0.25, 0.40), constant(24, 0),
                constant(24, 0.5), new BatteryFillPlanner.Battery(4, 100, 10, 100, 90, 3000, 3000, 0.03));

        assertThat(now.chargeWatts(), is(0.0));
        assertThat(now.dischargeLimitWatts(), is(closeTo(0, 1)));
        assertThat(now.reason(), containsString("saving"));
    }

    @Test
    public void flatPricesLeaveTheBatteryOnSelfConsumption() {
        BatteryFillPlanner.Now now = plan(START, constant(24, 0.25), constant(24, 0), constant(24, 0.5), battery(10));

        assertThat(now.isSelfConsumption(), is(true));
    }

    @Test
    public void aSpreadSmallerThanTheLossesIsNotWorthStoring() {
        // 0.25 / 0.9 = 0.278, so 0.28 leaves 0.002 against a least spread of 0.03
        BatteryFillPlanner.Now now = plan(START, prices(0.25, 0.26, 0.28), constant(24, 0), constant(24, 0.5),
                battery(10));

        assertThat(now.isSelfConsumption(), is(true));
    }

    @Test
    public void aDearerHourLaterWinsOverTheFirstExpensiveOne() {
        // now 0.20, then a little dearer, then much dearer: a battery that can cover only some hours keeps its charge
        double[] prices = constant(24, 0.20);
        prices[1] = 0.24;
        prices[2] = 0.24;
        for (int h = 4; h < 8; h++) {
            prices[h] = 0.45;
        }
        BatteryFillPlanner.Now now = plan(START, prices, constant(24, 0), constant(24, 1),
                new BatteryFillPlanner.Battery(4, 60, 10, 100, 90, 3000, 3000, 0.03));

        // the battery is not discharged now: it is either held or topped up while the price is low
        assertThat(now.chargeWatts() > 0 || now.dischargeLimitWatts() < 1, is(true));
    }

    @Test
    public void theReserveIsNeverPlannedAway() {
        BatteryFillPlanner.Now now = plan(START.plus(Duration.ofHours(18)), prices(0.10, 0.25, 0.40), constant(24, 0),
                constant(24, 0.5), battery(10));

        // at the reserve the battery has nothing to give, so there is nothing to hold either
        assertThat(now.isSelfConsumption(), is(true));
    }

    @Test
    public void theChargeIsSpreadOverWhatIsLeftOfTheSlot() {
        double[] load = constant(24, 0.5);
        BatteryFillPlanner.Now atStart = plan(START.plus(Duration.ofHours(5)), prices(0.10, 0.25, 0.40),
                constant(24, 0), load, battery(10));
        BatteryFillPlanner.Now late = plan(START.plus(Duration.ofMinutes(5 * 60 + 45)), prices(0.10, 0.25, 0.40),
                constant(24, 0), load, battery(10));

        assertThat(atStart.chargeWatts(), is(greaterThan(0.0)));
        assertThat(late.chargeWatts(), is(lessThanOrEqualTo(3000.0)));
        assertThat(late.chargeWatts(), is(greaterThanOrEqualTo(atStart.chargeWatts())));
    }

    @Test
    public void withoutPricesAheadNothingIsPlanned() {
        BatteryFillPlanner.Now now = new BatteryFillPlanner(START, SlotSeries.hourly(START, 0.10), DAY,
                hourly(constant(24, 0)), hourly(constant(24, 0.5)), battery(10)).plan();

        assertThat(now.isSelfConsumption(), is(true));
    }

    @Test
    public void theWholePlanSaysWhereTheGridChargeGoesAndWhatItCovers() {
        double[] load = constant(24, 0.5);
        BatteryFillPlanner planner = new BatteryFillPlanner(START.plus(Duration.ofHours(5)),
                SlotSeries.hourly(START, prices(0.10, 0.25, 0.40)), DAY, hourly(constant(24, 0)), hourly(load),
                battery(10));
        BatteryFillPlanner.Now now = planner.plan();
        List<BatteryFillPlanner.PlannedSlot> slots = planner.slots();

        assertThat(slots, hasSize(19));
        BatteryFillPlanner.PlannedSlot first = slots.get(0);
        assertThat(first.mode(), is(BatteryFillPlanner.Mode.GRID_CHARGE));
        assertThat(first.price(), is(0.10));
        assertThat(first.coveredPrice(), is(greaterThan(0.10)));
        assertThat(first.socAfter(), is(greaterThan(10.0)));
        Instant from = java.util.Objects.requireNonNull(first.coveredFrom());
        Instant until = java.util.Objects.requireNonNull(first.coveredUntil());
        assertThat(from.isAfter(first.start()), is(true));
        assertThat(from.isBefore(START.plus(Duration.ofHours(17))), is(false));
        assertThat(until.isAfter(START.plus(Duration.ofHours(21))), is(false));
        BatteryFillPlanner.PlannedSlot hold = slots.get(4);
        assertThat(hold.mode(), is(BatteryFillPlanner.Mode.HOLD));
        assertThat(java.util.Objects.requireNonNull(hold.coveredFrom()).isBefore(START.plus(Duration.ofHours(17))),
                is(false));
        assertThat(slots.get(18).coveredFrom(), is(nullValue()));
        assertThat(now.priceNow(), is(0.10));
        assertThat(now.coveredPrice(), is(first.coveredPrice()));
    }

    @Test
    public void noPlanMeansNoSlots() {
        BatteryFillPlanner planner = new BatteryFillPlanner(START, SlotSeries.hourly(START, 0.1), DAY,
                hourly(constant(24, 0)), hourly(constant(24, 0.5)), battery(10));
        planner.plan();

        assertThat(planner.slots(), is(empty()));
    }

    @Test
    public void theSnapshotMergesSlotsIntoWindowsOfOneMode() {
        Instant t = START;
        List<BatteryFillPlanner.PlannedSlot> slots = List.of(
                new BatteryFillPlanner.PlannedSlot(t, t.plusSeconds(3600), BatteryFillPlanner.Mode.GRID_CHARGE, 2, 0.10,
                        0.40, 40, t.plusSeconds(14400), t.plusSeconds(18000)),
                new BatteryFillPlanner.PlannedSlot(t.plusSeconds(3600), t.plusSeconds(7200),
                        BatteryFillPlanner.Mode.GRID_CHARGE, 1, 0.13, 0.40, 50, t.plusSeconds(18000),
                        t.plusSeconds(21600)),
                new BatteryFillPlanner.PlannedSlot(t.plusSeconds(7200), t.plusSeconds(10800),
                        BatteryFillPlanner.Mode.SELF_CONSUMPTION, 0, 0.25, Double.NaN, 45, null, null),
                new BatteryFillPlanner.PlannedSlot(t.plusSeconds(10800), t.plusSeconds(14400),
                        BatteryFillPlanner.Mode.HOLD, 0.5, 0.20, 0.40, 45, t.plusSeconds(18000), t.plusSeconds(21600)));
        BatteryAlgorithm.Snapshot snapshot = new BatteryAlgorithm.Snapshot(t, 20.0, 10.0, 10.0, 100.0, null, slots);

        org.openhab.core.energy.engine.dto.EnergyPlanDTO.BatteryPlan plan = snapshot.toDto("battery", t,
                t.plusSeconds(86400));

        assertThat(plan.windows, hasSize(3));
        assertThat(plan.windows.get(0).mode, is("GRID_CHARGE"));
        assertThat(plan.windows.get(0).end, is(t.plusSeconds(7200).toString()));
        assertThat(plan.windows.get(0).energyKWh, is(3.0));
        assertThat(plan.windows.get(0).pricePaid, is(0.11));
        assertThat(plan.windows.get(0).priceCovered, is(0.4));
        assertThat(plan.windows.get(0).targetSoc, is(50.0));
        assertThat(plan.windows.get(0).coveredFrom, is(t.plusSeconds(14400).toString()));
        assertThat(plan.windows.get(0).coveredUntil, is(t.plusSeconds(21600).toString()));
        assertThat(plan.windows.get(1).mode, is("SELF_CONSUMPTION"));
        assertThat(plan.windows.get(1).energyKWh, is(nullValue()));
        assertThat(plan.windows.get(1).coveredFrom, is(nullValue()));
        assertThat(plan.windows.get(2).mode, is("HOLD"));
        assertThat(plan.windows.get(2).pricePaid, is(0.2));
    }
}
