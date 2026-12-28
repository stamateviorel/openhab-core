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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openhab.core.energy.automation.internal.Fixtures.*;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.module.script.LockableScriptEngine;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * How a function in a script is called from the engine's cycle, and what happens when it misbehaves.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ScriptedAlgorithmTest {

    private final ExecutorService executor = Fixtures.executor();
    private final ReentrantLock scriptLock = new ReentrantLock();
    private final LockableScriptEngine lockableEngine = mock(LockableScriptEngine.class);
    private final EnergyContext context = context();

    private ScriptedAlgorithm algorithm(Function<Map<String, @Nullable Object>, @Nullable Object> function,
            @Nullable ScriptEngine engine, Duration budget) {
        return new ScriptedAlgorithm("script-test", 50, function, () -> engine,
                each -> ContextViews.of(each, null, null), executor, budget,
                new RateLimitedWarnings(Clock.systemUTC()));
    }

    private ScriptedAlgorithm algorithm(Function<Map<String, @Nullable Object>, @Nullable Object> function) {
        return algorithm(function, null, Duration.ofSeconds(2));
    }

    private static Map<String, Object> proposal(String participant, String action, String reason) {
        return Map.of("participant", participant, "action", action, "reason", reason);
    }

    @AfterEach
    public void stopWorkers() {
        executor.shutdownNow();
    }

    @Test
    public void whatTheFunctionReturnsBecomesOptimizationDecisionsAtItsPriority() {
        ScriptedAlgorithm algorithm = algorithm(
                view -> List.of(proposal("boiler", "OFF", "sauna is running"), proposal("car", "16 A", "")));

        List<Decision> decisions = algorithm.evaluate(context);

        assertThat(decisions, hasSize(2));
        Decision boiler = decisions.get(0);
        assertThat(boiler.participantId(), is("boiler"));
        assertThat(boiler.action(), is(ControlAction.off()));
        assertThat(boiler.reason(), is("sauna is running"));
        assertThat(boiler.algorithmId(), is("script-test"));
        assertThat(boiler.priority(), is(50));
        assertThat(boiler.kind(), is(DecisionKind.OPTIMIZATION));
        assertThat(decisions.get(1).action(), is(ControlAction.amperes(16)));
        assertThat(decisions.get(1).reason(), is(""));
    }

    @Test
    public void theFunctionGetsAReadOnlyViewOfTheCycle() {
        List<Object> seen = new ArrayList<>();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            seen.add(view);
            try {
                view.put("level", "BLOCKED");
            } catch (UnsupportedOperationException e) {
                seen.add("read-only");
            }
            return List.of();
        });

        algorithm.evaluate(context);

        assertThat(seen, hasItem("read-only"));
        Map<?, ?> view = (Map<?, ?>) seen.get(0);
        assertThat(view.get("level"), is("NORMAL"));
        assertThat(view.get("gridW"), is(-1500.0));
        assertThat(view.get("pvW"), is(3200.0));
    }

    @Test
    public void nothingArrayAndIterableAreAllReadable() {
        assertThat(algorithm(view -> null).evaluate(context), is(empty()));
        assertThat(algorithm(view -> new Object[] { proposal("boiler", "ON", "") }).evaluate(context), hasSize(1));
        Iterable<Object> iterable = () -> List.<Object> of(proposal("boiler", "ON", "")).iterator();
        assertThat(algorithm(view -> iterable).evaluate(context), hasSize(1));
    }

    @Test
    public void aProposalThatCannotBeReadCostsOnlyThatProposal() {
        ScriptedAlgorithm algorithm = algorithm(view -> List.of(proposal("boiler", "sideways", ""),
                Map.of("action", "ON"), "nonsense", proposal("car", "stop", "")));

        List<Decision> decisions = algorithm.evaluate(context);

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("car"));
    }

    @Test
    public void aSetpointOutsideTheDeclaredRangeCostsOnlyThatProposal() {
        ScriptedAlgorithm algorithm = algorithm(view -> List.of(proposal("car", "40 A", ""),
                proposal("car", "-10 A", ""), proposal("boiler", "OFF", ""), proposal("car", "16 A", "")));

        List<Decision> decisions = algorithm.evaluate(context);

        assertThat(decisions.stream().map(Decision::action).toList(),
                contains(ControlAction.off(), ControlAction.amperes(16)));
    }

    @Test
    public void aFunctionReturningTheWrongThingIsSkippedForTheCycle() {
        assertThat(algorithm(view -> "boiler").evaluate(context), is(empty()));
    }

    @Test
    public void aFunctionThatThrowsIsSkippedAndCalledAgainNextCycle() {
        AtomicInteger calls = new AtomicInteger();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("script error");
            }
            return List.of(proposal("boiler", "OFF", ""));
        });

        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(algorithm.evaluate(context), hasSize(1));
    }

    @Test
    public void aFunctionThatIsTooSlowIsSkippedAndNotCalledWhileItIsStillRunning() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            if (calls.incrementAndGet() == 1) {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return List.of(proposal("boiler", "OFF", ""));
        }, null, Duration.ofMillis(50));

        long started = System.nanoTime();
        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(Duration.ofNanos(System.nanoTime() - started).toMillis(), lessThan(1500L));
        // cancelling interrupted the first call, so it returns on its own
        assertThat(waitUntilIdle(algorithm, calls), is(true));

        assertThat(algorithm.evaluate(context), hasSize(1));
        assertThat(calls.get(), is(2));
    }

    @Test
    public void aCallThatIgnoresTheInterruptKeepsTheAlgorithmFromPilingUpWorkers() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            calls.incrementAndGet();
            boolean released = false;
            while (!released) {
                try {
                    released = release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    // a script that cannot be interrupted
                }
            }
            return List.of(proposal("boiler", "OFF", ""));
        }, null, Duration.ofMillis(50));

        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(calls.get(), is(1));

        release.countDown();
        waitFor(() -> !algorithm.evaluate(context).isEmpty());
        assertThat(calls.get(), greaterThanOrEqualTo(2));
    }

    @Test
    public void theFunctionRunsUnderTheLockOfItsScriptEngine() {
        when(lockableEngine.getLock()).thenReturn(scriptLock);
        when(lockableEngine.getLockAcquisitionTimeoutMs()).thenReturn(5000L);
        AtomicBoolean held = new AtomicBoolean();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            held.set(scriptLock.isHeldByCurrentThread());
            return List.of(proposal("boiler", "OFF", ""));
        }, lockableEngine, Duration.ofSeconds(2));

        assertThat(algorithm.evaluate(context), hasSize(1));

        assertThat(held.get(), is(true));
        assertThat(scriptLock.isLocked(), is(false));
    }

    @Test
    public void aScriptThatIsBusyCostsTheCycleNotTheScript() throws Exception {
        when(lockableEngine.getLock()).thenReturn(scriptLock);
        when(lockableEngine.getLockAcquisitionTimeoutMs()).thenReturn(5000L);
        AtomicInteger calls = new AtomicInteger();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            calls.incrementAndGet();
            return List.of(proposal("boiler", "OFF", ""));
        }, lockableEngine, Duration.ofMillis(100));
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch letGo = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            scriptLock.lock();
            try {
                holding.countDown();
                letGo.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                scriptLock.unlock();
            }
        });
        holder.start();
        assertThat(holding.await(5, TimeUnit.SECONDS), is(true));

        assertThat(algorithm.evaluate(context), is(empty()));
        assertThat(calls.get(), is(0));

        letGo.countDown();
        holder.join(5000);
        waitFor(() -> !algorithm.evaluate(context).isEmpty());
        assertThat(calls.get(), greaterThanOrEqualTo(1));
    }

    @Test
    public void aDisposedAlgorithmNeverCallsTheScriptAgain() {
        AtomicInteger calls = new AtomicInteger();
        ScriptedAlgorithm algorithm = algorithm(view -> {
            calls.incrementAndGet();
            return List.of();
        });

        algorithm.evaluate(context);
        algorithm.dispose();
        algorithm.evaluate(context);

        assertThat(calls.get(), is(1));
    }

    private boolean waitUntilIdle(ScriptedAlgorithm algorithm, AtomicInteger calls) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Thread.sleep(50);
            if (calls.get() >= 1 && !algorithm.isRunning()) {
                return true;
            }
        }
        return false;
    }

    private void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
    }
}
