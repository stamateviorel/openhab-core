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
package org.openhab.core.energy.engine.support;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Answers the one question the electrical-limit floor needs: how much site load would this action
 * cause, in watts. Load is positive under the site sign convention of {@link SignConvention}: a
 * consumer's power and a charging battery are load, PV and grid supply are negative load. A current
 * is converted as amperes times nominal voltage times phase count. A current-steered consumer that
 * declares no phases is taken to draw on three, the worst case for every limit; anything else that
 * declares none counts as one. The current of a provider is always taken on three, see {@link
 * #wattsPerAmpere}. A mode books the draw the site declared for it and has no estimate when none
 * was declared.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public class PowerEstimator {

    private final double nominalVoltage;

    /** Creates the estimator. */
    public PowerEstimator(double nominalVoltage) {
        this.nominalVoltage = nominalVoltage;
    }

    /** The phase count assumed for a current whose phases are not known. */
    static final int WORST_CASE_PHASES = 3;

    /** How far the mains voltage may be above its nominal value. */
    public static final double MAINS_TOLERANCE = 1.1;

    /**
     * Returns the number of phases the participant draws on: the declared ones, three for a
     * current-steered consumer that declares none, one otherwise.
     */
    public int phaseCount(ParticipantState state) {
        int declared = state.phases().size();
        if (declared > 0) {
            return declared;
        }
        return isCurrentSteered(state) ? WORST_CASE_PHASES : 1;
    }

    /** Tells whether this participant is a consumer steered by a current. */
    public static boolean isCurrentSteered(ParticipantState state) {
        return state.consumer().filter(
                consumer -> consumer.profile() instanceof ControllableProfile profile && profile.isCurrentBased())
                .isPresent();
    }

    /**
     * Returns how much of a load lands on each phase. Declared phases share it evenly. A participant
     * that declares none may sit on any phase, so a load is booked on every one of the given phases
     * at the share {@link #phaseCount} gives, and a supply is credited to none.
     */
    public Map<Integer, Double> phaseShares(double watts, ParticipantState state, Set<Integer> undeclaredPhases) {
        Map<Integer, Double> shares = new TreeMap<>();
        Set<Integer> phases = state.phases();
        if (phases.isEmpty()) {
            if (watts > 0) {
                undeclaredPhases.forEach(phase -> shares.put(phase, watts / phaseCount(state)));
            }
            return shares;
        }
        phases.forEach(phase -> shares.put(phase, watts / phases.size()));
        return shares;
    }

    /**
     * Tells whether the participant is running: it draws power, or it reports being on, a setpoint
     * above zero, or a mode other than its most restricted one that draws power.
     */
    public boolean isRunning(ParticipantState state) {
        if (state.hasMeasurement() && currentLoadWatts(state) > EngineUnits.EPSILON) {
            return true;
        }
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty()) {
            return false;
        }
        return switch (consumer.get().profile()) {
            case ControllableProfile controllable ->
                EngineProhibitions.reportedSetpoint(state, controllable).orElse(0) > EngineUnits.EPSILON
                        || state.isReportedOn();
            case ModeControllableProfile modes ->
                reportedMode(state, modes).filter(mode -> !mode.equalsIgnoreCase(modes.mostRestricted()))
                        .flatMap(modes::drawOf).map(EngineUnits::watts).filter(OptionalDouble::isPresent)
                        .filter(draw -> draw.getAsDouble() > EngineUnits.EPSILON).isPresent();
            default -> state.isReportedOn();
        };
    }

    /**
     * Returns the load the participant is known to draw or to be set to, whichever is larger: its
     * measurement, its reported setpoint or mode, its rating while it reports being on.
     */
    public double currentDrawWatts(ParticipantState state) {
        double draw = Math.max(0, currentLoadWatts(state));
        Optional<EnergyConsumer> consumer = state.consumer();
        if (consumer.isEmpty()) {
            return draw;
        }
        double reported = switch (consumer.get().profile()) {
            case ControllableProfile controllable -> EngineProhibitions.reportedSetpoint(state, controllable).orElse(0)
                    * (controllable.isCurrentBased() ? nominalVoltage * phaseCount(state) : 1);
            case ModeControllableProfile modes -> reportedModeWatts(state, modes);
            default -> state.isReportedOn() ? ratedLoadWatts(state).orElse(0) : 0;
        };
        return Math.max(draw, reported);
    }

    /**
     * Tells whether an action can only lower the participant's draw or leave it where it is.
     */
    public boolean doesNotRaise(ParticipantState state, ControlAction action) {
        if (action instanceof ControlAction.Stop || action instanceof ControlAction.Hold
                || action instanceof ControlAction.Switch onOff && !onOff.on()) {
            return true;
        }
        OptionalInt byPosition = comparedToReportedMode(state, action);
        if (byPosition.isPresent()) {
            return byPosition.getAsInt() <= 0;
        }
        OptionalDouble estimate = loadWatts(state, action);
        return estimate.isPresent() && estimate.getAsDouble() <= currentDrawWatts(state) + EngineUnits.EPSILON;
    }

    /** Tells whether an action takes a running participant below the draw it has now. */
    public boolean lowers(ParticipantState state, ControlAction action) {
        if (!isRunning(state)) {
            return false;
        }
        if (action instanceof ControlAction.Stop || action instanceof ControlAction.Switch onOff && !onOff.on()) {
            return true;
        }
        OptionalInt byPosition = comparedToReportedMode(state, action);
        if (byPosition.isPresent()) {
            return byPosition.getAsInt() < 0;
        }
        OptionalDouble estimate = loadWatts(state, action);
        return estimate.isPresent() && estimate.getAsDouble() < currentDrawWatts(state) - EngineUnits.EPSILON;
    }

    /**
     * Compares the mode an action selects with the one the participant reports by their position,
     * negative when the action's is more restricted; empty when either is unknown.
     */
    private static OptionalInt comparedToReportedMode(ParticipantState state, ControlAction action) {
        if (!(action instanceof ControlAction.SetMode mode) || !(state.participant() instanceof EnergyConsumer consumer)
                || !(consumer.profile() instanceof ModeControllableProfile modes)) {
            return OptionalInt.empty();
        }
        Optional<String> reported = reportedMode(state, modes);
        if (reported.isEmpty()) {
            return OptionalInt.empty();
        }
        OptionalInt target = modes.indexOf(mode.mode());
        OptionalInt current = modes.indexOf(reported.get());
        return target.isPresent() && current.isPresent()
                ? OptionalInt.of(Integer.compare(target.getAsInt(), current.getAsInt()))
                : OptionalInt.empty();
    }

    private double reportedModeWatts(ParticipantState state, ModeControllableProfile modes) {
        Optional<String> reported = reportedMode(state, modes);
        return reported.isEmpty() ? 0 : loadWatts(state, ControlAction.mode(reported.get())).orElse(0);
    }

    /** Returns the mode a mode consumer reports, spelled as declared. */
    static Optional<String> reportedMode(ParticipantState state, ModeControllableProfile modes) {
        String reported = state.reportedState();
        if (reported == null) {
            return Optional.empty();
        }
        String trimmed = reported.trim();
        return modes.modes().stream().filter(mode -> mode.equalsIgnoreCase(trimmed)).findFirst();
    }

    /** Estimates the site load an action would cause. */
    public OptionalDouble loadWatts(ParticipantState state, ControlAction action) {
        double sign = sign(state.participant());
        return switch (action) {
            case ControlAction.Hold hold -> OptionalDouble.of(currentLoadWatts(state));
            case ControlAction.Switch onOff -> onOff.on() ? ratedLoadWatts(state) : OptionalDouble.of(0);
            case ControlAction.SetPower power -> scale(EngineUnits.watts(power.power()), sign);
            case ControlAction.SetCurrent current ->
                scale(EngineUnits.amperes(current.current()), sign * wattsPerAmpere(state));
            case ControlAction.SetMode mode -> state.participant() instanceof EnergyConsumer consumer
                    && consumer.profile() instanceof ModeControllableProfile modes
                            ? modes.drawOf(mode.mode()).map(EngineUnits::watts).orElse(OptionalDouble.empty())
                            : OptionalDouble.empty();
            case ControlAction.Stop stop -> OptionalDouble.of(0);
        };
    }

    /**
     * Returns the power an ampere of a setpoint stands for. The current of a battery may be the one on its direct
     * current side, whose voltage is declared nowhere, so a provider is taken at three phases whatever it declares:
     * more than the voltage of a home battery, so that a limit is never judged on too little.
     */
    public double wattsPerAmpere(ParticipantState state) {
        return nominalVoltage * (state.participant() instanceof EnergyConsumer ? phaseCount(state) : WORST_CASE_PHASES);
    }

    /** Returns the load the participant is drawing right now, as far as the snapshot knows. */
    public double currentLoadWatts(ParticipantState state) {
        return state.hasMeasurement() ? sign(state.participant()) * state.measuredWatts() : 0;
    }

    /**
     * Returns the part of a consumer's measured draw that its setpoint explains: no more than the setpoint it reports
     * stands for with the mains at the top of its tolerance. A meter that lags behind a setpoint that was lowered
     * shows a draw that is gone, and what is left in a grid reading once that is taken out would pass for free.
     */
    public double explainedLoadWatts(ParticipantState state) {
        double measured = Math.max(0, currentLoadWatts(state));
        if (!(state.participant() instanceof EnergyConsumer consumer)
                || !(consumer.profile() instanceof ControllableProfile profile)) {
            return measured;
        }
        OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
        double perUnit = profile.isCurrentBased() ? wattsPerAmpere(state) : 1;
        return reported.isEmpty() ? measured
                : Math.min(measured, Math.max(0, reported.getAsDouble()) * perUnit * MAINS_TOLERANCE);
    }

    /**
     * Returns the smallest site load the participant may be steered to while it keeps running - the
     * hard floor of a {@link ControllableProfile}, below which the device has to be stopped instead
     * of throttled.
     */
    public OptionalDouble minimumLoadWatts(ParticipantState state) {
        if (!(state.participant() instanceof EnergyConsumer consumer)) {
            return OptionalDouble.empty();
        }
        if (!(consumer.profile() instanceof ControllableProfile controllable)) {
            return OptionalDouble.empty();
        }
        if (controllable.isPowerBased()) {
            return EngineUnits.watts(controllable.min());
        }
        return scale(EngineUnits.amperes(controllable.min()), nominalVoltage * phaseCount(state));
    }

    /** Returns the largest site load the participant may be steered to. */
    public OptionalDouble ratedLoadWatts(ParticipantState state) {
        if (!(state.participant() instanceof EnergyConsumer consumer)) {
            return OptionalDouble.empty();
        }
        PowerProfile profile = consumer.profile();
        return switch (profile) {
            case SimpleProfile simple -> {
                QuantityType<Power> figure = simple.powerFigure().orElse(null);
                yield figure == null ? OptionalDouble.empty() : EngineUnits.watts(figure);
            }
            case BatchProfile batch -> EngineUnits.watts(batch.admissionPower());
            case ControllableProfile controllable -> controllable.isPowerBased() ? EngineUnits.watts(controllable.max())
                    : scale(EngineUnits.amperes(controllable.max()), nominalVoltage * phaseCount(state));
            case ModeControllableProfile modes ->
                modes.modes().stream().map(modes::drawOf).flatMap(Optional::stream).map(EngineUnits::watts)
                        .filter(OptionalDouble::isPresent).mapToDouble(OptionalDouble::getAsDouble).max();
        };
    }

    /** Returns the nominal phase voltage used for current-to-power conversions. */
    public double nominalVoltage() {
        return nominalVoltage;
    }

    /**
     * Returns the coefficient turning a participant's own power into site load, under the one site
     * sign convention.
     */
    private static double sign(EnergyParticipant participant) {
        return SignConvention.loadWatts(participant, 1);
    }

    private static OptionalDouble scale(OptionalDouble value, double factor) {
        return value.isPresent() ? OptionalDouble.of(value.getAsDouble() * factor) : OptionalDouble.empty();
    }

    /**
     * A lower setpoint for a load and the draw it aims at.
     *
     * @param action the setpoint to command
     * @param targetWatts the draw that was asked for, before it was put on the step grid
     */
    public record Lowered(ControlAction action, double targetWatts) {
    }

    /**
     * Returns the setpoint that takes the given power off a setpoint load: on the step grid, never below the load's
     * minimum. Empty when the load takes no setpoint, its minimum is unknown, or nothing can be taken off.
     *
     * @param state the load
     * @param draw what the load draws now, in watts
     * @param reduction how much is to come off, in watts
     * @param steering the step sizes
     * @return the lower setpoint
     */
    public Optional<Lowered> lower(ParticipantState state, double draw, double reduction, SteeringSettings steering) {
        EnergyConsumer consumer = state.consumer().orElseThrow();
        if (!(consumer.profile() instanceof ControllableProfile profile)) {
            return Optional.empty();
        }
        OptionalDouble minimum = minimumLoadWatts(state);
        if (minimum.isEmpty()) {
            return Optional.empty();
        }
        double wanted = Math.max(minimum.getAsDouble(), draw - reduction);
        if (wanted >= draw - EngineUnits.EPSILON) {
            return Optional.empty();
        }
        if (profile.isCurrentBased()) {
            double wattsPerAmpere = nominalVoltage() * phaseCount(state);
            double step = steering.currentStep();
            double amperes = Math.floor(wanted / wattsPerAmpere / step + EngineUnits.EPSILON) * step;
            double min = EngineUnits.convert(profile.min(), Units.AMPERE).orElse(0);
            return Optional.of(new Lowered(ControlAction.amperes(Math.max(min, amperes)), wanted));
        }
        double step = steering.powerStep();
        return Optional.of(new Lowered(
                ControlAction
                        .watts(Math.max(minimum.getAsDouble(), Math.floor(wanted / step + EngineUnits.EPSILON) * step)),
                wanted));
    }
}
