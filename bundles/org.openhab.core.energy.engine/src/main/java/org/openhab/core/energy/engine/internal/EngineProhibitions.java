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
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.common.Durations;
import org.openhab.core.library.unit.Units;

/**
 * The engine-owned prohibitions, in the two shapes the electrical-limit rung and the safe state
 * need them: which participants they may not steer, and which ones a declared device protection is
 * currently holding. The list of prohibitions is closed and engine-owned - the hands-off flag, the
 * user-declared level gate, the readiness interlock, device protections, and which readings count
 * as safety inputs.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class EngineProhibitions {

    private EngineProhibitions() {
    }

    /** Tells whether this participant is a consumer its owner marked hands-off. */
    static boolean isHandsOff(ParticipantState state) {
        return state.consumer().filter(EnergyConsumer::handsOff).isPresent();
    }

    /**
     * Returns the reason the user-declared level gate currently forbids running this consumer, if
     * it does.
     */
    static Optional<String> levelGateClosed(ParticipantState state, EnergyLevel level) {
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty()) {
            return Optional.empty();
        }
        Optional<LevelGate> gate = consumer.get().levelGate();
        if (gate.isEmpty() || gate.get().permits(level)) {
            return Optional.empty();
        }
        return Optional.of("the site level " + level + " is below the declared gate of " + gate.get().minimumLevel()
                + " and the gate is enforced for every algorithm");
    }

    /** Tells whether this participant is a Batch program that has already started. */
    static boolean isRunningBatch(ParticipantState state) {
        return state.consumer().filter(consumer -> consumer.profile() instanceof BatchProfile).isPresent()
                && state.isReportedOn();
    }

    /**
     * Tells whether this participant is a setpoint consumer, declared to stop below its minimum,
     * that is running: its reported setpoint is above zero or, when it reports none, it draws
     * power.
     */
    static boolean isRunningStoppableSetpoint(ParticipantState state) {
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty() || !(consumer.get().profile() instanceof ControllableProfile profile)
                || !stopsBelowMinimum(state, profile)) {
            return false;
        }
        return reportedSetpoint(state, profile).orElse(state.measuredWatts()) > EngineUnits.EXACT_EPSILON;
    }

    /**
     * Tells whether a setpoint consumer is stopped, rather than held at its minimum, while it has no surplus to run
     * on: what its mode says, else what its profile declares.
     */
    static boolean stopsBelowMinimum(ParticipantState state, ControllableProfile profile) {
        return switch (state.chargeMode()) {
            case SURPLUS, OFF -> true;
            case MINSURPLUS, FAST -> false;
            case AUTO -> profile.stopsBelowMinimum();
        };
    }

    /** Returns the setpoint a setpoint consumer reports, in the dimension of its bounds. */
    static OptionalDouble reportedSetpoint(ParticipantState state, ControllableProfile profile) {
        String reported = state.reportedState();
        return reported == null ? OptionalDouble.empty()
                : EngineUnits.parse(reported, profile.isCurrentBased() ? Units.AMPERE : Units.WATT);
    }

    /**
     * Tells whether the electrical rung and the safe state must leave this participant untouched,
     * booking its draw as load everything else is trimmed against.
     */
    static boolean isExemptFromShedding(ParticipantState state) {
        return isHandsOff(state) || isRunningBatch(state);
    }

    /**
     * Returns the reason a declared device protection currently forbids switching this participant
     * off, if one does.
     */
    static Optional<String> protectionHolding(ParticipantState state, EnergyContext context) {
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty() || !(consumer.get().profile() instanceof SimpleProfile profile)) {
            return Optional.empty();
        }
        Duration minOn = profile.minOn();
        if (minOn == null || !state.isReportedOn()) {
            return Optional.empty();
        }
        Optional<Duration> elapsed = state.protectionElapsed(context.timestamp());
        if (elapsed.isEmpty() || elapsed.get().compareTo(minOn) >= 0) {
            return Optional.empty();
        }
        return Optional.of("it has run for only " + Durations.describe(elapsed.get()) + " of its declared minOn of "
                + Durations.describe(minOn));
    }
}
