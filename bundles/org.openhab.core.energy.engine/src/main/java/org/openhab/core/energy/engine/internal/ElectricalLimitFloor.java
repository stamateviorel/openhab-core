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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.types.QuantityType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The runtime floor beneath every plan: no cycle may dispatch the site past its declared total
 * budget or past the headroom of a phase, whatever the algorithm proposed and whichever algorithm
 * proposed it. Decisions arrive in {@link ConstraintLadder#STRENGTH_ORDER} and claim headroom from
 * the strongest down, so an overload is resolved from the worst priority up. What happens to a load
 * once reached depends on its shape. A continuous setpoint is trimmed to the largest value that
 * fits, rounded down to the step, if that is still at or above the declared minimum. A switch, or a
 * trim below the minimum, is deferred; deferring a running Simple load switches it off unless a
 * device protection holds it, and a running setpoint consumer declared to stop below its minimum is
 * stopped. A running program and a hands-off consumer are never touched, and their draw is booked
 * first.
 *
 * <p>
 * A participant is booked at the larger of its declared figure and its live measurement while it
 * runs, and at its declared figure otherwise. A consumer already running books its draw before the
 * first decision, and the booking is replaced when a decision for it is committed. While a safety
 * input is stale every increase is deferred except a device-protection decision, because a stale
 * reading is an unknown rather than a known overload. Watts are site load under the sign convention
 * of {@link SignConvention}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ElectricalLimitFloor {

    /**
     * The algorithm id of the decisions the floor makes itself, such as the switch-off or stop that
     * stands in for a deferral.
     */
    public static final String ID = "electrical-limits";

    private static final double ROUNDING_TOLERANCE = 1e-6;

    private final Logger logger = LoggerFactory.getLogger(ElectricalLimitFloor.class);

    private final PowerEstimator estimator;
    private final double currentStep;
    private final double powerStep;

    /** Creates the floor with the default setpoint steps. */
    public ElectricalLimitFloor(PowerEstimator estimator) {
        this(estimator, SteeringSettings.DEFAULT_CURRENT_STEP, SteeringSettings.DEFAULT_POWER_STEP);
    }

    /** Creates the floor. */
    public ElectricalLimitFloor(PowerEstimator estimator, double currentStep, double powerStep) {
        this.estimator = estimator;
        this.currentStep = currentStep;
        this.powerStep = powerStep;
    }

    /** Applies the floor to one cycle's conflict-resolved decisions. */
    public Result apply(EnergyContext context, List<Decision> ordered) {
        Ledger ledger = new Ledger(context);
        List<Admission> admitted = new ArrayList<>();
        List<DecisionOutcome> rejected = new ArrayList<>();

        for (Decision decision : ordered) {
            ParticipantState state = context.participants().get(decision.participantId());
            if (state == null) {
                rejected.add(
                        DecisionOutcome.of(decision, DecisionStatus.REJECTED, "participant is not part of this cycle"));
                continue;
            }
            if (EngineProhibitions.isExemptFromShedding(state)) {
                // already booked by the ledger; the ladder forbids the floor from touching it
                admitted.add(new Admission(decision, null, exemptionReason(state) + ", booked but never trimmed"));
                continue;
            }
            OptionalDouble estimate = bookedWatts(state, decision.action());
            if (context.measurementsStale() && increasesLoad(state, estimate)
                    && decision.kind() != DecisionKind.DEVICE_PROTECTION) {
                rejected.add(DecisionOutcome.of(decision, DecisionStatus.DEFERRED,
                        "safety measurements are stale, load increases are refused until they return"));
                continue;
            }
            if (estimate.isEmpty()) {
                logger.debug("Admitting {} without checking it against the budget: its power demand cannot be "
                        + "derived from the declaration", decision.describe());
                admitted.add(new Admission(decision, null, "demand unknown, not counted against the budget"));
                continue;
            }

            double watts = estimate.getAsDouble();
            if (watts <= 0) {
                ledger.commit(watts, state);
                admitted.add(new Admission(decision, null, ""));
                continue;
            }
            double allowed = ledger.headroomFor(state);
            if (watts <= allowed) {
                ledger.commit(watts, state);
                admitted.add(new Admission(decision, null, ""));
                continue;
            }
            Optional<ControlAction> trimmedAction = trim(state, decision.action(), allowed);
            if (trimmedAction.isEmpty()) {
                defer(context, ledger, decision, state, watts, allowed, admitted, rejected);
                continue;
            }
            Decision trimmed = decision.withAction(trimmedAction.get());
            double trimmedWatts = bookedWatts(state, trimmedAction.get()).orElse(0);
            ledger.commit(trimmedWatts, state);
            admitted.add(
                    new Admission(trimmed, decision, "trimmed to fit " + format(allowed) + " W of available headroom"));
        }
        return new Result(admitted, rejected);
    }

    /**
     * Defers a decision the floor has no headroom for, switching the participant off when deferring
     * a running load means exactly that, and refusing with a reason that names what the floor was
     * not allowed to shed.
     */
    private void defer(EnergyContext context, Ledger ledger, Decision decision, ParticipantState state, double watts,
            double allowed, List<Admission> admitted, List<DecisionOutcome> rejected) {
        String reason = "no headroom: needs " + format(watts) + " W, " + format(allowed) + " W available"
                + ledger.exemptNote();
        rejected.add(DecisionOutcome.of(decision, DecisionStatus.DEFERRED, reason));
        boolean alreadyOff = decision.action() instanceof ControlAction.Switch onOff && !onOff.on()
                || decision.action() instanceof ControlAction.Stop;
        if (alreadyOff) {
            return;
        }
        if (EngineProhibitions.isRunningStoppableSetpoint(state)) {
            ledger.release(state);
            Decision stop = new Decision(decision.participantId(), ControlAction.stop(), ID, decision.priority(),
                    DecisionKind.ELECTRICAL_LIMIT, "deferred by the electrical limit: " + reason);
            admitted.add(new Admission(stop, decision, "deferring a running setpoint consumer stops it"));
            return;
        }
        if (!state.isReportedOn()) {
            return;
        }
        Optional<String> held = EngineProhibitions.protectionHolding(state, context);
        if (held.isPresent()) {
            // a protection outranks the deferral: the load keeps running and its draw stays booked
            ledger.commit(Math.max(0, estimator.currentLoadWatts(state)), state);
            logger.debug("Not switching {} off to resolve the overload: {}", decision.participantId(), held.get());
            return;
        }
        // the load is being switched off, so the headroom it was pre-booked for is available to
        // what follows
        ledger.release(state);
        Decision off = new Decision(decision.participantId(), ControlAction.off(), ID, decision.priority(),
                DecisionKind.ELECTRICAL_LIMIT, "deferred by the electrical limit: " + reason);
        admitted.add(new Admission(off, decision, "deferring a running load switches it off"));
    }

    private String exemptionReason(ParticipantState state) {
        return EngineProhibitions.isRunningBatch(state) ? "a running batch programme is not interrupted"
                : "the participant is marked hands-off";
    }

    /**
     * Returns what the floor books for an action: the larger of the participant's declared figure
     * and its live measurement while it is running, and the declared figure while it is not.
     */
    private OptionalDouble bookedWatts(ParticipantState state, ControlAction action) {
        OptionalDouble declared = estimator.loadWatts(state, action);
        if (declared.isEmpty() || !state.isReportedOn() || !state.hasMeasurement()) {
            return declared;
        }
        double measured = estimator.currentLoadWatts(state);
        return measured > declared.getAsDouble() ? OptionalDouble.of(measured) : declared;
    }

    private boolean increasesLoad(ParticipantState state, OptionalDouble estimate) {
        return estimate.isEmpty() || estimate.getAsDouble() > estimator.currentLoadWatts(state);
    }

    private Optional<ControlAction> trim(ParticipantState state, ControlAction action, double allowedWatts) {
        if (allowedWatts <= 0) {
            return Optional.empty();
        }
        return switch (action) {
            case ControlAction.SetPower power -> trimPower(state, allowedWatts);
            case ControlAction.SetCurrent current -> trimCurrent(state, allowedWatts);
            case ControlAction.Switch onOff -> Optional.empty();
            case ControlAction.SetMode mode -> Optional.empty();
            case ControlAction.Stop stop -> Optional.empty();
            case ControlAction.Hold hold -> Optional.empty();
        };
    }

    private Optional<ControlAction> trimPower(ParticipantState state, double allowedWatts) {
        if (state.participant() instanceof EnergyProvider provider) {
            // a provider setpoint takes the sign of its own reading (SignConvention), and a battery
            // charging at 3 kW *is* 3 kW of load, so the setpoint that fits the remaining headroom
            // is the headroom itself; for a role whose positive direction is supply, fitting the
            // headroom means supplying that much
            double setpoint = provider.role() == ProviderRole.BATTERY ? allowedWatts : -allowedWatts;
            QuantityType<?> minPower = provider.minPower();
            OptionalDouble minimum = minPower == null ? OptionalDouble.empty() : EngineUnits.watts(minPower);
            if (minimum.isPresent() && setpoint < minimum.getAsDouble()) {
                return Optional.empty();
            }
            return Optional.of(ControlAction.watts(setpoint));
        }
        double watts = roundDown(allowedWatts, powerStep);
        OptionalDouble minimum = estimator.minimumLoadWatts(state);
        if (minimum.isPresent() && watts < minimum.getAsDouble()) {
            return Optional.empty();
        }
        return Optional.of(ControlAction.watts(watts));
    }

    private Optional<ControlAction> trimCurrent(ParticipantState state, double allowedWatts) {
        double wattsPerAmpere = estimator.nominalVoltage() * estimator.phaseCount(state);
        double amperes = roundDown(allowedWatts / wattsPerAmpere, currentStep);
        OptionalDouble minimum = estimator.minimumLoadWatts(state);
        if (minimum.isPresent() && amperes * wattsPerAmpere < minimum.getAsDouble() - ROUNDING_TOLERANCE) {
            return Optional.empty();
        }
        return Optional.of(ControlAction.amperes(amperes));
    }

    private static double roundDown(double value, double step) {
        return Math.floor(value / step + ROUNDING_TOLERANCE) * step;
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    /**
     * The running budget of one cycle: how much of the total and of each phase has been claimed so
     * far. Every running consumer is booked here, before the first decision is looked at.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private final class Ledger {

        private final ElectricalLimits limits;
        private final Map<Integer, Double> phaseUsed = new HashMap<>();
        private final List<String> exempt = new ArrayList<>();
        private final Map<String, Double> prebooked = new HashMap<>();
        private double totalUsed;
        private double exemptWatts;

        private Ledger(EnergyContext context) {
            limits = context.limits();
            totalUsed = context.uncontrolledLoadWatts();
            for (Integer phase : limits.phaseBudgets().keySet()) {
                phaseUsed.put(phase, context.uncontrolledPhaseWatts(phase));
            }
            for (ParticipantState state : context.consumers()) {
                if (EngineProhibitions.isExemptFromShedding(state)) {
                    double booked = Math.max(0, Math.max(estimator.currentLoadWatts(state),
                            state.isReportedOn() ? estimator.ratedLoadWatts(state).orElse(0) : 0));
                    exempt.add(state.id());
                    exemptWatts += booked;
                    book(booked, state);
                    continue;
                }
                if (!state.isReportedOn()) {
                    continue;
                }
                double running = Math.max(0, estimator.currentLoadWatts(state));
                if (running > 0) {
                    prebooked.put(state.id(), running);
                    book(running, state);
                }
            }
        }

        /**
         * Drops a participant's pre-booking, which is what switching it off does to the site load.
         */
        private void release(ParticipantState state) {
            Double booked = prebooked.remove(state.id());
            if (booked != null) {
                book(-booked, state);
            }
        }

        /**
         * Returns the note the floor appends to a refusal, naming the load it was not allowed to
         * shed.
         */
        private String exemptNote() {
            return exempt.isEmpty() ? ""
                    : " (" + format(exemptWatts) + " W of it booked for " + String.join(", ", exempt)
                            + ", which the ladder does not allow the floor to shed)";
        }

        /**
         * Returns the largest total load this participant may still be given, its own pre-booking
         * included: a command to a running device replaces what it draws rather than adding to it.
         */
        private double headroomFor(ParticipantState state) {
            double allowed = Double.POSITIVE_INFINITY;
            double own = prebooked.getOrDefault(state.id(), 0.0);
            OptionalDouble total = limits.totalBudgetWatts();
            if (total.isPresent()) {
                allowed = total.getAsDouble() - totalUsed + own;
            }
            int phases = estimator.phaseCount(state);
            double ownPerPhase = estimator.perPhaseWatts(own, state);
            for (Integer phase : state.phases()) {
                OptionalDouble budget = limits.phaseBudgetWatts(phase);
                if (budget.isPresent()) {
                    double used = phaseUsed.getOrDefault(phase, 0.0) - ownPerPhase;
                    allowed = Math.min(allowed, phases * (budget.getAsDouble() - used));
                }
            }
            return allowed;
        }

        /**
         * Books what a decision will draw, releasing whatever the participant was pre-booked for
         * first.
         */
        private void commit(double watts, ParticipantState state) {
            release(state);
            book(watts, state);
        }

        /** Adds a load to the total and to every phase the participant declares. */
        private void book(double watts, ParticipantState state) {
            totalUsed += watts;
            double perPhase = estimator.perPhaseWatts(watts, state);
            for (Integer phase : state.phases()) {
                phaseUsed.merge(phase, perPhase, Double::sum);
            }
        }
    }

    /**
     * A decision the floor lets through, with the untrimmed original when it had to be reduced.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public record Admission(Decision decision, @Nullable Decision original, String detail) {
    }

    /**
     * What the floor made of one cycle.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public record Result(List<Admission> admitted, List<DecisionOutcome> rejected) {

        /** Takes immutable copies of both lists. */
        public Result {
            admitted = List.copyOf(admitted);
            rejected = List.copyOf(rejected);
        }

        /** Returns the participants whose decisions the floor removed. */
        public Set<String> deferredParticipants() {
            return rejected.stream().map(outcome -> outcome.decision().participantId())
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }
    }
}
