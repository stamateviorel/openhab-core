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
package org.openhab.core.energy.planning.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.ReasonDetail;
import org.openhab.core.energy.window.Slot;

/**
 * The starts an algorithm has planned, one per consumer, as the last cycle worked them out.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class PlannedStarts {

    /**
     * How long a planned start is reported without a cycle confirming it. A consumer the planner stops being asked
     * about, because its mode changed or it left the site, drops out after this.
     */
    static final Duration STALE_AFTER = Duration.ofMinutes(15);

    /** How long after its moment a planned start is still taken. */
    static final Duration REACHED_WITHIN = Duration.ofMinutes(5);

    /**
     * One planned start.
     *
     * @param latest whether the start is only the latest moment it can start
     * @param slots the slots it is planned to run in, empty when none were picked
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Start(Instant plannedAt, Instant start, boolean latest, @Nullable Instant deadline, String reason,
            ReasonDetail detail, List<Slot> slots) {
    }

    private final String algorithmId;
    private final Map<String, Start> starts = new ConcurrentHashMap<>();
    private final Map<String, ReasonDetail> details = new ConcurrentHashMap<>();

    PlannedStarts(String algorithmId) {
        this.algorithmId = algorithmId;
    }

    void plan(String consumerId, Start start) {
        starts.put(consumerId, start);
    }

    /** Records why the consumer is started now, which is also its planned start. */
    void startNow(String consumerId, Instant now, @Nullable Instant deadline, String reason, ReasonDetail detail,
            List<Slot> slots) {
        details.put(consumerId, detail);
        starts.put(consumerId, new Start(now, now, false, deadline, reason, detail, slots));
    }

    void forget(String consumerId) {
        starts.remove(consumerId);
        details.remove(consumerId);
    }

    ReasonDetail detail(String consumerId) {
        return details.getOrDefault(consumerId, ReasonDetail.NONE);
    }

    void retain(Set<String> ids) {
        starts.keySet().retainAll(ids);
        details.keySet().retainAll(ids);
    }

    @Nullable
    Start get(String consumerId) {
        return starts.get(consumerId);
    }

    /**
     * Returns the start that was planned for a moment which has now come, or null. It is to be taken as planned:
     * choosing again at that very moment can move it on to a later time that is better by next to nothing.
     */
    @Nullable
    Start reached(String consumerId, Instant now, Instant deadline) {
        Start planned = starts.get(consumerId);
        boolean due = planned != null && !planned.latest() && deadline.equals(planned.deadline())
                && planned.start().isAfter(planned.plannedAt()) && !now.isBefore(planned.start())
                && now.isBefore(planned.start().plus(REACHED_WITHIN));
        return due ? planned : null;
    }

    void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
        starts.forEach((id, start) -> {
            if (start.plannedAt().plus(STALE_AFTER).isBefore(now) || !start.start().isBefore(until)) {
                return;
            }
            EnergyPlanDTO.PlannedStart dto = new EnergyPlanDTO.PlannedStart();
            dto.participantId = id;
            dto.algorithmId = algorithmId;
            dto.start = (start.start().isBefore(now) ? now : start.start()).toString();
            dto.latest = start.latest();
            Instant deadline = start.deadline();
            dto.deadline = deadline == null ? null : deadline.toString();
            dto.reason = start.reason();
            dto.reasonCode = start.detail().code();
            dto.reasonParams = start.detail().params().isEmpty() ? null : new LinkedHashMap<>(start.detail().params());
            for (Slot slot : start.slots()) {
                EnergyPlanDTO.Span span = new EnergyPlanDTO.Span();
                span.start = slot.start().toString();
                span.end = slot.end().toString();
                dto.slots.add(span);
            }
            plan.starts.add(dto);
        });
    }
}
