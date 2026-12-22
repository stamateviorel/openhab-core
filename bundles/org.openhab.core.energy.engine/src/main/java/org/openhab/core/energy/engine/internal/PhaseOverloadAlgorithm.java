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
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.unit.Units;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Brings a phase back under its budget when what is measured on it already exceeds it, which no increase the floor
 * refuses can do. The load of a phase is the grid reading of that phase, so only a phase with a reading of its own is
 * judged. The consumer drawing most on the overloaded phase is reduced first, down to its minimum; if the phase is
 * still over, the largest are then stopped or switched off, a load held by a device protection excepted. A consumer
 * that is hands-off or a program that is running is never touched, and one whose last command is not yet
 * acknowledged is left to finish. Its decisions are electrical limits, the strongest rung, so a charge mode does not
 * outbid them.
 * <p>
 * A load without a measurement is already in the reading of the phase and is judged on what it reports setting.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class PhaseOverloadAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "phase-overload";

    private static final double EPSILON = 1e-6;

    private volatile SteeringSettings settings;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public PhaseOverloadAlgorithm(Map<String, Object> properties) {
        this.settings = SteeringSettings.fromProperties(properties);
    }

    PhaseOverloadAlgorithm(SteeringSettings settings) {
        this.settings = settings;
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return DeviceProtectionAlgorithm.PRIORITY;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        Map<Integer, Double> budgets = new TreeMap<>();
        for (Integer phase : context.measuredPhases()) {
            OptionalDouble budget = context.limits().phaseBudgetWatts(phase);
            if (budget.isPresent()) {
                budgets.put(phase, budget.getAsDouble());
            }
        }
        // a stale reading is the safe state's business, and it floors everything already
        if (budgets.isEmpty() || context.measurementsStale()) {
            return List.of();
        }
        SteeringSettings current = settings;
        PowerEstimator estimator = new PowerEstimator(current.nominalVoltage());
        Set<Integer> budgeted = context.limits().phaseBudgets().keySet();

        Map<Integer, Double> used = new HashMap<>();
        for (Integer phase : budgets.keySet()) {
            used.put(phase, context.uncontrolledPhaseWatts(phase));
        }
        List<Load> loads = new ArrayList<>();
        for (ParticipantState state : context.consumers()) {
            if (EngineProhibitions.isExemptFromShedding(state) || state.commandPending()) {
                // what it draws stays where the reading has it, and nothing is asked of it
                if (state.hasMeasurement() && !state.phases().isEmpty()) {
                    book(used, estimator, state, Math.max(0, state.measuredWatts()), budgeted);
                }
                continue;
            }
            double draw = state.hasMeasurement() ? Math.max(0, state.measuredWatts())
                    : estimator.currentDrawWatts(state);
            if (state.hasMeasurement() && !state.phases().isEmpty()) {
                book(used, estimator, state, draw, budgeted);
            }
            if (draw > EPSILON) {
                loads.add(new Load(state, draw));
            }
        }

        List<Decision> decisions = new ArrayList<>();
        for (int stage = 1; stage <= 2; stage++) {
            for (Integer phase : overloaded(used, budgets)) {
                List<Load> onPhase = new ArrayList<>(loads);
                onPhase.removeIf(load -> load.draw() <= EPSILON);
                onPhase.removeIf(
                        load -> estimator.phaseShares(1, load.state(), budgeted).getOrDefault(phase, 0.0) <= 0);
                onPhase.sort(Comparator.<Load> comparingDouble(load -> -load.draw())
                        .thenComparing(load -> load.state().id()));
                for (Load load : onPhase) {
                    double excess = excessOf(used, budgets, phase);
                    if (excess <= EPSILON) {
                        break;
                    }
                    Optional<Decision> decision = stage == 1
                            ? reduce(load, phase, excess, budgets.getOrDefault(phase, 0.0), estimator, budgeted,
                                    current)
                            : shed(context, load, estimator);
                    if (decision.isEmpty()) {
                        continue;
                    }
                    Decision made = decision.get();
                    double after = estimator.loadWatts(load.state(), made.action()).orElse(0);
                    book(used, estimator, load.state(), after - load.draw(), budgeted);
                    load.draw(after);
                    decisions.removeIf(earlier -> earlier.participantId().equals(made.participantId()));
                    decisions.add(made);
                }
            }
        }
        return decisions;
    }

    private static List<Integer> overloaded(Map<Integer, Double> used, Map<Integer, Double> budgets) {
        return budgets.keySet().stream().filter(phase -> excessOf(used, budgets, phase) > EPSILON).sorted(Comparator
                .<Integer> comparingDouble(phase -> -excessOf(used, budgets, phase)).thenComparing(phase -> phase))
                .toList();
    }

    private static double excessOf(Map<Integer, Double> used, Map<Integer, Double> budgets, int phase) {
        return used.getOrDefault(phase, 0.0) - budgets.getOrDefault(phase, 0.0);
    }

    /** Adds a change of draw to the phases a consumer draws on, in the proportion it draws on them. */
    private static void book(Map<Integer, Double> used, PowerEstimator estimator, ParticipantState state, double watts,
            Set<Integer> budgeted) {
        double sign = Math.signum(watts);
        estimator.phaseShares(Math.abs(watts), state, budgeted)
                .forEach((phase, share) -> used.computeIfPresent(phase, (key, value) -> value + sign * share));
    }

    /** Reduces a setpoint consumer to just what removes the excess, never below its minimum. */
    private Optional<Decision> reduce(Load load, int phase, double excess, double phaseBudget, PowerEstimator estimator,
            Set<Integer> budgeted, SteeringSettings current) {
        ParticipantState state = load.state();
        EnergyConsumer consumer = state.consumer().orElseThrow();
        if (!(consumer.profile() instanceof ControllableProfile profile)) {
            return Optional.empty();
        }
        double share = estimator.phaseShares(1, state, budgeted).getOrDefault(phase, 0.0);
        OptionalDouble minimum = estimator.minimumLoadWatts(state);
        if (share <= 0 || minimum.isEmpty()) {
            return Optional.empty();
        }
        double wanted = Math.max(minimum.getAsDouble(), load.draw() - excess / share);
        if (wanted >= load.draw() - EPSILON) {
            return Optional.empty();
        }
        ControlAction action;
        if (profile.isCurrentBased()) {
            double wattsPerAmpere = estimator.nominalVoltage() * estimator.phaseCount(state);
            double step = current.currentStep();
            double amperes = Math.floor(wanted / wattsPerAmpere / step + EPSILON) * step;
            double min = EngineUnits.convert(profile.min(), Units.AMPERE).orElse(0);
            action = ControlAction.amperes(Math.max(min, amperes));
        } else {
            double step = current.powerStep();
            action = ControlAction.watts(Math.max(minimum.getAsDouble(), Math.floor(wanted / step + EPSILON) * step));
        }
        if (estimator.loadWatts(state, action).orElse(load.draw()) >= load.draw() - EPSILON) {
            return Optional.empty();
        }
        return Optional.of(decision(state, action,
                "phase " + phase + " is over its budget by " + format(excess)
                        + " W, so its largest flexible load is reduced")
                .withReasonCode(ReasonCodes.PHASE_OVERLOAD_REDUCE,
                        Map.of("phase", phase, "excessW", ReasonCodes.round(excess), "phaseBudgetW",
                                ReasonCodes.round(phaseBudget), "phaseBudgetA",
                                ReasonCodes.round(phaseBudget / current.nominalVoltage()), "loadW",
                                ReasonCodes.round(load.draw()), "targetW", ReasonCodes.round(wanted))));
    }

    /** Stops or switches off a load that cannot be reduced any further. */
    private Optional<Decision> shed(EnergyContext context, Load load, PowerEstimator estimator) {
        ParticipantState state = load.state();
        EnergyConsumer consumer = state.consumer().orElseThrow();
        ControlAction action;
        switch (consumer.profile()) {
            case ControllableProfile profile -> action = ControlAction.stop();
            case SimpleProfile profile -> {
                if (EngineProhibitions.protectionHolding(state, context).isPresent()) {
                    return Optional.empty();
                }
                action = ControlAction.off();
            }
            case ModeControllableProfile modes -> {
                action = ControlAction.mode(modes.mostRestricted());
                if (estimator.loadWatts(state, action).orElse(load.draw()) >= load.draw() - EPSILON) {
                    return Optional.empty();
                }
            }
            default -> {
                return Optional.empty();
            }
        }
        return Optional.of(decision(state, action, "a phase is still over its budget with everything at its minimum")
                .withReasonCode(ReasonCodes.PHASE_OVERLOAD_SHED, Map.of("loadW", ReasonCodes.round(load.draw()))));
    }

    private static Decision decision(ParticipantState state, ControlAction action, String reason) {
        return new Decision(state.id(), action, ID, DeviceProtectionAlgorithm.PRIORITY, DecisionKind.ELECTRICAL_LIMIT,
                reason);
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    /** A consumer drawing power, with the draw this evaluation currently books for it. */
    private static final class Load {

        private final ParticipantState state;
        private double draw;

        private Load(ParticipantState state, double draw) {
            this.state = state;
            this.draw = draw;
        }

        ParticipantState state() {
            return state;
        }

        double draw() {
            return draw;
        }

        void draw(double watts) {
            draw = watts;
        }
    }
}
