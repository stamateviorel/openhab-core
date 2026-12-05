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

import java.time.Instant;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * Keeps the engine from re-sending a command while the previous one is still unacknowledged.
 * {@link EngineAcknowledgementTracker} polices repeats centrally by comparing the participant's
 * reported state against the last command; {@link AdapterAcknowledgementTracker} steps aside and
 * leaves it to the actuation adapter behind the sink.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface AcknowledgementTracker {

    /** Returns the stable id of this tracker, used in log lines. */
    String getId();

    /**
     * Reconciles outstanding commands against the fresh snapshot: a command whose value the
     * participant now reports counts as acknowledged, and a command older than the acknowledgement
     * window is given up on.
     */
    void observe(EnergyContext context);

    /**
     * Tells whether this decision must be held back because an earlier command has not been
     * acknowledged.
     */
    boolean isSuppressed(Decision decision, EnergyContext context);

    /** Records that a decision was dispatched, opening its acknowledgement window. */
    void recordDispatch(Decision decision, Instant at);

    /** Returns the participants with an outstanding, unacknowledged command. */
    Set<String> pendingParticipants();

    /**
     * Returns the command outstanding for a participant, or {@code null} when none is or this tracker does not tell.
     */
    default @Nullable ControlAction outstanding(String participantId) {
        return null;
    }

    /**
     * Forgets every outstanding command - used when the master stop is engaged, so that releasing
     * it starts from a clean slate rather than from commands nobody is waiting for any more.
     */
    void reset();

    /** Takes over the outstanding commands of the tracker this one replaces. */
    default void adopt(AcknowledgementTracker previous) {
    }
}
