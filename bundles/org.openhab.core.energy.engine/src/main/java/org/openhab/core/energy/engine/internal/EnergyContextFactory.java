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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.ProtectionHistory;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes the one snapshot a cycle reasons about. Everything the engine will look at this cycle is
 * read here, once, and frozen into an immutable {@link EnergyContext}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyContextFactory {

    private final Logger logger = LoggerFactory.getLogger(EnergyContextFactory.class);

    private final ItemStateReader reader;
    private final Clock clock;

    /**
     * When each participant without readable state history was first seen, the fallback clock of
     * its protections. Retained to the participants of the current cycle.
     */
    private final Map<String, Instant> firstObserved = new ConcurrentHashMap<>();

    /** Creates the factory. */
    public EnergyContextFactory(ItemStateReader reader, Clock clock) {
        this.reader = reader;
        this.clock = clock;
    }

    /** Reads everything one cycle needs and freezes it, against a level that is already known. */
    public EnergyContext createSnapshot(Collection<EnergyParticipant> participants, EnergyLevel level,
            SnapshotRequest request) {
        return createSnapshot(participants, (moment, surplus) -> level, request);
    }

    /**
     * Reads everything one cycle needs and freezes it, resolving the site level from the very
     * readings it took.
     */
    public EnergyContext createSnapshot(Collection<EnergyParticipant> participants, LevelResolver level,
            SnapshotRequest request) {
        Instant now = clock.instant();
        List<ParticipantState> states = new ArrayList<>();

        double pvWatts = 0;
        double batteryWatts = 0;
        double gridWatts = 0;
        boolean gridKnown = false;
        boolean pvKnown = false;
        boolean batteryKnown = false;
        boolean gridDeclared = false;
        boolean stale = false;
        double steeredWatts = 0;

        for (EnergyParticipant participant : participants) {
            Set<Integer> phases = phasesOf(participant);
            boolean pending = request.pendingParticipants().contains(participant.id());
            switch (participant) {
                case EnergyProvider provider -> {
                    OptionalDouble reading = normalise(readWatts(provider.itemName()), provider.invert());
                    stale |= isUnreadable(provider.itemName(), reading)
                            || isStale(provider.itemName(), now, maxAgeOf(provider, request));
                    if (provider.role() == ProviderRole.GRID) {
                        gridDeclared = true;
                    }
                    if (reading.isPresent()) {
                        switch (provider.role()) {
                            case GRID -> {
                                gridWatts += reading.getAsDouble();
                                gridKnown = true;
                            }
                            case PV -> {
                                pvWatts += reading.getAsDouble();
                                pvKnown = true;
                            }
                            case BATTERY -> {
                                batteryWatts += reading.getAsDouble();
                                batteryKnown = true;
                            }
                        }
                    }
                    states.add(providerState(provider, reading, phases, pending));
                }
                case EnergyConsumer consumer -> {
                    String measureItem = consumer.measureItemName();
                    OptionalDouble measured = measureItem == null ? OptionalDouble.empty() : readWatts(measureItem);
                    if (measureItem != null) {
                        stale |= isUnreadable(measureItem, measured)
                                || isStale(measureItem, now, maxAgeOf(consumer, request));
                    }
                    if (measured.isPresent()) {
                        steeredWatts += measured.getAsDouble();
                    }
                    states.add(consumerState(consumer, measured, phases, pending, now));
                }
            }
        }

        firstObserved.keySet().retainAll(states.stream().map(ParticipantState::id).toList());

        // This is the same site-wide figure EnergyContext.surplusWatts() reports; it has to be
        // computed here as well because the level is resolved while the snapshot is still being
        // assembled.
        double reclaimableCharge = batteryKnown ? Math.max(0, batteryWatts) : 0;
        OptionalDouble surplus = gridKnown ? OptionalDouble.of(Math.max(0, gridWatts + reclaimableCharge))
                : OptionalDouble.empty();
        EnergyContext.Builder builder = EnergyContext.builder(now, level.resolve(now, surplus))
                .limits(request.limits());
        states.forEach(builder::participant);

        if (gridKnown) {
            builder.gridWatts(gridWatts);
        } else if (gridDeclared) {
            stale = true;
            logger.debug("No usable grid reading in this cycle; the engine degrades to a safe state");
        }
        if (pvKnown) {
            builder.pvWatts(pvWatts);
        }
        if (batteryKnown) {
            builder.batteryWatts(batteryWatts);
        }
        if (gridKnown) {
            double siteLoad = SignConvention.siteLoadWatts(pvWatts, batteryWatts, gridWatts);
            builder.uncontrolledWatts(Math.max(0, siteLoad - steeredWatts));
        }
        return builder.measurementsStale(stale).build();
    }

    /**
     * Computes the site energy level from the moment one cycle was taken at and the surplus it
     * measured. The engine computes the level of a cycle; it never reads one back.
     *
     * @author Stamate Viorel - Initial contribution
     */
    @FunctionalInterface
    public interface LevelResolver {

        /** Returns the level in force for this cycle. */
        EnergyLevel resolve(Instant moment, OptionalDouble surplusWatts);
    }

    private ParticipantState providerState(EnergyProvider provider, OptionalDouble reading, Set<Integer> phases,
            boolean pending) {
        ParticipantState state = ParticipantState.of(provider).withPhases(phases).withCommandPending(pending);
        if (reading.isPresent()) {
            state = state.withMeasuredWatts(reading.getAsDouble());
        }
        String controlItem = provider.controlItemName();
        String reported = controlItem == null ? null : readText(controlItem);
        return reported == null ? state : state.withReportedState(reported);
    }

    /** Builds the state of one consumer, including the clock its protections are measured from. */
    private ParticipantState consumerState(EnergyConsumer consumer, OptionalDouble measured, Set<Integer> phases,
            boolean pending, Instant now) {
        ParticipantState state = ParticipantState.of(consumer).withPhases(phases).withCommandPending(pending)
                .withReady(isReady(consumer));
        if (measured.isPresent()) {
            state = state.withMeasuredWatts(measured.getAsDouble());
        }
        String reported = readText(consumer.itemName());
        if (reported != null) {
            state = state.withReportedState(reported);
        }
        String readyItem = consumer.readyItemName();
        Instant readyChange = readyItem == null ? null : reader.lastChange(readyItem);
        if (readyChange != null) {
            state = state.withReadyChangedAt(readyChange);
        }
        Instant lastChange = reader.lastChange(consumer.itemName());
        if (lastChange != null) {
            firstObserved.remove(consumer.id());
            return state.withLastChangedAt(lastChange);
        }
        Instant first = firstObserved.putIfAbsent(consumer.id(), now);
        return state.withFirstObservedAt(first == null ? now : first)
                .withProtectionHistory(conditionOf(consumer.itemName()));
    }

    /**
     * Returns how an Item's missing state history is to be understood. It is asked once per cycle
     * and frozen into the snapshot, so the protection algorithm, the electrical floor and the report
     * read the same answer.
     */
    private ProtectionHistory conditionOf(String itemName) {
        return switch (reader.retentionOf(itemName)) {
            case KEPT -> ProtectionHistory.NO_CHANGE_YET;
            case NOT_KEPT -> ProtectionHistory.NOT_KEPT;
            case UNKNOWN -> ProtectionHistory.UNDETERMINED;
        };
    }

    /** Evaluates the readiness interlock. */
    private boolean isReady(EnergyConsumer consumer) {
        String readyItem = consumer.readyItemName();
        if (readyItem == null) {
            return true;
        }
        State state = reader.readState(readyItem);
        if (state == null) {
            logger.debug("Readiness Item '{}' of consumer '{}' has no usable state; treating it as not ready",
                    readyItem, consumer.id());
            return false;
        }
        return OnOffType.ON.equals(state);
    }

    private OptionalDouble readWatts(String itemName) {
        State state = reader.readState(itemName);
        if (state == null) {
            return OptionalDouble.empty();
        }
        if (state instanceof QuantityType<?> quantity) {
            return EngineUnits.watts(quantity);
        }
        if (state instanceof DecimalType decimal) {
            return OptionalDouble.of(decimal.doubleValue());
        }
        return EngineUnits.parse(state.toFullString(), Units.WATT);
    }

    private @Nullable String readText(String itemName) {
        State state = reader.readState(itemName);
        return state == null ? null : state.toFullString();
    }

    /** Normalises a raw device reading onto the site's one sign convention. */
    private static OptionalDouble normalise(OptionalDouble raw, boolean invert) {
        return raw.isEmpty() ? raw : OptionalDouble.of(SignConvention.normalise(raw.getAsDouble(), invert));
    }

    /**
     * Tells whether a declared reading could not be read at all, which always trips the safe state
     * - whether or not the site declared a staleness age.
     */
    private boolean isUnreadable(String itemName, OptionalDouble reading) {
        if (reading.isPresent()) {
            return false;
        }
        logger.debug("Declared reading '{}' has no usable state; the engine degrades to a safe state", itemName);
        return true;
    }

    /** Returns the phases this participant draws on, as its own declaration states them. */
    private static Set<Integer> phasesOf(EnergyParticipant participant) {
        return switch (participant) {
            case EnergyConsumer consumer -> consumer.phases();
            case EnergyProvider provider -> provider.phaseItemNames().keySet();
        };
    }

    /**
     * Returns the age at which this participant's reading counts as stale: its own declared maximum
     * where it states one, the engine-wide setting where it does not.
     */
    private static @Nullable Duration maxAgeOf(EnergyParticipant participant, SnapshotRequest request) {
        Duration declared = participant.maxReadingAge();
        return declared != null ? declared : request.staleAfter();
    }

    private boolean isStale(String itemName, Instant now, @Nullable Duration staleAfter) {
        if (staleAfter == null) {
            return false;
        }
        Instant lastUpdate = reader.lastUpdate(itemName);
        if (lastUpdate == null) {
            return false;
        }
        boolean stale = lastUpdate.plus(staleAfter).isBefore(now);
        if (stale) {
            logger.debug("Item '{}' has not been updated since {}, which is older than the configured {}", itemName,
                    lastUpdate, Durations.describe(staleAfter));
        }
        return stale;
    }

    /**
     * The parameters of a snapshot that do not come from Items.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public record SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants,
            @Nullable Duration staleAfter) {
    }
}
