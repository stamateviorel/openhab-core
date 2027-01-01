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
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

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
import org.openhab.core.energy.surplus.internal.SurplusWalk;
import org.openhab.core.library.types.QuantityType;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Brings a phase, or the site as a whole, back under its budget when what is measured already exceeds it, which no
 * increase the floor refuses can do. A phase is judged on the grid reading of that phase, so only a phase with a
 * reading of its own is judged. The site is judged on its import: the fuse sits at the grid connection, and what the
 * sun and the battery deliver does not pass it. The phases go first, since what they take off lowers the import.
 * <p>
 * The gentlest step comes first. Setpoint loads are turned down, the largest first, never below their minimum. If that
 * is not enough, loads are stopped or switched off, the least important first. A load inside its minimum on time and a
 * charger that holds its minimum are cut last, and only for an excess that an earlier judgement saw a minute before on
 * an older reading; a cut that turns out not to be needed is taken back.
 * <p>
 * Nothing is ever raised: a new setpoint is below the one the device reports, and a device that reports off or stopped
 * is not commanded again, whatever it still draws. A consumer that is hands-off or in shadow, a program that is running
 * and a load of unknown draw are never used. One whose last command is not yet acknowledged is left to finish, and what
 * that command takes off counts as gone.
 * <p>
 * After a decision the same reading is not judged again: the next judgement waits for a grid reading taken after the
 * devices had the time to follow, or for the meter to settle where the time of a reading is unknown. A steered battery
 * discharges to hold the import under the total budget, so loads are reduced for that budget only once the excess has
 * lasted long enough for the battery to have answered. Its decisions are electrical limits, the strongest rung, so
 * neither a charge mode nor a device protection outbids them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class PhaseOverloadAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm, ForgetsOnStop {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "phase-overload";

    /** The key of the site as a whole next to the phases, whose numbers start at one. */
    private static final int SITE = 0;

    /** How long a device, a battery and the grid meter may take to show what was asked. */
    private static final Duration RESPONSE = Duration.ofSeconds(30);

    /** How long an excess has to last before a minimum on time or a charger that holds its minimum is cut. */
    private static final Duration LASTING = Duration.ofSeconds(60);

    /** How long a load this response stopped or switched off is kept from starting again. */
    private static final Duration RESTART_WAIT = Duration.ofMinutes(5);

    /** The excess of the total budget that is no overload yet: this share of the budget, and at least this much. */
    private static final double SITE_MARGIN_SHARE = 0.01;
    private static final double SITE_MARGIN_WATTS = 50;

    private static final Comparator<Load> LARGEST_FIRST = Comparator.<Load> comparingDouble(load -> -load.draw)
            .thenComparing(load -> load.state.id());

    private static final Comparator<Load> LEAST_IMPORTANT_FIRST = Comparator
            .<Load> comparingInt(load -> -load.consumer.priority()).thenComparing(LARGEST_FIRST);

    private final Map<Integer, Seen> overSince = new HashMap<>();
    private final Map<String, Shed> shedAt = new TreeMap<>();
    private volatile SteeringSettings settings;
    private @Nullable Instant decidedAt;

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
    public synchronized void engineStopped() {
        overSince.clear();
        shedAt.clear();
        decidedAt = null;
    }

    @Override
    public synchronized List<Decision> evaluate(EnergyContext context) {
        Instant now = context.timestamp();
        shedAt.keySet().retainAll(context.participants().keySet());
        shedAt.values().removeIf(shed -> !now.isBefore(shed.at().plus(RESTART_WAIT)));
        if (context.measurementsStale()) {
            // a stale reading is the safe state's business, and it floors everything already
            overSince.clear();
            return List.of();
        }
        if (!showsTheLastDecision(context)) {
            return keptOff(context);
        }
        Books books = new Books(context, settings);
        Set<Integer> lasting = noteExcess(context, books);
        books.countReductionsUnderWay();
        books.turnDown();
        books.switchOff();
        books.lastResort(lasting);
        for (Decision decision : books.decisions) {
            decidedAt = now;
            if (decision.action() instanceof ControlAction.Stop) {
                shedAt.put(decision.participantId(), new Shed(now, "stopped"));
            } else if (decision.action() instanceof ControlAction.Switch) {
                shedAt.put(decision.participantId(), new Shed(now, "switched off"));
            }
        }
        List<Decision> decisions = new ArrayList<>(books.decisions);
        decisions.addAll(keptOff(context));
        return List.copyOf(decisions);
    }

    /**
     * Keeps what this response stopped or switched off as it is until the restart wait is over, so that an algorithm
     * that wants the load on does not bring the overload back the next minute. A device that runs again without a
     * command on its way was started by someone, and is judged like any other.
     */
    private List<Decision> keptOff(EnergyContext context) {
        DateTimeFormatter clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
        List<Decision> kept = new ArrayList<>();
        shedAt.forEach((id, shed) -> {
            ParticipantState state = context.participants().get(id);
            if (state == null || shed.at().equals(context.timestamp()) || !state.commandPending() && runs(state)) {
                return;
            }
            String from = clock.format(shed.at());
            String until = clock.format(shed.at().plus(RESTART_WAIT));
            kept.add(decision(state, ControlAction.hold(),
                    shed.how() + " for the fuse at " + from + ", not restarted before " + until)
                    .withReasonCode(ReasonCodes.OVERLOAD_RESTART_WAIT, Map.of("at", from, "until", until)));
        });
        return kept;
    }

    /** Tells whether a consumer reports that it is on, or a setpoint above zero. */
    private static boolean runs(ParticipantState state) {
        return state.consumer()
                .map(consumer -> consumer.profile() instanceof ControllableProfile profile
                        ? EngineProhibitions.reportedSetpoint(state, profile).orElse(0) > EngineUnits.EPSILON
                        : state.isReportedOn())
                .orElse(false);
    }

    /**
     * Tells whether the grid reading can show what the last decision did: it was taken after the devices had the time
     * to follow. Where the time of a reading is unknown the meter is given the time to settle, and a reading that is
     * not renewed is judged again once it would count as too old.
     */
    private boolean showsTheLastDecision(EnergyContext context) {
        Instant decided = decidedAt;
        Instant now = context.timestamp();
        if (decided == null || now.isBefore(decided)) {
            return true;
        }
        Instant read = context.gridReadAt();
        if (read == null) {
            return !now.isBefore(decided.plus(SurplusWalk.SWITCH_SETTLE));
        }
        return !read.isBefore(decided.plus(RESPONSE))
                || !now.isBefore(decided.plus(EnergyEngineConfiguration.DEFAULT_SAFETY_STALE_AFTER));
    }

    /**
     * Notes which budgets the readings exceed and returns those whose excess has lasted. An excess is forgotten once
     * it has not been seen for the time a meter takes to settle, so a short dip does not start it over. The site is
     * left out while a steered battery has not had the time to cover its excess.
     */
    private Set<Integer> noteExcess(EnergyContext context, Books books) {
        Instant now = context.timestamp();
        Set<Integer> lasting = new HashSet<>();
        overSince.keySet().retainAll(books.budgets.keySet());
        for (Integer key : List.copyOf(books.budgets.keySet())) {
            Seen before = overSince.get(key);
            if (!books.readsOver(key)) {
                if (before != null && !now.isBefore(before.last().plus(SurplusWalk.SWITCH_SETTLE))) {
                    overSince.remove(key);
                }
                continue;
            }
            Seen seen = before == null ? new Seen(now, context.gridReadAt(), now)
                    : new Seen(before.first(), before.readAt(), now);
            overSince.put(key, seen);
            if (seen.hasLasted(LASTING, context)) {
                lasting.add(key);
            }
            if (key == SITE && hasSteeredBattery(context) && !seen.hasLasted(RESPONSE, context)) {
                books.leaveOut(SITE);
            }
        }
        return lasting;
    }

    private static boolean hasSteeredBattery(EnergyContext context) {
        return context.providers().stream().flatMap(state -> state.provider().stream())
                .anyMatch(provider -> provider.role() == ProviderRole.BATTERY && provider.isControllable());
    }

    private static Decision decision(ParticipantState state, ControlAction action, String reason) {
        return new Decision(state.id(), action, ID, DeviceProtectionAlgorithm.PRIORITY, DecisionKind.ELECTRICAL_LIMIT,
                reason);
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    /**
     * Since when a budget has been seen exceeded.
     *
     * @param first the first judgement that saw the excess
     * @param readAt when the grid reading of that judgement was taken, if known
     * @param last the latest judgement that saw it
     */
    private record Seen(Instant first, @Nullable Instant readAt, Instant last) {

        /** Tells whether the excess was first seen this long ago, on an older reading than the one of this cycle. */
        boolean hasLasted(Duration time, EnergyContext context) {
            Instant then = readAt;
            Instant read = context.gridReadAt();
            return !context.timestamp().isBefore(first.plus(time))
                    && (then == null || read == null || read.isAfter(then));
        }
    }

    /**
     * A load this response stopped or switched off.
     *
     * @param at when
     * @param how the word for it in the reason: stopped or switched off
     */
    private record Shed(Instant at, String how) {
    }

    /** One thing asked of a load: the decision, the draw it leaves and, for a setpoint, the setpoint it sets. */
    private record Step(Decision decision, double after, double setpoint) {
    }

    /** A step that was taken, with the draw it took off and the decision it replaced. */
    private record Taken(Load load, Decision decision, double watts, @Nullable Decision earlier) {
    }

    /** Finds what one stage asks of a load for a budget that is over by the given excess. */
    @FunctionalInterface
    private interface Stage {
        Optional<Step> stepFor(Load load, int key, double excess);
    }

    /**
     * What one evaluation works on: the budgets that have a reading, what is drawn against each, and the loads that can
     * give way.
     */
    private static final class Books {

        private final EnergyContext context;
        private final SteeringSettings steering;
        private final PowerEstimator estimator;
        private final Set<Integer> budgeted;
        private final Map<Integer, Double> budgets = new TreeMap<>();
        private final Map<Integer, Double> read = new HashMap<>();
        private final Map<Integer, Double> used = new HashMap<>();
        private final List<Load> loads = new ArrayList<>();
        private final List<ParticipantState> finishing = new ArrayList<>();
        private final List<Decision> decisions = new ArrayList<>();

        private Books(EnergyContext context, SteeringSettings steering) {
            this.context = context;
            this.steering = steering;
            this.estimator = new PowerEstimator(steering.nominalVoltage());
            this.budgeted = context.limits().phaseBudgets().keySet();
            for (Integer phase : context.measuredPhases()) {
                OptionalDouble budget = context.limits().phaseBudgetWatts(phase);
                if (budget.isPresent()) {
                    budgets.put(phase, budget.getAsDouble());
                    used.put(phase, context.phaseImportWatts(phase).orElse(context.uncontrolledPhaseWatts(phase)));
                }
            }
            OptionalDouble total = context.limits().totalBudgetWatts();
            QuantityType<?> grid = context.gridPower();
            if (total.isPresent() && grid != null) {
                budgets.put(SITE, total.getAsDouble());
                used.put(SITE, Math.max(0, -EngineUnits.watts(grid).orElse(0)));
            }
            context.consumers().forEach(this::enter);
            read.putAll(used);
        }

        /** Takes a consumer in as a load that can give way, as one that is finishing a command, or not at all. */
        private void enter(ParticipantState state) {
            double measured = state.hasMeasurement() ? Math.max(0, state.measuredWatts()) : 0;
            if (measured > 0 && !state.phases().isEmpty()) {
                // a phase filed without its import is put together again from what the snapshot took out of it
                estimator.phaseShares(measured, state, budgeted).forEach((phase, share) -> {
                    if (context.phaseImportWatts(phase).isEmpty()) {
                        used.computeIfPresent(phase, (key, value) -> value + share);
                    }
                });
            }
            if (EngineProhibitions.isExemptFromShedding(state) || context.shadowedParticipants().contains(state.id())) {
                return;
            }
            if (state.commandPending()) {
                finishing.add(state);
                return;
            }
            Load load = Load.of(state, estimator);
            if (load.draw > EngineUnits.EPSILON && !load.reportsOff()) {
                loads.add(load);
            }
        }

        /** Tells whether the reading of a budget is above it. */
        private boolean readsOver(int key) {
            return read.getOrDefault(key, 0.0) - budgets.getOrDefault(key, 0.0) > margin(key);
        }

        /**
         * Returns the excess that is no overload: a small share of the total budget, nothing to speak of on a phase.
         */
        private double margin(int key) {
            return key == SITE ? Math.max(SITE_MARGIN_SHARE * budgets.getOrDefault(SITE, 0.0), SITE_MARGIN_WATTS)
                    : EngineUnits.EPSILON;
        }

        private void leaveOut(int key) {
            budgets.remove(key);
            used.remove(key);
        }

        /** Takes off what the commands still on their way will take off, which no reading shows yet. */
        private void countReductionsUnderWay() {
            for (ParticipantState state : finishing) {
                ControlAction pending = state.pendingCommand();
                if (pending != null) {
                    double draw = Load.of(state, estimator).draw;
                    book(state, Math.min(0, estimator.loadWatts(state, pending).orElse(draw) - draw));
                }
            }
        }

        private void turnDown() {
            walk(LARGEST_FIRST, key -> true, this::lowered);
        }

        private void switchOff() {
            walk(LEAST_IMPORTANT_FIRST, key -> true, this::shed);
        }

        /**
         * Cuts what is protected, for the budgets whose excess has lasted. A budget waits while a setpoint load on it
         * is finishing a command and can be turned down after that.
         */
        private void lastResort(Set<Integer> lasting) {
            List<Taken> cuts = walk(LEAST_IMPORTANT_FIRST,
                    key -> lasting.contains(key)
                            && finishing.stream().noneMatch(state -> shareOn(key, state) > 0 && canBeTurnedDown(state)),
                    this::cut);
            cuts.sort(Comparator.comparing(Taken::load, LEAST_IMPORTANT_FIRST).reversed());
            for (Taken cut : cuts) {
                book(cut.load().state, cut.watts());
                if (budgets.keySet().stream()
                        .anyMatch(key -> shareOn(key, cut.load().state) > 0 && excessOf(key) > margin(key))) {
                    book(cut.load().state, -cut.watts());
                    continue;
                }
                decisions.remove(cut.decision());
                Decision earlier = cut.earlier();
                if (earlier != null) {
                    decisions.add(earlier);
                }
            }
        }

        /** Goes through the budgets that are over, and through the loads on each in the given order. */
        private List<Taken> walk(Comparator<Load> order, Predicate<Integer> open, Stage stage) {
            List<Taken> taken = new ArrayList<>();
            for (Integer key : overloaded()) {
                if (!open.test(key)) {
                    continue;
                }
                List<Load> onIt = loads.stream()
                        .filter(load -> load.draw > EngineUnits.EPSILON && shareOn(key, load.state) > 0).sorted(order)
                        .toList();
                for (Load load : onIt) {
                    double excess = excessOf(key);
                    if (excess <= margin(key)) {
                        break;
                    }
                    stage.stepFor(load, key, excess).ifPresent(step -> taken.add(take(load, step)));
                }
            }
            return taken;
        }

        private Taken take(Load load, Step step) {
            double watts = load.draw - step.after();
            book(load.state, -watts);
            load.draw = step.after();
            load.setpoint = step.setpoint();
            Optional<Decision> earlier = decisions.stream().filter(made -> made.participantId().equals(load.state.id()))
                    .findFirst();
            earlier.ifPresent(decisions::remove);
            decisions.add(step.decision());
            return new Taken(load, step.decision(), watts, earlier.orElse(null));
        }

        private List<Integer> overloaded() {
            return budgets.keySet().stream().filter(key -> excessOf(key) > margin(key))
                    .sorted(Comparator.<Integer, Boolean> comparing(key -> key == SITE)
                            .thenComparingDouble(key -> -excessOf(key)).thenComparing(key -> key))
                    .toList();
        }

        private double excessOf(int key) {
            return used.getOrDefault(key, 0.0) - budgets.getOrDefault(key, 0.0);
        }

        /** Returns the part of a consumer's draw that counts on a phase, all of it for the site as a whole. */
        private double shareOn(int key, ParticipantState state) {
            return key == SITE ? 1 : estimator.phaseShares(1, state, budgeted).getOrDefault(key, 0.0);
        }

        /**
         * Adds a change of draw to the site and to the phases a consumer draws on, in the proportion it draws on them.
         */
        private void book(ParticipantState state, double watts) {
            double sign = Math.signum(watts);
            estimator.phaseShares(Math.abs(watts), state, budgeted)
                    .forEach((phase, share) -> used.computeIfPresent(phase, (key, value) -> value + sign * share));
            used.computeIfPresent(SITE, (key, value) -> value + watts);
        }

        /** Tells whether a setpoint consumer that is finishing a command will be above its minimum after it. */
        private static boolean canBeTurnedDown(ParticipantState state) {
            if (!(state.consumer().orElseThrow().profile() instanceof ControllableProfile profile)) {
                return false;
            }
            ControlAction pending = state.pendingCommand();
            OptionalDouble setpoint = pending == null ? EngineProhibitions.reportedSetpoint(state, profile)
                    : EngineUnits.setpointOf(pending);
            OptionalDouble minimum = EngineUnits.minimumSetpoint(profile);
            return setpoint.isPresent() && minimum.isPresent()
                    && setpoint.getAsDouble() > minimum.getAsDouble() + EngineUnits.EPSILON;
        }

        /**
         * Turns a setpoint load down to just what removes the excess: on the step grid, at least one step below the
         * setpoint it reports, never below its minimum.
         */
        private Optional<Step> lowered(Load load, int key, double excess) {
            if (!(load.consumer.profile() instanceof ControllableProfile profile)) {
                return Optional.empty();
            }
            OptionalDouble minimum = EngineUnits.minimumSetpoint(profile);
            if (minimum.isEmpty()) {
                return Optional.empty();
            }
            double step = profile.isCurrentBased() ? steering.currentStep() : steering.powerStep();
            double wanted = Math.max(minimum.getAsDouble() * load.wattsPerUnit,
                    load.draw - excess / shareOn(key, load.state));
            double setpoint = Math.floor(wanted / load.wattsPerUnit / step + EngineUnits.EPSILON) * step;
            if (!Double.isNaN(load.setpoint)) {
                setpoint = Math.min(setpoint, load.setpoint - step);
            }
            setpoint = Math.max(minimum.getAsDouble(), setpoint);
            double after = setpoint * load.wattsPerUnit;
            boolean lower = Double.isNaN(load.setpoint) ? after < load.draw - EngineUnits.EPSILON
                    : setpoint < load.setpoint - EngineUnits.EPSILON;
            if (!lower) {
                return Optional.empty();
            }
            double budget = budgets.getOrDefault(key, 0.0);
            Decision decision = key == SITE
                    ? decision(load.state, EngineUnits.setpoint(profile, setpoint),
                            "the site is over its power budget by " + format(excess)
                                    + " W, so its largest flexible load is reduced")
                            .withReasonCode(ReasonCodes.SITE_OVERLOAD_REDUCE,
                                    Map.of("excessW", ReasonCodes.round(excess), "limitW", ReasonCodes.round(budget),
                                            "loadW", ReasonCodes.round(load.draw), "targetW",
                                            ReasonCodes.round(wanted)))
                    : decision(load.state, EngineUnits.setpoint(profile, setpoint),
                            "phase " + key + " is over its budget by " + format(excess)
                                    + " W, so its largest flexible load is reduced")
                            .withReasonCode(ReasonCodes.PHASE_OVERLOAD_REDUCE,
                                    Map.of("phase", key, "excessW", ReasonCodes.round(excess), "phaseBudgetW",
                                            ReasonCodes.round(budget), "phaseBudgetA",
                                            ReasonCodes.round(budget / steering.nominalVoltage()), "loadW",
                                            ReasonCodes.round(load.draw), "targetW", ReasonCodes.round(wanted)));
            return Optional.of(new Step(decision, after, setpoint));
        }

        /** Stops or switches off a load that no protection and no declaration keeps running. */
        private Optional<Step> shed(Load load, int key, double excess) {
            ControlAction action;
            switch (load.consumer.profile()) {
                case ControllableProfile profile -> {
                    if (!EngineProhibitions.stopsBelowMinimum(load.state, profile)) {
                        return Optional.empty();
                    }
                    action = ControlAction.stop();
                }
                case SimpleProfile profile -> {
                    if (load.heldBy(context).isPresent()) {
                        return Optional.empty();
                    }
                    action = ControlAction.off();
                }
                case ModeControllableProfile modes -> {
                    action = ControlAction.mode(modes.mostRestricted());
                    if (EngineAcknowledgementTracker.unlessReported(load.state, action).isEmpty() || estimator
                            .loadWatts(load.state, action).orElse(load.draw) >= load.draw - EngineUnits.EPSILON) {
                        return Optional.empty();
                    }
                }
                default -> {
                    return Optional.empty();
                }
            }
            boolean site = key == SITE;
            Decision decision = decision(load.state, action,
                    (site ? "the site is still over its power budget" : "a phase is still over its budget")
                            + " with everything at its minimum")
                    .withReasonCode(site ? ReasonCodes.SITE_OVERLOAD_SHED : ReasonCodes.PHASE_OVERLOAD_SHED,
                            Map.of("excessW", ReasonCodes.round(excess), "loadW", ReasonCodes.round(load.draw)));
            return Optional.of(new Step(decision, estimator.loadWatts(load.state, action).orElse(0), Double.NaN));
        }

        /**
         * Switches off a load inside its minimum on time, or stops a charger that holds its minimum, which a tripped
         * fuse would do as well.
         */
        private Optional<Step> cut(Load load, int key, double excess) {
            String still = (key == SITE ? "the site is still over its power budget by "
                    : "phase " + key + " is still over its budget by ") + format(excess)
                    + " W with everything else at its minimum or off, so ";
            Map<String, Object> params = Map.of("excessW", ReasonCodes.round(excess), "loadW",
                    ReasonCodes.round(load.draw));
            Optional<String> held = load.heldBy(context);
            if (held.isPresent()) {
                return Optional.of(new Step(decision(load.state, ControlAction.off(),
                        still + "its minimum on time is cut short to protect the fuse: " + held.get())
                        .withReasonCode(ReasonCodes.OVERLOAD_MIN_ON_CUT, params), 0, Double.NaN));
            }
            if (load.consumer.profile() instanceof ControllableProfile profile
                    && !EngineProhibitions.stopsBelowMinimum(load.state, profile)) {
                return Optional.of(new Step(decision(load.state, ControlAction.stop(),
                        still + "it is stopped to protect the fuse although it holds its minimum")
                        .withReasonCode(ReasonCodes.OVERLOAD_HOLD_STOP, params), 0, Double.NaN));
            }
            return Optional.empty();
        }
    }

    /** A consumer drawing power, with the draw and the setpoint this evaluation currently books for it. */
    private static final class Load {

        private final ParticipantState state;
        private final EnergyConsumer consumer;
        private final double wattsPerUnit;
        private double draw;
        private double setpoint;

        private Load(ParticipantState state, EnergyConsumer consumer, double draw, double setpoint,
                double wattsPerUnit) {
            this.state = state;
            this.consumer = consumer;
            this.draw = draw;
            this.setpoint = setpoint;
            this.wattsPerUnit = wattsPerUnit;
        }

        /**
         * Reads a load. A setpoint load draws no more than its reported setpoint stands for, whatever a meter that lags
         * still shows, and a unit of its setpoint is worth what the meter shows of it, never more than the nominal
         * figure: a car may charge on fewer phases than its wallbox has.
         */
        static Load of(ParticipantState state, PowerEstimator estimator) {
            EnergyConsumer consumer = state.consumer().orElseThrow();
            double measured = Math.max(0, state.measuredWatts());
            if (!(consumer.profile() instanceof ControllableProfile profile)) {
                return new Load(state, consumer, state.hasMeasurement() ? measured : estimator.currentDrawWatts(state),
                        Double.NaN, 1);
            }
            double nominal = profile.isCurrentBased() ? estimator.wattsPerAmpere(state) : 1;
            OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
            if (reported.isEmpty()) {
                return new Load(state, consumer, measured, Double.NaN, nominal);
            }
            double set = reported.getAsDouble();
            if (set <= EngineUnits.EPSILON) {
                return new Load(state, consumer, 0, 0, nominal);
            }
            double draw = state.hasMeasurement() ? Math.min(measured, set * nominal) : set * nominal;
            return new Load(state, consumer, draw, set, draw / set);
        }

        /** Tells whether an on/off load reports being off, so that a switch-off would change nothing. */
        boolean reportsOff() {
            return consumer.profile() instanceof SimpleProfile && state.reportedState() != null
                    && !state.isReportedOn();
        }

        /** Returns why the minimum on time of this load keeps it on, empty when it does not. */
        Optional<String> heldBy(EnergyContext context) {
            return EngineProhibitions.protectionHolding(state, context);
        }
    }
}
