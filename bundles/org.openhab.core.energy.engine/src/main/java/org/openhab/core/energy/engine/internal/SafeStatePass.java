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

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Freeze and floor: what the engine does while a reading it counts as a safety input is stale. Every
 * action here is a reduction, so nothing can push the site past a limit. Increases are refused in
 * {@link ElectricalLimitFloor}; this pass floors what is already running. A setpoint consumer running
 * above its declared minimum drops to it, one at or below it is left alone, and one whose setpoint
 * cannot be read is left alone. A mode consumer drops to its most restricted mode. A Simple load is
 * switched off.
 *
 * <p>
 * A Simple load inside its declared minimum runtime is held rather than shed. A program that is
 * already running is never interrupted, and a consumer marked hands-off is never touched, though its
 * draw still counts against the limits. A decision this cycle that keeps a participant above its
 * floor is replaced by the floor, unless it is an electrical limit or a device protection, the two
 * rungs the electrical floor lets through a stale reading. A hold is such a decision when what the
 * participant reports is above its floor. Decisions made here carry
 * {@link DecisionKind#ELECTRICAL_LIMIT}, the strongest rung.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SafeStatePass {

    /** The algorithm id the safe state's own decisions carry. */
    public static final String ID = "safe-state";

    /**
     * The priority of those decisions: the strongest available, since nothing may outbid a degraded
     * safety input.
     */
    public static final int PRIORITY = 0;

    private final Logger logger = LoggerFactory.getLogger(SafeStatePass.class);

    private final PowerEstimator estimator;

    /** Creates the pass at the default nominal voltage. */
    public SafeStatePass() {
        this(new PowerEstimator(EnergyEngineConfiguration.DEFAULT_NOMINAL_VOLTAGE));
    }

    /** Creates the pass. */
    public SafeStatePass(PowerEstimator estimator) {
        this.estimator = estimator;
    }

    /** Floors every steered participant the cycle has not already decided about. */
    public List<ElectricalLimitFloor.Admission> apply(EnergyContext context,
            List<ElectricalLimitFloor.Admission> floored) {
        return apply(context, floored, decision -> false);
    }

    /**
     * Floors every steered participant the cycle has not already decided about. A decision that will only be logged
     * leaves its participant undecided.
     *
     * @param context the snapshot of the cycle
     * @param floored what the electrical-limit floor admitted
     * @param onlyLogged tells whether the gate holds a decision back while it lets the floor for the same
     *            participant through
     * @return the admissions, with the floor in place of or next to them
     */
    List<ElectricalLimitFloor.Admission> apply(EnergyContext context, List<ElectricalLimitFloor.Admission> floored,
            Predicate<Decision> onlyLogged) {
        if (!context.measurementsStale()) {
            return floored;
        }
        String reason = reason(context);
        Set<String> decided = new HashSet<>();
        List<ElectricalLimitFloor.Admission> result = new ArrayList<>();
        for (ElectricalLimitFloor.Admission admission : floored) {
            Decision decision = admission.decision();
            Decision original = admission.original();
            if (onlyLogged.test(decision) || original != null && onlyLogged.test(original)) {
                result.add(admission);
                continue;
            }
            decided.add(decision.participantId());
            ParticipantState state = context.participants().get(decision.participantId());
            if (state == null || decision.kind() == DecisionKind.ELECTRICAL_LIMIT
                    || decision.kind() == DecisionKind.DEVICE_PROTECTION
                    || EngineProhibitions.isExemptFromShedding(state)) {
                result.add(admission);
                continue;
            }
            Optional<ControlAction> floor = decision.action() instanceof ControlAction.Hold ? floorOf(state, context)
                    : floorTarget(state, context).filter(target -> isAbove(state, decision.action(), target));
            result.add(floor.isEmpty() ? admission
                    : new ElectricalLimitFloor.Admission(decision(context, state, floor.get(), reason), decision,
                            reason + ", so the floor replaces it"));
        }
        for (ParticipantState state : context.consumers()) {
            if (decided.contains(state.id()) || EngineProhibitions.isExemptFromShedding(state)) {
                continue;
            }
            floorOf(state, context).ifPresent(action -> result
                    .add(new ElectricalLimitFloor.Admission(decision(context, state, action, reason), null, reason)));
        }
        return result;
    }

    /**
     * Returns the action that floors one participant, or empty when it is already there, has
     * nothing to be floored to, or a declared protection is holding it.
     */
    private Optional<ControlAction> floorOf(ParticipantState state, EnergyContext context) {
        Optional<EnergyConsumer> maybeConsumer = state.consumer();
        if (maybeConsumer.isEmpty()) {
            return Optional.empty();
        }
        return switch (maybeConsumer.get().profile()) {
            case ControllableProfile controllable -> floorSetpoint(state, controllable);
            case ModeControllableProfile modes ->
                EngineAcknowledgementTracker.unlessReported(state, ControlAction.mode(modes.mostRestricted()));
            case SimpleProfile simple -> switchOff(state, context);
            // a program that has not started is not started: the floor refuses every increase
            case BatchProfile batch -> Optional.empty();
        };
    }

    /**
     * Returns the floor of a participant whatever it reports: its minimum, its most restricted mode,
     * or off unless a protection holds it.
     */
    private Optional<ControlAction> floorTarget(ParticipantState state, EnergyContext context) {
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty()) {
            return Optional.empty();
        }
        return switch (consumer.get().profile()) {
            case ControllableProfile controllable -> EngineUnits.minimumAction(controllable);
            case ModeControllableProfile modes -> Optional.of(ControlAction.mode(modes.mostRestricted()));
            case SimpleProfile simple ->
                EngineProhibitions.protectionHolding(state, context).isPresent() ? Optional.empty()
                        : Optional.of(ControlAction.off());
            case BatchProfile batch -> Optional.empty();
        };
    }

    /** Tells whether an action keeps a participant above the floor it would be sent to. */
    private boolean isAbove(ParticipantState state, ControlAction action, ControlAction floor) {
        if (action instanceof ControlAction.Stop || action instanceof ControlAction.Switch onOff && !onOff.on()) {
            return false;
        }
        if (action instanceof ControlAction.SetMode mode && floor instanceof ControlAction.SetMode restricted) {
            return !mode.mode().equalsIgnoreCase(restricted.mode());
        }
        OptionalDouble load = estimator.loadWatts(state, action);
        OptionalDouble floorLoad = estimator.loadWatts(state, floor);
        return load.isEmpty() || floorLoad.isEmpty()
                || load.getAsDouble() > floorLoad.getAsDouble() + EngineUnits.EPSILON;
    }

    /**
     * Floors a setpoint consumer at its minimum when it runs above it, and never raises one below
     * it.
     */
    private Optional<ControlAction> floorSetpoint(ParticipantState state, ControllableProfile profile) {
        OptionalDouble min = EngineUnits.minimumSetpoint(profile);
        OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
        if (min.isEmpty() || reported.isEmpty() || reported.getAsDouble() <= min.getAsDouble()) {
            return Optional.empty();
        }
        return Optional.of(EngineUnits.setpoint(profile, min.getAsDouble()));
    }

    /**
     * Switches a Simple load off unless a declared device protection is currently holding it on.
     */
    private Optional<ControlAction> switchOff(ParticipantState state, EnergyContext context) {
        if (!state.isReportedOn()) {
            return Optional.empty();
        }
        Optional<String> held = EngineProhibitions.protectionHolding(state, context);
        if (held.isPresent()) {
            logger.debug("Holding '{}' on while the safety input is stale: {}", state.id(), held.get());
            return Optional.empty();
        }
        return Optional.of(ControlAction.off());
    }

    private Decision decision(EnergyContext context, ParticipantState state, ControlAction action, String reason) {
        List<String> stale = context.staleReadings().stream().map(StaleReading::itemName).distinct().toList();
        return new Decision(state.id(), action, ID, PRIORITY, DecisionKind.ELECTRICAL_LIMIT,
                reason + ", so the site is frozen and floored")
                .withReasonCode(ReasonCodes.SAFE_STATE, Map.of("staleItems", stale));
    }

    /** Names the stale inputs, so the user can see which reading to look at. */
    static String reason(EnergyContext context) {
        List<StaleReading> readings = context.staleReadings();
        if (readings.isEmpty()) {
            return "a safety input is stale";
        }
        String names = readings.stream().map(SafeStatePass::describe).distinct().collect(Collectors.joining(", "));
        return (readings.size() == 1 ? "safety input " : "safety inputs ") + names
                + (readings.size() == 1 ? " is stale" : " are stale");
    }

    private static String describe(StaleReading reading) {
        String what = reading.itemName();
        if (reading.noValue()) {
            return what + " (no value)";
        }
        Instant last = reading.lastUpdate();
        return last == null ? what + " (never updated)" : what + " (last update " + last + ")";
    }
}
