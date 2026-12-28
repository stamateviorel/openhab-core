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
package org.openhab.core.energy.automation.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.automation.module.script.LockableScriptEngine;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * An {@link EnergyAlgorithm} whose proposals come from a function in a script.
 * <p>
 * The engine calls it from its cycle thread, but a script language such as GraalJS lets one thread at a time into a
 * script. The call is therefore made on a worker thread, under the lock of the script's engine when it has one, and the
 * cycle waits no longer than the time budget for it. What the function returns is read inside the lock, because
 * reading it touches the script's objects, and handed to the engine as plain decisions.
 * <p>
 * A function that throws, runs over its budget or cannot get the lock costs the algorithm that one cycle. A function
 * that is still running when the next cycle comes is not called again until it has returned, so a stuck script cannot
 * pile up workers.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ScriptedAlgorithm implements EnergyAlgorithm {

    /** How long one call may take, lock wait included. */
    static final Duration DEFAULT_BUDGET = Duration.ofMillis(200);

    private final Logger logger = LoggerFactory.getLogger(ScriptedAlgorithm.class);

    private final String id;
    private final int priority;
    private final Function<Map<String, @Nullable Object>, @Nullable Object> function;
    private final Supplier<@Nullable ScriptEngine> engine;
    private final Function<EnergyContext, Map<String, @Nullable Object>> views;
    private final ExecutorService executor;
    private final Duration budget;
    private final RateLimitedWarnings warnings;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean disposed;

    ScriptedAlgorithm(String id, int priority, Function<Map<String, @Nullable Object>, @Nullable Object> function,
            Supplier<@Nullable ScriptEngine> engine, Function<EnergyContext, Map<String, @Nullable Object>> views,
            ExecutorService executor, Duration budget, RateLimitedWarnings warnings) {
        this.id = id;
        this.priority = priority;
        this.function = function;
        this.engine = engine;
        this.views = views;
        this.executor = executor;
        this.budget = budget;
        this.warnings = warnings;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public int getPriority() {
        return priority;
    }

    /** Tells whether a call into the script is still in flight. */
    boolean isRunning() {
        return running.get();
    }

    /** Stops the algorithm from calling into the script any more. */
    void dispose() {
        disposed = true;
        warnings.forget(id);
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        if (disposed) {
            return List.of();
        }
        if (!running.compareAndSet(false, true)) {
            if (warnings.due(id)) {
                logger.warn("Script algorithm '{}' is still running from an earlier cycle and is skipped", id);
            }
            return List.of();
        }
        Map<String, @Nullable Object> view = views.apply(context);
        AtomicBoolean started = new AtomicBoolean();
        Future<List<Decision>> call;
        try {
            call = executor.submit(() -> {
                started.set(true);
                try {
                    return invoke(view, context);
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        try {
            return call.get(budget.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            cancel(call, started);
            if (warnings.due(id)) {
                logger.warn("Script algorithm '{}' took longer than {} ms and is skipped for this cycle", id,
                        budget.toMillis());
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause == null) {
                cause = e;
            }
            if (warnings.due(id)) {
                logger.warn("Script algorithm '{}' failed and is skipped for this cycle: {}", id,
                        String.valueOf(cause.getMessage()));
            }
            logger.debug("Script algorithm '{}' threw", id, cause);
        } catch (InterruptedException e) {
            cancel(call, started);
            Thread.currentThread().interrupt();
        }
        return List.of();
    }

    /** Cancels a call; one that never got to run cannot clear the running flag itself. */
    private void cancel(Future<?> call, AtomicBoolean started) {
        call.cancel(true);
        if (!started.get()) {
            running.set(false);
        }
    }

    private List<Decision> invoke(Map<String, @Nullable Object> view, EnergyContext context)
            throws InterruptedException {
        ScriptEngine scriptEngine = engine.get();
        Lock lock = null;
        if (scriptEngine instanceof LockableScriptEngine lockable) {
            lock = lockable.getLock();
            long wait = Math.min(lockable.getLockAcquisitionTimeoutMs(), budget.toMillis());
            if (!lock.tryLock(wait, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("the script is busy: its lock was not free within " + wait + " ms");
            }
        }
        try {
            return read(function.apply(view), context);
        } finally {
            if (lock != null) {
                lock.unlock();
            }
        }
    }

    /**
     * Turns what the function returned into decisions, skipping a proposal that cannot be read or whose setpoint is
     * outside the declared range.
     */
    private List<Decision> read(@Nullable Object returned, EnergyContext context) {
        if (returned == null) {
            return List.of();
        }
        Collection<?> proposals;
        if (returned instanceof Collection<?> collection) {
            proposals = collection;
        } else if (returned instanceof Iterable<?> iterable) {
            List<Object> all = new ArrayList<>();
            iterable.forEach(all::add);
            proposals = all;
        } else if (returned instanceof Object[] array) {
            proposals = List.of(array);
        } else {
            throw new IllegalArgumentException(
                    "expected a list of {participant, action, reason} but got " + returned.getClass().getSimpleName());
        }
        List<Decision> decisions = new ArrayList<>();
        for (Object proposal : proposals) {
            try {
                decisions.add(decisionOf(proposal, context));
            } catch (RuntimeException e) {
                if (warnings.due(id + "#proposal")) {
                    logger.warn("Script algorithm '{}' made a proposal that is skipped: {}", id,
                            String.valueOf(e.getMessage()));
                }
            }
        }
        return decisions;
    }

    private Decision decisionOf(@Nullable Object proposal, EnergyContext context) {
        if (!(proposal instanceof Map<?, ?> fields)) {
            throw new IllegalArgumentException("a decision is {participant, action, reason}");
        }
        Object participant = fields.get("participant");
        Object action = fields.get("action");
        Object reason = fields.get("reason");
        if (participant == null || action == null) {
            throw new IllegalArgumentException("a decision needs a participant and an action");
        }
        ControlAction parsed = ActionParser.parse(action.toString());
        context.participant(participant.toString())
                .ifPresent(state -> DeclaredRange.require(state.participant(), parsed));
        return Decision.of(participant.toString(), parsed, id, priority, reason == null ? "" : reason.toString());
    }
}
