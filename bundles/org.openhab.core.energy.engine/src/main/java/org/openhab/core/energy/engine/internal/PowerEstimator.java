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

import java.util.Optional;
import java.util.OptionalDouble;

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

/**
 * Answers the one question the electrical-limit floor needs: how much site load would this action
 * cause, in watts. Load is positive under the site sign convention of {@link SignConvention}: a
 * consumer's power and a charging battery are load, PV and grid supply are negative load. A current
 * is converted as amperes times nominal voltage times phase count, one phase when none is declared.
 * A mode books the draw the site declared for it and has no estimate when none was declared.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PowerEstimator {

    private final double nominalVoltage;

    /** Creates the estimator. */
    public PowerEstimator(double nominalVoltage) {
        this.nominalVoltage = nominalVoltage;
    }

    /**
     * Returns the number of phases the participant draws on, falling back to one when nothing is
     * declared.
     */
    public int phaseCount(ParticipantState state) {
        return Math.max(1, state.phases().size());
    }

    /** Estimates the site load an action would cause. */
    public OptionalDouble loadWatts(ParticipantState state, ControlAction action) {
        double sign = sign(state.participant());
        return switch (action) {
            case ControlAction.Hold hold -> OptionalDouble.of(currentLoadWatts(state));
            case ControlAction.Switch onOff -> onOff.on() ? ratedLoadWatts(state) : OptionalDouble.of(0);
            case ControlAction.SetPower power -> scale(EngineUnits.watts(power.power()), sign);
            case ControlAction.SetCurrent current -> state.participant() instanceof EnergyConsumer
                    ? scale(EngineUnits.amperes(current.current()), nominalVoltage * phaseCount(state))
                    : OptionalDouble.empty();
            case ControlAction.SetMode mode -> state.participant() instanceof EnergyConsumer consumer
                    && consumer.profile() instanceof ModeControllableProfile modes
                            ? modes.drawOf(mode.mode()).map(EngineUnits::watts).orElse(OptionalDouble.empty())
                            : OptionalDouble.empty();
            case ControlAction.Stop stop -> OptionalDouble.of(0);
        };
    }

    /** Returns the load the participant is drawing right now, as far as the snapshot knows. */
    public double currentLoadWatts(ParticipantState state) {
        return state.hasMeasurement() ? sign(state.participant()) * state.measuredWatts() : 0;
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

    /**
     * Returns the per-phase share of a total load, assuming an even split across the declared
     * phases.
     */
    public double perPhaseWatts(double totalWatts, ParticipantState state) {
        return totalWatts / phaseCount(state);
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
}
