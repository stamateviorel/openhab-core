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

import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * Everything one evaluation cycle produced: the snapshot it ran against and the fate of every
 * proposal. The engine returns it from each cycle so that a caller can compare a shadow run against
 * an existing automation without reading log lines.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record CycleOutcome(EnergyContext context, List<DecisionOutcome> outcomes, boolean shadow, boolean stopped) {

    public CycleOutcome {
        outcomes = List.copyOf(outcomes);
    }

    public List<Decision> applied() {
        return withStatus(DecisionStatus.APPLIED);
    }

    public List<Decision> shadowed() {
        return withStatus(DecisionStatus.SHADOWED);
    }

    public List<Decision> withStatus(DecisionStatus status) {
        return outcomes.stream().filter(outcome -> outcome.status() == status).map(DecisionOutcome::decision).toList();
    }

    public Optional<DecisionOutcome> forParticipant(String participantId) {
        return outcomes.stream().filter(outcome -> outcome.decision().participantId().equals(participantId))
                .findFirst();
    }
}
