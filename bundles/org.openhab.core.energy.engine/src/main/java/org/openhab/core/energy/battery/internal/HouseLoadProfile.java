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

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Learns what the house draws by quarter of an hour, separately for working days and weekends, from the load the
 * engine does not steer. Each quarter is the average of what it was on the last days, the older days counting less, so
 * the profile follows the season. A quarter that was only partly observed is not learned from.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class HouseLoadProfile {

    public static final int QUARTERS = 96;

    /** How many days a quarter averages over before older days start to fade. */
    public static final int MEMORY_DAYS = 7;

    private static final Duration QUARTER = Duration.ofMinutes(15);
    private static final Duration LONGEST_GAP = Duration.ofMinutes(2);

    /** What is kept between restarts. */
    public static final class State {
        public double[] watts = new double[2 * QUARTERS];
        public int[] days = new int[2 * QUARTERS];
    }

    private final State state;
    private @Nullable Instant quarterStart;
    private @Nullable Instant lastSeen;
    private double lastWatts;
    private double wattSeconds;
    private double seconds;

    public HouseLoadProfile() {
        this(new State());
    }

    public HouseLoadProfile(State state) {
        State usable = state.watts.length == 2 * QUARTERS && state.days.length == 2 * QUARTERS ? state : new State();
        this.state = usable;
    }

    public State state() {
        return state;
    }

    /**
     * Takes in one reading of the load the engine does not steer.
     *
     * @return whether a quarter was completed and learned from, which is when the state is worth saving
     */
    public boolean observe(Instant now, double watts, ZoneId zone) {
        Instant start = now.atZone(zone).truncatedTo(ChronoUnit.HOURS)
                .plusMinutes(now.atZone(zone).getMinute() / 15 * 15L).toInstant();
        boolean learned = false;
        Instant previousStart = quarterStart;
        Instant previous = lastSeen;
        if (previous != null && previousStart != null) {
            Instant until = now.isAfter(previousStart.plus(QUARTER)) ? previousStart.plus(QUARTER) : now;
            Duration gap = Duration.between(previous, until);
            if (!gap.isNegative() && gap.compareTo(LONGEST_GAP) <= 0) {
                double span = gap.toMillis() / 1000.0;
                wattSeconds += lastWatts * span;
                seconds += span;
            }
            if (!start.equals(previousStart)) {
                learned = learn(previousStart, zone);
                wattSeconds = 0;
                seconds = 0;
                if (Duration.between(until, now).compareTo(LONGEST_GAP) <= 0) {
                    double span = Duration.between(start, now).toMillis() / 1000.0;
                    wattSeconds += lastWatts * span;
                    seconds += span;
                }
            }
        }
        quarterStart = start;
        lastSeen = now;
        lastWatts = Math.max(0, watts);
        return learned;
    }

    private boolean learn(Instant start, ZoneId zone) {
        if (seconds < QUARTER.toSeconds() * 0.8) {
            return false;
        }
        int index = index(start.atZone(zone));
        double average = wattSeconds / seconds;
        int days = state.days[index];
        state.watts[index] = days == 0 ? average : state.watts[index] + (average - state.watts[index]) / (days + 1);
        state.days[index] = Math.min(days + 1, MEMORY_DAYS - 1);
        return true;
    }

    /** Tells whether a whole day's worth of quarters has been learned, enough to plan with. */
    public boolean isReady() {
        int learned = 0;
        for (int days : state.days) {
            if (days > 0) {
                learned++;
            }
        }
        return learned >= QUARTERS;
    }

    /**
     * Returns the expected house load in kWh between two instants. A quarter that has not been learned yet counts at
     * the average of those of the same kind of day that have, or of all of them.
     */
    public double kilowattHours(Instant from, Instant to, ZoneId zone) {
        double total = 0;
        ZonedDateTime cursor = from.atZone(zone);
        ZonedDateTime end = to.atZone(zone);
        while (cursor.isBefore(end)) {
            ZonedDateTime quarterEnd = cursor.truncatedTo(ChronoUnit.HOURS).plusMinutes(cursor.getMinute() / 15 * 15L)
                    .plus(QUARTER);
            ZonedDateTime stop = quarterEnd.isBefore(end) ? quarterEnd : end;
            total += watts(cursor) * Duration.between(cursor, stop).toMillis() / 3_600_000_000.0;
            cursor = stop;
        }
        return total;
    }

    private double watts(ZonedDateTime at) {
        int index = index(at);
        if (state.days[index] > 0) {
            return state.watts[index];
        }
        int offset = index < QUARTERS ? 0 : QUARTERS;
        double kind = average(offset, offset + QUARTERS);
        if (!Double.isNaN(kind)) {
            return kind;
        }
        double any = average(0, 2 * QUARTERS);
        return Double.isNaN(any) ? 0 : any;
    }

    private double average(int from, int to) {
        double sum = 0;
        int count = 0;
        for (int i = from; i < to; i++) {
            if (state.days[i] > 0) {
                sum += state.watts[i];
                count++;
            }
        }
        return count == 0 ? Double.NaN : sum / count;
    }

    private static int index(ZonedDateTime at) {
        DayOfWeek day = at.getDayOfWeek();
        int offset = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY ? QUARTERS : 0;
        return offset + at.getHour() * 4 + at.getMinute() / 15;
    }
}
