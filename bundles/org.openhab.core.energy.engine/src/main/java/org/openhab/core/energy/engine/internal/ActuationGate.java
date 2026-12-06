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

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;

/**
 * The two operator controls, which are independent. Shadow mode decides whether a decision may be
 * written: it is layered - global, per algorithm, per participant - and a fresh install starts in it.
 * The master stop decides whether the engine runs at all and starts released; a stop engaged while a
 * cycle is in flight is still honoured per decision.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ActuationGate {

    private volatile Set<String> shadowedAlgorithms;
    private volatile Set<String> shadowedParticipants;

    private volatile boolean shadow;
    private volatile boolean stopped;

    /** Creates the gate. */
    public ActuationGate(boolean shadow, boolean stopped, Set<String> shadowedAlgorithms,
            Set<String> shadowedParticipants) {
        this.shadow = shadow;
        this.stopped = stopped;
        this.shadowedAlgorithms = Set.copyOf(shadowedAlgorithms);
        this.shadowedParticipants = Set.copyOf(shadowedParticipants);
    }

    /**
     * Installs a configuration on the gate the engine is already using, rather than handing the
     * engine a second gate.
     */
    public void configure(boolean isShadow, boolean isStopped, Set<String> algorithms, Set<String> participants) {
        shadowedAlgorithms = Set.copyOf(algorithms);
        shadowedParticipants = Set.copyOf(participants);
        shadow = isShadow;
        stopped = isStopped;
    }

    /** Tells whether the master stop is engaged. */
    public boolean isStopped() {
        return stopped;
    }

    /** Engages or releases the master stop. */
    public void setStopped(boolean halted) {
        stopped = halted;
    }

    /** Tells whether global shadow mode is on. */
    public boolean isShadow() {
        return shadow;
    }

    /** Turns global shadow mode on or off. */
    public void setShadow(boolean shadowed) {
        shadow = shadowed;
    }

    /**
     * Tells whether the gate would let a decision through if the master stop were not engaged: the neutral command
     * a steered battery gets when the engine stops is only sent where the engine was writing to it before.
     *
     * @param decision the decision to test
     * @return {@code true} unless shadow mode or a per-algorithm or per-participant shadow applies
     */
    public boolean allowsWriteIgnoringStop(Decision decision) {
        return !shadow && !shadowedAlgorithms.contains(decision.algorithmId())
                && !shadowedParticipants.contains(decision.participantId());
    }

    /** Tells whether this decision may reach the actuation sink. */
    public boolean allowsWrite(Decision decision) {
        return !shadow && !stopped && !shadowedAlgorithms.contains(decision.algorithmId())
                && !shadowedParticipants.contains(decision.participantId());
    }
}
