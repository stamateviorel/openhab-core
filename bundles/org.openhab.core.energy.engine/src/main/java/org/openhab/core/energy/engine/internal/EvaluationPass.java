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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.function.Predicate;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs every algorithm against the one snapshot of a cycle and resolves the conflicts between what
 * they propose. The result does not depend on registration order or on hash iteration order:
 * algorithms run in (priority, id) order, proposals are grouped per participant, and each group is
 * sorted by {@link ConstraintLadder#STRENGTH_ORDER}, a total order that no configuration or
 * contribution can change. The strongest proposal wins and the rest are superseded.
 *
 * <p>
 * An algorithm that throws loses its proposals for that cycle only; the others are still evaluated.
 * A proposal naming a participant the cycle does not know is rejected with a reason, and so is a
 * setpoint its participant cannot take; a setpoint outside the declared range is clamped to it (see
 * {@link SetpointCheck}).
 *
 * <p>
 * A contributed algorithm cannot claim a rung above the level gate by labeling its decision. The
 * claim is honored only when the participant's own declaration corroborates it (see {@link
 * DeclaredProtections#corroborate}); otherwise the decision is demoted to the level gate and carries
 * the reason in {@link Decision#reason()}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EvaluationPass {

    private final Logger logger = LoggerFactory.getLogger(EvaluationPass.class);

    /**
     * Returns the deterministic evaluation order of a set of algorithms: better priority first,
     * ties on the id.
     */
    public static List<EnergyAlgorithm> ordered(List<EnergyAlgorithm> algorithms) {
        return algorithms.stream()
                .sorted(Comparator.comparingInt(EnergyAlgorithm::getPriority).thenComparing(EnergyAlgorithm::getId))
                .toList();
    }

    /** Evaluates all algorithms against one snapshot and resolves the conflicts. */
    public Result run(EnergyContext context, List<EnergyAlgorithm> algorithms) {
        return run(context, algorithms, new SetpointCheck());
    }

    /**
     * Evaluates all algorithms against one snapshot and resolves the conflicts. Every setpoint is first held against
     * what its participant declares, so that one that is refused supersedes nothing.
     */
    Result run(EnergyContext context, List<EnergyAlgorithm> algorithms, SetpointCheck setpoints) {
        return run(context, algorithms, setpoints, decision -> true);
    }

    /**
     * Evaluates all algorithms and resolves the conflicts, given which decisions would be sent if they won: the
     * answer to an overload takes a lower action only from one of those.
     */
    Result run(EnergyContext context, List<EnergyAlgorithm> algorithms, SetpointCheck setpoints,
            Predicate<Decision> sent) {
        List<DecisionOutcome> discarded = new ArrayList<>();
        Map<String, List<Decision>> byParticipant = new TreeMap<>();

        for (EnergyAlgorithm algorithm : ordered(algorithms)) {
            List<Decision> proposals;
            try {
                // the copy also rejects a null list or null elements from a loosely typed script
                // implementation
                proposals = List.copyOf(algorithm.evaluate(context));
            } catch (RuntimeException e) {
                // the trace goes to debug: a permanently broken algorithm would otherwise write one
                // per cycle
                logger.warn("Algorithm '{}' failed and is skipped for this cycle: {}", algorithm.getId(),
                        e.getMessage());
                logger.debug("Algorithm '{}' threw", algorithm.getId(), e);
                continue;
            }
            for (Decision claimed : proposals) {
                Decision proposal = admissibleKind(algorithm, claimed, context);
                ParticipantState state = context.participants().get(proposal.participantId());
                if (state == null) {
                    logger.debug("Algorithm '{}' addressed '{}', which is not a participant of this cycle",
                            algorithm.getId(), proposal.participantId());
                    discarded.add(DecisionOutcome.of(proposal, DecisionStatus.REJECTED,
                            "participant '" + proposal.participantId() + "' is not part of this cycle"));
                    continue;
                }
                SetpointCheck.Outcome checked = setpoints.check(proposal, state);
                String refusal = checked.refusal();
                if (refusal != null) {
                    logger.debug("Algorithm '{}' proposed {}: {}", algorithm.getId(), proposal.describe(), refusal);
                    discarded.add(DecisionOutcome.of(proposal, DecisionStatus.REJECTED, refusal));
                    continue;
                }
                proposal = checked.decision();
                List<Decision> group = byParticipant.get(proposal.participantId());
                if (group == null) {
                    group = new ArrayList<>();
                    byParticipant.put(proposal.participantId(), group);
                }
                group.add(proposal);
            }
        }

        Comparator<Decision> strength = ConstraintLadder.STRENGTH_ORDER;
        List<Decision> winners = new ArrayList<>();
        for (Map.Entry<String, List<Decision>> entry : byParticipant.entrySet()) {
            List<Decision> group = new ArrayList<>(entry.getValue());
            group.sort(strength);
            Decision winner = theLowerOf(group, context.participants().get(entry.getKey()), sent);
            winners.add(winner);
            for (Decision loser : group.subList(1, group.size())) {
                discarded.add(
                        DecisionOutcome.of(loser, DecisionStatus.SUPERSEDED, "superseded by " + winner.describe()));
                logger.trace("Decision {} superseded by {}", loser.describe(), winner.describe());
            }
        }
        winners.sort(strength);
        return new Result(winners, discarded);
    }

    /**
     * Returns the strongest decision of a group. Where that is the answer to an overload and the strongest decision
     * it outranks that would itself be sent asks for less, the answer carries the lower action: an overload is no
     * reason to draw more than was wanted. An answer that keeps a setpoint as it is stands for the setpoint the
     * participant reports.
     */
    private static Decision theLowerOf(List<Decision> group, @Nullable ParticipantState state,
            Predicate<Decision> sent) {
        Decision winner = group.get(0);
        Decision next = group.stream().skip(1).filter(sent).findFirst().orElse(null);
        if (next == null || winner.kind() != DecisionKind.ELECTRICAL_LIMIT
                || !PhaseOverloadAlgorithm.ID.equals(winner.algorithmId())) {
            return winner;
        }
        OptionalDouble answer = winner.action() instanceof ControlAction.Hold && state != null
                && state.participant() instanceof EnergyConsumer consumer
                && consumer.profile() instanceof ControllableProfile profile
                        ? EngineProhibitions.reportedSetpoint(state, profile)
                        : levelOf(winner.action());
        OptionalDouble wanted = levelOf(next.action());
        if (answer.isEmpty() || wanted.isEmpty() || wanted.getAsDouble() >= answer.getAsDouble()) {
            return winner;
        }
        return winner.withAction(next.action())
                .withReason(winner.reason() + "; " + next.algorithmId() + " asks for less: " + next.reason());
    }

    /** Returns the setpoint an action leaves a consumer on, zero for a stop or a switch-off. */
    private static OptionalDouble levelOf(ControlAction action) {
        return action instanceof ControlAction.Stop || action instanceof ControlAction.Switch onOff && !onOff.on()
                ? OptionalDouble.of(0)
                : EngineUnits.setpointOf(action);
    }

    /** Returns the proposal at the strongest rung its author is allowed to claim. */
    private Decision admissibleKind(EnergyAlgorithm algorithm, Decision proposal, EnergyContext context) {
        if (algorithm instanceof EngineOwnedAlgorithm
                || ConstraintLadder.rank(proposal.kind()) >= ConstraintLadder.rank(DecisionKind.LEVEL_GATE)) {
            return proposal;
        }
        String refusal = DeclaredProtections.corroborate(proposal, context);
        if (refusal.isEmpty()) {
            logger.debug(
                    "Algorithm '{}' claimed {} for '{}' and the participant's own declaration corroborates it, "
                            + "so it is honored at that rung",
                    algorithm.getId(), proposal.kind(), proposal.participantId());
            return proposal;
        }
        String note = "demoted from " + proposal.kind() + " to " + DecisionKind.LEVEL_GATE + " because " + refusal;
        logger.debug("Algorithm '{}' claimed {} for '{}': {}", algorithm.getId(), proposal.kind(),
                proposal.participantId(), note);
        String claimedReason = proposal.reason();
        return proposal.withKind(DecisionKind.LEVEL_GATE)
                .withReason(claimedReason.isBlank() ? note : claimedReason + "; " + note);
    }

    /**
     * What the evaluation pass made of one cycle.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public record Result(List<Decision> winners, List<DecisionOutcome> discarded) {

        /** Takes immutable copies of both lists. */
        public Result {
            winners = List.copyOf(winners);
            discarded = List.copyOf(discarded);
        }
    }
}
