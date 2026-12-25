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
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.PlanContributor;

/**
 * An algorithm contributed as an OSGi service is held once per id, however the bind and unbind calls of a package
 * refresh are ordered: bound twice, or replaced by a new object before the old one is unbound, it is listed once and
 * evaluated once per cycle, and the late unbind of the old object does not remove the new one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ContributedAlgorithmBindingTest {

    private static final String ID = "capacity-tariff";

    private final MapItemStateReader reader = new MapItemStateReader();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    /** Counts how often the engine and the plan ask it. */
    private static final class Counting implements EnergyAlgorithm, PlanContributor {

        private final AtomicInteger evaluations = new AtomicInteger();
        private final AtomicInteger contributions = new AtomicInteger();

        @Override
        public String getId() {
            return ID;
        }

        @Override
        public int getPriority() {
            return 10;
        }

        @Override
        public List<Decision> evaluate(EnergyContext context) {
            evaluations.incrementAndGet();
            return List.of();
        }

        @Override
        public void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
            contributions.incrementAndGet();
        }
    }

    private final Counting old = new Counting();
    private final Counting replacement = new Counting();

    private EnergyEngine engine() {
        reader.putWatts("Grid_Power", 0);
        EnergyEngine engine = new EnergyEngine(scheduler, new MutableClock(T0), reader, Map.of());
        engine.setParticipantSnapshotSource(new FixedParticipants(grid));
        return engine;
    }

    private static List<String> listed(EnergyEngine engine) {
        return engine.getAlgorithms().stream().map(AlgorithmInfo::id).toList();
    }

    @Test
    public void theSameObjectBoundTwiceIsListedAndEvaluatedOnce() {
        EnergyEngine engine = engine();

        engine.addAlgorithm(old);
        engine.addAlgorithm(old);
        engine.runCycleNow();

        assertThat(listed(engine), contains(ID));
        assertThat(old.evaluations.get(), is(1));
    }

    @Test
    public void oneUnbindRemovesTheObjectThatWasBoundTwice() {
        EnergyEngine engine = engine();
        engine.addAlgorithm(old);
        engine.addAlgorithm(old);

        engine.removeAlgorithm(old);
        engine.runCycleNow();

        assertThat(engine.algorithms(), is(empty()));
        assertThat(old.evaluations.get(), is(0));
    }

    @Test
    public void aReplacementBoundBeforeTheOldOneIsUnboundIsTheOnlyOneEvaluated() {
        EnergyEngine engine = engine();
        engine.addAlgorithm(old);

        engine.addAlgorithm(replacement);
        engine.runCycleNow();

        assertThat(listed(engine), contains(ID));
        assertThat(old.evaluations.get(), is(0));
        assertThat(replacement.evaluations.get(), is(1));
    }

    @Test
    public void theLateUnbindOfTheOldObjectLeavesTheReplacement() {
        EnergyEngine engine = engine();
        engine.addAlgorithm(old);
        engine.addAlgorithm(replacement);

        engine.removeAlgorithm(old);
        engine.runCycleNow();

        assertThat(engine.algorithms(), contains(replacement));
        assertThat(replacement.evaluations.get(), is(1));

        engine.removeAlgorithm(replacement);
        assertThat(engine.algorithms(), is(empty()));
    }

    @Test
    public void theOldObjectUnboundFirstThenTheReplacementBoundEndsWithTheReplacement() {
        EnergyEngine engine = engine();
        engine.addAlgorithm(old);

        engine.removeAlgorithm(old);
        engine.addAlgorithm(replacement);
        engine.runCycleNow();

        assertThat(engine.algorithms(), contains(replacement));
        assertThat(replacement.evaluations.get(), is(1));
    }

    @Test
    public void aRefreshThatBindsTheOldObjectTwiceAndThenReplacesItLeavesOneEntry() {
        EnergyEngine engine = engine();

        engine.addAlgorithm(old);
        engine.addAlgorithm(old);
        engine.addAlgorithm(replacement);
        engine.removeAlgorithm(old);
        engine.runCycleNow();

        assertThat(engine.algorithms(), contains(replacement));
        assertThat(old.evaluations.get(), is(0));
        assertThat(replacement.evaluations.get(), is(1));
    }

    @Test
    public void thePlanAsksOneContributorPerId() {
        EnergyPlanServiceImpl plans = new EnergyPlanServiceImpl(new MutableClock(T0));

        plans.addAlgorithm(old);
        plans.addAlgorithm(old);
        plans.addAlgorithm(replacement);
        plans.plan(T0, Duration.ofHours(1));

        assertThat(old.contributions.get(), is(0));
        assertThat(replacement.contributions.get(), is(1));

        plans.removeAlgorithm(old);
        plans.plan(T0, Duration.ofHours(1));
        assertThat(replacement.contributions.get(), is(2));

        plans.removeAlgorithm(replacement);
        plans.plan(T0, Duration.ofHours(1));
        assertThat(replacement.contributions.get(), is(2));
    }
}
