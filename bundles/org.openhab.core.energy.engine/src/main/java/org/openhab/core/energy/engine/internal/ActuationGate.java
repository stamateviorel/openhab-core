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
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;

/**
 * The two operator controls, which are independent. Shadow mode decides whether a decision may be
 * written: it is layered - global, per algorithm, per participant - and a fresh install starts in it.
 * The master stop decides whether the engine runs at all and starts released; a stop engaged while a
 * cycle is in flight is still honored per decision.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ActuationGate {

    private final AtomicReference<State> state;

    /** Creates the gate. */
    public ActuationGate(boolean shadow, boolean stopped, Set<String> shadowedAlgorithms,
            Set<String> shadowedParticipants) {
        state = new AtomicReference<>(
                new State(shadow, stopped, Set.copyOf(shadowedAlgorithms), Set.copyOf(shadowedParticipants)));
    }

    /**
     * Installs a configuration on the gate the engine is already using, rather than handing the
     * engine a second gate.
     */
    public void configure(boolean isShadow, boolean isStopped, Set<String> algorithms, Set<String> participants) {
        state.set(new State(isShadow, isStopped, Set.copyOf(algorithms), Set.copyOf(participants)));
    }

    /** Tells whether the master stop is engaged. */
    public boolean isStopped() {
        return state.get().stopped();
    }

    /** Engages or releases the master stop. */
    public void setStopped(boolean halted) {
        state.updateAndGet(
                now -> new State(now.shadow(), halted, now.shadowedAlgorithms(), now.shadowedParticipants()));
    }

    /** Tells whether global shadow mode is on. */
    public boolean isShadow() {
        return state.get().shadow();
    }

    /**
     * Returns the participants whose commands are only logged while those of the others are sent, none while global
     * shadow mode holds everything back.
     */
    public Set<String> shadowedAlone() {
        State now = state.get();
        return now.shadow() ? Set.of() : now.shadowedParticipants();
    }

    /** Turns global shadow mode on or off. */
    public void setShadow(boolean shadowed) {
        state.updateAndGet(
                now -> new State(shadowed, now.stopped(), now.shadowedAlgorithms(), now.shadowedParticipants()));
    }

    /**
     * Tells whether the gate would let a decision through if the master stop were not engaged: the neutral command
     * a steered battery gets when the engine stops is only sent where the engine was writing to it before.
     *
     * @param decision the decision to test
     * @return {@code true} unless shadow mode or a per-algorithm or per-participant shadow applies
     */
    public boolean allowsWriteIgnoringStop(Decision decision) {
        return state.get().allowsIgnoringStop(decision);
    }

    /** Tells whether this decision may reach the actuation sink. */
    public boolean allowsWrite(Decision decision) {
        State now = state.get();
        return !now.stopped() && now.allowsIgnoringStop(decision);
    }

    /**
     * Tells whether another gate would hold back some decision this one lets through, the master stop aside.
     *
     * @param next the gate to compare with
     * @return {@code true} if the other gate shadows something this one does not
     */
    boolean holdsBackMore(ActuationGate next) {
        State now = state.get();
        State then = next.state.get();
        return !now.shadow() && (then.shadow() || !now.shadowedAlgorithms().containsAll(then.shadowedAlgorithms())
                || !now.shadowedParticipants().containsAll(then.shadowedParticipants()));
    }

    /**
     * Tells whether a decision is held back only because of the algorithm that made it, so that the same decision
     * made by another algorithm would go through.
     *
     * @param decision the decision to test
     * @param other the id of the other algorithm
     * @return {@code true} if the decision's own algorithm is shadowed and the other algorithm and the participant are
     *         not
     */
    boolean shadowsOnlyItsAlgorithm(Decision decision, String other) {
        State now = state.get();
        return !now.shadow() && now.shadowedAlgorithms().contains(decision.algorithmId())
                && !now.shadowedAlgorithms().contains(other)
                && !now.shadowedParticipants().contains(decision.participantId());
    }

    /** The whole gate at one moment, so a test of a decision never mixes two configurations. */
    private record State(boolean shadow, boolean stopped, Set<String> shadowedAlgorithms,
            Set<String> shadowedParticipants) {

        boolean allowsIgnoringStop(Decision decision) {
            return !shadow && !shadowedAlgorithms.contains(decision.algorithmId())
                    && !shadowedParticipants.contains(decision.participantId());
        }
    }
}
