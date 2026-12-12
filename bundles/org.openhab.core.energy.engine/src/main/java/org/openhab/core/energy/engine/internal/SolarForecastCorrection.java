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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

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
final class SolarForecastCorrection {

    static final double LOWEST = 0.1;
    static final double HIGHEST = 1.5;

    /** How many days the learned ratio averages over before older days start to fade. */
    static final int MEMORY_DAYS = 10;

    /** A day whose forecast was smaller than this says too little about the forecast to learn from, in kWh. */
    static final double MEANINGFUL_DAY_KWH = 1;

    /** Before this much forecast energy has passed, today's ratio is not trusted at all, in kWh. */
    static final double MEANINGFUL_SO_FAR_KWH = 0.3;

    private static final Duration LONGEST_GAP = Duration.ofMinutes(2);

    /** What is kept between restarts. */
    static final class State {
        public double learned = 1;
        public int days;
        public @Nullable String day;
        public double actualKwh;
        public double forecastKwh;
        public double forecastDayKwh;
    }

    private final State state;
    private @Nullable Instant lastSeen;
    private double lastActual;
    private double lastForecast;
    private boolean lastKnown;

    SolarForecastCorrection() {
        this(new State());
    }

    SolarForecastCorrection(State state) {
        this.state = state;
    }

    State state() {
        return state;
    }

    /**
     * Takes in one moment of the day.
     *
     * @param now the moment
     * @param actualWatts the measured solar production, {@code null} when unknown
     * @param forecastWatts the forecast solar power at this moment
     * @param forecastDayKwh the forecast solar energy of the whole day, as the forecast says now
     * @return whether a day was completed, which is when the state is worth saving
     */
    boolean observe(Instant now, @Nullable Double actualWatts, double forecastWatts, double forecastDayKwh,
            ZoneId zone) {
        String today = LocalDate.ofInstant(now, zone).toString();
        boolean finished = false;
        if (!today.equals(state.day)) {
            finished = finishDay();
            state.day = today;
            state.actualKwh = 0;
            state.forecastKwh = 0;
            lastSeen = null;
        }
        Instant previous = lastSeen;
        if (previous != null && lastKnown) {
            Duration gap = Duration.between(previous, now);
            if (!gap.isNegative() && gap.compareTo(LONGEST_GAP) <= 0) {
                double hours = gap.toMillis() / 3_600_000.0;
                state.actualKwh += Math.max(0, lastActual) * hours / 1000;
                state.forecastKwh += Math.max(0, lastForecast) * hours / 1000;
            }
        }
        state.forecastDayKwh = Math.max(0, forecastDayKwh);
        lastSeen = now;
        lastKnown = actualWatts != null;
        lastActual = actualWatts == null ? 0 : actualWatts;
        lastForecast = forecastWatts;
        return finished;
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

    /** Returns the factor the forecast of a moment is to be multiplied by. */
    double factor(Instant at, ZoneId zone) {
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
