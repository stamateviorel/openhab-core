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
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link HouseLoadProfile}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class HouseLoadProfileTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    // a Monday
    private static final Instant MONDAY = Instant.parse("2026-12-14T00:00:00Z");

    private static void feed(HouseLoadProfile profile, Instant from, Duration span, double watts) {
        for (Instant t = from; t.isBefore(from.plus(span)); t = t.plusSeconds(15)) {
            profile.observe(t, watts, UTC);
        }
    }

    @Test
    public void aWatchedQuarterIsLearned() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofMinutes(30), 800);

        assertThat(profile.kilowattHours(MONDAY, MONDAY.plus(Duration.ofMinutes(15)), UTC), is(closeTo(0.2, 0.001)));
    }

    @Test
    public void quartersNotYetLearnedCountAtTheAverageOfThoseThatAre() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofMinutes(45), 400);

        // two quarters learned at 400 W, so an unlearned hour of a working day counts at 400 W
        Instant noon = MONDAY.plus(Duration.ofHours(12));
        assertThat(profile.kilowattHours(noon, noon.plus(Duration.ofHours(1)), UTC), is(closeTo(0.4, 0.001)));
    }

    @Test
    public void workingDaysAndWeekendsAreLearnedApart() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofMinutes(30), 400);
        Instant saturday = MONDAY.plus(Duration.ofDays(5));
        feed(profile, saturday, Duration.ofMinutes(30), 2000);

        assertThat(profile.kilowattHours(MONDAY, MONDAY.plus(Duration.ofMinutes(15)), UTC), is(closeTo(0.1, 0.001)));
        assertThat(profile.kilowattHours(saturday, saturday.plus(Duration.ofMinutes(15)), UTC),
                is(closeTo(0.5, 0.001)));
    }

    @Test
    public void aNewDayMovesTheQuarterOnlyPartOfTheWay() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofMinutes(30), 400);
        Instant tuesday = MONDAY.plus(Duration.ofDays(1));
        feed(profile, tuesday, Duration.ofMinutes(30), 1200);

        // the average of the two days
        assertThat(profile.kilowattHours(MONDAY, MONDAY.plus(Duration.ofMinutes(15)), UTC), is(closeTo(0.2, 0.001)));
    }

    @Test
    public void aQuarterWithAGapInTheReadingsIsNotLearned() {
        HouseLoadProfile profile = new HouseLoadProfile();
        profile.observe(MONDAY, 500, UTC);
        profile.observe(MONDAY.plus(Duration.ofMinutes(10)), 500, UTC);
        profile.observe(MONDAY.plus(Duration.ofMinutes(16)), 500, UTC);

        assertThat(profile.kilowattHours(MONDAY, MONDAY.plus(Duration.ofMinutes(15)), UTC), is(0.0));
    }

    @Test
    public void itIsReadyToPlanWithAfterADay() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofHours(12), 500);
        assertThat(profile.isReady(), is(false));

        feed(profile, MONDAY.plus(Duration.ofHours(12)), Duration.ofHours(12).plusMinutes(20), 500);
        assertThat(profile.isReady(), is(true));
    }

    @Test
    public void theLearnedStateSurvivesBeingKept() {
        HouseLoadProfile profile = new HouseLoadProfile();
        feed(profile, MONDAY, Duration.ofMinutes(30), 800);

        HouseLoadProfile restored = new HouseLoadProfile(profile.state());
        assertThat(restored.kilowattHours(MONDAY, MONDAY.plus(Duration.ofMinutes(15)), UTC), is(closeTo(0.2, 0.001)));
    }

    @Test
    public void aDamagedStateIsStartedAfresh() {
        HouseLoadProfile.State damaged = new HouseLoadProfile.State();
        damaged.watts = new double[3];

        assertThat(new HouseLoadProfile(damaged).state().watts.length, is(2 * HouseLoadProfile.QUARTERS));
    }
}
