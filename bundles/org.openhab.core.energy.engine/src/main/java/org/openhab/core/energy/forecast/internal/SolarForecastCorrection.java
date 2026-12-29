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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Corrects the solar forecast with what the panels actually produce. While a day goes on, the production so far is
 * compared with what the forecast said for the same time, and the rest of the day is scaled by that ratio, the more
 * so the more of the day's forecast lies behind. At the end of each day the day's ratio is learned, so that the days
 * ahead are scaled by how the forecast has been doing lately.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class SolarForecastCorrection {

    public static final double LOWEST = 0.1;
    public static final double HIGHEST = 1.5;

    /** How many days the learned ratio averages over before older days start to fade. */
    public static final int MEMORY_DAYS = 10;

    /** A day whose forecast was smaller than this says too little about the forecast to learn from, in kWh. */
    public static final double MEANINGFUL_DAY_KWH = 1;

    /** Before this much forecast energy has passed, today's ratio is not trusted at all, in kWh. */
    public static final double MEANINGFUL_SO_FAR_KWH = 0.3;

    /** How many days with production must have been watched before the highest production is trusted. */
    public static final int PEAK_DAYS = 3;

    private static final Duration LONGEST_GAP = Duration.ofMinutes(2);

    /** What is kept between restarts. */
    public static final class State {
        public double learned = 1;
        public int days;
        public @Nullable String day;
        /** What was produced while there was a forecast to compare it with. */
        public double actualKwh;
        /** What was produced after the forecast had ended, which says nothing about the forecast. */
        public double actualAfterForecastKwh;
        public double forecastKwh;
        public double forecastDayKwh;
        public double peakWatts;
        public int peakDays;
    }

    private final State state;
    private @Nullable Instant lastSeen;
    private double lastActual;
    private double lastForecast;
    private boolean lastKnown;

    public SolarForecastCorrection() {
        this(new State());
    }

    public SolarForecastCorrection(State state) {
        this.state = state;
    }

    public State state() {
        return state;
    }

    /**
     * Takes in one moment of the day.
     *
     * @param now the moment
     * @param actualWatts the measured solar production, {@code null} when unknown
     * @param forecastWatts the forecast solar power at this moment, NaN when the forecast has ended
     * @param forecastDayKwh the forecast solar energy of the whole day, as the forecast says now
     * @return whether the state is worth saving: a day was completed or a new hour began
     */
    public boolean observe(Instant now, @Nullable Double actualWatts, double forecastWatts, double forecastDayKwh,
            ZoneId zone) {
        String today = LocalDate.ofInstant(now, zone).toString();
        boolean finished = false;
        if (!today.equals(state.day)) {
            finished = finishDay();
            if (state.day != null && state.actualKwh > 0) {
                state.peakDays = Math.min(state.peakDays + 1, 1000);
                finished = true;
            }
            state.day = today;
            state.actualKwh = 0;
            state.actualAfterForecastKwh = 0;
            state.forecastKwh = 0;
            state.forecastDayKwh = 0;
            lastSeen = null;
        }
        Instant previous = lastSeen;
        boolean newHour = previous != null
                && !previous.truncatedTo(ChronoUnit.HOURS).equals(now.truncatedTo(ChronoUnit.HOURS));
        if (previous != null && lastKnown) {
            Duration gap = Duration.between(previous, now);
            if (!gap.isNegative() && gap.compareTo(LONGEST_GAP) <= 0) {
                double hours = gap.toMillis() / 3_600_000.0;
                double produced = Math.max(0, lastActual) * hours / 1000;
                if (Double.isNaN(lastForecast)) {
                    state.actualAfterForecastKwh += produced;
                } else {
                    state.actualKwh += produced;
                    state.forecastKwh += Math.max(0, lastForecast) * hours / 1000;
                }
                if (actualWatts != null) {
                    // held over two readings in a row, so that a single spike of a meter does not become the peak
                    state.peakWatts = Math.max(state.peakWatts, Math.min(lastActual, actualWatts));
                }
            }
        }
        // the largest the day has been forecast at, so that a day watched only from midday is seen as a fragment
        state.forecastDayKwh = Math.max(state.forecastDayKwh, Math.max(0, forecastDayKwh));
        lastSeen = now;
        lastKnown = actualWatts != null;
        lastActual = actualWatts == null ? 0 : actualWatts;
        lastForecast = forecastWatts;
        return finished || newHour;
    }

    private boolean finishDay() {
        // the day must have been watched for most of what its forecast promised, or the ratio is of a fragment
        if (state.day == null || state.forecastKwh < MEANINGFUL_DAY_KWH
                || state.forecastKwh < 0.7 * state.forecastDayKwh) {
            return false;
        }
        double ratio = clamp(state.actualKwh / state.forecastKwh);
        state.learned = clamp(state.learned + (ratio - state.learned) / (state.days + 1));
        state.days = Math.min(state.days + 1, MEMORY_DAYS - 1);
        return true;
    }

    /**
     * Returns the highest solar power measured here, once enough days with production have been watched to trust it.
     */
    public OptionalDouble peakWatts() {
        return state.peakDays >= PEAK_DAYS && state.peakWatts > 0 ? OptionalDouble.of(state.peakWatts)
                : OptionalDouble.empty();
    }

    /** Returns the solar energy measured so far on the day of a moment, in kWh. */
    public double actualKwh(Instant at, ZoneId zone) {
        return LocalDate.ofInstant(at, zone).toString().equals(state.day)
                ? state.actualKwh + state.actualAfterForecastKwh
                : 0;
    }

    /** Returns the solar energy the forecast gave for the day of a moment up to the last observation, in kWh. */
    public double forecastKwh(Instant at, ZoneId zone) {
        return LocalDate.ofInstant(at, zone).toString().equals(state.day) ? state.forecastKwh : 0;
    }

    /** Returns the factor the forecast of a moment is to be multiplied by. */
    public double factor(Instant at, ZoneId zone) {
        String day = LocalDate.ofInstant(at, zone).toString();
        if (!day.equals(state.day) || state.forecastKwh < MEANINGFUL_SO_FAR_KWH) {
            return state.learned;
        }
        double today = clamp(state.actualKwh / state.forecastKwh);
        double passed = state.forecastDayKwh <= 0 ? 1 : Math.min(1, state.forecastKwh / state.forecastDayKwh);
        // half of the day's forecast behind is enough to go by today alone
        double trust = Math.min(1, 2 * passed);
        return clamp(state.learned + (today - state.learned) * trust);
    }

    private static double clamp(double ratio) {
        return Double.isFinite(ratio) ? Math.max(LOWEST, Math.min(HIGHEST, ratio)) : 1;
    }
}
