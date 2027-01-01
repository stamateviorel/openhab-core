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
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Brings a phase, or the site as a whole, back under its budget when what is measured already exceeds it, which no
 * increase the floor refuses can do. The load of a phase is the grid reading of that phase, so only a phase with a
 * reading of its own is judged. The load of the site is its import: the fuse sits at the grid connection, and what the
 * sun and the battery deliver does not pass it. The phases go first, since what they take off lowers the import. The
 * consumer drawing most on the overloaded phase is reduced first, down to its minimum; if the phase is
 * still over, the largest are then stopped or switched off. A load inside its minimum on time is switched off only when
 * that is not enough either, the least important first. A consumer that is hands-off or a program that is running is
 * never touched, and one whose last command is not yet acknowledged is left to finish. Its decisions are electrical
 * limits, the strongest rung, so neither a charge mode nor a device protection outbids them.
 * <p>
 * A steered battery discharges to hold the import under the total budget. Where the site has one, loads are reduced for
 * that budget only once the excess has lasted long enough for the battery to have answered.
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

    /** The key of the site as a whole next to the phases, whose numbers start at one. */
    private static final int SITE = 0;

    /** How long a battery and the grid meter may take to show what the battery was told. */
    private static final Duration BATTERY_RESPONSE = Duration.ofSeconds(30);

    private static final Comparator<Load> LARGEST_FIRST = Comparator.<Load> comparingDouble(load -> -load.draw())
            .thenComparing(load -> load.state().id());

    private static final Comparator<Load> LEAST_IMPORTANT_FIRST = Comparator
            .<Load> comparingInt(load -> -load.state().consumer().map(EnergyConsumer::priority).orElse(0))
            .thenComparing(LARGEST_FIRST);

    private volatile SteeringSettings settings;
    private volatile @Nullable Instant siteOverSince;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public PhaseOverloadAlgorithm(Map<String, Object> properties) {
        this.settings = SteeringSettings.fromProperties(properties);
    }

    /**
     * Creates the algorithm with the given settings.
     * Not a public constructor: the component runtime tries every public constructor with as many
     * arguments as the activating one.
     */
    public static PhaseOverloadAlgorithm withSettings(SteeringSettings settings) {
        return new PhaseOverloadAlgorithm(settings);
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
        double siteImport = importWatts(context);
        boolean siteOver = isSiteOver(context, siteImport);
        // a stale reading is the safe state's business, and it floors everything already
        if (budgets.isEmpty() && !siteOver || context.measurementsStale()) {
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
            if (draw > EngineUnits.EPSILON) {
                loads.add(new Load(state, draw));
            }
        }

        if (siteOver) {
            budgets.put(SITE, context.limits().totalBudgetWatts().orElseThrow());
            used.put(SITE, siteImport);
        }

        List<Decision> decisions = new ArrayList<>();
        for (int stage = 1; stage <= 3; stage++) {
            boolean lastResort = stage == 3;
            if (lastResort) {
                bookReductionsUnderWay(context, used, estimator, budgeted);
            }
            for (Integer phase : overloaded(used, budgets)) {
                List<Load> onPhase = new ArrayList<>(loads);
                onPhase.removeIf(load -> load.draw() <= EngineUnits.EPSILON);
                onPhase.removeIf(load -> shareOn(phase, load.state(), estimator, budgeted) <= 0);
                onPhase.removeIf(load -> lastResort && load.heldBy(context).isEmpty());
                onPhase.sort(lastResort ? LEAST_IMPORTANT_FIRST : LARGEST_FIRST);
                for (Load load : onPhase) {
                    double excess = excessOf(used, budgets, phase);
                    if (excess <= EngineUnits.EPSILON) {
                        break;
                    }
                    Optional<Decision> decision = switch (stage) {
                        case 1 ->
                            reduce(load, phase, excess, budgets.getOrDefault(phase, 0.0), estimator, budgeted, current);
                        case 2 -> shed(context, load, phase, estimator);
                        default -> shedHeld(context, load, phase, excess);
                    };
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

    /** Returns what the site draws from the grid, zero while it exports or the reading is unknown. */
    private static double importWatts(EnergyContext context) {
        QuantityType<?> grid = context.gridPower();
        return grid == null ? 0 : Math.max(0, -EngineUnits.watts(grid).orElse(0));
    }

    /**
     * Tells whether loads are to be reduced for the total budget: the import is above it, and a steered battery has had
     * the time to cover the excess.
     */
    private boolean isSiteOver(EnergyContext context, double siteImport) {
        OptionalDouble budget = context.limits().totalBudgetWatts();
        if (context.measurementsStale() || budget.isEmpty()
                || siteImport <= budget.getAsDouble() + EngineUnits.EPSILON) {
            siteOverSince = null;
            return false;
        }
        Instant now = context.timestamp();
        Instant since = siteOverSince;
        if (since == null || since.isAfter(now)) {
            since = now;
            siteOverSince = now;
        }
        return !hasSteeredBattery(context) || !now.isBefore(since.plus(BATTERY_RESPONSE));
    }

    private static boolean hasSteeredBattery(EnergyContext context) {
        return context.providers().stream().flatMap(state -> state.provider().stream())
                .anyMatch(provider -> provider.role() == ProviderRole.BATTERY && provider.isControllable());
    }

    /** Returns the part of a consumer's draw that counts on a phase, all of it for the site as a whole. */
    private static double shareOn(int phase, ParticipantState state, PowerEstimator estimator, Set<Integer> budgeted) {
        return phase == SITE ? 1 : estimator.phaseShares(1, state, budgeted).getOrDefault(phase, 0.0);
    }

    /**
     * Takes off what the commands that are still on their way will take off. Without it the last resort would cut a
     * minimum on time short for an excess that is about to go.
     */
    private static void bookReductionsUnderWay(EnergyContext context, Map<Integer, Double> used,
            PowerEstimator estimator, Set<Integer> budgeted) {
        for (ParticipantState state : context.consumers()) {
            ControlAction pending = state.pendingCommand();
            if (pending == null || EngineProhibitions.isExemptFromShedding(state)) {
                continue;
            }
            double draw = state.hasMeasurement() ? Math.max(0, state.measuredWatts())
                    : estimator.currentDrawWatts(state);
            double after = estimator.loadWatts(state, pending).orElse(draw);
            book(used, estimator, state, Math.min(0, after - draw), budgeted);
        }
    }

    private static List<Integer> overloaded(Map<Integer, Double> used, Map<Integer, Double> budgets) {
        return budgets.keySet().stream().filter(phase -> excessOf(used, budgets, phase) > EngineUnits.EPSILON)
                .sorted(Comparator.<Integer, Boolean> comparing(phase -> phase == SITE)
                        .thenComparingDouble(phase -> -excessOf(used, budgets, phase)).thenComparing(phase -> phase))
                .toList();
    }

    private static double excessOf(Map<Integer, Double> used, Map<Integer, Double> budgets, int phase) {
        return used.getOrDefault(phase, 0.0) - budgets.getOrDefault(phase, 0.0);
    }

    /**
     * Adds a change of draw to the site and to the phases a consumer draws on, in the proportion it draws on them.
     */
    private static void book(Map<Integer, Double> used, PowerEstimator estimator, ParticipantState state, double watts,
            Set<Integer> budgeted) {
        double sign = Math.signum(watts);
        estimator.phaseShares(Math.abs(watts), state, budgeted)
                .forEach((phase, share) -> used.computeIfPresent(phase, (key, value) -> value + sign * share));
        used.computeIfPresent(SITE, (key, value) -> value + watts);
    }

    /** Reduces a setpoint consumer to just what removes the excess, never below its minimum. */
    private Optional<Decision> reduce(Load load, int phase, double excess, double phaseBudget, PowerEstimator estimator,
            Set<Integer> budgeted, SteeringSettings current) {
        ParticipantState state = load.state();
        double share = shareOn(phase, state, estimator, budgeted);
        if (share <= 0) {
            return Optional.empty();
        }
        Optional<PowerEstimator.Lowered> lowered = estimator.lower(state, load.draw(), excess / share, current);
        if (lowered.isEmpty()) {
            return Optional.empty();
        }
        ControlAction action = lowered.get().action();
        double wanted = lowered.get().targetWatts();
        if (estimator.loadWatts(state, action).orElse(load.draw()) >= load.draw() - EngineUnits.EPSILON) {
            return Optional.empty();
        }
        if (phase == SITE) {
            return Optional.of(decision(state, action,
                    "the site is over its power budget by " + format(excess)
                            + " W, so its largest flexible load is reduced")
                    .withReasonCode(ReasonCodes.SITE_OVERLOAD_REDUCE,
                            Map.of("excessW", ReasonCodes.round(excess), "limitW", ReasonCodes.round(phaseBudget),
                                    "loadW", ReasonCodes.round(load.draw()), "targetW", ReasonCodes.round(wanted))));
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
    private Optional<Decision> shed(EnergyContext context, Load load, int phase, PowerEstimator estimator) {
        ParticipantState state = load.state();
        EnergyConsumer consumer = state.consumer().orElseThrow();
        ControlAction action;
        switch (consumer.profile()) {
            case ControllableProfile profile -> action = ControlAction.stop();
            case SimpleProfile profile -> {
                if (load.heldBy(context).isPresent()) {
                    return Optional.empty();
                }
                action = ControlAction.off();
            }
            case ModeControllableProfile modes -> {
                action = ControlAction.mode(modes.mostRestricted());
                if (estimator.loadWatts(state, action).orElse(load.draw()) >= load.draw() - EngineUnits.EPSILON) {
                    return Optional.empty();
                }
            }
            default -> {
                return Optional.empty();
            }
        }
        boolean site = phase == SITE;
        return Optional.of(decision(state, action,
                (site ? "the site is still over its power budget" : "a phase is still over its budget")
                        + " with everything at its minimum")
                .withReasonCode(site ? ReasonCodes.SITE_OVERLOAD_SHED : ReasonCodes.PHASE_OVERLOAD_SHED,
                        Map.of("loadW", ReasonCodes.round(load.draw()))));
    }

    /** Switches off a load inside its minimum on time, which a tripped fuse would cut short as well. */
    private static Optional<Decision> shedHeld(EnergyContext context, Load load, int phase, double excess) {
        return load.heldBy(context).map(held -> decision(load.state(), ControlAction.off(),
                (phase == SITE ? "the site is still over its power budget by "
                        : "phase " + phase + " is still over its budget by ") + format(excess)
                        + " W with everything else at its minimum or off, so its minimum on time is cut short to "
                        + "protect the fuse: " + held)
                .withReasonCode(ReasonCodes.OVERLOAD_MIN_ON_CUT,
                        Map.of("excessW", ReasonCodes.round(excess), "loadW", ReasonCodes.round(load.draw()))));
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

        /** Returns why the minimum on time of this load keeps it on, empty when it does not. */
        Optional<String> heldBy(EnergyContext context) {
            return EngineProhibitions.protectionHolding(state, context);
        }

        double draw() {
            return draw;
        }

        void draw(double watts) {
            draw = watts;
        }
    }
}
