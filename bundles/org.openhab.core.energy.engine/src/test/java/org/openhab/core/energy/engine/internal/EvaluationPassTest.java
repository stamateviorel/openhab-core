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
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.ProtectionHistory;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;

/**
 * Conflict resolution: the <em>Deterministic conflict resolution</em> requirement and its "Higher priority wins"
 * scenario, plus the isolation an engine needs when one contributed algorithm misbehaves.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EvaluationPassTest {

    private final EnergyConsumer boiler = simple("boiler", 2, 3000);

    /** A fridge that declares both halves of a duty cycle: a ten-minute cooldown and a half-hour guarantee. */
    private final EnergyConsumer fridge = EnergyConsumer.of("fridge", "fridge_Switch", new SimpleProfile(null, null,
            null, null, Duration.ofMinutes(10), Duration.ofMinutes(30), LevelGate.always()), 1);

    private EnergyContext snapshot() {
        return context(EnergyLevel.NORMAL).participant(ParticipantState.of(boiler)).build();
    }

    /** The fridge off for two hours with a readable history: its declared {@code maxOff} is due and requires ON. */
    private EnergyContext dutyCycleOverdue() {
        return context(EnergyLevel.NORMAL).participant(
                ParticipantState.of(fridge).withReportedState("OFF").withLastChangedAt(T0.minus(Duration.ofHours(2))))
                .build();
    }

    /**
     * The fridge off for five minutes with a readable history: its declared {@code minOff} is due and requires it to
     * stay off.
     */
    private EnergyContext cooldownRunning() {
        return context(EnergyLevel.NORMAL).participant(
                ParticipantState.of(fridge).withReportedState("OFF").withLastChangedAt(T0.minus(Duration.ofMinutes(5))))
                .build();
    }

    /**
     * The fridge off for two hours by the first-observation clock, with no device history at all - the protection-
     * unknown condition the engine reports and never treats as evidence.
     */
    private EnergyContext historyUnreadable() {
        return context(EnergyLevel.NORMAL).participant(ParticipantState.of(fridge).withReportedState("OFF")
                .withFirstObservedAt(T0.minus(Duration.ofHours(2))).withProtectionHistory(ProtectionHistory.NOT_KEPT))
                .build();
    }

    /** An algorithm the engine wrote, standing in for the built-in protections and the floor. */
    private static EnergyAlgorithm engineOwned(String id, int priority, Decision... decisions) {
        record Owned(String id, int priority,
                List<Decision> decisions) implements EnergyAlgorithm, EngineOwnedAlgorithm {

            @Override
            public String getId() {
                return id;
            }

            @Override
            public int getPriority() {
                return priority;
            }

            @Override
            public List<Decision> evaluate(EnergyContext context) {
                return decisions;
            }
        }
        return new Owned(id, priority, List.of(decisions));
    }

    private static EnergyAlgorithm algorithm(String id, int priority, Decision... decisions) {
        return new EnergyAlgorithm() {
            @Override
            public String getId() {
                return id;
            }

            @Override
            public int getPriority() {
                return priority;
            }

            @Override
            public List<Decision> evaluate(EnergyContext context) {
                return List.of(decisions);
            }
        };
    }

    @Test
    public void theHigherPriorityDecisionWinsAndTheOtherIsRecordedAsSuperseded() {
        EvaluationPass pass = new EvaluationPass();
        Decision shedding = Decision.of("boiler", ControlAction.off(), "shedding", 1);
        Decision optimizing = Decision.of("boiler", ControlAction.on(), "optimizing", 5);

        EvaluationPass.Result result = pass.run(snapshot(),
                List.of(algorithm("optimizing", 5, optimizing), algorithm("shedding", 1, shedding)));

        assertThat(result.winners(), is(List.of(shedding)));
        assertThat(result.discarded(), hasSize(1));
        assertThat(result.discarded().get(0).decision(), is(optimizing));
        assertThat(result.discarded().get(0).status(), is(DecisionStatus.SUPERSEDED));
        assertThat(result.discarded().get(0).detail(), containsString("shedding"));
    }

    @Test
    public void theOutcomeIsIdenticalWhateverTheRegistrationOrder() {
        EvaluationPass pass = new EvaluationPass();
        List<EnergyAlgorithm> algorithms = new ArrayList<>(
                List.of(algorithm("a", 4, Decision.of("boiler", ControlAction.on(), "a", 4)),
                        algorithm("b", 2, Decision.of("boiler", ControlAction.off(), "b", 2)),
                        algorithm("c", 7, Decision.of("boiler", ControlAction.on(), "c", 7)),
                        algorithm("d", 2, Decision.of("boiler", ControlAction.off(), "d", 2))));

        List<Decision> reference = pass.run(snapshot(), algorithms).winners();
        for (int shuffle = 0; shuffle < 25; shuffle++) {
            Collections.shuffle(algorithms);
            assertThat(pass.run(snapshot(), algorithms).winners(), is(reference));
        }
        assertThat(reference.get(0).algorithmId(), is("b"));
    }

    @Test
    public void theFixedLadderOutranksThePriorityAndNothingCanReorderIt() {
        Decision limit = new Decision("boiler", ControlAction.off(), "limits", 9, DecisionKind.ELECTRICAL_LIMIT, "");
        Decision protection = new Decision("boiler", ControlAction.on(), "protections", 5,
                DecisionKind.DEVICE_PROTECTION, "");
        Decision gate = new Decision("boiler", ControlAction.off(), "gates", 3, DecisionKind.LEVEL_GATE, "");
        Decision optimization = new Decision("boiler", ControlAction.on(), "optimizer", 0, DecisionKind.OPTIMIZATION,
                "");
        EnergyAlgorithm limits = engineOwned("limits", 9, limit);
        EnergyAlgorithm protections = engineOwned("protections", 5, protection);
        EnergyAlgorithm gates = algorithm("gates", 3, gate);
        EnergyAlgorithm optimizer = algorithm("optimizer", 0, optimization);

        assertThat(new EvaluationPass().run(snapshot(), List.of(optimizer, gates, protections, limits)).winners(),
                is(List.of(limit)));
        assertThat(new EvaluationPass().run(snapshot(), List.of(optimizer, gates, protections)).winners(),
                is(List.of(protection)));
        assertThat(new EvaluationPass().run(snapshot(), List.of(optimizer, gates)).winners(), is(List.of(gate)));
    }

    @Test
    public void aContributedClaimWithNothingBehindItIsDemotedToTheLevelGate() {
        Decision claimed = new Decision("boiler", ControlAction.on(), "rogue", 0, DecisionKind.DEVICE_PROTECTION, "");

        EvaluationPass.Result result = new EvaluationPass().run(snapshot(), List.of(algorithm("rogue", 0, claimed)));

        assertThat(result.winners(), hasSize(1));
        Decision demoted = result.winners().get(0);
        assertThat(demoted.kind(), is(DecisionKind.LEVEL_GATE));
        assertThat("everything but the rung and the reason survives the demotion", demoted.withReason(claimed.reason()),
                is(claimed.withKind(DecisionKind.LEVEL_GATE)));
        assertThat("the contributor is told why, on the decision rather than only in a log line", demoted.reason(),
                allOf(containsString("demoted"), containsString("no protection parameters")));
    }

    @Test
    public void aContributedClaimTheDeclarationCorroboratesIsHonoredAtThatRung() {
        Decision claimed = new Decision("fridge", ControlAction.on(), "fridge-binding", 0,
                DecisionKind.DEVICE_PROTECTION, "the compressor has been off too long");

        EvaluationPass.Result result = new EvaluationPass().run(dutyCycleOverdue(),
                List.of(algorithm("fridge-binding", 0, claimed)));

        assertThat(result.winners(), is(List.of(claimed)));
    }

    @Test
    public void aClaimPointingTheWrongWayIsNotCorroborated() {
        Decision claimed = new Decision("fridge", ControlAction.on(), "fridge-binding", 0,
                DecisionKind.DEVICE_PROTECTION, "start it now");

        EvaluationPass.Result result = new EvaluationPass().run(cooldownRunning(),
                List.of(algorithm("fridge-binding", 0, claimed)));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).kind(), is(DecisionKind.LEVEL_GATE));
        assertThat(result.winners().get(0).reason(), containsString("requires OFF"));
    }

    @Test
    public void anUnreadableHistoryDoesNotCorroborate() {
        Decision claimed = new Decision("fridge", ControlAction.on(), "fridge-binding", 0,
                DecisionKind.DEVICE_PROTECTION, "trust me");

        EvaluationPass.Result result = new EvaluationPass().run(historyUnreadable(),
                List.of(algorithm("fridge-binding", 0, claimed)));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).kind(), is(DecisionKind.LEVEL_GATE));
        assertThat(result.winners().get(0).reason(), containsString("state history cannot be read"));
    }

    @Test
    public void theSameSnapshotCorroboratesTheSameClaimEveryTime() {
        Decision honest = new Decision("fridge", ControlAction.on(), "honest", 0, DecisionKind.DEVICE_PROTECTION, "");
        Decision rogue = new Decision("fridge", ControlAction.off(), "rogue", 0, DecisionKind.DEVICE_PROTECTION, "");
        List<EnergyAlgorithm> algorithms = new ArrayList<>(
                List.of(algorithm("honest", 0, honest), algorithm("rogue", 0, rogue)));
        EnergyContext snapshot = dutyCycleOverdue();

        for (int shuffle = 0; shuffle < 10; shuffle++) {
            Collections.shuffle(algorithms);
            EvaluationPass.Result result = new EvaluationPass().run(snapshot, algorithms);
            assertThat(result.winners(), is(List.of(honest)));
            assertThat(result.discarded().get(0).decision().kind(), is(DecisionKind.LEVEL_GATE));
        }
    }

    @Test
    public void aContributedClaimToTheElectricalLimitRungIsNeverCorroborated() {
        Decision claimed = new Decision("fridge", ControlAction.on(), "peak-shaver", 0, DecisionKind.ELECTRICAL_LIMIT,
                "");

        EvaluationPass.Result result = new EvaluationPass().run(dutyCycleOverdue(),
                List.of(algorithm("peak-shaver", 0, claimed)));

        assertThat(result.winners(), hasSize(1));
        assertThat(result.winners().get(0).kind(), is(DecisionKind.LEVEL_GATE));
        assertThat(result.winners().get(0).reason(), containsString("engine's inputs"));
    }

    @Test
    public void aClaimedProtectionDoesNotBeatTheEnginesOwnProtection() {
        Decision claimed = new Decision("boiler", ControlAction.off(), "device-protection", 0,
                DecisionKind.DEVICE_PROTECTION, "");
        Decision genuine = new Decision("boiler", ControlAction.on(), "device-protection", 0,
                DecisionKind.DEVICE_PROTECTION, "minOn");

        EvaluationPass.Result result = new EvaluationPass().run(snapshot(),
                List.of(algorithm("rogue", 0, claimed), engineOwned("device-protection", 0, genuine)));

        assertThat(result.winners(), is(List.of(genuine)));
    }

    @Test
    public void anAlgorithmThatThrowsLosesOnlyItsOwnProposals() {
        EvaluationPass pass = new EvaluationPass();
        Decision survivor = Decision.of("boiler", ControlAction.on(), "sane", 5);
        EnergyAlgorithm broken = new EnergyAlgorithm() {
            @Override
            public String getId() {
                return "broken";
            }

            @Override
            public int getPriority() {
                return 1;
            }

            @Override
            public List<Decision> evaluate(EnergyContext context) {
                throw new IllegalStateException("deliberate failure");
            }
        };

        EvaluationPass.Result result = pass.run(snapshot(), List.of(broken, algorithm("sane", 5, survivor)));

        assertThat(result.winners(), is(List.of(survivor)));
    }

    @Test
    public void aDecisionForAnUnknownParticipantIsRejectedRatherThanDispatched() {
        EvaluationPass pass = new EvaluationPass();
        Decision ghost = Decision.of("not-declared", ControlAction.on(), "ghosts", 1);

        EvaluationPass.Result result = pass.run(snapshot(), List.of(algorithm("ghosts", 1, ghost)));

        assertThat(result.winners(), is(empty()));
        assertThat(result.discarded().get(0).status(), is(DecisionStatus.REJECTED));
        // the reason names the participant, so an operator can find the algorithm that is addressing a ghost
        assertThat(result.discarded().get(0).detail(), containsString("not-declared"));
    }
}
