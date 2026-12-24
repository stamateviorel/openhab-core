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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * When the engine's cycle runs: at a fixed interval, and once more when one is asked for, no sooner than the debounce
 * window after the last one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class CycleTimer {

    private final Logger logger = LoggerFactory.getLogger(CycleTimer.class);
    private final ScheduledExecutorService scheduler;
    private final Clock clock;
    private final Runnable cycle;

    /** When a triggered cycle was last submitted. */
    private final AtomicReference<Instant> lastTriggerAt = new AtomicReference<>(Instant.EPOCH);
    private final AtomicBoolean deferredTriggerPending = new AtomicBoolean();
    private final Set<Future<?>> queued = ConcurrentHashMap.newKeySet();
    private @Nullable ScheduledFuture<?> handle;

    CycleTimer(ScheduledExecutorService scheduler, Clock clock, Runnable cycle) {
        this.scheduler = scheduler;
        this.clock = clock;
        this.cycle = cycle;
    }

    /** Runs the cycle at this interval from now on, in place of the interval it ran at. */
    synchronized void every(Duration interval) {
        cancel();
        handle = scheduler.scheduleWithFixedDelay(cycle, interval.toMillis(), interval.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    /** Stops the interval and drops the cycles that are queued. */
    void stop() {
        cancel();
        queued.forEach(waiting -> waiting.cancel(false));
        queued.clear();
        deferredTriggerPending.set(false);
    }

    /**
     * Runs a cycle outside the interval: now, or at the end of the debounce window when one ran or was asked for within
     * it.
     *
     * @param debounce how long after a cycle the next one may run
     * @param lastCycleAt when the last cycle ran
     */
    void trigger(Duration debounce, Instant lastCycleAt) {
        Instant now = clock.instant();
        Instant submitted = lastTriggerAt.get();
        Instant reference = submitted.isAfter(lastCycleAt) ? submitted : lastCycleAt;
        Instant earliest = reference.plus(debounce);
        if (now.isBefore(earliest)) {
            if (deferredTriggerPending.compareAndSet(false, true)) {
                long delay = Math.max(1, Duration.between(now, earliest).toMillis());
                logger.trace("Queueing an evaluation trigger for the end of the debounce window");
                track(scheduler.schedule(() -> {
                    deferredTriggerPending.set(false);
                    cycle.run();
                }, delay, TimeUnit.MILLISECONDS));
            }
            return;
        }
        if (!lastTriggerAt.compareAndSet(submitted, now)) {
            logger.trace("Debouncing an evaluation trigger: another one was submitted at the same moment");
            return;
        }
        track(scheduler.submit(cycle));
    }

    private synchronized void cancel() {
        ScheduledFuture<?> running = handle;
        if (running != null) {
            running.cancel(false);
            handle = null;
        }
    }

    /** Remembers a queued cycle so that stopping can cancel it. */
    private void track(@Nullable Future<?> waiting) {
        if (waiting != null) {
            queued.removeIf(Future::isDone);
            queued.add(waiting);
        }
    }
}
