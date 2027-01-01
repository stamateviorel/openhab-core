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

import java.time.Instant;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * The immutable snapshot every decision of one cycle is judged against. All algorithms of a cycle receive the same
 * instance.
 *
 * @param timestamp the moment the snapshot was taken; every decision of the cycle is stamped with it
 * @param level the current site energy level
 * @param gridPower the grid reading, positive = export, or {@code null} when no grid provider is declared or its
 *            reading is unavailable
 * @param pvPower the PV production reading, or {@code null} when unavailable
 * @param batteryPower the battery reading, or {@code null} when unavailable
 * @param uncontrolledLoad the site draw the engine does not steer, against which the electrical-limit floor
 *            measures its headroom, or {@code null} when unknown (treated as zero)
 * @param uncontrolledPhaseLoad the same figure per phase, empty when unknown
 * @param participants the per-participant state, keyed by participant id
 * @param limits the declared electrical limits
 * @param measurementsStale whether a measurement feeding the electrical-limit floor is missing or stale, in which
 *            case the engine degrades to a safe state instead of optimizing on stale safety data
 * @param batteryDischarge whether a discharging battery counts against the surplus
 * @param measuredPhases the phases whose load comes from a reading of that phase, as against the assumption that the
 *            whole uncontrolled load sits on it
 * @param batteryReservePercent the reading of the Item that holds the battery reserve in percent, or {@code null}
 *            when the site configured none or it has no reading
 * @param staleReadings the inputs that made the measurements stale, empty when none did
 * @param phaseImport what each phase draws from the grid as its own reading gives it, never below zero; a phase
 *            without a reading has no entry
 * @param gridReadAt when the reading of the grid power was last updated, the oldest where there are several, or
 *            {@code null} when that is not known for every one of them
 * @param shadowedParticipants the participants whose commands are only logged while the others are sent; empty
 *            while nothing at all is sent
 * @param phaseReadAt when the grid reading of each phase was last updated, the oldest where a phase has several; a
 *            phase for which that is not known has no entry
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record EnergyContext(Instant timestamp, EnergyLevel level, @Nullable QuantityType<Power> gridPower,
        @Nullable QuantityType<Power> pvPower, @Nullable QuantityType<Power> batteryPower,
        @Nullable QuantityType<Power> uncontrolledLoad, Map<Integer, QuantityType<Power>> uncontrolledPhaseLoad,
        Map<String, ParticipantState> participants, ElectricalLimits limits, boolean measurementsStale,
        BatteryDischarge batteryDischarge, Set<Integer> measuredPhases, @Nullable Double batteryReservePercent,
        List<StaleReading> staleReadings, Map<Integer, QuantityType<Power>> phaseImport, @Nullable Instant gridReadAt,
        Set<String> shadowedParticipants, Map<Integer, Instant> phaseReadAt) {

    /**
     * Creates a snapshot without the import of a phase, the time of the grid readings and shadowed participants.
     *
     * @param timestamp the moment the snapshot was taken
     * @param level the current site energy level
     * @param gridPower the grid reading
     * @param pvPower the PV production reading
     * @param batteryPower the battery reading
     * @param uncontrolledLoad the uncontrolled site draw
     * @param uncontrolledPhaseLoad the same per phase
     * @param participants the per-participant state
     * @param limits the declared electrical limits
     * @param measurementsStale whether a safety measurement is missing or stale
     * @param batteryDischarge whether a discharging battery counts against the surplus
     * @param measuredPhases the phases whose load comes from a reading
     * @param batteryReservePercent the battery reserve reading
     * @param staleReadings the inputs that made the measurements stale
     */
    public EnergyContext(Instant timestamp, EnergyLevel level, @Nullable QuantityType<Power> gridPower,
            @Nullable QuantityType<Power> pvPower, @Nullable QuantityType<Power> batteryPower,
            @Nullable QuantityType<Power> uncontrolledLoad, Map<Integer, QuantityType<Power>> uncontrolledPhaseLoad,
            Map<String, ParticipantState> participants, ElectricalLimits limits, boolean measurementsStale,
            BatteryDischarge batteryDischarge, Set<Integer> measuredPhases, @Nullable Double batteryReservePercent,
            List<StaleReading> staleReadings) {
        this(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad, uncontrolledPhaseLoad, participants,
                limits, measurementsStale, batteryDischarge, measuredPhases, batteryReservePercent, staleReadings,
                Map.of(), null, Set.of(), Map.of());
    }

    /**
     * Creates a snapshot without stale readings named.
     *
     * @param timestamp the moment the snapshot was taken
     * @param level the current site energy level
     * @param gridPower the grid reading
     * @param pvPower the PV production reading
     * @param batteryPower the battery reading
     * @param uncontrolledLoad the uncontrolled site draw
     * @param uncontrolledPhaseLoad the same per phase
     * @param participants the per-participant state
     * @param limits the declared electrical limits
     * @param measurementsStale whether a safety measurement is missing or stale
     * @param batteryDischarge whether a discharging battery counts against the surplus
     * @param measuredPhases the phases whose load comes from a reading
     * @param batteryReservePercent the battery reserve reading
     */
    public EnergyContext(Instant timestamp, EnergyLevel level, @Nullable QuantityType<Power> gridPower,
            @Nullable QuantityType<Power> pvPower, @Nullable QuantityType<Power> batteryPower,
            @Nullable QuantityType<Power> uncontrolledLoad, Map<Integer, QuantityType<Power>> uncontrolledPhaseLoad,
            Map<String, ParticipantState> participants, ElectricalLimits limits, boolean measurementsStale,
            BatteryDischarge batteryDischarge, Set<Integer> measuredPhases, @Nullable Double batteryReservePercent) {
        this(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad, uncontrolledPhaseLoad, participants,
                limits, measurementsStale, batteryDischarge, measuredPhases, batteryReservePercent, List.of());
    }

    /**
     * Creates a snapshot without a battery reserve reading.
     *
     * @param timestamp the moment the snapshot was taken
     * @param level the current site energy level
     * @param gridPower the grid reading
     * @param pvPower the PV production reading
     * @param batteryPower the battery reading
     * @param uncontrolledLoad the uncontrolled site draw
     * @param uncontrolledPhaseLoad the same per phase
     * @param participants the per-participant state
     * @param limits the declared electrical limits
     * @param measurementsStale whether a safety measurement is missing or stale
     * @param batteryDischarge whether a discharging battery counts against the surplus
     * @param measuredPhases the phases whose load comes from a reading
     */
    public EnergyContext(Instant timestamp, EnergyLevel level, @Nullable QuantityType<Power> gridPower,
            @Nullable QuantityType<Power> pvPower, @Nullable QuantityType<Power> batteryPower,
            @Nullable QuantityType<Power> uncontrolledLoad, Map<Integer, QuantityType<Power>> uncontrolledPhaseLoad,
            Map<String, ParticipantState> participants, ElectricalLimits limits, boolean measurementsStale,
            BatteryDischarge batteryDischarge, Set<Integer> measuredPhases) {
        this(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad, uncontrolledPhaseLoad, participants,
                limits, measurementsStale, batteryDischarge, measuredPhases, null, List.of());
    }

    /**
     * Validates the snapshot and takes immutable, key-ordered copies of its maps.
     *
     * @throws IllegalArgumentException if a power reading is not a power
     */
    public EnergyContext {
        requirePower(gridPower, "gridPower");
        requirePower(pvPower, "pvPower");
        requirePower(batteryPower, "batteryPower");
        requirePower(uncontrolledLoad, "uncontrolledLoad");
        Map<Integer, QuantityType<Power>> phaseCopy = new TreeMap<>();
        for (Map.Entry<Integer, QuantityType<Power>> entry : uncontrolledPhaseLoad.entrySet()) {
            EngineChecks.requireCompatible(entry.getValue(), Units.WATT, "uncontrolledPhaseLoad");
            phaseCopy.put(entry.getKey(), entry.getValue());
        }
        uncontrolledPhaseLoad = Collections.unmodifiableMap(phaseCopy);
        Map<Integer, QuantityType<Power>> importCopy = new TreeMap<>();
        for (Map.Entry<Integer, QuantityType<Power>> entry : phaseImport.entrySet()) {
            EngineChecks.requireCompatible(entry.getValue(), Units.WATT, "phaseImport");
            importCopy.put(entry.getKey(), entry.getValue());
        }
        phaseImport = Collections.unmodifiableMap(importCopy);
        shadowedParticipants = Set.copyOf(shadowedParticipants);
        phaseReadAt = Collections.unmodifiableMap(new TreeMap<>(phaseReadAt));
        participants = Collections.unmodifiableMap(new TreeMap<>(participants));
        measuredPhases = Collections.unmodifiableSet(new TreeSet<>(measuredPhases));
        staleReadings = List.copyOf(staleReadings);
    }

    private static void requirePower(@Nullable QuantityType<Power> value, String name) {
        if (value != null) {
            EngineChecks.requireCompatible(value, Units.WATT, name);
        }
    }

    /**
     * Returns this snapshot with other participant states.
     *
     * @param states the participant states, by participant id
     * @return the snapshot with these states
     */
    public EnergyContext withParticipants(Map<String, ParticipantState> states) {
        return new EnergyContext(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad,
                uncontrolledPhaseLoad, states, limits, measurementsStale, batteryDischarge, measuredPhases,
                batteryReservePercent, staleReadings, phaseImport, gridReadAt, shadowedParticipants, phaseReadAt);
    }

    /**
     * Returns this snapshot with other participants whose commands are only logged.
     *
     * @param shadowed the ids of those participants
     * @return the snapshot with these participants in shadow
     */
    public EnergyContext withShadowedParticipants(Set<String> shadowed) {
        return new EnergyContext(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad,
                uncontrolledPhaseLoad, participants, limits, measurementsStale, batteryDischarge, measuredPhases,
                batteryReservePercent, staleReadings, phaseImport, gridReadAt, shadowed, phaseReadAt);
    }

    /**
     * Starts building a snapshot.
     *
     * @param timestamp the moment the snapshot is taken
     * @param level the current site energy level
     * @return a builder
     */
    public static Builder builder(Instant timestamp, EnergyLevel level) {
        return new Builder(timestamp, level);
    }

    /**
     * Returns the state of one participant.
     *
     * @param participantId the participant id
     * @return the state, or empty when the participant is not part of this cycle
     */
    public Optional<ParticipantState> participant(String participantId) {
        return Optional.ofNullable(participants.get(participantId));
    }

    /**
     * Returns the consumers of this cycle, better priority first, ties broken on the participant id.
     *
     * @return the consumer states, never {@code null}
     */
    public List<ParticipantState> consumers() {
        Comparator<ParticipantState> order = Comparator
                .comparingInt((ParticipantState state) -> ((EnergyConsumer) state.participant()).priority())
                .thenComparing(ParticipantState::id);
        return participants.values().stream().filter(state -> state.participant() instanceof EnergyConsumer)
                .sorted(order).toList();
    }

    /**
     * Returns the providers of this cycle, ordered by participant id.
     *
     * @return the provider states, never {@code null}
     */
    public List<ParticipantState> providers() {
        return participants.values().stream().filter(state -> state.participant() instanceof EnergyProvider).toList();
    }

    /**
     * Returns the site surplus in watts: {@code max(0, grid + reclaimable battery charging)}, less a
     * battery discharge where {@link #batteryDischarge()} subtracts it for a consumer outranking
     * every battery. The grid reading is signed, so an import is netted against battery charging
     * before the clamp at zero.
     *
     * @return the surplus in watts, or empty when no grid reading is available
     */
    public OptionalDouble surplusWatts() {
        return clamp(signedSurplusWatts(provider -> true));
    }

    /**
     * Returns the surplus in watts one consumer may claim: grid export plus the battery charging it outranks, less
     * the battery discharge {@link #batteryDischarge()} counts against it. A battery outranks a consumer when its
     * priority number is strictly lower; a tie does not.
     *
     * @param consumerPriority the claiming consumer's priority, lower being better
     * @return the surplus that consumer may claim in watts, or empty when no grid reading is available
     */
    public OptionalDouble surplusWattsFor(int consumerPriority) {
        return clamp(signedSurplusWattsFor(consumerPriority));
    }

    /**
     * Returns what {@link #surplusWattsFor(int)} reports before the clamp at zero, negative while the site imports
     * more than the claimable battery charging covers. Use it to decide whether to keep a running load.
     *
     * @param consumerPriority the claiming consumer's priority, lower being better
     * @return the signed surplus in watts, or empty when no grid reading is available
     */
    public OptionalDouble signedSurplusWattsFor(int consumerPriority) {
        return signedSurplusWatts(provider -> consumerPriority < provider.priority());
    }

    private static OptionalDouble clamp(OptionalDouble signed) {
        return signed.isEmpty() ? signed : OptionalDouble.of(Math.max(0, signed.getAsDouble()));
    }

    /**
     * Returns grid plus the charging of the batteries the consumer outranks, less the discharge the
     * configured choice counts against it.
     */
    private OptionalDouble signedSurplusWatts(Predicate<EnergyProvider> outranked) {
        QuantityType<Power> grid = gridPower;
        if (grid == null) {
            return OptionalDouble.empty();
        }
        double total = EngineChecks.toDouble(grid, Units.WATT, "gridPower");
        for (ParticipantState state : participants.values()) {
            EnergyParticipant participant = state.participant();
            if (participant instanceof EnergyProvider provider && provider.role() == ProviderRole.BATTERY
                    && state.hasMeasurement()) {
                double watts = state.measuredWatts();
                if (watts > 0 && outranked.test(provider)) {
                    total += watts;
                } else if (watts < 0 && countsDischarge(outranked.test(provider))) {
                    total += watts;
                }
            }
        }
        return OptionalDouble.of(total);
    }

    private boolean countsDischarge(boolean consumerOutranksBattery) {
        return switch (batteryDischarge) {
            case IGNORE -> false;
            case SUBTRACT -> true;
            case PRIORITY -> !consumerOutranksBattery;
        };
    }

    /**
     * Returns the draw the engine does not steer, in watts.
     *
     * @return the uncontrolled load in watts, zero when unknown
     */
    public double uncontrolledLoadWatts() {
        QuantityType<Power> load = uncontrolledLoad;
        return load == null ? 0 : EngineChecks.toDouble(load, Units.WATT, "uncontrolledLoad");
    }

    /**
     * Returns the draw the engine does not steer on one phase, in watts.
     *
     * @param phase the phase number, starting at 1
     * @return the uncontrolled load on that phase in watts, zero when unknown
     */
    public double uncontrolledPhaseWatts(int phase) {
        QuantityType<Power> load = uncontrolledPhaseLoad.get(phase);
        return load == null ? 0 : EngineChecks.toDouble(load, Units.WATT, "uncontrolledPhaseLoad");
    }

    /**
     * Returns what one phase draws from the grid, as the reading of that phase gives it.
     *
     * @param phase the phase number, starting at 1
     * @return the import on that phase in watts, empty when the phase has no reading
     */
    public OptionalDouble phaseImportWatts(int phase) {
        QuantityType<Power> reading = phaseImport.get(phase);
        return reading == null ? OptionalDouble.empty()
                : OptionalDouble.of(EngineChecks.toDouble(reading, Units.WATT, "phaseImport"));
    }

    /**
     * A fluent builder for {@link EnergyContext}.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class Builder {

        private final Instant timestamp;
        private final EnergyLevel level;
        private final Map<String, ParticipantState> participants = new TreeMap<>();
        private final Map<Integer, QuantityType<Power>> uncontrolledPhaseLoad = new TreeMap<>();
        private @Nullable QuantityType<Power> gridPower;
        private @Nullable QuantityType<Power> pvPower;
        private @Nullable QuantityType<Power> batteryPower;
        private @Nullable QuantityType<Power> uncontrolledLoad;
        private ElectricalLimits limits = ElectricalLimits.unlimited();
        private boolean measurementsStale;
        private BatteryDischarge batteryDischarge = BatteryDischarge.IGNORE;
        private final Set<Integer> measuredPhases = new TreeSet<>();
        private @Nullable Double batteryReservePercent;
        private List<StaleReading> staleReadings = List.of();
        private final Map<Integer, QuantityType<Power>> phaseImport = new TreeMap<>();
        private @Nullable Instant gridReadAt;
        private final Map<Integer, Instant> phaseReadAt = new TreeMap<>();
        private Set<String> shadowedParticipants = Set.of();

        private Builder(Instant timestamp, EnergyLevel level) {
            this.timestamp = timestamp;
            this.level = level;
        }

        /**
         * Sets the grid reading.
         *
         * @param watts the reading in watts, positive = export
         * @return this builder
         */
        public Builder gridWatts(double watts) {
            gridPower = new QuantityType<>(watts, Units.WATT);
            return this;
        }

        /**
         * Sets the PV production reading.
         *
         * @param watts the reading in watts
         * @return this builder
         */
        public Builder pvWatts(double watts) {
            pvPower = new QuantityType<>(watts, Units.WATT);
            return this;
        }

        /**
         * Sets the battery reading.
         *
         * @param watts the reading in watts
         * @return this builder
         */
        public Builder batteryWatts(double watts) {
            batteryPower = new QuantityType<>(watts, Units.WATT);
            return this;
        }

        /**
         * Sets the draw the engine does not steer.
         *
         * @param watts the load in watts
         * @return this builder
         */
        public Builder uncontrolledWatts(double watts) {
            uncontrolledLoad = new QuantityType<>(watts, Units.WATT);
            return this;
        }

        /**
         * Sets the draw the engine does not steer on one phase.
         *
         * @param phase the phase number, starting at 1
         * @param watts the load in watts
         * @return this builder
         */
        public Builder uncontrolledPhaseWatts(int phase, double watts) {
            uncontrolledPhaseLoad.put(phase, new QuantityType<>(watts, Units.WATT));
            return this;
        }

        /**
         * Adds the state of one participant.
         *
         * @param state the participant state
         * @return this builder
         */
        public Builder participant(ParticipantState state) {
            participants.put(state.id(), state);
            return this;
        }

        /**
         * Sets the declared electrical limits.
         *
         * @param electricalLimits the limits
         * @return this builder
         */
        public Builder limits(ElectricalLimits electricalLimits) {
            limits = electricalLimits;
            return this;
        }

        /**
         * Marks the safety-relevant measurements of this snapshot as missing or stale.
         *
         * @param stale {@code true} if the engine must not optimize on this data
         * @return this builder
         */
        public Builder measurementsStale(boolean stale) {
            measurementsStale = stale;
            return this;
        }

        /**
         * Names the inputs that made the measurements stale.
         *
         * @param readings the stale readings
         * @return this builder
         */
        public Builder staleReadings(List<StaleReading> readings) {
            staleReadings = readings;
            return this;
        }

        /**
         * Sets whether a discharging battery counts against the surplus.
         *
         * @param choice the choice
         * @return this builder
         */
        public Builder batteryDischarge(BatteryDischarge choice) {
            batteryDischarge = choice;
            return this;
        }

        /**
         * Marks the load of a phase as read from that phase rather than assumed.
         *
         * @param phase the phase number, starting at 1
         * @return this builder
         */
        public Builder measuredPhase(int phase) {
            measuredPhases.add(phase);
            return this;
        }

        /**
         * Sets what a phase draws from the grid, as the reading of that phase gives it.
         *
         * @param phase the phase number, starting at 1
         * @param watts the import in watts
         * @return this builder
         */
        public Builder phaseImportWatts(int phase, double watts) {
            phaseImport.put(phase, new QuantityType<>(watts, Units.WATT));
            return this;
        }

        /**
         * Sets when the reading of the grid power was last updated.
         *
         * @param at the moment of that update
         * @return this builder
         */
        public Builder gridReadAt(Instant at) {
            gridReadAt = at;
            return this;
        }

        /**
         * Sets when the grid reading of a phase was last updated.
         *
         * @param phase the phase number, starting at 1
         * @param at the moment of that update
         * @return this builder
         */
        public Builder phaseReadAt(int phase, Instant at) {
            phaseReadAt.put(phase, at);
            return this;
        }

        /**
         * Sets the participants whose commands are only logged while the others are sent.
         *
         * @param shadowed the ids of those participants
         * @return this builder
         */
        public Builder shadowedParticipants(Set<String> shadowed) {
            shadowedParticipants = shadowed;
            return this;
        }

        /**
         * Sets the reading of the battery reserve Item.
         *
         * @param percent the reserve in percent
         * @return this builder
         */
        public Builder batteryReservePercent(double percent) {
            batteryReservePercent = percent;
            return this;
        }

        /**
         * Builds the snapshot.
         *
         * @return the immutable snapshot
         */
        public EnergyContext build() {
            return new EnergyContext(timestamp, level, gridPower, pvPower, batteryPower, uncontrolledLoad,
                    uncontrolledPhaseLoad, participants, limits, measurementsStale, batteryDischarge, measuredPhases,
                    batteryReservePercent, staleReadings, phaseImport, gridReadAt, shadowedParticipants, phaseReadAt);
        }
    }
}
