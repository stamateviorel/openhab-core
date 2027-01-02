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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The runtime floor beneath every plan: no cycle may dispatch the site past its declared total
 * budget or past the headroom of a phase, whatever the algorithm proposed and whichever algorithm
 * proposed it. Decisions arrive in {@link ConstraintLadder#STRENGTH_ORDER} and claim headroom from
 * the strongest down, so an overload is resolved from the worst priority up. A continuous setpoint
 * that does not fit is trimmed to the largest value that fits, rounded down to the step and never
 * above what was decided, if that is still at or above the declared minimum. Otherwise a running
 * participant is sent to its floor: a Simple load is switched off unless a device protection holds
 * it, a setpoint consumer is stopped or held at its minimum as it declares, a mode consumer drops to
 * its most restricted mode. A decision that raises the draw or keeps it is then deferred; one that
 * lowers it is never deferred, since refusing it would leave the higher draw in place: that is how
 * {@link PhaseOverloadAlgorithm} switches a protected load off when nothing else is left to shed. A running
 * program and a hands-off consumer are never touched, and their draw is booked first.
 *
 * <p>
 * An action whose draw cannot be derived from the declaration is deferred while a limit is declared. It
 * is admitted when it can only lower the draw, when a device protection asks for it, and when no limit
 * is declared. A mode consumer in its most restricted mode still gets the mode after that, in place of
 * a higher one if need be, as long as the site has headroom left: it would otherwise never leave the
 * mode a stale reading or its user once put it in.
 *
 * <p>
 * Before the first decision the ledger books every load the snapshot subtracted from the
 * uncontrolled load (book what you subtract), a command still in flight, and the measured charging
 * of a battery. A decision that will not be sent, being shadowed or suppressed, replaces its
 * participant's booking only where it books more, so it never frees headroom. A
 * consumer is booked at the larger of its declared figure and its live measurement, a provider at
 * its declared figure but never below zero. A
 * participant that declares no phases is booked on every budgeted phase, less what the reading of a
 * phase already shows of it. While a safety input is
 * stale every increase is deferred except a device-protection decision, because a stale reading is
 * an unknown rather than a known overload. Watts are site load under the sign convention of
 * {@link SignConvention}.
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

    /** Applies the floor to one cycle's conflict-resolved decisions, every one of which will be sent. */
    public Result apply(EnergyContext context, List<Decision> ordered) {
        return apply(context, ordered, (decision, replaced) -> true);
    }

    /** Applies the floor to one cycle's conflict-resolved decisions, booking only what will be sent. */
    public Result apply(EnergyContext context, List<Decision> ordered, Dispatch dispatch) {
        Ledger ledger = new Ledger(context);
        Pass pass = new Pass(context, ledger, dispatch);

        for (Decision decision : ordered) {
            ParticipantState state = context.participants().get(decision.participantId());
            if (state == null) {
                pass.rejected.add(
                        DecisionOutcome.of(decision, DecisionStatus.REJECTED, "participant is not part of this cycle"));
                continue;
            }
            if (EngineProhibitions.isExemptFromShedding(state)) {
                // already booked by the ledger; the ladder forbids the floor from touching it
                pass.admitted.add(new Admission(decision, null, exemptionReason(state) + ", booked but never trimmed"));
                continue;
            }
            boolean raises = !estimator.doesNotRaise(state, decision.action())
                    || raisesSetpoint(state, decision.action())
                            && atTheMeter(state, decision.action()) > estimator.currentLoadWatts(state);
            if (context.measurementsStale() && raises && decision.kind() != DecisionKind.DEVICE_PROTECTION) {
                pass.rejected.add(DecisionOutcome.of(decision, DecisionStatus.DEFERRED,
                        "safety measurements are stale, load increases are refused until they return"));
                continue;
            }
            OptionalDouble estimate = bookedWatts(state, decision.action());
            if (estimate.isEmpty()) {
                if (raises && decision.kind() != DecisionKind.DEVICE_PROTECTION && !context.limits().isUnlimited()
                        && !isLowestMode(state, decision.action())) {
                    Optional<ControlAction> next = nextMode(state, decision.action(), ledger.headroomFor(state));
                    if (next.isPresent()) {
                        admitNextMode(pass, decision, state, next.get());
                        continue;
                    }
                    pass.rejected.add(DecisionOutcome.of(decision, DecisionStatus.DEFERRED,
                            "demand unknown, so the increase cannot be checked against the declared limits; "
                                    + "declare the power it draws"));
                    continue;
                }
                logger.debug("Admitting {} without checking it against the budget: its power demand cannot be "
                        + "derived from the declaration", decision.describe());
                pass.admitted.add(new Admission(decision, null, "demand unknown, not counted against the budget"));
                continue;
            }

            double watts = estimate.getAsDouble();
            double allowed = ledger.headroomFor(state);
            boolean fits = watts <= allowed && !(raises && atTheMeter(state, decision.action()) > allowed);
            if (watts <= 0 || fits || answersOverload(decision, state)) {
                pass.admit(decision, null, "", watts, state);
                continue;
            }
            if (!raises && importIsWithinLimits(context)) {
                pass.admit(decision, null, "does not raise the draw, and what is imported is within the limits", watts,
                        state);
                continue;
            }
            Optional<ControlAction> trimmedAction = trim(state, decision.action(), allowed);
            if (trimmedAction.isPresent()) {
                ControlAction action = trimmedAction.get();
                double trimmedWatts = bookedWatts(state, action).orElse(0);
                if (action.equals(decision.action())) {
                    pass.admit(decision, null, "", trimmedWatts, state);
                } else {
                    pass.admit(decision.withAction(action).withReasonParam("headroomW", ReasonCodes.round(allowed)),
                            decision, "trimmed to fit " + format(allowed) + " W of available headroom", trimmedWatts,
                            state);
                }
                continue;
            }
            String reason = "no headroom: needs " + format(watts) + " W, " + format(allowed) + " W available"
                    + ledger.exemptNote();
            if (estimator.lowers(state, decision.action())) {
                lower(pass, decision, state, reason, watts, allowed);
            } else {
                pass.rejected.add(DecisionOutcome.of(decision, DecisionStatus.DEFERRED, reason));
                floor(pass, decision, state, reason, watts, allowed);
            }
        }
        return new Result(pass.admitted, pass.rejected);
    }

    /**
     * Tells whether a decision is the measured answer to an overload, which passes as it is. It was worked out from
     * the grid reading. The books leave out what the sun and a battery deliver, so they would cut the load further than
     * the import asks for. A setpoint above the one the participant reports answers no overload, and is held to the
     * books like any other.
     */
    private static boolean answersOverload(Decision decision, ParticipantState state) {
        return decision.kind() == DecisionKind.ELECTRICAL_LIMIT
                && PhaseOverloadAlgorithm.ID.equals(decision.algorithmId())
                && !raisesSetpoint(state, decision.action());
    }

    private static boolean raisesSetpoint(ParticipantState state, ControlAction action) {
        if (!(state.participant() instanceof EnergyConsumer consumer)
                || !(consumer.profile() instanceof ControllableProfile profile)) {
            return false;
        }
        OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
        OptionalDouble asked = EngineUnits.setpointOf(action);
        return reported.isPresent() && asked.isPresent()
                && asked.getAsDouble() > reported.getAsDouble() + ROUNDING_TOLERANCE;
    }

    /** Tells whether an action selects the most restricted mode of a mode consumer. */
    private static boolean isLowestMode(ParticipantState state, ControlAction action) {
        return action instanceof ControlAction.SetMode mode
                && state.consumer().filter(consumer -> consumer.profile() instanceof ModeControllableProfile modes
                        && modes.mostRestricted().equalsIgnoreCase(mode.mode())).isPresent();
    }

    /**
     * Returns the mode after the most restricted one for a consumer that reports the most restricted one or none it
     * knows, empty when the action selects no mode, the consumer is elsewhere or there is no headroom for it.
     */
    private Optional<ControlAction> nextMode(ParticipantState state, ControlAction action, double allowed) {
        if (!(action instanceof ControlAction.SetMode) || allowed <= 0
                || !(state.participant() instanceof EnergyConsumer consumer)
                || !(consumer.profile() instanceof ModeControllableProfile modes)) {
            return Optional.empty();
        }
        String reported = state.reportedState();
        if (reported != null
                && modes.modes().stream().skip(1).anyMatch(mode -> mode.equalsIgnoreCase(reported.trim()))) {
            return Optional.empty();
        }
        ControlAction next = ControlAction.mode(modes.modes().get(1));
        return bookedWatts(state, next).orElse(0) <= allowed ? Optional.of(next) : Optional.empty();
    }

    private void admitNextMode(Pass pass, Decision decision, ParticipantState state, ControlAction next) {
        Decision sent = decision.action().equals(next) ? decision : decision.withAction(next);
        Decision original = decision.action().equals(next) ? null : decision;
        String detail = original == null ? "" : "one mode up only, the draw of the wanted mode is not declared";
        OptionalDouble watts = bookedWatts(state, next);
        if (watts.isPresent()) {
            pass.admit(sent, original, detail, watts.getAsDouble(), state);
        } else {
            pass.admitted.add(new Admission(sent, original,
                    (detail.isEmpty() ? "" : detail + "; ") + "demand unknown, not counted against the budget"));
        }
    }

    /**
     * Sends a reduction that does not fit through anyway, or the participant's floor in its place
     * when the floor is lower still: refusing it would leave the higher draw in place.
     */
    private void lower(Pass pass, Decision decision, ParticipantState state, String reason, double needed,
            double allowed) {
        Optional<ControlAction> floor = floorAction(state, pass.context);
        if (floor.isEmpty() || floor.get().equals(decision.action())) {
            pass.admit(decision, null, "lowers the draw although it does not fit: " + reason,
                    bookedWatts(state, decision.action()).orElse(0), state);
            return;
        }
        pass.standIn(decision, state, floor.get(), reason, "the reduction does not fit, so the floor is sent", needed,
                allowed);
    }

    /**
     * Tells whether the grid readings show the import within the total budget and within the budget of every phase.
     * The books count what the site consumes, so on a site the sun feeds they can be over while the fuse is not, and
     * a device that is not asked for more is then not cut back for them.
     */
    private static boolean importIsWithinLimits(EnergyContext context) {
        QuantityType<?> grid = context.gridPower();
        if (context.measurementsStale() || grid == null) {
            return false;
        }
        ElectricalLimits limits = context.limits();
        OptionalDouble total = limits.totalBudgetWatts();
        double imported = -EngineUnits.watts(grid).orElse(Double.NEGATIVE_INFINITY);
        if (total.isPresent() && imported > total.getAsDouble()) {
            return false;
        }
        for (Integer phase : limits.phaseBudgets().keySet()) {
            OptionalDouble read = context.phaseImportWatts(phase);
            if (read.isEmpty() || read.getAsDouble() > limits.phaseBudgetWatts(phase).orElse(0)) {
                return false;
            }
        }
        return true;
    }

    /** Sends a running participant whose decision was deferred to its floor. */
    private void floor(Pass pass, Decision decision, ParticipantState state, String reason, double needed,
            double allowed) {
        if (decision.action() instanceof ControlAction.Switch onOff && !onOff.on()
                || decision.action() instanceof ControlAction.Stop) {
            return;
        }
        Optional<String> held = EngineProhibitions.protectionHolding(state, pass.context);
        if (held.isPresent()) {
            // a protection outranks the deferral: the load keeps running and its draw stays booked
            pass.ledger.commit(Math.max(0, estimator.currentLoadWatts(state)), state);
            logger.debug("Not switching {} off to resolve the overload: {}", decision.participantId(), held.get());
            return;
        }
        Optional<ControlAction> floor = floorAction(state, pass.context);
        if (floor.isPresent()) {
            pass.standIn(decision, state, floor.get(), reason, "deferring a running participant sends it to its floor",
                    needed, allowed);
        }
    }

    /**
     * Returns the lowest draw a running participant may be sent to by the floor, or empty when it
     * is not running, is already there, or a protection holds it.
     */
    private Optional<ControlAction> floorAction(ParticipantState state, EnergyContext context) {
        if (!estimator.isRunning(state) || state.consumer().isEmpty()) {
            return Optional.empty();
        }
        return switch (state.consumer().get().profile()) {
            case SimpleProfile simple ->
                EngineProhibitions.protectionHolding(state, context).isPresent() ? Optional.empty()
                        : Optional.of(ControlAction.off());
            case ControllableProfile controllable -> minimumOf(state, controllable);
            case ModeControllableProfile modes ->
                EngineAcknowledgementTracker.unlessReported(state, ControlAction.mode(modes.mostRestricted()));
            default -> Optional.empty();
        };
    }

    private Optional<ControlAction> minimumOf(ParticipantState state, ControllableProfile profile) {
        if (EngineProhibitions.stopsBelowMinimum(state, profile)) {
            return Optional.of(ControlAction.stop());
        }
        OptionalDouble min = EngineUnits.minimumSetpoint(profile);
        if (min.isEmpty()) {
            return Optional.empty();
        }
        OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
        if (reported.isPresent() && reported.getAsDouble() <= min.getAsDouble() + ROUNDING_TOLERANCE) {
            return Optional.empty();
        }
        return Optional.of(EngineUnits.setpoint(profile, min.getAsDouble()));
    }

    private String exemptionReason(ParticipantState state) {
        return EngineProhibitions.isRunningBatch(state) ? "a running batch program is not interrupted"
                : "the participant is marked hands-off";
    }

    /**
     * Returns what the floor books for an action: for a consumer the larger of its declared figure
     * and its live measurement, since a device follows a command with a lag, so a reduction frees no
     * headroom before the measurement shows it. Of that measurement only what the reported setpoint
     * explains is booked: the rest is in the uncontrolled load. A provider is booked at its declared
     * figure but never below zero: supply it is only told to give may never come, and what it supplies
     * now is in the phase readings already.
     */
    private OptionalDouble bookedWatts(ParticipantState state, ControlAction action) {
        OptionalDouble declared = estimator.loadWatts(state, action);
        if (declared.isEmpty()) {
            return declared;
        }
        if (state.provider().isPresent()) {
            return OptionalDouble.of(Math.max(0, declared.getAsDouble()));
        }
        if (!state.hasMeasurement()) {
            return declared;
        }
        double measured = estimator.explainedLoadWatts(state);
        return measured > declared.getAsDouble() ? OptionalDouble.of(measured) : declared;
    }

    /** Trims a setpoint to the headroom, never above the setpoint that was decided. */
    private Optional<ControlAction> trim(ParticipantState state, ControlAction action, double allowedWatts) {
        if (allowedWatts <= 0) {
            return Optional.empty();
        }
        Optional<ControlAction> trimmed = switch (action) {
            case ControlAction.SetPower power -> trimPower(state, allowedWatts);
            case ControlAction.SetCurrent current -> trimCurrent(state, allowedWatts);
            case ControlAction.Switch onOff -> Optional.empty();
            case ControlAction.SetMode mode -> Optional.empty();
            case ControlAction.Stop stop -> Optional.empty();
            case ControlAction.Hold hold -> Optional.empty();
        };
        if (trimmed.isEmpty()) {
            return trimmed;
        }
        OptionalDouble trimmedWatts = estimator.loadWatts(state, trimmed.get());
        OptionalDouble ownWatts = estimator.loadWatts(state, action);
        return trimmedWatts.isPresent() && ownWatts.isPresent() && trimmedWatts.getAsDouble() > ownWatts.getAsDouble()
                ? Optional.of(action)
                : trimmed;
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

    /**
     * Trims a current to the headroom at what an ampere really draws, never below the minimum of the consumer: the
     * minimum is sent where the headroom reaches it at the nominal figure, and nothing where it does not.
     */
    private Optional<ControlAction> trimCurrent(ParticipantState state, double allowedWatts) {
        double nominal = estimator.wattsPerAmpere(state);
        double amperes = roundDown(allowedWatts / wattsPerAmpere(state), currentStep);
        OptionalDouble minimum = estimator.minimumLoadWatts(state);
        if (minimum.isEmpty()) {
            return Optional.of(ControlAction.amperes(amperes));
        }
        double least = minimum.getAsDouble() / nominal;
        if (roundDown(allowedWatts / nominal, currentStep) < least - ROUNDING_TOLERANCE) {
            return Optional.empty();
        }
        return Optional.of(ControlAction.amperes(Math.max(amperes, least)));
    }

    /**
     * Returns what an ampere of a setpoint draws: what the meter shows of one where that is more than the nominal
     * figure, by no more than the mains voltage may be above its nominal value.
     */
    private double wattsPerAmpere(ParticipantState state) {
        double nominal = estimator.wattsPerAmpere(state);
        double reported = state.participant() instanceof EnergyConsumer consumer
                && consumer.profile() instanceof ControllableProfile profile
                        ? EngineProhibitions.reportedSetpoint(state, profile).orElse(0)
                        : 0;
        return state.hasMeasurement() && reported > ROUNDING_TOLERANCE ? Math.max(nominal,
                Math.min(state.measuredWatts() / reported, PowerEstimator.MAINS_TOLERANCE * nominal)) : nominal;
    }

    /** Returns what a current draws at what an ampere really draws, nothing for any other action. */
    private double atTheMeter(ParticipantState state, ControlAction action) {
        return action instanceof ControlAction.SetCurrent
                ? estimator.loadWatts(state, action).orElse(0) * wattsPerAmpere(state) / estimator.wattsPerAmpere(state)
                : 0;
    }

    private static double roundDown(double value, double step) {
        return Math.floor(value / step + ROUNDING_TOLERANCE) * step;
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    /**
     * Tells whether a decision will reach its device, so that only what is sent claims or frees
     * headroom.
     *
     * @author Stamate Viorel - Initial contribution
     */
    @FunctionalInterface
    public interface Dispatch {

        /**
         * Tells whether this decision will be sent; a decision the floor made in place of another is
         * given the one it replaces as well.
         */
        boolean willSend(Decision decision, @Nullable Decision replaced);
    }

    /**
     * What one application of the floor has admitted and rejected so far.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private final class Pass {

        private final EnergyContext context;
        private final Ledger ledger;
        private final Dispatch dispatch;
        private final List<Admission> admitted = new ArrayList<>();
        private final List<DecisionOutcome> rejected = new ArrayList<>();

        private Pass(EnergyContext context, Ledger ledger, Dispatch dispatch) {
            this.context = context;
            this.ledger = ledger;
            this.dispatch = dispatch;
        }

        /**
         * Admits a decision. One that will not be sent never frees headroom, but still claims what
         * it would draw, so a shadow cycle reports what a live one would do.
         */
        private void admit(Decision decision, @Nullable Decision original, String detail, double watts,
                ParticipantState state) {
            if (dispatch.willSend(decision, original) || watts > ledger.bookedFor(state)) {
                ledger.commit(watts, state);
            }
            admitted.add(new Admission(decision, original, detail));
        }

        /** Admits a decision the floor makes in place of another. */
        private void standIn(Decision replaced, ParticipantState state, ControlAction action, String reason,
                String detail, double needed, double allowed) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("neededW", ReasonCodes.round(needed));
            params.put("headroomW", ReasonCodes.round(allowed));
            context.limits().totalBudgetWatts().ifPresent(limit -> params.put("limitW", ReasonCodes.round(limit)));
            Map<String, Object> phases = new TreeMap<>();
            for (Integer phase : ledger.budgeted) {
                context.limits().phaseBudgetWatts(phase)
                        .ifPresent(budget -> phases.put(String.valueOf(phase), ReasonCodes.round(budget)));
            }
            if (!phases.isEmpty()) {
                params.put("phaseBudgetW", phases);
            }
            Decision standIn = new Decision(replaced.participantId(), action, ID, replaced.priority(),
                    DecisionKind.ELECTRICAL_LIMIT, "deferred by the electrical limit: " + reason)
                    .withReasonCode(ReasonCodes.ELECTRICAL_LIMIT_FLOOR, params);
            // a switch-off or stop the floor sends frees what the participant was booked for
            boolean off = action instanceof ControlAction.Stop
                    || action instanceof ControlAction.Switch onOff && !onOff.on();
            admit(standIn, replaced, detail, off ? 0 : bookedWatts(state, action).orElse(0), state);
        }
    }

    /**
     * What the ledger holds for one participant: its share of the total and of each phase.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Booking(double total, Map<Integer, Double> phases) {
    }

    /**
     * The running budget of one cycle: how much of the total and of each phase has been claimed so
     * far.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private final class Ledger {

        private final ElectricalLimits limits;
        private final Set<Integer> budgeted;
        private final Set<Integer> read;
        private final Map<Integer, Double> phaseUsed = new HashMap<>();
        private final List<String> exempt = new ArrayList<>();
        private final Map<String, Booking> booked = new HashMap<>();
        private double totalUsed;
        private double exemptWatts;

        private Ledger(EnergyContext context) {
            limits = context.limits();
            budgeted = limits.phaseBudgets().keySet();
            read = context.measuredPhases();
            totalUsed = context.uncontrolledLoadWatts();
            for (Integer phase : budgeted) {
                phaseUsed.put(phase, context.uncontrolledPhaseWatts(phase));
            }
            for (ParticipantState state : context.consumers()) {
                if (EngineProhibitions.isExemptFromShedding(state)) {
                    double draw = Math.max(estimator.explainedLoadWatts(state),
                            state.isReportedOn() ? estimator.ratedLoadWatts(state).orElse(0) : 0);
                    exempt.add(state.id());
                    exemptWatts += draw;
                    prebook(state, draw);
                    continue;
                }
                prebook(state, inFlight(state));
            }
            for (ParticipantState state : context.providers()) {
                if (state.provider().filter(provider -> provider.role() == ProviderRole.BATTERY).isPresent()
                        && state.measuredWatts() > 0) {
                    // the site load leaves a battery's charging out, and the phase readings have it
                    // in already
                    place(state, new Booking(state.measuredWatts(), Map.of()));
                }
            }
        }

        /**
         * Returns what a consumer draws or is about to: its measurement or the command still in
         * flight to it, whichever is larger. What it draws above what its setpoint explains is left
         * out: the snapshot keeps that in the uncontrolled load.
         */
        private double inFlight(ParticipantState state) {
            double draw = estimator.explainedLoadWatts(state);
            ControlAction pending = state.pendingCommand();
            return pending == null ? draw : Math.max(draw, estimator.loadWatts(state, pending).orElse(0));
        }

        /**
         * Books a consumer before the first decision: the part of its measured draw the snapshot
         * subtracted, phase by phase as it was subtracted, and anything above that as a load of
         * its own.
         */
        private void prebook(ParticipantState state, double watts) {
            double subtracted = state.hasMeasurement() ? estimator.explainedLoadWatts(state) : 0;
            double total = Math.max(watts, subtracted);
            if (total <= 0) {
                return;
            }
            Map<Integer, Double> phases = new TreeMap<>();
            for (Integer phase : state.phases()) {
                phases.put(phase, subtracted / state.phases().size());
            }
            estimator.phaseShares(total - subtracted, state, budgeted)
                    .forEach((phase, share) -> phases.merge(phase, share, Double::sum));
            place(state, new Booking(total, phases));
        }

        /** Returns what a participant is booked for so far. */
        private double bookedFor(ParticipantState state) {
            Booking booking = booked.get(state.id());
            return booking == null ? 0 : booking.total();
        }

        /** Drops a participant's booking, which is what switching it off does to the site load. */
        private void release(ParticipantState state) {
            Booking booking = booked.remove(state.id());
            if (booking != null) {
                totalUsed -= booking.total();
                booking.phases().forEach((phase, watts) -> phaseUsed.merge(phase, -watts, Double::sum));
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
         * Returns the largest total load this participant may still be given, its own booking
         * included: a command to a running device replaces what it draws rather than adding to it.
         */
        private double headroomFor(ParticipantState state) {
            double allowed = Double.POSITIVE_INFINITY;
            Booking own = booked.getOrDefault(state.id(), new Booking(0, Map.of()));
            OptionalDouble total = limits.totalBudgetWatts();
            if (total.isPresent()) {
                allowed = total.getAsDouble() - totalUsed + own.total();
            }
            for (Map.Entry<Integer, Double> share : estimator.phaseShares(1, state, budgeted).entrySet()) {
                OptionalDouble budget = limits.phaseBudgetWatts(share.getKey());
                if (budget.isPresent()) {
                    double used = phaseUsed.getOrDefault(share.getKey(), 0.0)
                            - own.phases().getOrDefault(share.getKey(), 0.0) - inReading(state, share.getKey());
                    allowed = Math.min(allowed, (budget.getAsDouble() - Math.max(0, used)) / share.getValue());
                }
            }
            return allowed;
        }

        /**
         * Returns what the reading of a phase already holds of a participant that declares no phases: the part of
         * its measured draw its setpoint explains, at the share it is booked with, nothing on a phase without a
         * reading.
         */
        private double inReading(ParticipantState state, int phase) {
            if (!state.phases().isEmpty() || !state.hasMeasurement() || !read.contains(phase)) {
                return 0;
            }
            return estimator.explainedLoadWatts(state) / estimator.phaseCount(state);
        }

        /** Books what a decision will draw, in place of whatever the participant was booked for. */
        private void commit(double watts, ParticipantState state) {
            release(state);
            Map<Integer, Double> phases = estimator.phaseShares(watts, state, budgeted);
            phases.replaceAll((phase, share) -> Math.max(0, share - inReading(state, phase)));
            place(state, new Booking(watts, phases));
        }

        private void place(ParticipantState state, Booking booking) {
            booked.put(state.id(), booking);
            totalUsed += booking.total();
            booking.phases().forEach((phase, watts) -> phaseUsed.merge(phase, watts, Double::sum));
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
    }
}
