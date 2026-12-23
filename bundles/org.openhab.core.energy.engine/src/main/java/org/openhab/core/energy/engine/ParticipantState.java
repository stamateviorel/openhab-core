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

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.util.ModelChecks;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * One participant as observed at the start of a cycle: the declaration plus what the engine read about it, frozen.
 * <p>
 * Protection durations ({@code minOn}, {@code maxOn}, {@code minOff}, {@code maxOff}) are measured from
 * {@code lastChangedAt}. When the Item has no readable history the clock starts at {@code firstObservedAt} and
 * {@link #protectionHistoryUnknown()} is {@code true}; use {@link #protectionElapsed(Instant)} to read either.
 *
 * @param participant the declaration this state belongs to
 * @param measuredPower the measured draw, or {@code null} when the participant declares no measurement or the
 *            measurement is unavailable; positive means consumption for a consumer, and follows the provider sign
 *            convention for a provider
 * @param reportedState the steered Item's state as a string, or {@code null} when unknown
 * @param ready whether the readiness interlock permits an engine-initiated start
 * @param commandPending whether a command sent in an earlier cycle is still unacknowledged
 * @param phases the phase numbers this participant draws on; empty when not declared, in which case it counts
 *            against the site total only
 * @param lastChangedAt when the steered Item last changed state, or {@code null} when the site does not persist it
 * @param firstObservedAt the first cycle that observed this participant, the protection clock while
 *            {@code lastChangedAt} is {@code null}; {@code null} when never needed
 * @param protectionHistory where the protection clock comes from
 * @param readyChangedAt when the readiness Item last changed state, or {@code null} when the participant declares
 *            none or the site does not persist it
 * @param pendingCommand the unacknowledged command, or {@code null} when none is outstanding or the acknowledgement
 *            handling does not tell
 * @param chargeMode the mode in force this cycle: what the consumer's mode Item holds, else its declared mode
 * @param stateOfCharge the battery charge in percent, or {@code null} when the participant is not a battery with a
 *            readable state of charge
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ParticipantState(EnergyParticipant participant, @Nullable QuantityType<Power> measuredPower,
        @Nullable String reportedState, boolean ready, boolean commandPending, Set<Integer> phases,
        @Nullable Instant lastChangedAt, @Nullable Instant firstObservedAt, ProtectionHistory protectionHistory,
        @Nullable Instant readyChangedAt, @Nullable ControlAction pendingCommand, ChargeMode chargeMode,
        @Nullable Double stateOfCharge) {

    /** Creates a state without a state of charge. */
    public ParticipantState(EnergyParticipant participant, @Nullable QuantityType<Power> measuredPower,
            @Nullable String reportedState, boolean ready, boolean commandPending, Set<Integer> phases,
            @Nullable Instant lastChangedAt, @Nullable Instant firstObservedAt, ProtectionHistory protectionHistory,
            @Nullable Instant readyChangedAt, @Nullable ControlAction pendingCommand, ChargeMode chargeMode) {
        this(participant, measuredPower, reportedState, ready, commandPending, phases, lastChangedAt, firstObservedAt,
                protectionHistory, readyChangedAt, pendingCommand, chargeMode, null);
    }

    /**
     * Validates the state and takes an immutable, numerically ordered copy of the phase set.
     *
     * @throws IllegalArgumentException if the measurement is not a power or a phase number is below one
     */
    public ParticipantState {
        QuantityType<Power> measured = measuredPower;
        if (measured != null) {
            ModelChecks.requireCompatible(measured, Units.WATT, "measuredPower");
        }
        for (Integer phase : phases) {
            if (phase < 1) {
                throw new IllegalArgumentException("phase numbers start at 1 but was " + phase);
            }
        }
        phases = Collections.unmodifiableSet(new TreeSet<>(phases));
    }

    /**
     * Creates the state of a participant about which nothing has been read yet: ready, nothing pending.
     *
     * @param participant the declaration
     * @return the state
     */
    public static ParticipantState of(EnergyParticipant participant) {
        return new ParticipantState(participant, null, null, true, false, Set.of(), null, null,
                ProtectionHistory.FROM_DEVICE, null, null,
                participant instanceof EnergyConsumer consumer ? consumer.chargeMode() : ChargeMode.AUTO, null);
    }

    /**
     * Returns a copy carrying a measured power.
     *
     * @param watts the measured draw in watts
     * @return the copy
     */
    public ParticipantState withMeasuredWatts(double watts) {
        return new ParticipantState(participant, new QuantityType<>(watts, Units.WATT), reportedState, ready,
                commandPending, phases, lastChangedAt, firstObservedAt, protectionHistory, readyChangedAt,
                pendingCommand, chargeMode, stateOfCharge);
    }

    /**
     * Returns a copy carrying a reported state.
     *
     * @param state the steered Item's state as reported
     * @return the copy
     */
    public ParticipantState withReportedState(String state) {
        return new ParticipantState(participant, measuredPower, state, ready, commandPending, phases, lastChangedAt,
                firstObservedAt, protectionHistory, readyChangedAt, pendingCommand, chargeMode, stateOfCharge);
    }

    /**
     * Returns a copy of this state with a state of charge.
     *
     * @param percent the charge in percent
     * @return the copy
     */
    public ParticipantState withStateOfCharge(double percent) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases,
                lastChangedAt, firstObservedAt, protectionHistory, readyChangedAt, pendingCommand, chargeMode, percent);
    }

    /**
     * Returns a copy carrying the charge mode in force this cycle.
     *
     * @param mode the mode
     * @return the copy
     */
    public ParticipantState withChargeMode(ChargeMode mode) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases,
                lastChangedAt, firstObservedAt, protectionHistory, readyChangedAt, pendingCommand, mode, stateOfCharge);
    }

    /**
     * Returns a copy carrying a readiness flag.
     *
     * @param isReady whether the readiness interlock permits an engine-initiated start
     * @return the copy
     */
    public ParticipantState withReady(boolean isReady) {
        return new ParticipantState(participant, measuredPower, reportedState, isReady, commandPending, phases,
                lastChangedAt, firstObservedAt, protectionHistory, readyChangedAt, pendingCommand, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying a pending-command flag.
     *
     * @param pending whether an earlier command is still unacknowledged
     * @return the copy
     */
    public ParticipantState withCommandPending(boolean pending) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, pending, phases, lastChangedAt,
                firstObservedAt, protectionHistory, readyChangedAt, pending ? pendingCommand : null, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying the command still awaiting acknowledgement, which also marks a command as pending.
     *
     * @param command the unacknowledged command
     * @return the copy
     */
    public ParticipantState withPendingCommand(ControlAction command) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, true, phases, lastChangedAt,
                firstObservedAt, protectionHistory, readyChangedAt, command, chargeMode, stateOfCharge);
    }

    /**
     * Returns a copy carrying a phase assignment.
     *
     * @param assignedPhases the phase numbers this participant draws on
     * @return the copy
     */
    public ParticipantState withPhases(Set<Integer> assignedPhases) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, assignedPhases,
                lastChangedAt, firstObservedAt, protectionHistory, readyChangedAt, pendingCommand, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying the moment the steered Item last changed state.
     *
     * @param changedAt when the steered Item last changed state
     * @return the copy
     */
    public ParticipantState withLastChangedAt(Instant changedAt) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases, changedAt,
                firstObservedAt, ProtectionHistory.FROM_DEVICE, readyChangedAt, pendingCommand, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying the moment the readiness Item last changed state.
     *
     * @param changedAt when the readiness Item last changed state
     * @return the copy
     */
    public ParticipantState withReadyChangedAt(Instant changedAt) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases,
                lastChangedAt, firstObservedAt, protectionHistory, changedAt, pendingCommand, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying the moment this participant was first observed.
     *
     * @param observedAt the moment of the first cycle that saw it
     * @return the copy
     */
    public ParticipantState withFirstObservedAt(Instant observedAt) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases,
                lastChangedAt, observedAt, protectionHistory, readyChangedAt, pendingCommand, chargeMode,
                stateOfCharge);
    }

    /**
     * Returns a copy carrying where the protection clock comes from.
     *
     * @param condition where the protection clock is coming from
     * @return the copy
     */
    public ParticipantState withProtectionHistory(ProtectionHistory condition) {
        return new ParticipantState(participant, measuredPower, reportedState, ready, commandPending, phases,
                lastChangedAt, firstObservedAt, condition, readyChangedAt, pendingCommand, chargeMode, stateOfCharge);
    }

    /**
     * Returns how long the participant has been in its current state at the given moment, from the device's own
     * history alone.
     *
     * @param now the moment of the snapshot
     * @return the time since the last state change, or empty when that moment is unknown
     */
    public Optional<Duration> timeInState(Instant now) {
        Instant changed = lastChangedAt;
        if (changed == null || changed.isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(Duration.between(changed, now));
    }

    /**
     * Returns the elapsed time device protections are measured against: since the last state change where readable,
     * otherwise since the participant was first observed.
     *
     * @param now the moment of the snapshot
     * @return the elapsed time, or empty when neither clock is available
     */
    public Optional<Duration> protectionElapsed(Instant now) {
        Optional<Duration> fromHistory = timeInState(now);
        if (fromHistory.isPresent()) {
            return fromHistory;
        }
        Instant observed = firstObservedAt;
        if (observed == null || observed.isAfter(now)) {
            return observed == null ? Optional.empty() : Optional.of(Duration.ZERO);
        }
        return Optional.of(Duration.between(observed, now));
    }

    /**
     * Tells whether protections run on the first-observation clock because the state history cannot be read.
     *
     * @return {@code true} if the device's own history is unavailable
     */
    public boolean protectionHistoryUnknown() {
        return lastChangedAt == null && firstObservedAt != null;
    }

    /**
     * Returns the participant id.
     *
     * @return the id
     */
    public String id() {
        return participant.id();
    }

    /**
     * Tests whether a measurement is available.
     *
     * @return {@code true} if {@link #measuredPower()} is present
     */
    public boolean hasMeasurement() {
        return measuredPower != null;
    }

    /**
     * Returns the measured draw in watts, or zero when no measurement is available.
     *
     * @return the measured draw in watts
     */
    public double measuredWatts() {
        QuantityType<Power> measured = measuredPower;
        return measured == null ? 0 : ModelChecks.toDouble(measured, Units.WATT, "measuredPower");
    }

    /**
     * Tests whether the reported state reads as switched on.
     *
     * @return {@code true} if the reported state is "ON"
     */
    public boolean isReportedOn() {
        return "ON".equalsIgnoreCase(reportedState);
    }

    /**
     * Returns this participant as a consumer, if it is one.
     *
     * @return the consumer, or empty for a provider
     */
    public Optional<EnergyConsumer> consumer() {
        return participant instanceof EnergyConsumer consumer ? Optional.of(consumer) : Optional.empty();
    }

    /**
     * Returns this participant as a provider, if it is one.
     *
     * @return the provider, or empty for a consumer
     */
    public Optional<EnergyProvider> provider() {
        return participant instanceof EnergyProvider provider ? Optional.of(provider) : Optional.empty();
    }
}
