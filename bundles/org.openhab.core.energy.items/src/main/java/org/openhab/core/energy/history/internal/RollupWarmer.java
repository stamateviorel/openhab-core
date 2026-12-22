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
package org.openhab.core.energy.history.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.NamedThreadFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rolls up the hours that have no figures yet, in the background: the days that a request asked for first, newest
 * first, then the days of the retention period that are due, newest first.
 * <p>
 * It is one thread, and it works on one UTC day at a time. After each day it waits as long as the day took, so that it
 * never takes more than half of the time of the persistence service and the host; it is at the lowest priority.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RollupWarmer implements AutoCloseable {

    /** How long the hours of the past are kept: 26 months. */
    static final int RETENTION_DAYS = 790;

    /** How many days in a row without any figure are taken to mean that the data begins after them. */
    static final int EMPTY_STREAK = 30;

    static final Duration IDLE = Duration.ofMinutes(10);
    static final Duration START_DELAY = Duration.ofSeconds(30);
    static final Duration RETRY = Duration.ofMinutes(5);
    private static final String THREAD_ID = "energy-history-rollup";
    private static final long MIN_PAUSE_MILLIS = 200;
    private static final long MAX_PAUSE_MILLIS = 5_000;

    /** Takes in the days a response was short of. */
    interface Requests {
        void request(String serviceId, Collection<Long> epochDays);
    }

    /** The hours of the days of one persistence service. */
    interface Rolling {

        /** Whether the day has hours that have ended and have no usable figures. */
        boolean isDue(long epochDay, Instant now);

        /** Whether the day is rolled up and has no figure at all. */
        boolean isEmpty(long epochDay);

        /** Rolls up the hours of the day that are due. */
        void roll(long epochDay, Instant now);
    }

    /** Where the work is. */
    interface Source {

        /** The persistence service to keep rolled up without being asked, or {@code null} if there is none. */
        @Nullable
        String defaultServiceId();

        @Nullable
        Rolling rolling(String serviceId);

        /** Forgets what was rolled up for the days before the given one. */
        void purge(long beforeEpochDay);
    }

    private record Key(String serviceId, long epochDay) {
    }

    private final Logger logger = LoggerFactory.getLogger(RollupWarmer.class);
    private final Source source;
    private final Clock clock;
    private final ScheduledExecutorService executor;
    private final TreeSet<Key> requested = new TreeSet<>(
            Comparator.comparingLong(Key::epochDay).reversed().thenComparing(Key::serviceId));

    private @Nullable ScheduledFuture<?> next;
    private boolean idle;
    private boolean closed;

    RollupWarmer(Source source, Clock clock) {
        this.source = source;
        this.clock = clock;
        this.executor = Executors
                .newSingleThreadScheduledExecutor(new NamedThreadFactory(THREAD_ID, true, Thread.MIN_PRIORITY));
    }

    /** Starts working after a while, when the persistence services are likely to be there. */
    void start() {
        schedule(START_DELAY.toMillis(), false);
    }

    void request(String serviceId, Collection<Long> epochDays) {
        synchronized (this) {
            for (long day : epochDays) {
                requested.add(new Key(serviceId, day));
            }
            if (idle) {
                schedule(0, false);
            }
        }
    }

    private synchronized void schedule(long delayMillis, boolean willBeIdle) {
        if (closed) {
            return;
        }
        ScheduledFuture<?> pending = next;
        if (pending != null) {
            pending.cancel(false);
        }
        idle = willBeIdle;
        next = executor.schedule(this::run, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void run() {
        long started = System.nanoTime();
        try {
            synchronized (this) {
                idle = false;
            }
            boolean more = step(clock.instant());
            long took = (System.nanoTime() - started) / 1_000_000;
            if (more) {
                schedule(Math.max(MIN_PAUSE_MILLIS, Math.min(MAX_PAUSE_MILLIS, took)), false);
            } else {
                schedule(IDLE.toMillis(), true);
            }
        } catch (RuntimeException e) {
            logger.warn("Rolling up the energy history failed, trying again later: {}", e.getMessage());
            logger.debug("Rolling up the energy history failed", e);
            schedule(RETRY.toMillis(), true);
        }
    }

    /**
     * Rolls up one day.
     *
     * @return whether there may be more to do
     */
    boolean step(Instant now) {
        Key key;
        synchronized (this) {
            key = requested.pollFirst();
        }
        if (key != null) {
            Rolling rolling = source.rolling(key.serviceId());
            if (rolling != null && rolling.isDue(key.epochDay(), now)) {
                rolling.roll(key.epochDay(), now);
            }
            return true;
        }
        String serviceId = source.defaultServiceId();
        Rolling rolling = serviceId == null ? null : source.rolling(serviceId);
        if (rolling == null) {
            return false;
        }
        long today = Math.floorDiv(now.getEpochSecond(), 86_400L);
        int empty = 0;
        for (long day = today; day > today - RETENTION_DAYS; day--) {
            if (rolling.isDue(day, now)) {
                rolling.roll(day, now);
                return true;
            }
            empty = rolling.isEmpty(day) ? empty + 1 : 0;
            if (empty >= EMPTY_STREAK) {
                break;
            }
        }
        source.purge(today - RETENTION_DAYS);
        return false;
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            ScheduledFuture<?> pending = next;
            if (pending != null) {
                pending.cancel(false);
            }
        }
        executor.shutdownNow();
    }
}
