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
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link SolarForecastCorrection}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class SolarForecastCorrectionTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final Instant DAY = Instant.parse("2026-12-14T00:00:00Z");

    /** A day whose forecast is 1 kW from 08:00 to 16:00, 8 kWh in all, of which the panels give the given share. */
    private static void watch(SolarForecastCorrection correction, Instant day, Duration until, double share) {
        for (Instant t = day; t.isBefore(day.plus(until)); t = t.plusSeconds(60)) {
            int hour = (int) Duration.between(day, t).toHours();
            double forecast = hour >= 8 && hour < 16 ? 1000 : 0;
            @Nullable
            Double actual = forecast * share;
            correction.observe(t, actual, forecast, 8, UTC);
        }
    }

    @Test
    public void withNothingLearnedTheForecastIsTakenAsItIs() {
        assertThat(new SolarForecastCorrection().factor(DAY, UTC), is(1.0));
    }

    @Test
    public void earlyInTheDayTodayCountsOnlyALittle() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        watch(correction, DAY, Duration.ofHours(9), 0.5);

        // one of eight forecast hours behind: a quarter of the way to today's half
        assertThat(correction.factor(DAY.plus(Duration.ofHours(9)), UTC), is(closeTo(0.875, 0.01)));
    }

    @Test
    public void halfWayThroughTheDayTodayIsAllThatCounts() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        watch(correction, DAY, Duration.ofHours(12), 0.5);

        assertThat(correction.factor(DAY.plus(Duration.ofHours(12)), UTC), is(closeTo(0.5, 0.01)));
    }

    @Test
    public void aFinishedDayTeachesTheDaysAhead() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        watch(correction, DAY, Duration.ofHours(24), 0.5);
        watch(correction, DAY.plus(Duration.ofDays(1)), Duration.ofHours(1), 0.5);

        assertThat(correction.state().days, is(1));
        assertThat(correction.factor(DAY.plus(Duration.ofDays(2)), UTC), is(closeTo(0.5, 0.01)));
    }

    @Test
    public void theRatioIsKeptWithinBounds() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        watch(correction, DAY, Duration.ofHours(14), 5);

        assertThat(correction.factor(DAY.plus(Duration.ofHours(14)), UTC), is(SolarForecastCorrection.HIGHEST));
    }

    @Test
    public void aDayWatchedOnlyInPartIsNotLearned() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        // started at noon: half of the day's forecast was never watched
        for (Instant t = DAY.plus(Duration.ofHours(12)); t
                .isBefore(DAY.plus(Duration.ofHours(25))); t = t.plusSeconds(60)) {
            int hour = (int) Duration.between(DAY, t).toHours();
            double forecast = hour >= 8 && hour < 16 ? 1000 : 0;
            correction.observe(t, forecast * 0.3, forecast, 8, UTC);
        }

        assertThat(correction.state().days, is(0));
    }

    @Test
    public void withoutAReadingTheDayIsNotCountedAgainstTheForecast() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        for (Instant t = DAY; t.isBefore(DAY.plus(Duration.ofHours(12))); t = t.plusSeconds(60)) {
            int hour = (int) Duration.between(DAY, t).toHours();
            correction.observe(t, null, hour >= 8 ? 1000 : 0, 8, UTC);
        }

        assertThat(correction.factor(DAY.plus(Duration.ofHours(12)), UTC), is(1.0));
    }

    @Test
    public void theHighestProductionIsTrustedOnlyAfterAFewDays() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        for (int day = 0; day < SolarForecastCorrection.PEAK_DAYS; day++) {
            assertThat(correction.peakWatts().isPresent(), is(false));
            watch(correction, DAY.plus(Duration.ofDays(day)), Duration.ofHours(24), 0.5);
        }
        watch(correction, DAY.plus(Duration.ofDays(SolarForecastCorrection.PEAK_DAYS)), Duration.ofMinutes(1), 0.5);

        assertThat(correction.peakWatts().getAsDouble(), is(500.0));
    }

    @Test
    public void aSingleSpikeOfTheMeterIsNotThePeak() {
        SolarForecastCorrection correction = new SolarForecastCorrection();
        correction.state().peakDays = SolarForecastCorrection.PEAK_DAYS;
        Instant noon = DAY.plus(Duration.ofHours(12));
        correction.observe(noon, 1000.0, 1000, 8, UTC);
        correction.observe(noon.plusSeconds(60), 65000.0, 1000, 8, UTC);
        correction.observe(noon.plusSeconds(120), 1000.0, 1000, 8, UTC);

        assertThat(correction.peakWatts().getAsDouble(), is(1000.0));
    }
}
