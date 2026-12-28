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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns the overrides a rule asked for into decisions. They sit on the level-gate rung of the constraint ladder at the
 * strongest priority, so they replace what the optimizing algorithms, a closed level gate and the limit of a capacity
 * tariff would have done, while an electrical limit and a device protection (minimum on or off time) still outrank them
 * and the electrical-limit floor
 * still trims what does not fit.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { EnergyAlgorithm.class, EnergyOverrides.class })
public class OverrideAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm, EnergyOverrides {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "override";

    /** The priority override decisions carry, stronger than every other algorithm's. */
    public static final int PRIORITY = -1000;

    /** What an override's decision reason starts with. */
    public static final String REASON_PREFIX = "override by rule";

    private final Logger logger = LoggerFactory.getLogger(OverrideAlgorithm.class);
    private final Clock clock;
    private final Map<String, OverrideInfo> active = new ConcurrentHashMap<>();

    /** Creates the algorithm on the system clock. */
    public OverrideAlgorithm() {
        this(Clock.systemUTC());
    }

    OverrideAlgorithm(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public OverrideInfo override(String participantId, ControlAction action, Duration duration, String reason) {
        if (participantId.isBlank()) {
            throw new IllegalArgumentException("participantId must not be blank");
        }
        if (duration.isNegative() || duration.isZero() || duration.compareTo(MAXIMUM_DURATION) > 0) {
            throw new IllegalArgumentException("duration must be positive and at most " + MAXIMUM_DURATION.toHours()
                    + " hours but was " + duration);
        }
        OverrideInfo info = new OverrideInfo(participantId, action, clock.instant().plus(duration), reason);
        active.put(participantId, info);
        logger.info("Override of '{}': {} for {} ({})", participantId, action.describe(), duration, reason);
        return info;
    }

    @Override
    public boolean release(String participantId) {
        boolean released = active.remove(participantId) != null;
        if (released) {
            logger.info("Override of '{}' released", participantId);
        }
        return released;
    }

    @Override
    public List<OverrideInfo> overrides() {
        Instant now = clock.instant();
        purge(now);
        List<OverrideInfo> all = new ArrayList<>(active.values());
        all.sort(Comparator.comparing(OverrideInfo::participantId));
        return List.copyOf(all);
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        Instant now = context.timestamp();
        purge(now);
        List<Decision> decisions = new ArrayList<>();
        for (OverrideInfo info : active.values()) {
            if (!context.participants().containsKey(info.participantId())) {
                continue;
            }
            String reason = info.reason().isBlank() ? REASON_PREFIX : REASON_PREFIX + ": " + info.reason();
            decisions.add(
                    new Decision(info.participantId(), info.action(), ID, PRIORITY, DecisionKind.LEVEL_GATE, reason));
        }
        return decisions;
    }

    private void purge(Instant now) {
        active.values().removeIf(info -> {
            boolean lapsed = !info.expiresAt().isAfter(now);
            if (lapsed) {
                logger.info("Override of '{}' expired", info.participantId());
            }
            return lapsed;
        });
    }
}
