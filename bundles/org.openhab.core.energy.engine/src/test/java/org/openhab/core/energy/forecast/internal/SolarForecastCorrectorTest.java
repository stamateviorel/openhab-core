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
package org.openhab.core.energy.forecast.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.engine.internal.EngineTestFixtures.MutableClock;
import org.openhab.core.energy.events.dto.SolarForecastDTO;
import org.openhab.core.energy.forecast.ForecastFixtures;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;
import org.openhab.core.storage.Storage;
import org.openhab.core.test.storage.VolatileStorageService;

/**
 * Tests {@link SolarForecastCorrector}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class SolarForecastCorrectorTest {

    private static final Instant DAY = Instant.parse("2026-12-14T00:00:00Z");

    /** 1 kW from 08:00 to 16:00, 8 kWh in all. */
    private static ForecastSeries forecast(Instant day) {
        double[] watts = new double[24];
        for (int hour = 8; hour < 16; hour++) {
            watts[hour] = 1000;
        }
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, day, SlotSeries.hourly(day, watts));
    }

    private static SolarForecastCorrector corrector(SolarForecastCorrection correction,
            @Nullable ForecastSeries forecast) {
        SolarForecastCorrector corrector = new SolarForecastCorrector(correction);
        corrector.setSources(() -> Optional.ofNullable(forecast), () -> ZoneOffset.UTC);
        return corrector;
    }

    private static SolarForecastCorrection learned(double factor) {
        SolarForecastCorrection.State state = new SolarForecastCorrection.State();
        state.learned = factor;
        state.days = 5;
        return new SolarForecastCorrection(state);
    }

    @Test
    public void everySlotIsScaledByWhatHasBeenLearned() {
        ForecastSeries corrected = corrector(learned(0.2), forecast(DAY)).corrected().orElseThrow();

        assertThat(corrected.valueAt(DAY.plus(Duration.ofHours(12))).getAsDouble(), is(closeTo(200, 0.01)));
        assertThat(corrected.unit(), is(Units.WATT));
    }

    @Test
    public void noSlotIsForecastAboveTheHighestProductionMeasured() {
        SolarForecastCorrection.State state = new SolarForecastCorrection.State();
        state.peakWatts = 600;
        state.peakDays = SolarForecastCorrection.PEAK_DAYS;

        ForecastSeries corrected = corrector(new SolarForecastCorrection(state), forecast(DAY)).corrected()
                .orElseThrow();

        assertThat(corrected.valueAt(DAY.plus(Duration.ofHours(12))).getAsDouble(), is(closeTo(600, 0.01)));
    }

    @Test
    public void aPeakOfTooFewDaysCapsNothing() {
        SolarForecastCorrection.State state = new SolarForecastCorrection.State();
        state.peakWatts = 600;
        state.peakDays = SolarForecastCorrection.PEAK_DAYS - 1;

        ForecastSeries corrected = corrector(new SolarForecastCorrection(state), forecast(DAY)).corrected()
                .orElseThrow();

        assertThat(corrected.valueAt(DAY.plus(Duration.ofHours(12))).getAsDouble(), is(closeTo(1000, 0.01)));
    }

    @Test
    public void theLearnerWatchesTheRawForecastNotItsOwnCorrection() {
        SolarForecastCorrection correction = learned(0.5);
        SolarForecastCorrector corrector = corrector(correction, forecast(DAY));
        // the panels give exactly what the correction already predicts: half the raw forecast
        for (Instant t = DAY; t.isBefore(DAY.plus(Duration.ofDays(1)).plusSeconds(60)); t = t.plusSeconds(60)) {
            int hour = (int) Duration.between(DAY, t).toHours();
            corrector.observe(t, hour >= 8 && hour < 16 ? 500.0 : 0.0);
        }

        assertThat(correction.state().learned, is(closeTo(0.5, 0.01)));
    }

    @Test
    public void theSummaryComparesTodayWithItsForecast() {
        SolarForecastCorrector corrector = corrector(learned(0.5), forecast(DAY));
        for (Instant t = DAY.plus(Duration.ofHours(8)); t
                .isBefore(DAY.plus(Duration.ofHours(12))); t = t.plusSeconds(60)) {
            corrector.observe(t, 250.0);
        }

        SolarForecastDTO summary = Objects.requireNonNull(corrector.summary());
        assertThat(summary.todayForecastKwh, is(closeTo(8, 0.01)));
        assertThat(summary.todayActualKwh, is(closeTo(1, 0.01)));
        assertThat(summary.learnedFactor, is(0.5));
        assertThat(summary.learnedDays, is(5));
        // half of the day's forecast behind: today's quarter alone counts, for the rest of the day too
        assertThat(summary.factor, is(closeTo(0.25, 0.01)));
        assertThat(summary.todayCorrectedKwh, is(closeTo(2, 0.02)));
        assertThat(summary.peakWatts, is(nullValue()));
    }

    /**
     * A forecast source that drops the hours behind it still gives the whole day's forecast, also after sunset.
     */
    @Test
    public void theDaysForecastKeepsTheHoursAlreadyBehind() {
        AtomicReference<ForecastSeries> live = new AtomicReference<>(forecast(DAY));
        SolarForecastCorrector corrector = new SolarForecastCorrector(learned(0.5));
        corrector.setSources(() -> Optional.of(live.get()), () -> ZoneOffset.UTC);
        Instant noon = DAY.plus(Duration.ofHours(12));
        for (Instant t = DAY.plus(Duration.ofHours(8)); t.isBefore(noon); t = t.plusSeconds(60)) {
            corrector.observe(t, 250.0);
        }

        live.set(from(noon));
        SolarForecastDTO atNoon = Objects.requireNonNull(corrector.observe(noon, 250.0));

        assertThat(atNoon.todayForecastKwh, is(closeTo(8, 0.05)));
        assertThat(atNoon.todayCorrectedKwh, is(closeTo(2, 0.05)));

        Instant evening = DAY.plus(Duration.ofHours(20));
        for (Instant t = noon.plusSeconds(60); !t.isAfter(evening); t = t.plusSeconds(60)) {
            if (Duration.between(DAY, t).toMinutesPart() == 0) {
                live.set(from(t));
            }
            corrector.observe(t, Duration.between(DAY, t).toHours() < 16 ? 250.0 : 0.0);
        }

        SolarForecastDTO atNight = Objects.requireNonNull(corrector.summary());
        assertThat(atNight.todayForecastKwh, is(closeTo(8, 0.05)));
        assertThat(atNight.todayCorrectedKwh, is(closeTo(atNight.todayActualKwh, 0.05)));
        assertThat(atNight.todayActualKwh, is(closeTo(2, 0.05)));
    }

    /** The forecast from an hour to the end of the day, as a source that drops the past publishes it. */
    private static ForecastSeries from(Instant hour) {
        int first = (int) Duration.between(DAY, hour).toHours();
        double[] watts = new double[24 - first];
        for (int i = 0; i < watts.length; i++) {
            watts[i] = first + i >= 8 && first + i < 16 ? 1000 : 0;
        }
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, hour,
                SlotSeries.hourly(hour, watts));
    }

    @Test
    public void theFiguresOfTheDayStayAfterItsForecastHasEnded() {
        // the source publishes the daylight hours of today only, from 08:00 to 16:00
        Instant first = DAY.plus(Duration.ofHours(8));
        double[] watts = new double[8];
        Arrays.fill(watts, 1000);
        ForecastSeries daylight = ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "test", Units.WATT, DAY,
                SlotSeries.hourly(first, watts));
        MutableClock clock = new MutableClock(first);
        ForecastRegistryImpl registry = ForecastRegistryImpl.withClock(clock, Map.of());
        registry.addForecastSeriesSource(ForecastFixtures.source("test", ForecastRole.SOLAR_PRODUCTION, daylight, 0));
        SolarForecastCorrector corrector = new SolarForecastCorrector(learned(1));
        corrector.setForecastRegistry(registry);
        corrector.setTimeZoneProvider(() -> ZoneOffset.UTC);
        for (; clock.instant().isBefore(DAY.plus(Duration.ofHours(18))); clock.advance(Duration.ofMinutes(1))) {
            corrector.observe(clock.instant(), clock.instant().isBefore(first.plus(Duration.ofHours(8))) ? 500.0 : 0.0);
        }

        SolarForecastDTO summary = Objects.requireNonNull(corrector.summary());
        assertThat(summary.todayForecastKwh, is(closeTo(8, 0.02)));
        assertThat(summary.todayActualKwh, is(closeTo(4, 0.02)));
        assertThat("nothing plans with a forecast that has ended", corrector.corrected().isPresent(), is(false));

        clock.advance(Duration.ofHours(7));
        assertThat("the next day has no forecast yet", corrector.observe(clock.instant(), 0.0), is(nullValue()));
    }

    @Test
    public void whatIsProducedAfterTheForecastHasEndedIsCountedButNotLearnedFrom() {
        // the last run of the source ends at 13:00, in the middle of the production
        double[] watts = new double[13];
        Arrays.fill(watts, 8, 13, 1000);
        ForecastSeries ended = ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "old", Units.WATT, DAY,
                SlotSeries.hourly(DAY, watts));
        MutableClock clock = new MutableClock(DAY);
        ForecastRegistryImpl registry = ForecastRegistryImpl.withClock(clock, Map.of());
        registry.addForecastSeriesSource(ForecastFixtures.source("old", ForecastRole.SOLAR_PRODUCTION, ended, 0));
        SolarForecastCorrection correction = learned(0.6);
        SolarForecastCorrector corrector = new SolarForecastCorrector(correction);
        corrector.setForecastRegistry(registry);
        corrector.setTimeZoneProvider(() -> ZoneOffset.UTC);
        Instant tomorrow = DAY.plus(Duration.ofDays(1));
        for (; clock.instant().isBefore(tomorrow); clock.advance(Duration.ofMinutes(1))) {
            long hour = Duration.between(DAY, clock.instant()).toHours();
            corrector.observe(clock.instant(), hour >= 8 && hour < 16 ? 600.0 : 0.0);
        }

        SolarForecastDTO evening = Objects.requireNonNull(corrector.summary());
        assertThat(evening.todayActualKwh, is(closeTo(4.8, 0.02)));
        assertThat(evening.factor, is(closeTo(0.6, 0.01)));

        registry.addForecastSeriesSource(
                ForecastFixtures.source("new", ForecastRole.SOLAR_PRODUCTION, forecast(tomorrow), 1));
        SolarForecastDTO morning = Objects.requireNonNull(corrector.observe(clock.instant(), 0.0));
        assertThat(morning.learnedFactor, is(closeTo(0.6, 0.005)));
        assertThat("a new day starts from nothing", morning.todayActualKwh, is(0.0));
        assertThat("the day counts, its forecast was watched to the end", morning.learnedDays, is(6));
    }

    @Test
    public void withoutAForecastThereIsNoSummary() {
        SolarForecastCorrector corrector = corrector(new SolarForecastCorrection(), null);

        assertThat(corrector.observe(DAY, 500.0), is(nullValue()));
        assertThat(corrector.corrected().isPresent(), is(false));
    }

    @Test
    public void theCorrectionTheBatteryLearnedIsTakenOver() {
        VolatileStorageService service = new VolatileStorageService();
        SolarForecastCorrection.State kept = new SolarForecastCorrection.State();
        kept.learned = 0.15;
        kept.days = 9;
        service.getStorage(SolarForecastCorrector.LEGACY_STORAGE_NAME).put(SolarForecastCorrector.LEGACY_KEY, kept);
        SolarForecastCorrector corrector = corrector(new SolarForecastCorrection(), forecast(DAY));

        corrector.setStorageService(service);

        assertThat(corrector.corrected().orElseThrow().valueAt(DAY.plus(Duration.ofHours(12))).getAsDouble(),
                is(closeTo(150, 0.01)));
        Storage<Object> own = service.getStorage(SolarForecastCorrector.STORAGE_NAME);
        assertThat(own.get(SolarForecastCorrector.STATE_KEY), is(sameInstance(kept)));
    }

    @Test
    public void theCorrectorsOwnStateWinsOverTheBatterysOld() {
        VolatileStorageService service = new VolatileStorageService();
        SolarForecastCorrection.State old = new SolarForecastCorrection.State();
        old.learned = 0.15;
        SolarForecastCorrection.State own = new SolarForecastCorrection.State();
        own.learned = 0.4;
        service.getStorage(SolarForecastCorrector.LEGACY_STORAGE_NAME).put(SolarForecastCorrector.LEGACY_KEY, old);
        service.getStorage(SolarForecastCorrector.STORAGE_NAME).put(SolarForecastCorrector.STATE_KEY, own);
        SolarForecastCorrector corrector = corrector(new SolarForecastCorrection(), forecast(DAY));

        corrector.setStorageService(service);

        assertThat(corrector.corrected().orElseThrow().valueAt(DAY.plus(Duration.ofHours(12))).getAsDouble(),
                is(closeTo(400, 0.01)));
    }
}
