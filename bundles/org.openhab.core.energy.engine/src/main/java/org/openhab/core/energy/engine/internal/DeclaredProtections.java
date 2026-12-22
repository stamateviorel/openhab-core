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

import java.time.Duration;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.common.Durations;
import org.openhab.core.energy.engine.internal.support.EngineProhibitions;

/**
 * The four declared Simple-consumer protections - {@code maxOn}, {@code minOn}, {@code maxOff} and
 * {@code minOff} - written out once as the question "what does this participant's own declaration
 * require of it right now". The protection algorithm and the check of a contributed protection claim
 * both ask it and must agree.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class DeclaredProtections {

    private DeclaredProtections() {
    }

    /**
     * A declared protection that is due, and what it requires be done.
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Due(ControlAction action, String reason) {
    }

    /** Returns the declared protection that is due for a consumer in a given state, if one is. */
    static Optional<Due> due(SimpleProfile profile, boolean running, Duration elapsed) {
        if (running) {
            Duration maxOn = profile.maxOn();
            if (maxOn != null && elapsed.compareTo(maxOn) >= 0) {
                return Optional.of(new Due(ControlAction.off(), "it has run for " + Durations.describe(elapsed)
                        + ", reaching its declared maxOn of " + Durations.describe(maxOn)));
            }
            Duration minOn = profile.minOn();
            if (minOn != null && elapsed.compareTo(minOn) < 0) {
                return Optional.of(new Due(ControlAction.on(), "it has run for only " + Durations.describe(elapsed)
                        + " of its declared minOn of " + Durations.describe(minOn)));
            }
            return Optional.empty();
        }
        Duration maxOff = profile.maxOff();
        if (maxOff != null && elapsed.compareTo(maxOff) >= 0) {
            return Optional.of(new Due(ControlAction.on(), "it has been off for " + Durations.describe(elapsed)
                    + ", reaching its declared maxOff of " + Durations.describe(maxOff)));
        }
        Duration minOff = profile.minOff();
        if (minOff != null && elapsed.compareTo(minOff) < 0) {
            return Optional.of(new Due(ControlAction.off(), "it has been off for only " + Durations.describe(elapsed)
                    + " of its declared minOff of " + Durations.describe(minOff)));
        }
        return Optional.empty();
    }

    /**
     * Tests a contributed decision's claim to the device-protection rung against what the engine
     * can see for itself.
     */
    static String corroborate(Decision proposal, EnergyContext context) {
        if (proposal.kind() != DecisionKind.DEVICE_PROTECTION) {
            return "the " + proposal.kind()
                    + " rung is the engine's own and carries no participant declaration to corroborate a claim "
                    + "against - a site's electrical limits are the engine's inputs, not a device's declaration";
        }
        Optional<ParticipantState> maybeState = context.participant(proposal.participantId());
        if (maybeState.isEmpty()) {
            return "'" + proposal.participantId() + "' is not a participant of this cycle";
        }
        ParticipantState state = maybeState.get();
        if (EngineProhibitions.isHandsOff(state)) {
            return "its owner marked it hands-off, so the engine enforces no protection on it either";
        }
        Optional<SimpleProfile> maybeProfile = state.consumer().map(EnergyConsumer::profile)
                .filter(SimpleProfile.class::isInstance).map(SimpleProfile.class::cast);
        if (maybeProfile.isEmpty()) {
            return "it does not declare a Simple profile, which is the only class that carries protection parameters";
        }
        SimpleProfile profile = maybeProfile.get();
        if (!profile.declaresProtections()) {
            return "its effective declaration carries no protection parameters at all";
        }
        if (state.protectionHistoryUnknown()) {
            return "its state history cannot be read, and an absence of evidence does not stand in for evidence";
        }
        Optional<Duration> elapsed = state.protectionElapsed(context.timestamp());
        if (elapsed.isEmpty()) {
            return "how long it has been in its current state is unknown";
        }
        Optional<Due> due = due(profile, state.isReportedOn(), elapsed.get());
        if (due.isEmpty()) {
            return "none of its declared protections is due at this cycle";
        }
        ControlAction required = due.get().action();
        if (!required.equals(proposal.action())) {
            return "the protection that is due requires " + required.describe() + " (" + due.get().reason()
                    + "), which is not " + proposal.action().describe();
        }
        return "";
    }
}
