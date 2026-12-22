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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.energy.events.EnergyEventFactory;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.energy.events.dto.StaleReadingDTO;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The engine's outward voice: it turns a finished cycle into events and posts them. This is the
 * only class in this bundle that holds an {@link EventPublisher}, and it can post exactly two
 * things - an {@link org.openhab.core.energy.events.EnergyDecisionEvent} and an {@link
 * org.openhab.core.energy.events.EnergyCycleEvent}, both of them this bundle's own.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class CycleEventReporter {

    private final Logger logger = LoggerFactory.getLogger(CycleEventReporter.class);

    private final Map<String, String> lastDecisionLines = new ConcurrentHashMap<>();

    private volatile String lastCycleLine = "";
    private volatile @Nullable EventPublisher publisher;

    /** Installs the event publisher, or removes it. */
    void setPublisher(@Nullable EventPublisher eventPublisher) {
        publisher = eventPublisher;
    }

    /** Tells whether anything is listening at all. */
    boolean isPublishing() {
        return publisher != null;
    }

    /**
     * Publishes what a finished cycle decided: one event per decision whose outcome changed, and
     * one summarising the cycle whenever the summary changed or a decision was published.
     */
    void report(CycleOutcome outcome, Map<String, String> gaps) {
        EventPublisher target = publisher;
        if (target == null) {
            return;
        }
        boolean anyDecision = false;
        for (DecisionOutcome decisionOutcome : outcome.outcomes()) {
            EnergyDecisionDTO decision = decisionOf(decisionOutcome, outcome);
            if (isNew(decisionOutcome.decision(), render(decision))) {
                post(target, EnergyEventFactory.createDecisionEvent(decision));
                anyDecision = true;
            }
        }
        EnergyCycleDTO cycle = cycleOf(outcome, gaps);
        String line = render(cycle);
        boolean cycleChanged = !line.equals(lastCycleLine);
        lastCycleLine = line;
        if (cycleChanged || anyDecision) {
            post(target, EnergyEventFactory.createCycleEvent(cycle));
        }
    }

    /**
     * Forgets every participant outside the given set, so that a device which leaves the site and
     * comes back is reported again rather than silently suppressed, and the memory cannot grow
     * without bound.
     */
    void retainParticipants(Set<String> participantIds) {
        lastDecisionLines.keySet().removeIf(key -> !participantIds.contains(key.substring(0, key.indexOf('\n'))));
    }

    /**
     * Records what the engine concluded about one participant from one algorithm, and says whether
     * that differs from what it last concluded.
     */
    private boolean isNew(Decision decision, String line) {
        return !Objects.equals(lastDecisionLines.put(decision.participantId() + "\n" + decision.algorithmId(), line),
                line);
    }

    /**
     * Posts an event, and treats a failure to do so as a reporting problem rather than a cycle
     * problem.
     */
    private void post(EventPublisher target, Event event) {
        try {
            target.post(event);
        } catch (RuntimeException e) {
            logger.debug("Could not publish {}: {}", event.getType(), e.getMessage());
        }
    }

    /** Builds the payload describing one decision and its outcome. */
    static EnergyDecisionDTO decisionOf(DecisionOutcome decisionOutcome, CycleOutcome outcome) {
        Decision decision = decisionOutcome.decision();
        Decision proposed = decisionOutcome.original();
        EnergyDecisionDTO dto = new EnergyDecisionDTO();
        dto.participantId = decision.participantId();
        dto.algorithmId = decision.algorithmId();
        dto.priority = decision.priority();
        dto.kind = decision.kind().name();
        dto.status = decisionOutcome.status().name();
        dto.action = decision.action().describe();
        dto.trimmedFrom = proposed == null ? null : proposed.action().describe();
        dto.reason = decisionOutcome.detail();
        dto.reasonCode = decision.reasonCode().isEmpty() ? null : decision.reasonCode();
        dto.reasonParams = decision.reasonParams().isEmpty() ? null : new LinkedHashMap<>(decision.reasonParams());
        dto.cycle = outcome.context().timestamp().toString();
        dto.shadow = outcome.shadow();
        return dto;
    }

    /** Builds the payload summarising one cycle. */
    static EnergyCycleDTO cycleOf(CycleOutcome outcome, Map<String, String> gaps) {
        EnergyCycleDTO dto = new EnergyCycleDTO();
        dto.timestamp = outcome.context().timestamp().toString();
        dto.level = outcome.context().level().name();
        dto.shadow = outcome.shadow();
        dto.stopped = outcome.stopped();
        dto.measurementsStale = outcome.context().measurementsStale();
        dto.staleReadings = outcome.context().staleReadings().stream().map(CycleEventReporter::staleOf).toList();
        dto.participants = outcome.context().participants().size();
        Map<String, Integer> counts = new TreeMap<>();
        for (DecisionOutcome decisionOutcome : outcome.outcomes()) {
            counts.merge(decisionOutcome.status().name(), 1, Integer::sum);
        }
        dto.outcomes = counts;
        dto.participantGaps = new TreeMap<>(gaps);
        return dto;
    }

    private static StaleReadingDTO staleOf(StaleReading reading) {
        StaleReadingDTO dto = new StaleReadingDTO();
        dto.item = reading.itemName();
        dto.participantId = reading.participantId();
        dto.role = reading.role().name();
        dto.phase = reading.phase();
        Instant lastUpdate = reading.lastUpdate();
        dto.lastUpdate = lastUpdate == null ? null : lastUpdate.toString();
        Duration allowed = reading.allowedAge();
        dto.allowedAgeSeconds = allowed == null ? null : allowed.toSeconds();
        dto.neverUpdated = reading.neverUpdated();
        dto.noValue = reading.noValue();
        return dto;
    }

    /** Renders a decision to the string the deduplication compares. */
    private static String render(EnergyDecisionDTO decision) {
        return decision.status + "|" + decision.action + "|" + decision.trimmedFrom + "|" + decision.kind + "|"
                + decision.priority + "|" + decision.shadow + "|" + decision.reason + "|" + decision.reasonCode;
    }

    /**
     * Renders a cycle summary to the string the deduplication compares; the timestamp is left out
     * because it changes every cycle.
     */
    private static String render(EnergyCycleDTO cycle) {
        return cycle.level + "|" + cycle.shadow + "|" + cycle.stopped + "|" + cycle.measurementsStale + "|"
                + cycle.participants + "|" + cycle.outcomes + "|" + cycle.participantGaps + "|"
                + cycle.staleReadings.stream().map(reading -> reading.item + "@" + reading.lastUpdate).toList();
    }
}
