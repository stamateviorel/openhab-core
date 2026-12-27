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
import static org.openhab.core.energy.automation.internal.Fixtures.*;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.DecisionStatus;
import org.openhab.core.energy.engine.internal.DeviceProtectionAlgorithm;
import org.openhab.core.energy.engine.internal.EvaluationPass;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A script algorithm is arbitrated like any other: by priority among optimizers, below the device protections, with
 * a participant it does not know rejected.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ScriptedAlgorithmArbitrationTest {

    private final ExecutorService executor = Fixtures.executor();
    private final EvaluationPass pass = new EvaluationPass();

    @AfterEach
    public void stopWorkers() {
        executor.shutdownNow();
    }

    private ScriptedAlgorithm script(String id, int priority,
            Function<Map<String, @Nullable Object>, @Nullable Object> function) {
        return new ScriptedAlgorithm(id, priority, function, () -> null, each -> ContextViews.of(each, null, null),
                executor, Duration.ofSeconds(2), new RateLimitedWarnings(Clock.systemUTC()));
    }

    private static EnergyAlgorithm optimizer(String participant, ControlAction action, int priority) {
        return new EnergyAlgorithm() {
            @Override
            public List<Decision> evaluate(EnergyContext context) {
                return List.of(Decision.of(participant, action, "optimizer", priority));
            }

            @Override
            public String getId() {
                return "optimizer";
            }

            @Override
            public int getPriority() {
                return priority;
            }
        };
    }

    @Test
    public void aStrongerScriptAlgorithmWinsAndTheOptimizerIsSuperseded() {
        ScriptedAlgorithm sauna = script("sauna", 50,
                view -> List.of(Map.of("participant", "boiler", "action", "OFF", "reason", "sauna is running")));

        EvaluationPass.Result result = pass.run(context(),
                List.of(sauna, optimizer("boiler", ControlAction.on(), 100)));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).algorithmId(), is("sauna"));
        assertThat(result.winners().get(0).action(), is(ControlAction.off()));
        assertThat(result.discarded(), hasSize(1));
        assertThat(result.discarded().get(0).status(), is(DecisionStatus.SUPERSEDED));
    }

    @Test
    public void aWeakerScriptAlgorithmLosesToTheEnginesOwn() {
        ScriptedAlgorithm sauna = script("sauna", 150,
                view -> List.of(Map.of("participant", "boiler", "action", "OFF")));

        EvaluationPass.Result result = pass.run(context(),
                List.of(sauna, optimizer("boiler", ControlAction.on(), 100)));

        assertThat(result.winners().get(0).algorithmId(), is("optimizer"));
    }

    @Test
    public void aDeviceProtectionOutranksAScriptAlgorithmWhateverItsPriority() {
        EnergyConsumer compressor = EnergyConsumer.of("compressor", "compressor",
                new SimpleProfile(new QuantityType<>(200, Units.WATT), null, null, null, Duration.ofMinutes(10), null,
                        LevelGate.always()),
                1);
        EnergyContext context = context(ParticipantState.of(compressor).withReportedState("OFF")
                .withLastChangedAt(T0.minus(Duration.ofMinutes(4))));
        ScriptedAlgorithm script = script("greedy", -1000,
                view -> List.of(Map.of("participant", "compressor", "action", "ON")));

        EvaluationPass.Result result = pass.run(context, List.of(script, new DeviceProtectionAlgorithm()));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).kind(), is(DecisionKind.DEVICE_PROTECTION));
        assertThat(result.winners().get(0).action(), is(ControlAction.off()));
    }

    @Test
    public void aParticipantTheCycleDoesNotKnowIsRejectedNotTrusted() {
        ScriptedAlgorithm script = script("typo", 50, view -> List.of(Map.of("participant", "kar", "action", "ON")));

        EvaluationPass.Result result = pass.run(context(), List.of(script));

        assertThat(result.winners(), is(empty()));
        assertThat(result.discarded(), hasSize(1));
        assertThat(result.discarded().get(0).status(), is(DecisionStatus.REJECTED));
    }

    @Test
    public void aScriptAlgorithmThatFailsLeavesTheOthersAlone() {
        ScriptedAlgorithm broken = script("broken", 10, view -> {
            throw new IllegalStateException("script error");
        });

        EvaluationPass.Result result = pass.run(context(),
                List.of(broken, optimizer("boiler", ControlAction.on(), 100)));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).algorithmId(), is("optimizer"));
    }
}
