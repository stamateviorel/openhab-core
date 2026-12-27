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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.engine.ActuationSink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The actuation sinks that are installed, the one a decision is dispatched through, and the reason the engine is not
 * switching devices when it is not.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ActuationRouter {

    private static final Duration SINK_GRACE = Duration.ofMinutes(1);

    private final Logger logger = LoggerFactory.getLogger(ActuationRouter.class);
    private final Clock clock;
    private final ActuationSink loggingSink = new LoggingActuationSink();
    private final Map<String, ActuationSink> sinks = new ConcurrentHashMap<>();
    private final AtomicReference<@Nullable String> reported = new AtomicReference<>();
    private volatile @Nullable Instant missingSince;

    /** Why decisions are not dispatched to devices. */
    private enum Hold {
        NONE,
        STOPPED,
        SHADOW,
        NO_TARGET,
        MISSING_TARGET
    }

    ActuationRouter(Clock clock) {
        this.clock = clock;
        sinks.put(loggingSink.getId(), loggingSink);
    }

    void add(ActuationSink sink) {
        sinks.put(sink.getId(), sink);
    }

    void remove(ActuationSink sink) {
        sinks.remove(sink.getId(), sink);
    }

    /** Tells whether a sink is the one installed under its id. */
    boolean holds(ActuationSink sink) {
        return sinks.get(sink.getId()) == sink; // NOPMD
    }

    /**
     * Returns the sink one decision is dispatched through, as {@link #select} does, without reporting a sink that is
     * not available.
     *
     * @param selected the sink id the site configured, blank for none
     * @param participant the participant the decision is for, or {@code null} if it is not known
     */
    ActuationSink route(String selected, @Nullable EnergyParticipant participant) {
        if (namesNoTarget(selected)) {
            return loggingSink;
        }
        String declared = participant == null ? null : participant.sinkId();
        return sinks.getOrDefault(declared != null && !declared.isBlank() ? declared : selected, loggingSink);
    }

    /** Tells whether the site names no command target, so that every decision is only logged. */
    private static boolean namesNoTarget(String selected) {
        return selected.isBlank() || LoggingActuationSink.ID.equals(selected);
    }

    /** The ids of the sinks that are installed. */
    Set<String> installedIds() {
        return sinks.keySet();
    }

    /**
     * Returns the sink one decision is dispatched through: the engine's own logging sink while the site names no
     * command target, otherwise the one the participant names, otherwise the one an operator named site-wide.
     *
     * @param selected the sink id the site configured, blank for none
     * @param participant the participant the decision is for, or {@code null} if it is not known
     */
    ActuationSink select(String selected, @Nullable EnergyParticipant participant) {
        if (namesNoTarget(selected)) {
            return loggingSink;
        }
        String declared = participant == null ? null : participant.sinkId();
        if (participant != null && declared != null && !declared.isBlank()) {
            ActuationSink sink = sinks.get(declared);
            if (sink != null) {
                return sink;
            }
            logger.warn("Participant '{}' names actuation sink '{}', which is not available; logging instead of "
                    + "dispatching", participant.id(), declared);
            return loggingSink;
        }
        ActuationSink sink = sinks.get(selected);
        if (sink != null) {
            return sink;
        }
        logger.warn("Configured actuation sink '{}' is not available; logging instead of dispatching", selected);
        return loggingSink;
    }

    /**
     * Returns what keeps the sink a participant's commands go through from seeing whether they arrive. Unlike
     * {@link #select}, it says nothing about a sink that is missing.
     *
     * @param selected the sink id the site configured, blank for none
     * @param participant the participant the commands are for
     */
    Optional<String> deliveryGap(String selected, EnergyParticipant participant) {
        String declared = participant.sinkId();
        ActuationSink sink = namesNoTarget(selected) ? null
                : sinks.get(declared != null && !declared.isBlank() ? declared : selected);
        if (sink == null) {
            return Optional.empty();
        }
        try {
            return sink.deliveryGap(participant);
        } catch (RuntimeException e) {
            logger.debug("Actuation sink '{}' could not tell how it sees its deliveries", sink.getId(), e);
            return Optional.empty();
        }
    }

    /**
     * Tells why the engine is not switching devices, or an empty text when it is.
     *
     * @param gate the shadow and master stop state
     * @param selected the sink id the site configured, blank for none
     */
    String note(ActuationGate gate, String selected) {
        return describe(holdOf(gate, selected), selected);
    }

    private Hold holdOf(ActuationGate gate, String selected) {
        if (gate.isStopped()) {
            return Hold.STOPPED;
        }
        if (gate.isShadow()) {
            return Hold.SHADOW;
        }
        if (namesNoTarget(selected)) {
            return Hold.NO_TARGET;
        }
        return sinks.containsKey(selected) ? Hold.NONE : Hold.MISSING_TARGET;
    }

    private static String describe(Hold hold, String selected) {
        return switch (hold) {
            case NONE -> "";
            case STOPPED -> "the master stop is engaged";
            case SHADOW -> "shadow mode is on, so decisions are only logged";
            case NO_TARGET ->
                "no command target is set, so decisions are only logged; set actuationSink to item to switch devices";
            case MISSING_TARGET ->
                "the command target '" + selected + "' is not installed, so decisions are only logged";
        };
    }

    /**
     * Logs whether the engine is switching devices, once per change.
     *
     * @param gate the shadow and master stop state
     * @param selected the sink id the site configured, blank for none
     */
    void report(ActuationGate gate, String selected) {
        Hold hold = holdOf(gate, selected);
        String note = describe(hold, selected);
        // the command target binds a moment after the engine and goes a moment before it; only a lasting absence
        // is news
        if (hold == Hold.MISSING_TARGET) {
            Instant now = clock.instant();
            Instant since = missingSince;
            if (since == null) {
                missingSince = now;
                since = now;
            }
            if (now.isBefore(since.plus(SINK_GRACE))) {
                logger.debug("Energy engine is not switching devices for now: {}", note);
                return;
            }
        } else {
            missingSince = null;
        }
        if (!Objects.equals(reported.getAndSet(note), note)) {
            if (note.isEmpty()) {
                logger.info("Energy engine is switching devices through the '{}' command target", selected);
            } else {
                logger.info("Energy engine is not switching devices: {}", note);
            }
        }
    }
}
