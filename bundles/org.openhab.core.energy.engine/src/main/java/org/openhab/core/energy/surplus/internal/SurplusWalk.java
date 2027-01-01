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
package org.openhab.core.energy.surplus.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.measure.Unit;
import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.AlgorithmIds;
import org.openhab.core.energy.engine.support.DemandPlanner;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ProgramPlanner;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.level.internal.ModeLevelAlgorithm;
import org.openhab.core.library.types.QuantityType;

/**
 * Hands the live surplus to the on/off, setpoint and program consumers of one cycle in a single
 * walk, best priority first, so that a watt given to one is not offered to the next. The walk
 * starts from what the site would export if every steerable consumer now running were off: the
 * signed surplus a consumer may claim ({@link EnergyContext#signedSurplusWattsFor(int)}) plus the
 * draw of those consumers. Each consumer is offered what is left after the better-priority ones, so
 * a shortfall falls on the worst priority first. What cannot be given up is never offered: the
 * minimum of a running setpoint consumer, the draw of an on/off consumer inside its minimum
 * runtime and the whole draw of a consumer whose mode is fast. A started on/off consumer is booked
 * at its rated power, a started program at the first sample of its load curve times its rated
 * power.
 *
 * <p>
 * A setpoint consumer is set to its offer rounded down to the setpoint step and clamped to its
 * bounds, and is not started below its minimum. One declared to hold its minimum is held there. One
 * declared to stop below it is stopped after the offer stays below the minimum for the stop delay
 * and started again after it covers the minimum for the start delay; meanwhile its minimum stays
 * reserved. A change smaller than one step, or sooner than the setpoint interval after the control
 * Item last changed, is not sent. Amounts are watts; a current converts at nominal voltage times the
 * phase count.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class SurplusWalk {

    /** How long a switched load's meter may lag the switch before its reading is trusted. */
    public static final Duration SWITCH_SETTLE = Duration.ofMinutes(2);

    private final SteeringSettings settings;
    private final SetpointMemory memory;
    private final PowerEstimator estimator;

    /** Creates the walk. */
    public SurplusWalk(SteeringSettings settings, SetpointMemory memory) {
        this.settings = settings;
        this.memory = memory;
        this.estimator = new PowerEstimator(settings.nominalVoltage());
    }

    /** Allocates the surplus of one cycle. */
    public List<Decision> allocate(EnergyContext context, boolean steerSimple, boolean steerSetpoints,
            @Nullable ProgramPlanner programs, boolean bookPrograms, @Nullable DemandPlanner demands) {
        List<Decision> decisions = new ArrayList<>();
        List<Claim> claims = new ArrayList<>();
        double reclaimable = 0;
        for (ParticipantState state : context.consumers()) {
            Optional<Claim> claim = claimOf(context, state).filter(candidate -> switch (candidate.profile()) {
                case SimpleProfile simple -> steerSimple || demands != null;
                case BatchProfile batch -> programs != null;
                case ModeControllableProfile modes -> !settings.keepsInShadow(ModeLevelAlgorithm.ID);
                default -> steerSetpoints;
            });
            if (claim.isPresent()) {
                claims.add(claim.get());
                reclaimable += claim.get().reclaimable();
            }
        }
        OptionalDouble surplus = context.surplusWatts();
        double granted = 0;
        for (Claim claim : claims) {
            if (claim.profile() instanceof BatchProfile batch && programs != null) {
                OptionalDouble offered = surplus.isEmpty() ? OptionalDouble.empty()
                        : OptionalDouble.of(pool(context, claim, reclaimable) - granted);
                double booked = program(context, claim, batch, programs, offered, decisions);
                granted += bookPrograms ? booked : 0;
            } else if (claim.pending() || claim.profile() instanceof ModeControllableProfile) {
                // no decision of its own: a pending command is awaited, a mode is the mode
                // algorithm's; what either is about to draw is not offered to a consumer further down
                granted += claim.draw();
            } else if (surplus.isPresent() || ignoresSurplus(claim)) {
                double available = pool(context, claim, reclaimable) - granted + claim.fixed();
                double draw = claim.profile() instanceof SimpleProfile simple
                        ? simple(context, claim, simple, available, decisions, steerSimple, demands)
                        : controllable(context, claim, (ControllableProfile) claim.profile(), available, decisions);
                granted += draw - claim.fixed();
            } else {
                // nothing is timed without a grid reading, so a delay starts afresh once it returns
                memory.forget(claim.consumer().id());
            }
        }
        if (demands != null) {
            demands.retain(claims.stream().filter(claim -> claim.profile() instanceof SimpleProfile)
                    .map(claim -> claim.consumer().id()).collect(Collectors.toSet()));
        }
        if (programs != null) {
            programs.retain(claims.stream().filter(claim -> claim.profile() instanceof BatchProfile)
                    .map(claim -> claim.consumer().id()).collect(Collectors.toSet()));
        }
        Set<String> remembered = new HashSet<>();
        for (ParticipantState state : context.consumers()) {
            // a consumer awaiting an acknowledgement keeps its clock; one that is not ready or not
            // steered loses it
            boolean timed = steerSetpoints
                    && state.consumer().filter(c -> c.profile() instanceof ControllableProfile).isPresent()
                    || steerSimple && state.consumer().filter(c -> c.profile() instanceof SimpleProfile).isPresent();
            if (timed && !EngineProhibitions.isHandsOff(state) && (state.commandPending() || state.ready())) {
                remembered.add(state.id());
            }
        }
        // a reading too old to trust times nothing either, so a delay starts afresh once it is current again
        memory.retain(context.measurementsStale() ? Set.of() : remembered);
        return decisions;
    }

    /** Tells whether the consumer's mode decides without looking at the surplus. */
    private static boolean ignoresSurplus(Claim claim) {
        return switch (claim.state().chargeMode()) {
            case OFF, FAST -> true;
            default -> false;
        };
    }

    private static double pool(EnergyContext context, Claim claim, double reclaimable) {
        return context.signedSurplusWattsFor(claim.consumer().priority()).orElse(0) + reclaimable;
    }

    /**
     * Plans one program and returns what it is booked at: the first sample of its load curve times
     * its rated power when it starts now, nothing otherwise.
     */
    private double program(EnergyContext context, Claim claim, BatchProfile profile, ProgramPlanner programs,
            OptionalDouble offered, List<Decision> decisions) {
        EnergyConsumer consumer = claim.consumer();
        Optional<String> reason = programs.startReason(context, claim.state(), consumer, profile, offered);
        if (reason.isEmpty()) {
            return 0;
        }
        decisions.add(programs.detail(consumer.id()).applyTo(new Decision(consumer.id(), ControlAction.on(),
                AlgorithmIds.BATCH_WINDOW, consumer.priority(), DecisionKind.OPTIMIZATION, reason.get())));
        LoadCurve curve = profile.loadCurve();
        double share = curve == null ? 1 : curve.samples().getFirst();
        return EngineUnits.watts(profile.ratedPower()).orElse(0) * share;
    }

    private Optional<Claim> claimOf(EnergyContext context, ParticipantState state) {
        Optional<EnergyConsumer> maybeConsumer = state.consumer();
        if (maybeConsumer.isEmpty() || EngineProhibitions.isHandsOff(state)) {
            return Optional.empty();
        }
        EnergyConsumer consumer = maybeConsumer.get();
        if (consumer.profile() instanceof SimpleProfile profile) {
            if (state.commandPending()) {
                return Optional.of(pending(state, consumer, profile));
            }
            if (!state.isReportedOn()) {
                return Optional.of(Claim.idle(state, consumer, profile, false));
            }
            QuantityType<Power> threshold = profile.onThreshold();
            double reflected = state.hasMeasurement() ? state.measuredWatts()
                    : threshold == null ? 0 : EngineUnits.watts(threshold).orElse(0);
            // a meter lags a switch-on, so a load that has only just switched is booked at its rating
            double draw = settling(context, state) ? Math.max(reflected, estimator.ratedLoadWatts(state).orElse(0))
                    : reflected;
            boolean kept = EngineProhibitions.protectionHolding(state, context).isPresent()
                    || state.chargeMode() == ChargeMode.FAST && profile.levelGate().permits(context.level());
            return Optional.of(Claim.switchedOn(state, consumer, profile, reflected, draw, kept ? draw : 0));
        }
        if (consumer.profile() instanceof BatchProfile profile) {
            return Optional.of(Claim.idle(state, consumer, profile, state.isReportedOn()));
        }
        if (consumer.profile() instanceof ModeControllableProfile profile) {
            return modeClaim(context, state, consumer, profile);
        }
        if (consumer.profile() instanceof ControllableProfile profile) {
            if (state.commandPending()) {
                return Optional.of(pending(state, consumer, profile));
            }
            if (!state.ready() && state.chargeMode() != ChargeMode.OFF) {
                return Optional.empty();
            }
            boolean currentBased = profile.isCurrentBased();
            double wattsPerUnit = currentBased ? settings.nominalVoltage() * estimator.phaseCount(state) : 1;
            OptionalDouble setpoint = EngineProhibitions.reportedSetpoint(state, profile);
            boolean running = setpoint.isPresent() ? setpoint.getAsDouble() > EngineUnits.EPSILON
                    : state.measuredWatts() > EngineUnits.EPSILON;
            double draw = !running ? 0
                    : state.hasMeasurement() ? Math.max(0, state.measuredWatts()) : setpoint.orElse(0) * wattsPerUnit;
            double minimum = EngineUnits.minimumSetpoint(profile).orElse(0) * wattsPerUnit;
            double fixed = state.chargeMode() == ChargeMode.FAST ? draw : Math.min(draw, minimum);
            return Optional.of(new Claim(state, consumer, profile, running, draw, draw, fixed, wattsPerUnit,
                    currentBased ? settings.currentStep() : settings.powerStep(), false));
        }
        return Optional.empty();
    }

    /**
     * Claims what a consumer with an unacknowledged command is about to draw on top of what it
     * draws now, so that the same surplus is not offered to a consumer further down.
     */
    private Claim pending(ParticipantState state, EnergyConsumer consumer, PowerProfile profile) {
        ControlAction command = state.pendingCommand();
        double now = estimator.currentDrawWatts(state);
        double commanded = command == null ? now : estimator.loadWatts(state, command).orElse(now);
        double rise = Math.max(0, commanded - now);
        return Claim.rising(state, consumer, profile, estimator.isRunning(state), rise, true);
    }

    /** Tells whether a switched load changed so recently that its meter may not show it yet. */
    private boolean settling(EnergyContext context, ParticipantState state) {
        Optional<Duration> inState = state.timeInState(context.timestamp());
        return inState.isPresent() && inState.get().compareTo(SWITCH_SETTLE) < 0;
    }

    /**
     * Claims the extra draw of the mode the site level selects, when the site declared what that
     * mode draws.
     */
    private Optional<Claim> modeClaim(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            ModeControllableProfile profile) {
        if (state.commandPending()) {
            Claim pending = pending(state, consumer, profile);
            return pending.draw() > EngineUnits.EPSILON ? Optional.of(pending) : Optional.empty();
        }
        if (!state.ready()) {
            return Optional.empty();
        }
        OptionalDouble target = estimator.loadWatts(state,
                ControlAction.mode(ModeLevelAlgorithm.modeFor(profile, context.level())));
        if (target.isEmpty()) {
            return Optional.empty();
        }
        String reported = String.valueOf(state.reportedState()).trim();
        double current = state.hasMeasurement() ? Math.max(0, state.measuredWatts()) : 0;
        if (!state.hasMeasurement()) {
            for (String mode : profile.modes()) {
                if (mode.equalsIgnoreCase(reported)) {
                    current = estimator.loadWatts(state, ControlAction.mode(mode)).orElse(0);
                }
            }
        }
        double rise = Math.max(0, target.getAsDouble() - current);
        return rise > EngineUnits.EPSILON ? Optional.of(Claim.rising(state, consumer, profile, true, rise, false))
                : Optional.empty();
    }

    private double simple(EnergyContext context, Claim claim, SimpleProfile profile, double available,
            List<Decision> decisions, boolean steerSurplus, @Nullable DemandPlanner demands) {
        EnergyConsumer consumer = claim.consumer();
        LevelGate gate = profile.levelGate();
        if (!gate.permits(context.level())) {
            memory.forget(consumer.id());
            if (claim.running()) {
                decisions.add(new Decision(consumer.id(), ControlAction.off(), AlgorithmIds.DEFAULT_SURPLUS,
                        consumer.priority(), DecisionKind.LEVEL_GATE,
                        "site level " + context.level() + " is below the declared gate")
                        .withReasonCode(ReasonCodes.LEVEL_GATE, Map.of("level", context.level().name())));
            }
            return claim.fixed();
        }
        ChargeMode mode = claim.state().chargeMode();
        if (mode == ChargeMode.OFF) {
            memory.forget(consumer.id());
            if (claim.running()) {
                decisions.add(new Decision(consumer.id(), ControlAction.off(), AlgorithmIds.DEFAULT_SURPLUS,
                        consumer.priority(), DecisionKind.OPTIMIZATION, "its mode is off")
                        .withReasonCode(ReasonCodes.MODE_OFF, Map.of()));
            }
            return claim.fixed();
        }
        if (mode == ChargeMode.FAST) {
            memory.forget(consumer.id());
            return start(claim, profile, decisions,
                    () -> new Decision(consumer.id(), ControlAction.on(), AlgorithmIds.DEFAULT_SURPLUS,
                            consumer.priority(), DecisionKind.OPTIMIZATION, "its mode is fast")
                            .withReasonCode(ReasonCodes.MODE_FAST, Map.of()));
        }
        if (mode == ChargeMode.AUTO && demands != null && consumer.demand() != null) {
            DemandPlanner planner = demands;
            Optional<String> planned = planner.mustRun(context, claim.state(), consumer, profile);
            if (planned.isPresent()) {
                memory.forget(consumer.id());
                return start(claim, profile, decisions,
                        () -> planner.detail(consumer.id())
                                .applyTo(new Decision(consumer.id(), ControlAction.on(), AlgorithmIds.DEMAND_WINDOW,
                                        consumer.priority(), DecisionKind.OPTIMIZATION, planned.get())));
            }
        }
        QuantityType<Power> onThreshold = profile.onThreshold();
        OptionalDouble threshold = onThreshold == null ? OptionalDouble.empty() : EngineUnits.watts(onThreshold);
        if (mode == ChargeMode.AUTO && demands != null && consumer.demand() != null && claim.running()) {
            // a device that cut itself out is not left switched on waiting for energy it will not take; surplus that
            // covers its threshold is its own reason to stay on
            Optional<String> met = demands.satisfied(consumer);
            boolean surplusHolds = steerSurplus && threshold.isPresent() && available >= threshold.getAsDouble();
            if (met.isPresent() && !surplusHolds) {
                memory.forget(consumer.id());
                decisions.add(new Decision(consumer.id(), ControlAction.off(), AlgorithmIds.DEMAND_WINDOW,
                        consumer.priority(), DecisionKind.OPTIMIZATION, met.get())
                        .withReasonCode(ReasonCodes.DEMAND_MET, Map.of("surplusW", ReasonCodes.round(available))));
                return claim.fixed();
            }
        }
        if (!steerSurplus) {
            memory.forget(consumer.id());
            return claim.running() ? claim.draw() : 0;
        }
        if (onThreshold == null || threshold.isEmpty()) {
            return claim.draw();
        }
        return bySurplus(context, claim, profile, available, decisions, onThreshold, threshold.getAsDouble());
    }

    /**
     * Books a load that is to run: what it draws when it runs already, nothing while it is not ready, and otherwise
     * its start.
     */
    private static double start(Claim claim, SimpleProfile profile, List<Decision> decisions,
            Supplier<Decision> decision) {
        if (claim.running()) {
            return claim.draw();
        }
        if (!claim.state().ready()) {
            return 0;
        }
        decisions.add(decision.get());
        return EngineUnits.bookedWatts(profile);
    }

    /** Switches a load on once the surplus has covered its threshold long enough, and off once it has not. */
    private double bySurplus(EnergyContext context, Claim claim, SimpleProfile profile, double available,
            List<Decision> decisions, QuantityType<Power> onThreshold, double thresholdWatts) {
        EnergyConsumer consumer = claim.consumer();
        Instant now = context.timestamp();
        // an Item that is unknown for a cycle says nothing about the load: that is no switch
        if (claim.state().reportedState() != null) {
            memory.seen(consumer.id(), claim.running());
        }
        if (available >= thresholdWatts) {
            Duration covered = memory.coveredFor(consumer.id(), now);
            if (claim.running()) {
                return claim.draw();
            }
            if (!claim.state().ready() || covered.compareTo(settings.switchOnDelay()) < 0) {
                return 0;
            }
            decisions.add(new Decision(consumer.id(), ControlAction.on(), AlgorithmIds.DEFAULT_SURPLUS,
                    consumer.priority(), DecisionKind.OPTIMIZATION, "surplus covers its threshold of " + onThreshold)
                    .withReasonCode(ReasonCodes.SURPLUS_SWITCH_ON, Map.of("surplusW", ReasonCodes.round(available),
                            "thresholdW", ReasonCodes.round(thresholdWatts), "level", context.level().name())));
            // booked at what it will draw, so the consumers after it are not offered the same watts
            QuantityType<Power> rated = profile.ratedPower();
            return rated == null ? thresholdWatts : EngineUnits.watts(rated).orElse(thresholdWatts);
        }
        Duration shortFor = memory.shortFor(consumer.id(), now);
        if (claim.running()) {
            if (shortFor.compareTo(settings.switchOffDelay()) < 0) {
                return claim.draw();
            }
            decisions.add(new Decision(consumer.id(), ControlAction.off(), AlgorithmIds.DEFAULT_SURPLUS,
                    consumer.priority(), DecisionKind.OPTIMIZATION,
                    "surplus has not covered its threshold of " + onThreshold + " for " + Durations.describe(shortFor))
                    .withReasonCode(ReasonCodes.SURPLUS_SWITCH_OFF,
                            Map.of("surplusW", ReasonCodes.round(available), "thresholdW",
                                    ReasonCodes.round(thresholdWatts), "shortForS", ReasonCodes.seconds(shortFor),
                                    "level", context.level().name())));
        }
        return claim.fixed();
    }

    private double controllable(EnergyContext context, Claim claim, ControllableProfile profile, double available,
            List<Decision> decisions) {
        boolean currentBased = profile.isCurrentBased();
        Unit<?> unit = EngineUnits.setpointUnit(profile);
        OptionalDouble min = EngineUnits.convert(profile.min(), unit);
        OptionalDouble max = EngineUnits.convert(profile.max(), unit);
        if (min.isEmpty() || max.isEmpty()) {
            return claim.draw();
        }
        double step = claim.step();
        OptionalDouble reported = EngineProhibitions.reportedSetpoint(claim.state(), profile);
        double setpoint = reported.orElse(0);

        EnergyConsumer consumer = claim.consumer();
        Instant now = context.timestamp();
        ChargeMode mode = claim.state().chargeMode();
        if (mode == ChargeMode.OFF) {
            memory.forget(consumer.id());
            if (claim.running()) {
                decisions.add(new Decision(consumer.id(), ControlAction.stop(), AlgorithmIds.CONTROLLABLE_SURPLUS,
                        consumer.priority(), DecisionKind.OPTIMIZATION, "its mode is off")
                        .withReasonCode(ReasonCodes.MODE_OFF, Map.of()));
            }
            return 0;
        }
        boolean stops = EngineProhibitions.stopsBelowMinimum(claim.state(), profile);
        double target = Math.min(Math.floor(available / claim.wattsPerUnit() / step + EngineUnits.EPSILON) * step,
                max.getAsDouble());
        String reason = String.format(Locale.ROOT, "%.0f W of surplus is available to it", Math.max(0, available));
        String code = ReasonCodes.SURPLUS_SETPOINT;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("surplusW", ReasonCodes.round(Math.max(0, available)));
        params.put("level", context.level().name());
        String unitSuffix = currentBased ? "A" : "W";
        params.put("min" + unitSuffix, ReasonCodes.round(min.getAsDouble()));
        params.put("max" + unitSuffix, ReasonCodes.round(max.getAsDouble()));
        if (mode == ChargeMode.FAST) {
            memory.forget(consumer.id());
            target = max.getAsDouble();
            reason = "its mode is fast";
            code = ReasonCodes.MODE_FAST;
        } else if (mode == ChargeMode.MINSURPLUS && target < min.getAsDouble()) {
            memory.forget(consumer.id());
            target = min.getAsDouble();
            reason = "its mode keeps it at its minimum of " + profile.min() + " on top of the surplus";
            code = ReasonCodes.MODE_MINSURPLUS;
        } else if (target < min.getAsDouble()) {
            if (!claim.running()) {
                memory.forget(consumer.id());
                return 0;
            }
            if (stops) {
                Duration shortFor = memory.shortFor(consumer.id(), now);
                if (shortFor.compareTo(settings.setpointStopDelay()) >= 0) {
                    params.put("belowForS", ReasonCodes.seconds(shortFor));
                    params.put("stopDelayS", ReasonCodes.seconds(settings.setpointStopDelay()));
                    decisions.add(new Decision(consumer.id(), ControlAction.stop(), AlgorithmIds.CONTROLLABLE_SURPLUS,
                            consumer.priority(), DecisionKind.OPTIMIZATION,
                            stopReason(profile.min(), shortFor, settings.setpointStopDelay()))
                            .withReasonCode(ReasonCodes.SURPLUS_BELOW_MINIMUM_STOP, params));
                    return 0;
                }
                reason += ", below its minimum of " + profile.min() + " for " + Durations.describe(shortFor);
                params.put("belowForS", ReasonCodes.seconds(shortFor));
            }
            target = min.getAsDouble();
        } else if (stops) {
            if (claim.running()) {
                memory.forget(consumer.id());
            } else if (memory.coveredFor(consumer.id(), now).compareTo(settings.setpointStartDelay()) < 0) {
                return min.getAsDouble() * claim.wattsPerUnit();
            }
        }
        boolean outOfBounds = reported.isPresent() && (setpoint > max.getAsDouble() + EngineUnits.EPSILON
                || (claim.running() && setpoint < min.getAsDouble() - EngineUnits.EPSILON));
        if (reported.isPresent() && !outOfBounds && (Math.abs(target - setpoint) < step - EngineUnits.EPSILON
                || tooSoon(context, claim.state()) && !(mode == ChargeMode.FAST && !claim.running()))) {
            target = setpoint;
        }
        if (!claim.running() && target <= EngineUnits.EPSILON) {
            return 0;
        }
        if (reported.isEmpty() || Math.abs(target - setpoint) > EngineUnits.EPSILON) {
            ControlAction action = EngineUnits.setpoint(profile, target);
            params.put("target" + unitSuffix, ReasonCodes.round(target));
            decisions.add(new Decision(consumer.id(), action, AlgorithmIds.CONTROLLABLE_SURPLUS, consumer.priority(),
                    DecisionKind.OPTIMIZATION, reason).withReasonCode(code, params));
        }
        return target * claim.wattsPerUnit();
    }

    /**
     * The reason of a stop: the shortfall is only checked on a cycle, so it can have lasted longer than the stop delay,
     * and the delay is named when the two read differently.
     */
    public static String stopReason(Object minimum, Duration shortFor, Duration stopDelay) {
        String observed = Durations.describe(shortFor);
        String delay = Durations.describe(stopDelay);
        String reason = "the surplus has stayed below its minimum of " + minimum + " for " + observed;
        return observed.equals(delay) ? reason : reason + " (stop delay " + delay + ")";
    }

    private boolean tooSoon(EnergyContext context, ParticipantState state) {
        Optional<Duration> inState = state.timeInState(context.timestamp());
        return inState.isPresent() && inState.get().compareTo(settings.setpointInterval()) < 0;
    }

    /**
     * One consumer taking part in the walk.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Claim(ParticipantState state, EnergyConsumer consumer, PowerProfile profile, boolean running,
            double reflected, double draw, double fixed, double wattsPerUnit, double step, boolean pending) {

        /** A load that draws nothing the walk could take back. */
        static Claim idle(ParticipantState state, EnergyConsumer consumer, PowerProfile profile, boolean running) {
            return new Claim(state, consumer, profile, running, 0, 0, 0, 1, 1, false);
        }

        /** A switched load that is on: what the grid reading shows of it, what it draws and what it must keep. */
        static Claim switchedOn(ParticipantState state, EnergyConsumer consumer, PowerProfile profile, double reflected,
                double draw, double fixed) {
            return new Claim(state, consumer, profile, true, reflected, draw, fixed, 1, 1, false);
        }

        /** A load on its way up by {@code rise} watts, none of which can be taken back. */
        static Claim rising(ParticipantState state, EnergyConsumer consumer, PowerProfile profile, boolean running,
                double rise, boolean pending) {
            return new Claim(state, consumer, profile, running, rise, rise, rise, 1, 1, pending);
        }

        /**
         * Returns what switching it off would add to the export: the draw the grid reading shows less what it keeps.
         */
        double reclaimable() {
            return pending ? 0 : reflected - fixed;
        }
    }
}
