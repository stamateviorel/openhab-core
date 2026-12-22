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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.ProtectionHistory;
import org.openhab.core.energy.engine.internal.support.EngineOwnedAlgorithm;
import org.openhab.core.energy.engine.internal.support.EngineProhibitions;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Turns the Simple-consumer protection parameters into decisions: a device off longer than {@code
 * maxOff} is switched on, one on longer than {@code maxOn} is switched off, one on for less than
 * {@code minOn} is kept on, and one off for less than {@code minOff} is kept off. The last two
 * propose the state the device is already in, and conflict resolution lets that proposal outrank any
 * optimizer proposal for the same participant by {@link ConstraintLadder}.
 *
 * <p>
 * The elapsed time comes from {@link ParticipantState#protectionElapsed}: the Item's own last state
 * change, or the first observation of the participant where that history cannot be read. Such a
 * participant is reported as protection-unknown. The engine keeps no protection timers.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class)
public class DeviceProtectionAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "device-protection";

    /** The priority protection decisions carry. */
    public static final int PRIORITY = 0;

    private final Logger logger = LoggerFactory.getLogger(DeviceProtectionAlgorithm.class);

    private final Set<String> protectionUnknown = ConcurrentHashMap.newKeySet();

    /**
     * Which condition each protection-unknown participant is in, so the report can say whether the
     * site has anything to fix.
     */
    private final Map<String, ProtectionHistory> conditions = new ConcurrentHashMap<>();

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        List<Decision> decisions = new ArrayList<>();
        Map<String, ProtectionHistory> unknownThisCycle = new TreeMap<>();
        for (ParticipantState state : context.consumers()) {
            Optional<EnergyConsumer> maybeConsumer = state.consumer();
            if (maybeConsumer.isEmpty()) {
                continue;
            }
            EnergyConsumer consumer = maybeConsumer.get();
            if (!(consumer.profile() instanceof SimpleProfile profile)) {
                continue;
            }
            if (EngineProhibitions.isHandsOff(state)) {
                continue;
            }
            if (state.protectionHistoryUnknown() && profile.declaresProtections()) {
                unknownThisCycle.put(state.id(), state.protectionHistory());
            }
            Optional<Duration> maybeElapsed = state.protectionElapsed(context.timestamp());
            if (maybeElapsed.isEmpty()) {
                continue;
            }
            protect(consumer, profile, state.isReportedOn(), maybeElapsed.get()).ifPresent(decisions::add);
        }
        report(unknownThisCycle);
        return decisions;
    }

    /** Returns the participants whose protections run on the first-observation fallback clock. */
    public Set<String> protectionUnknown() {
        return Set.copyOf(protectionUnknown);
    }

    /**
     * Publishes the protection-unknown set, logging only what changed so that a permanently
     * unpersisted Item does not produce one line per cycle.
     */
    private void report(Map<String, ProtectionHistory> unknown) {
        conditions.keySet().retainAll(unknown.keySet());
        conditions.putAll(unknown);
        if (protectionUnknown.equals(unknown.keySet())) {
            return;
        }
        Set<String> appeared = new TreeSet<>(unknown.keySet());
        appeared.removeAll(protectionUnknown);
        Set<String> cleared = new TreeSet<>(protectionUnknown);
        cleared.removeAll(unknown.keySet());
        protectionUnknown.retainAll(unknown.keySet());
        protectionUnknown.addAll(unknown.keySet());
        if (!appeared.isEmpty()) {
            Set<String> fixable = new TreeSet<>();
            Set<String> harmless = new TreeSet<>();
            appeared.forEach(
                    id -> (conditions.getOrDefault(id, ProtectionHistory.UNDETERMINED).isFixable() ? fixable : harmless)
                            .add(id));
            if (!fixable.isEmpty()) {
                logger.warn("Protections declared for {} but nothing is keeping the state history of those Items; "
                        + "their elapsed time is measured from the first cycle that observed them and starts over on "
                        + "every restart. Persist those Items with restoreOnStartup to close it.", fixable);
            }
            if (!harmless.isEmpty()) {
                logger.debug("Protections declared for {} and no state change has been observed for those Items yet; "
                        + "their elapsed time is measured from the first cycle that observed them until the devices "
                        + "next change state. Nothing is misconfigured.", harmless);
            }
        }
        if (!cleared.isEmpty()) {
            logger.info("The state history of {} is readable again; their protections are back on device history",
                    cleared);
        }
    }

    /** Applies the four protection rules to one consumer. */
    private Optional<Decision> protect(EnergyConsumer consumer, SimpleProfile profile, boolean running,
            Duration elapsed) {
        return DeclaredProtections.due(profile, running, elapsed)
                .map(protection -> decision(consumer, protection.action(), protection.reason()));
    }

    private Decision decision(EnergyConsumer consumer, ControlAction action, @Nullable String reason) {
        return new Decision(consumer.id(), action, ID, PRIORITY, DecisionKind.DEVICE_PROTECTION,
                reason == null ? "device protection" : reason);
    }
}
