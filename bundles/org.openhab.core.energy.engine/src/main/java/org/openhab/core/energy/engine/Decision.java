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
package org.openhab.core.energy.engine;

import java.util.Comparator;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;

/**
 * A single proposal from an algorithm: do this to that participant, this cycle. It is a proposal, not an order: the
 * engine's guardrails apply to it before anything reaches a device.
 * <p>
 * A numerically lower priority is the stronger decision, as for {@link EnergyConsumer#priority()}. Equal priorities are
 * broken by participant id ascending.
 *
 * @param participantId the id of the participant this decision addresses
 * @param action what to do
 * @param algorithmId the id of the proposing algorithm, carried so a log line and a conflict tie-break can name it
 * @param priority the strength of the proposal, lower is stronger
 * @param kind why the decision was proposed, ranked by the engine's one fixed constraint ladder
 * @param reason a free-text explanation for the "would have done" log line, may be empty
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record Decision(String participantId, ControlAction action, String algorithmId, int priority, DecisionKind kind,
        String reason) {

    /**
     * A total order over decisions that ignores their {@link DecisionKind}: better priority first, then participant
     * id, then algorithm id, then the rendered action. Sorting with it makes a cycle's outcome independent of
     * registration and iteration order.
     */
    public static final Comparator<Decision> PRIORITY_ORDER = Comparator.comparingInt(Decision::priority)
            .thenComparing(Decision::participantId).thenComparing(Decision::algorithmId)
            .thenComparing(decision -> decision.action().describe());

    /**
     * Validates the decision.
     *
     * @throws IllegalArgumentException if the participant or algorithm id is blank
     */
    public Decision {
        participantId = ModelChecks.requireText(participantId, "participantId");
        algorithmId = ModelChecks.requireText(algorithmId, "algorithmId");
    }

    /**
     * Creates an optimization decision without an explanation.
     *
     * @param participantId the participant to steer
     * @param action what to do
     * @param algorithmId the proposing algorithm
     * @param priority the strength of the proposal, lower is stronger
     * @return the decision
     */
    public static Decision of(String participantId, ControlAction action, String algorithmId, int priority) {
        return new Decision(participantId, action, algorithmId, priority, DecisionKind.OPTIMIZATION, "");
    }

    /**
     * Creates an optimization decision with an explanation.
     *
     * @param participantId the participant to steer
     * @param action what to do
     * @param algorithmId the proposing algorithm
     * @param priority the strength of the proposal, lower is stronger
     * @param reason why, for the log line
     * @return the decision
     */
    public static Decision of(String participantId, ControlAction action, String algorithmId, int priority,
            String reason) {
        return new Decision(participantId, action, algorithmId, priority, DecisionKind.OPTIMIZATION, reason);
    }

    /**
     * Returns a copy of this decision with a different kind.
     *
     * @param newKind the kind to carry
     * @return the copy
     */
    public Decision withKind(DecisionKind newKind) {
        return new Decision(participantId, action, algorithmId, priority, newKind, reason);
    }

    /**
     * Returns a copy of this decision with a different action.
     *
     * @param newAction the action to carry
     * @return the copy
     */
    public Decision withAction(ControlAction newAction) {
        return new Decision(participantId, newAction, algorithmId, priority, kind, reason);
    }

    /**
     * Returns a copy of this decision with a different explanation.
     *
     * @param newReason the explanation to carry
     * @return the copy
     */
    public Decision withReason(String newReason) {
        return new Decision(participantId, action, algorithmId, priority, kind, newReason);
    }

    /**
     * Renders the decision for a log line.
     *
     * @return a compact one-line rendering
     */
    public String describe() {
        return participantId + " " + action.describe() + " [" + algorithmId + ", priority " + priority + ", " + kind
                + (reason.isEmpty() ? "" : ", " + reason) + "]";
    }
}
