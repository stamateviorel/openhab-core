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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.IntToDoubleFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.capacity.internal.SimulatedSite.Load;

/**
 * States what limiting and releasing loads guarantees, on a site in a closed loop with {@link CapacityTariffAlgorithm}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CapacityReleaseTest {

    private static final int DAY = 24 * 60;
    private static final int SITES = 150;
    private static final String NO_ROOM = "no room for even the shortest run";
    private static final int[] MIN_ON = { 0, 0, 3, 5, 7, 10, 14, 20, 30 };
    private static final int[] MIN_OFF = { 0, 0, 3, 5, 10, 20 };

    /** A site with two to five switched loads, the engine looking every 5 to 60 seconds at a meter that is late. */
    private static SimulatedSite randomSite(Random random) {
        SimulatedSite site = new SimulatedSite(5, 60, 20);
        int count = 2 + random.nextInt(4);
        for (int i = 0; i < count; i++) {
            site.with("load" + i, 10 * (1 + random.nextInt(5)), 150 + 10 * random.nextInt(300),
                    MIN_ON[random.nextInt(MIN_ON.length)], MIN_OFF[random.nextInt(MIN_OFF.length)]);
        }
        return site;
    }

    /** A house load that jumps every 20 minutes, and exports now and then. */
    private static IntToDoubleFunction jumpingHouse(Random random) {
        double[] watts = random.ints(24, -400, 1900).asDoubleStream().toArray();
        return minute -> watts[minute / 20 % watts.length];
    }

    private static List<Load> byImportance(SimulatedSite site) {
        return site.loads().stream().sorted(Comparator.<Load> comparingInt(load -> load.consumer.priority())
                .thenComparingDouble(load -> load.watts).thenComparing(load -> load.consumer.id())).toList();
    }

    @Test
    public void noSlotExceedsThePeakBesideASteadyHouse() {
        for (int seed = 0; seed < SITES; seed++) {
            Random random = new Random(seed);
            SimulatedSite site = randomSite(random).run(DAY, 100 + 10 * random.nextInt(150));

            assertThat("site " + seed, site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
        }
    }

    @Test
    public void noSlotSetsAPeakThatLimitsCouldHaveAvoided() {
        for (int seed = 0; seed < SITES; seed++) {
            Random random = new Random(seed);
            SimulatedSite site = randomSite(random).run(DAY / 2, jumpingHouse(random));

            assertThat("site " + seed, site.avoidablePeaks, is(empty()));
        }
    }

    @Test
    public void aLoadStartsOnceASlotAtMostAndKeepsItsMinimumTimes() {
        for (int seed = 0; seed < SITES; seed++) {
            Random random = new Random(seed);
            SimulatedSite site = randomSite(random).run(DAY / 2, jumpingHouse(random));

            for (Load load : site.loads()) {
                assertThat("site " + seed + " " + load.consumer.id(), load.startsInASlot(), is(lessThanOrEqualTo(1)));
                assertThat("site " + seed + " " + load.consumer.id(), load.refused, is(0));
            }
        }
    }

    /**
     * A load that would fit beside the house and all more important loads that ever run is not off for good, whatever
     * was before, and one that is off for good says why.
     */
    @Test
    public void noLoadIsOffForGoodWithoutNeedOrReason() {
        for (int seed = 0; seed < SITES; seed++) {
            Random random = new Random(seed);
            SimulatedSite site = randomSite(random);
            double house = 100 + 10 * random.nextInt(150);
            if (seed % 2 == 0) {
                site.run(DAY / 3, jumpingHouse(random)).run(60, house);
            }
            if (site.highestSlot() > SimulatedSite.PEAK) {
                // what was billed already may be drawn from now on
                continue;
            }
            site.run(DAY, house);

            double before = house;
            for (Load load : byImportance(site)) {
                String name = "site " + seed + " " + load.consumer.id();
                if (before + load.watts < SimulatedSite.LINE - 10) {
                    assertThat(name, load.onShare(), is(greaterThan(before == house ? 0.98 : 0.02)));
                }
                if (load.onShare() < 0.02) {
                    assertThat(name, load.reason, containsString(NO_ROOM));
                } else {
                    before += load.watts;
                }
            }
        }
    }

    @Test
    public void aLoadThatNoSlotCarriesIsNamedAndBlocksNobody() {
        for (int minOn : new int[] { 10, 20 }) {
            SimulatedSite site = new SimulatedSite().with("pump", 10, 3000, minOn, 0).with("boiler", 50, 1500).run(DAY,
                    400);

            // 9 minutes of 3000 W is all a slot has to spare
            assertThat(site.load("pump").totalStarts(), is(0));
            assertThat(site.load("pump").reason, containsString(NO_ROOM));
            assertThat(site.load("boiler").onShare(), is(greaterThan(0.95)));
            assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
        }
    }

    @Test
    public void aLoadThatWasPassedOverComesBackBeforeTheOneThatTookItsRoom() {
        SimulatedSite site = new SimulatedSite().with("pump", 10, 3000, 20, 0).with("boiler", 50, 1500).run(120, 400);

        // the house exports 1000 W now, which carries the pump but not both
        site.run(DAY, -1000);

        assertThat(site.load("pump").onShare(), is(greaterThan(0.95)));
        assertThat(site.load("boiler").onShare(), is(lessThan(0.05)));
        assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
    }

    @Test
    public void theMoreImportantLoadGetsScarceRoom() {
        // each fits beside the house, both do not
        SimulatedSite site = new SimulatedSite().with("pump", 10, 1500).with("boiler", 50, 1200).run(DAY, 500);

        assertThat(site.load("pump").onShare(), is(greaterThan(0.95)));
        assertThat(site.load("boiler").onShare(), is(0.0));
        assertThat(site.load("boiler").reason, containsString(NO_ROOM));
    }

    @Test
    public void theMoreImportantLoadGetsThePartOfASlotItNeeds() {
        SimulatedSite site = new SimulatedSite().with("pump", 10, 3000, 5, 0).with("boiler", 50, 1500).run(DAY, 400);

        assertThat(site.load("pump").onShare(), is(greaterThan(0.4)));
        assertThat(site.load("boiler").onShare(), is(0.0));
        assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
    }

    @Test
    public void aLargeImportantLoadTakesItsPartBesideASmallOneThatFits() {
        SimulatedSite site = new SimulatedSite().with("pump", 10, 2000).with("boiler", 50, 1000).run(DAY, 400);

        assertThat(site.load("pump").onShare(), is(greaterThan(0.2)));
        assertThat(site.load("boiler").onShare(), is(greaterThan(0.95)));
        assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
    }

    @Test
    public void whatRunsDoesNotDependOnWhatRanBefore() {
        List<List<Double>> shares = new ArrayList<>();
        for (int before : new int[] { 0, 4 * 60 }) {
            SimulatedSite site = new SimulatedSite().with("pump", 10, 3000, 8, 0).with("boiler", 50, 1500)
                    .with("small", 60, 150).run(before, 700).run(DAY, 500);
            shares.add(site.loads().stream().map(load -> Math.rint(load.onShare() * 10)).toList());
            for (Load load : site.loads()) {
                if (load.onShare() == 0) {
                    assertThat(load.reason, containsString(NO_ROOM));
                }
            }
        }
        assertThat(shares.get(1), is(shares.get(0)));
    }

    @Test
    public void twoChargersShareWhatTheHouseExports() {
        SimulatedSite site = new SimulatedSite(5, 60, 20).withCharger("first", 10, 6, 16)
                .withCharger("second", 50, 6, 16).run(DAY, -1500);

        assertThat(site.load("first").onShare(), is(greaterThan(0.95)));
        assertThat(site.load("second").onShare(), is(greaterThan(0.95)));
        assertThat(site.load("first").averageWatts(), is(greaterThan(site.load("second").averageWatts())));
        assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
    }

    @Test
    public void aCarThatWasStoppedRunsForGoodOnceItsMinimumFits() {
        SimulatedSite site = new SimulatedSite().withCharger("car", 10, 6, 32).run(120, 2000).run(DAY, 500);

        assertThat(site.load("car").onShare(), is(greaterThan(0.95)));
        assertThat(site.load("car").totalStarts(), is(1));
        assertThat(site.highestSlot(), is(lessThanOrEqualTo(SimulatedSite.PEAK)));
    }

    @Test
    public void aSiteThatExportsLimitsNothing() {
        SimulatedSite site = new SimulatedSite().with("pump", 10, 3000, 5, 5).withCharger("car", 50, 6, 16).run(DAY,
                -7000);

        assertThat(site.limited, is(0));
    }
}
