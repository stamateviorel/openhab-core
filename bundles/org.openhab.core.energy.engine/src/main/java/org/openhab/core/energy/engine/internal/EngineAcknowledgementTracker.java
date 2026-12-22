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
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.internal.common.Durations;
import org.openhab.core.energy.engine.internal.support.EngineUnits;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The core-owned acknowledgement window: the engine remembers what it last sent to each participant
 * and does not send it again until the participant reports the commanded value, or until the window
 * runs out. This is what keeps a device whose reported state lags its command - an OCPP charger
 * with {@code autoupdate="false"}, whose current-limit Item only changes once the charger has
 * confirmed the SetChargingProfile - from being commanded again on every cycle. A command still
 * outstanding for a participant suppresses an identical decision; a different one is suppressed only
 * when configured to. A command is acknowledged when the reported state matches it within the
 * participant's tolerance, and lapses when its window passes. A hold is never recorded.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EngineAcknowledgementTracker implements AcknowledgementTracker {

    /** The id under which this tracker is selected in configuration. */
    public static final String ID = "engine";

    private final Logger logger = LoggerFactory.getLogger(EngineAcknowledgementTracker.class);

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Duration defaultWindow;
    private final boolean suppressChangedCommands;

    /** Creates the tracker. */
    public EngineAcknowledgementTracker(Duration defaultWindow, boolean suppressChangedCommands) {
        this.defaultWindow = defaultWindow;
        this.suppressChangedCommands = suppressChangedCommands;
    }

    /**
     * Returns the action unless the participant already reports it, so that a floor does not turn into one
     * identical command per cycle.
     */
    static Optional<ControlAction> unlessReported(ParticipantState state, ControlAction action) {
        String reported = state.reportedState();
        return reported != null && reportsExactly(action, reported) ? Optional.empty() : Optional.of(action);
    }

    /**
     * Tells whether a participant reporting this state has carried out exactly this action, under
     * the same unit-aware comparison the acknowledgement window uses and with no tolerance band.
     */
    public static boolean reportsExactly(ControlAction action, String reportedState) {
        return matches(action, reportedState, null);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public void observe(EnergyContext context) {
        Instant now = context.timestamp();
        for (Map.Entry<String, Pending> entry : Map.copyOf(pending).entrySet()) {
            String participantId = entry.getKey();
            Pending outstanding = entry.getValue();
            ParticipantState state = context.participants().get(participantId);
            AcknowledgementTerms terms = termsFor(state);
            String reported = state == null ? null : state.reportedState();
            if (reported != null && matches(outstanding.action(), reported, terms.tolerance())) {
                pending.remove(participantId);
                logger.trace("Participant '{}' acknowledged {}", participantId, outstanding.action().describe());
            } else if (now.isAfter(outstanding.sentAt().plus(terms.window()))) {
                pending.remove(participantId);
                logger.debug(
                        "Acknowledgement window of {} expired for participant '{}' and command {}; the command lapses "
                                + "and control resumes",
                        Durations.describe(terms.window()), participantId, outstanding.action().describe());
            }
        }
    }

    @Override
    public boolean isSuppressed(Decision decision, EnergyContext context) {
        Pending outstanding = pending.get(decision.participantId());
        if (outstanding == null) {
            return false;
        }
        if (outstanding.action().equals(decision.action())) {
            return true;
        }
        // an electrical limit that stops or switches off is never held back behind another command
        return suppressChangedCommands && !(decision.kind() == DecisionKind.ELECTRICAL_LIMIT
                && (decision.action() instanceof ControlAction.Stop
                        || decision.action() instanceof ControlAction.Switch onOff && !onOff.on()));
    }

    @Override
    public void recordDispatch(Decision decision, Instant at) {
        if (decision.action() instanceof ControlAction.Hold) {
            return;
        }
        pending.put(decision.participantId(), new Pending(decision.action(), at));
    }

    @Override
    public Set<String> pendingParticipants() {
        return Set.copyOf(pending.keySet());
    }

    @Override
    public void reset() {
        pending.clear();
    }

    @Override
    public void adopt(AcknowledgementTracker previous) {
        if (previous instanceof EngineAcknowledgementTracker engineTracker && !equals(engineTracker)) {
            pending.putAll(engineTracker.pending);
            logger.trace("Carried {} outstanding command(s) over to the rebuilt acknowledgement tracker",
                    engineTracker.pending.size());
        }
    }

    @Override
    public @Nullable ControlAction outstanding(String participantId) {
        Pending outstanding = pending.get(participantId);
        return outstanding == null ? null : outstanding.action();
    }

    /**
     * Returns the acknowledgement terms in force for a participant: its own declared window and
     * tolerance band where it declares them, this tracker's defaults where it does not.
     */
    private AcknowledgementTerms termsFor(@Nullable ParticipantState state) {
        return state == null ? new AcknowledgementTerms(defaultWindow, null)
                : AcknowledgementTerms.declaredBy(state.participant(), defaultWindow);
    }

    /**
     * Tests whether a reported state matches a command, under a unit-aware comparison and an
     * optional absolute tolerance band.
     */
    private static boolean matches(ControlAction action, String reported, @Nullable QuantityType<?> tolerance) {
        return switch (action) {
            case ControlAction.Switch on -> reported.trim().equalsIgnoreCase(on.on() ? "ON" : "OFF");
            case ControlAction.SetMode mode -> reported.trim().equalsIgnoreCase(mode.mode());
            case ControlAction.SetPower power ->
                matches(reported, EngineUnits.watts(power.power()), Units.WATT, bandIn(tolerance, EngineUnits::watts));
            case ControlAction.SetCurrent current -> matches(reported, EngineUnits.amperes(current.current()),
                    Units.AMPERE, bandIn(tolerance, EngineUnits::amperes));
            case ControlAction.Stop stop -> EngineUnits.isZero(reported);
            case ControlAction.Hold hold -> true;
        };
    }

    /** Converts a declared tolerance band into the unit the comparison is made in. */
    private static @Nullable Double bandIn(@Nullable QuantityType<?> band,
            Function<QuantityType<?>, OptionalDouble> conversion) {
        if (band == null) {
            return null;
        }
        OptionalDouble converted = conversion.apply(band);
        return converted.isPresent() ? converted.getAsDouble() : null;
    }

    /** Compares a reported state against a commanded figure. */
    private static boolean matches(String reported, OptionalDouble commanded, Unit<?> unit,
            @Nullable Double tolerance) {
        OptionalDouble observed = EngineUnits.parse(reported, unit);
        return commanded.isPresent() && observed.isPresent()
                && EngineUnits.acknowledges(observed.getAsDouble(), commanded.getAsDouble(), tolerance);
    }

    /**
     * One outstanding command.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Pending(ControlAction action, Instant sentAt) {
    }
}
