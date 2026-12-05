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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;

/**
 * Where a decision meets the engine-owned prohibitions. Every decision passes here, whichever
 * algorithm produced it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EngineEnforcedParticipantGuard {

    /** The id of this guard, used in log lines. */
    public static final String ID = "engine-enforced";

    /** Returns the id of this guard. */
    public String getId() {
        return ID;
    }

    /** Tests a decision against the addressed participant's own declaration. */
    public Optional<String> veto(Decision decision, EnergyContext context) {
        ParticipantState state = context.participants().get(decision.participantId());
        if (state == null || state.consumer().isEmpty()) {
            return Optional.empty();
        }
        if (EngineProhibitions.isHandsOff(state)) {
            return Optional.of("the participant is marked hands-off and is to be left alone");
        }
        if (belowTheGateRung(decision) && wouldRun(decision.action())) {
            Optional<String> gate = EngineProhibitions.levelGateClosed(state, context.level());
            if (gate.isPresent()) {
                return gate;
            }
        }
        if (!state.ready() && isStart(decision.action(), state)) {
            return Optional.of("the readiness interlock of the participant is open");
        }
        return Optional.empty();
    }

    /** Tells whether this action would start a participant that is not running. */
    private boolean isStart(ControlAction action, ParticipantState state) {
        if (state.isReportedOn()) {
            return false;
        }
        return switch (action) {
            case ControlAction.Switch onOff -> onOff.on();
            case ControlAction.Hold hold -> false;
            case ControlAction.Stop stop -> false;
            default -> true;
        };
    }

    /**
     * Tells whether this action would run the participant - the only thing a closed level gate
     * forbids.
     */
    private boolean wouldRun(ControlAction action) {
        return switch (action) {
            case ControlAction.Switch onOff -> onOff.on();
            case ControlAction.Hold hold -> false;
            case ControlAction.Stop stop -> false;
            default -> true;
        };
    }

    /** Tells whether the ladder lets the level gate outrank this decision. */
    private boolean belowTheGateRung(Decision decision) {
        return ConstraintLadder.rank(decision.kind()) >= ConstraintLadder.rank(DecisionKind.LEVEL_GATE);
    }
}
