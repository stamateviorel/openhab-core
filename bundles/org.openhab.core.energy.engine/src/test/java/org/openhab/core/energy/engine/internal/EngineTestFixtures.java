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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ControllableProfile.BelowMinimum;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.spi.ParticipantSnapshotSource;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.level.CurrentLevelFunction;
import org.openhab.core.energy.surplus.internal.DefaultSurplusAlgorithm;
import org.openhab.core.energy.surplus.internal.SurplusAllocation;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;

/**
 * Shared scaffolding for the engine tests: a clock that can be moved, a map-backed Item reader, a sink that records
 * instead of writing, and the two archetype consumers the tests keep using.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EngineTestFixtures {

    /** The moment every test starts at. */
    public static final Instant T0 = Instant.parse("2026-07-01T10:00:00Z");

    private EngineTestFixtures() {
    }

    /** Creates an ON/OFF consumer with a declared on-threshold and no protections. */
    public static EnergyConsumer simple(String id, int priority, double thresholdWatts) {
        SimpleProfile profile = new SimpleProfile(new QuantityType<Power>(thresholdWatts, Units.WATT), null, null, null,
                null, null, LevelGate.always());
        return EnergyConsumer.of(id, id + "_Switch", profile, priority);
    }

    /** Creates an ON/OFF consumer its owner marked hands-off - the engine reads it and never steers it. */
    public static EnergyConsumer handsOff(String id, int priority, double thresholdWatts) {
        return simple(id, priority, thresholdWatts).withHandsOff();
    }

    /** Creates an ON/OFF consumer gated on a minimum site level. */
    public static EnergyConsumer gated(String id, int priority, double thresholdWatts, LevelGate gate) {
        SimpleProfile profile = new SimpleProfile(new QuantityType<Power>(thresholdWatts, Units.WATT), null, null, null,
                null, null, gate);
        return EnergyConsumer.of(id, id + "_Switch", profile, priority);
    }

    /** Creates a current-bounded consumer - the wallbox of the requirement's own scenario. */
    public static EnergyConsumer wallbox(String id, int priority, double minAmperes, double maxAmperes) {
        return EnergyConsumer.of(id, id + "_Current", ControllableProfile.amperes(minAmperes, maxAmperes), priority);
    }

    /** Creates a current-bounded consumer declared to hold its minimum rather than stop below it. */
    public static EnergyConsumer holdingWallbox(String id, int priority, double minAmperes, double maxAmperes) {
        return EnergyConsumer.of(id, id + "_Current",
                ControllableProfile.amperes(minAmperes, maxAmperes).withBelowMinimum(BelowMinimum.HOLD), priority);
    }

    /**
     * Returns the default steering settings with the on/off switching delays turned off, so a test that is about
     * something else sees a Simple load switch in the cycle that decides it.
     */
    public static SteeringSettings instantSwitching() {
        return SteeringSettings.fromProperties(Map.of("switchOnDelay", 0, "switchOffDelay", 0));
    }

    /** Creates the on/off surplus algorithm on an allocation of its own with {@link #instantSwitching()}. */
    public static DefaultSurplusAlgorithm instantSurplus() {
        return new DefaultSurplusAlgorithm(SurplusAllocation.withSettings(instantSwitching()));
    }

    /** Starts a snapshot at {@link #T0} with the given level. */
    public static EnergyContext.Builder context(EnergyLevel level) {
        return EnergyContext.builder(T0, level);
    }

    /**
     * A clock the test moves by hand, so an acknowledgement window can expire without anything sleeping.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class MutableClock extends Clock {

        private Instant now;

        /** Creates the clock. */
        public MutableClock(Instant now) {
            this.now = now;
        }

        /** Moves the clock forward. */
        public void advance(Duration amount) {
            now = now.plus(amount);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(@Nullable ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /**
     * An Item reader backed by a map, so a test can change "the world" between cycles.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class MapItemStateReader implements ItemStateReader {

        private final Map<String, State> states = new HashMap<>();
        private final Map<String, Instant> updates = new HashMap<>();
        private final Map<String, Instant> changes = new HashMap<>();
        private final Map<String, HistoryRetention> retentions = new HashMap<>();

        /** Sets the state of an Item. */
        public MapItemStateReader put(String itemName, State state) {
            states.put(itemName, state);
            return this;
        }

        /** Sets the state of an Item to a power reading. */
        public MapItemStateReader putWatts(String itemName, double watts) {
            return put(itemName, new QuantityType<Power>(watts, Units.WATT));
        }

        /** Sets when an Item was last updated. */
        public MapItemStateReader putLastUpdate(String itemName, Instant at) {
            updates.put(itemName, at);
            return this;
        }

        @Override
        public @Nullable State readState(String itemName) {
            return states.get(itemName);
        }

        @Override
        public @Nullable Instant lastUpdate(String itemName) {
            return updates.get(itemName);
        }

        @Override
        public @Nullable Instant lastChange(String itemName) {
            return changes.get(itemName);
        }

        /** Records when an Item last changed state, which is what the protection durations are measured from. */
        public void putLastChange(String itemName, Instant at) {
            changes.put(itemName, at);
        }

        @Override
        public HistoryRetention retentionOf(String itemName) {
            HistoryRetention declared = retentions.get(itemName);
            return declared == null ? HistoryRetention.UNKNOWN : declared;
        }

        /**
         * Records what the site's persistence configuration says about an Item, which is what tells "nothing is keeping
         * this history" from "the history is kept and holds no change yet".
         */
        public MapItemStateReader putRetention(String itemName, HistoryRetention retention) {
            retentions.put(itemName, retention);
            return this;
        }
    }

    /** Names the recording sink in a configuration map. */
    public static Map<String, Object> withRecordingSink(Map<String, Object> configuration) {
        Map<String, Object> merged = new LinkedHashMap<>(configuration);
        merged.put("actuationSink", "recording");
        return merged;
    }

    /**
     * An actuation sink that records what it was handed. Even this one writes to no Item.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class RecordingSink implements ActuationSink {

        private final List<Decision> dispatched = new ArrayList<>();
        private final String id;

        /** Creates the sink under the id the fixtures name site-wide. */
        public RecordingSink() {
            this("recording");
        }

        /** Creates the sink under a given id, which is how a participant naming its own sink is exercised. */
        public RecordingSink(String sinkId) {
            id = sinkId;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public void dispatch(Decision decision, EnergyContext context) {
            dispatched.add(decision);
        }

        /** Returns what the engine dispatched, in order. */
        public List<Decision> dispatched() {
            return List.copyOf(dispatched);
        }
    }

    /**
     * An event bus that records what it was posted, so a test can assert on the engine's outward voice.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class RecordingEventPublisher implements EventPublisher {

        private final List<Event> posted = new ArrayList<>();

        @Override
        public void post(Event event) {
            posted.add(event);
        }

        /** Returns everything posted so far, in order. */
        public List<Event> events() {
            return List.copyOf(posted);
        }

        /** Returns the posted events of one type, in order. */
        public List<Event> events(String type) {
            return posted.stream().filter(event -> type.equals(event.getType())).toList();
        }

        /** Forgets everything posted so far, so a test can assert about one cycle in isolation. */
        public void clear() {
            posted.clear();
        }
    }

    /**
     * A participant source with a fixed set of participants.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class FixedParticipants implements ParticipantSnapshotSource {

        private final List<EnergyParticipant> participants;

        /** Creates the source. */
        public FixedParticipants(EnergyParticipant... participants) {
            this.participants = List.of(participants);
        }

        @Override
        public Collection<EnergyParticipant> getParticipants() {
            return participants;
        }
    }

    /**
     * A level function that answers the same level whatever it is asked.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static final class FixedLevel implements CurrentLevelFunction {

        private final EnergyLevel level;

        /** Creates the function. */
        public FixedLevel(EnergyLevel level) {
            this.level = level;
        }

        @Override
        public EnergyLevel levelAt(Instant moment, OptionalDouble surplusWatts) {
            return level;
        }
    }
}
