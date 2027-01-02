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
import java.util.Objects;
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
 * is not enough, loads are stopped or switched off, the least important first. A load inside its minimum on time, one
 * that declares a maximum off time and a charger declared to hold its minimum are cut last, and only for an excess that
 * has lasted: every judgement since one a minute ago or longer found it, on a newer reading. What is still more than a
 * quarter over the budget after the gentler steps does not have to last. A switch-off or cut that turns out not to be
 * needed is taken back, the most important load first.
 * <p>
 * Nothing is ever raised for an overload: a new setpoint is below the one the device reports, and a device that reports
 * off or stopped is not commanded again, whatever it still draws. A consumer that is hands-off or in shadow, a program
 * that is running
 * and a load of unknown draw are never used. One whose last command is not yet acknowledged is left to finish, and what
 * that command takes off counts as gone. A device that does not follow is asked again, and nothing is counted on it
 * until it reports another state or the budgets have held for five minutes, so the next load is used.
 * <p>
 * After a decision the same reading is not judged again. Every budget is judged on its own reading: the next judgement
 * of a budget waits for a reading of it taken after the devices had the time to follow, or for the meter to settle
 * where the time of a reading is unknown. A steered battery discharges to hold the import under the total budget, so
 * loads are reduced for that budget only once the excess has lasted long enough for the battery to have answered. No
 * wait for a newer reading lasts longer than five minutes. Its decisions are electrical limits, the strongest rung, so
 * neither a charge mode nor a device protection outbids them.
 * <p>
 * What it turned down is not raised for five minutes. What it stopped, switched off or restricted stays so for five
 * minutes, and after that until the readings leave room for what the load drew or declares, whichever is more. One
 * that still runs because it did not follow is not kept so: that would only keep others from switching it off. A load
 * that is shed again within an hour of running again waits twice as long each time, up to an hour. A charger declared
 * to hold its minimum is then started at its minimum again, as an ordinary decision the electrical limit checks, if
 * that is within the hour after its stop and it has stayed ready since.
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

    /** How long an excess has to last before a load that is protected is cut. */
    private static final Duration LASTING = Duration.ofSeconds(60);

    /** The share of a budget above which what is left of an excess does not have to last. */
    private static final double AT_ONCE_SHARE = 0.25;

    /** How long a wait for a newer reading lasts at most. */
    private static final Duration GIVE_UP = EnergyEngineConfiguration.DEFAULT_SAFETY_STALE_AFTER;

    /** How long a load this response turned down, stopped or switched off is kept from drawing more again. */
    private static final Duration RESTART_WAIT = Duration.ofMinutes(5);

    /** How long after its restart a load that is shed again waits twice as long, and the longest such wait. */
    private static final Duration REPEAT = Duration.ofHours(1);

    /** The excess of the total budget that is no overload yet: this share of the budget, and at least this much. */
    private static final double SITE_MARGIN_SHARE = 0.01;
    private static final double SITE_MARGIN_WATTS = 50;

    private static final Comparator<Load> LARGEST_FIRST = Comparator.<Load> comparingDouble(load -> -load.draw)
            .thenComparing(load -> load.state.id());

    private static final Comparator<Load> LEAST_IMPORTANT_FIRST = Comparator
            .<Load> comparingInt(load -> -load.consumer.priority()).thenComparing(LARGEST_FIRST);

    private final Map<Integer, Seen> overSince = new HashMap<>();
    private final Map<Integer, Seen> overInARow = new HashMap<>();
    private final Map<String, Shed> shedAt = new TreeMap<>();
    private final Map<String, Lowered> loweredAt = new TreeMap<>();
    private final Map<String, Asked> asked = new HashMap<>();
    private volatile SteeringSettings settings;
    private @Nullable Instant decidedAt;
    private @Nullable Instant evaluatedAt;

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
        overInARow.clear();
        shedAt.clear();
        loweredAt.clear();
        asked.clear();
        decidedAt = null;
    }

    @Override
    public synchronized void nothingWasSent() {
        asked.clear();
    }

    @Override
    public synchronized List<Decision> evaluate(EnergyContext context) {
        Instant now = context.timestamp();
        Instant before = evaluatedAt;
        if (before != null && now.isBefore(before)) {
            // the clock was set back, and no wait may last until it has caught up
            engineStopped();
        }
        evaluatedAt = now;
        Set<String> unanswered = unanswered(context);
        forget(context, unanswered);
        if (context.measurementsStale()) {
            // a stale reading is the safe state's business, and it floors everything already
            overSince.clear();
            overInARow.clear();
            return List.of();
        }
        Books books = new Books(context, settings, unanswered);
        for (Integer key : List.copyOf(books.used.keySet())) {
            if (!showsTheLastDecision(now, books.readAt(key))) {
                books.leaveOut(key);
            }
        }
        Set<Integer> lasting = noteExcess(context, books);
        books.countReductionsUnderWay();
        books.turnDown();
        books.switchOff();
        books.lastResort(lasting);
        for (Decision decision : books.decisions) {
            decidedAt = now;
            ParticipantState state = context.participants().get(decision.participantId());
            // nothing it asks is sent while it is in shadow, so no device can be said not to follow
            if (state != null && !settings.keepsInShadow(ID)) {
                asked.putIfAbsent(state.id(), new Asked(state.reportedState(), false));
            }
            if (state != null) {
                remember(state, decision.action(), books);
            }
        }
        List<Decision> decisions = new ArrayList<>(books.decisions);
        decisions.addAll(kept(books));
        return List.copyOf(decisions);
    }

    /**
     * Forgets the waits that are over, and notes which of the loads this response shed run again without a command on
     * its way: someone started them, and they are judged like any other. A load that is shed again within the hour
     * after that waits longer, so its restart is remembered that long.
     */
    private void forget(EnergyContext context, Set<String> unanswered) {
        Instant now = context.timestamp();
        loweredAt.keySet().retainAll(context.participants().keySet());
        loweredAt.values().removeIf(lowered -> !now.isBefore(lowered.at().plus(RESTART_WAIT)));
        shedAt.keySet().retainAll(context.participants().keySet());
        shedAt.replaceAll((id, shed) -> {
            ParticipantState state = context.participants().get(id);
            boolean started = state != null && !state.commandPending() && runs(state) && !unanswered.contains(id);
            return started && shed.restartedAt() == null ? shed.restarted(now) : shed;
        });
        shedAt.entrySet().removeIf(entry -> {
            Instant restarted = entry.getValue().restartedAt();
            return restarted != null ? !now.isBefore(restarted.plus(REPEAT))
                    : restartLapsed(context.participants().get(entry.getKey()), entry.getValue().at(), now);
        });
    }

    /**
     * Tells whether a charger declared to hold its minimum is no longer started again by this response: it was stopped
     * an hour ago or longer, or it has not stayed ready since, as when its car was unplugged.
     */
    private static boolean restartLapsed(@Nullable ParticipantState state, Instant stopped, Instant now) {
        if (state == null || !(state.participant() instanceof EnergyConsumer consumer)
                || !(consumer.profile() instanceof ControllableProfile profile) || !holdsItsMinimum(state, profile)) {
            return false;
        }
        Instant readyChanged = state.readyChangedAt();
        return !now.isBefore(stopped.plus(REPEAT)) || !state.ready()
                || readyChanged != null && readyChanged.isAfter(stopped);
    }

    /** Notes what a decision turned down, stopped, switched off or restricted, for the wait that follows. */
    private void remember(ParticipantState state, ControlAction action, Books books) {
        Instant now = books.context.timestamp();
        String how = action instanceof ControlAction.Stop ? "stopped"
                : action instanceof ControlAction.Switch ? "switched off"
                        : action instanceof ControlAction.SetMode ? "restricted" : "";
        if (how.isEmpty()) {
            loweredAt.put(state.id(), new Lowered(now, EngineUnits.setpointOf(action).orElse(0)));
            return;
        }
        Shed before = shedAt.get(state.id());
        Duration wait = before == null ? RESTART_WAIT : before.keptFor();
        if (before != null && before.restartedAt() != null) {
            wait = wait.multipliedBy(2).compareTo(REPEAT) < 0 ? wait.multipliedBy(2) : REPEAT;
        }
        loweredAt.remove(state.id());
        shedAt.put(state.id(), new Shed(now, how, books.restartWatts(state, action), wait, null));
    }

    /**
     * Returns the devices that do not follow: they were asked for less, no command is on its way to them any more and
     * they still report the state they had. What was asked of a device is forgotten once it reports another state, and
     * of all devices once no budget has been seen exceeded and nothing was decided for the time of a restart wait.
     */
    private Set<String> unanswered(EnergyContext context) {
        Instant decided = decidedAt;
        if (overSince.isEmpty() && decided != null && !context.timestamp().isBefore(decided.plus(RESTART_WAIT))) {
            asked.clear();
        }
        Set<String> unanswered = new HashSet<>();
        for (Map.Entry<String, Asked> entry : List.copyOf(asked.entrySet())) {
            ParticipantState state = context.participants().get(entry.getKey());
            Asked was = entry.getValue();
            if (state == null || !Objects.equals(state.reportedState(), was.reported())) {
                asked.remove(entry.getKey());
            } else if (was.unanswered() || !state.commandPending()) {
                asked.put(entry.getKey(), new Asked(was.reported(), true));
                unanswered.add(entry.getKey());
            }
        }
        return unanswered;
    }

    /**
     * Keeps what this response turned down, stopped, switched off or restricted as it is, so that an algorithm that
     * wants more does not bring the overload back the next minute: for the wait, and what was shed also after it
     * while the readings leave no room for what it draws. A charger declared to hold its minimum is started again
     * once there is room.
     */
    private List<Decision> kept(Books books) {
        EnergyContext context = books.context;
        Instant now = context.timestamp();
        DateTimeFormatter clock = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
        List<Decision> kept = new ArrayList<>();
        shedAt.forEach((id, shed) -> {
            ParticipantState state = context.participants().get(id);
            if (state == null || shed.at().equals(now) || shed.restartedAt() != null
                    || !state.commandPending() && runs(state) && !hasSetpoint(state)) {
                // it runs, whether it was started again or never followed: there is no restart to keep it from. A
                // setpoint may only be reported late, and a request for less passes the hold anyway
                return;
            }
            String since = shed.how() + " for the fuse at " + clock.format(shed.at());
            Instant until = shed.at().plus(shed.keptFor());
            if (now.isBefore(until)) {
                kept.add(decision(state, ControlAction.hold(), since + ", not restarted before " + clock.format(until))
                        .withReasonCode(ReasonCodes.OVERLOAD_RESTART_WAIT,
                                Map.of("at", clock.format(shed.at()), "until", clock.format(until))));
            } else if (!books.hasRoomFor(state, shed.watts())) {
                kept.add(decision(state, ControlAction.hold(),
                        since + ", not restarted while there is no room for the " + format(shed.watts())
                                + " W it draws")
                        .withReasonCode(ReasonCodes.OVERLOAD_RESTART_NO_ROOM,
                                Map.of("at", clock.format(shed.at()), "neededW", ReasonCodes.round(shed.watts()))));
            } else {
                startedAgain(state, since).ifPresent(kept::add);
            }
        });
        loweredAt.forEach((id, lowered) -> {
            ParticipantState state = context.participants().get(id);
            if (state == null || lowered.at().equals(now) || !state.commandPending() && isAbove(state, lowered)) {
                return;
            }
            String from = clock.format(lowered.at());
            String until = clock.format(lowered.at().plus(RESTART_WAIT));
            kept.add(decision(state, ControlAction.hold(),
                    "turned down for the fuse at " + from + ", not raised before " + until)
                    .withReasonCode(ReasonCodes.OVERLOAD_RAISE_WAIT, Map.of("at", from, "until", until)));
        });
        return kept;
    }

    /**
     * Starts a charger declared to hold its minimum at that minimum, as an ordinary decision that the electrical
     * limit checks like any other: nothing else starts it where there is no surplus.
     */
    private static Optional<Decision> startedAgain(ParticipantState state, String since) {
        EnergyConsumer consumer = state.consumer().orElse(null);
        if (consumer == null || !(consumer.profile() instanceof ControllableProfile profile)
                || !holdsItsMinimum(state, profile) || state.commandPending() || !state.ready() || runs(state)) {
            return Optional.empty();
        }
        return EngineUnits.minimumAction(profile)
                .map(action -> new Decision(state.id(), action, ID, consumer.priority(), DecisionKind.OPTIMIZATION,
                        since + ", and there is room for its minimum again")
                        .withReasonCode(ReasonCodes.OVERLOAD_RESTART, Map.of()));
    }

    /**
     * Tells whether this is a charger declared to hold its minimum. A mode that keeps a charger charging declares
     * nothing about the charger, and one that stops it below its minimum overrules the declaration.
     */
    private static boolean holdsItsMinimum(ParticipantState state, ControllableProfile profile) {
        return !profile.stopsBelowMinimum() && !EngineProhibitions.stopsBelowMinimum(state, profile);
    }

    private static boolean hasSetpoint(ParticipantState state) {
        return state.consumer().filter(consumer -> consumer.profile() instanceof ControllableProfile).isPresent();
    }

    /** Tells whether a load reports a setpoint above the one it was turned down to: someone turned it up again. */
    private static boolean isAbove(ParticipantState state, Lowered lowered) {
        return state.consumer()
                .filter(consumer -> consumer.profile() instanceof ControllableProfile profile && EngineProhibitions
                        .reportedSetpoint(state, profile).orElse(0) > lowered.setpoint() + EngineUnits.EPSILON)
                .isPresent();
    }

    /**
     * Tells whether a consumer reports that it is on, a setpoint above zero, or a mode other than its most restricted
     * one.
     */
    private static boolean runs(ParticipantState state) {
        String reported = state.reportedState();
        return state.consumer().map(consumer -> switch (consumer.profile()) {
            case ControllableProfile profile ->
                EngineProhibitions.reportedSetpoint(state, profile).orElse(0) > EngineUnits.EPSILON;
            case ModeControllableProfile modes ->
                reported != null && !modes.mostRestricted().equalsIgnoreCase(reported.trim());
            default -> state.isReportedOn();
        }).orElse(false);
    }

    /**
     * Tells whether the reading of a budget can show what the last decision did: it was taken after the devices had
     * the time to follow. Where the time of a reading is unknown the meter is given the time to settle, and a reading
     * that is not renewed is judged again once it would count as too old.
     */
    private boolean showsTheLastDecision(Instant now, @Nullable Instant read) {
        Instant decided = decidedAt;
        if (decided == null) {
            return true;
        }
        if (read == null) {
            return !now.isBefore(decided.plus(SurplusWalk.SWITCH_SETTLE));
        }
        return !read.isBefore(decided.plus(RESPONSE)) || !now.isBefore(decided.plus(GIVE_UP));
    }

    /**
     * Notes which of the judged budgets their readings exceed and returns those whose excess has lasted: every
     * judgement since a first one, a minute ago or longer, found the budget exceeded. The site is left out while a
     * steered battery has not had the time to cover its excess; that time does not start over for a dip shorter than
     * a meter takes to settle.
     */
    private Set<Integer> noteExcess(EnergyContext context, Books books) {
        Instant now = context.timestamp();
        Set<Integer> lasting = new HashSet<>();
        overSince.keySet().retainAll(books.budgets.keySet());
        overInARow.keySet().retainAll(books.budgets.keySet());
        for (Integer key : List.copyOf(books.used.keySet())) {
            Instant read = books.readAt(key);
            Seen before = overSince.get(key);
            if (!books.readsOver(key)) {
                overInARow.remove(key);
                if (before != null && !now.isBefore(before.last().plus(SurplusWalk.SWITCH_SETTLE))) {
                    overSince.remove(key);
                }
                continue;
            }
            Seen seen = before == null ? new Seen(now, read, now) : new Seen(before.first(), before.readAt(), now);
            overSince.put(key, seen);
            Seen inARow = overInARow.get(key);
            if (inARow == null) {
                overInARow.put(key, new Seen(now, read, now));
            } else if (inARow.hasLasted(LASTING, now, read)) {
                lasting.add(key);
            }
            if (key == SITE && hasSteeredBattery(context) && !seen.hasLasted(RESPONSE, now, read)) {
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
     * @param readAt when the reading of that judgement was taken, if known
     * @param last the latest judgement that saw it
     */
    private record Seen(Instant first, @Nullable Instant readAt, Instant last) {

        /**
         * Tells whether the excess was first seen this long ago, on an older reading than the one given. A reading
         * that is not renewed counts again once it would count as too old.
         */
        boolean hasLasted(Duration time, Instant now, @Nullable Instant read) {
            Instant then = readAt;
            return !now.isBefore(first.plus(time))
                    && (then == null || read == null || read.isAfter(then) || !now.isBefore(first.plus(GIVE_UP)));
        }
    }

    /**
     * A load this response stopped, switched off or restricted.
     *
     * @param at when
     * @param how the word for it in the reason: stopped, switched off or restricted
     * @param watts what has to fit before it may start again
     * @param keptFor how long it is kept from starting again
     * @param restartedAt when it was first seen running again, if it was
     */
    private record Shed(Instant at, String how, double watts, Duration keptFor, @Nullable Instant restartedAt) {

        Shed restarted(Instant when) {
            return new Shed(at, how, watts, keptFor, when);
        }
    }

    /**
     * A load this response turned down.
     *
     * @param at when
     * @param setpoint the setpoint it was turned down to
     */
    private record Lowered(Instant at, double setpoint) {
    }

    /**
     * What a device reported when it was first asked for less.
     *
     * @param reported the state it reported then
     * @param unanswered whether its command has gone since without a change of that state
     */
    private record Asked(@Nullable String reported, boolean unanswered) {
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
        private final Set<String> unanswered;
        private final Map<Integer, Double> budgets = new TreeMap<>();
        private final Map<Integer, Double> read = new HashMap<>();
        private final Map<Integer, Double> used = new HashMap<>();
        private final List<Load> loads = new ArrayList<>();
        private final List<ParticipantState> finishing = new ArrayList<>();
        private final List<Decision> decisions = new ArrayList<>();

        private Books(EnergyContext context, SteeringSettings steering, Set<String> unanswered) {
            this.context = context;
            this.steering = steering;
            this.unanswered = unanswered;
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
            double measured = state.hasMeasurement() ? estimator.explainedLoadWatts(state) : 0;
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
            Load load = Load.of(state, estimator, unanswered.contains(state.id()));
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

        /** Leaves a budget out of this judgement. */
        private void leaveOut(int key) {
            used.remove(key);
        }

        /** Tells whether every budget a consumer draws on has room for this much more next to what is read now. */
        private boolean hasRoomFor(ParticipantState state, double watts) {
            return read.entrySet().stream().allMatch(entry -> entry.getValue()
                    + shareOn(entry.getKey(), state) * watts <= budgets.getOrDefault(entry.getKey(), 0.0));
        }

        /**
         * Returns what has to fit before a load this response sheds may start again: the minimum of a setpoint load,
         * and of any other load what it draws or what it declares, whichever is more. A mode load declares that for
         * the mode it is in.
         */
        private double restartWatts(ParticipantState state, ControlAction action) {
            if (state.consumer().orElseThrow().profile() instanceof ControllableProfile) {
                return estimator.minimumLoadWatts(state).orElse(0);
            }
            double declared = state.consumer().orElseThrow().profile() instanceof ModeControllableProfile
                    ? estimator.currentDrawWatts(state)
                    : estimator.ratedLoadWatts(state).orElse(0);
            return Math.max(Load.of(state, estimator, false).draw, declared)
                    - estimator.loadWatts(state, action).orElse(0);
        }

        /** Returns when the reading of a budget was taken, if known. */
        private @Nullable Instant readAt(int key) {
            return key == SITE ? context.gridReadAt() : context.phaseReadAt().get(key);
        }

        /**
         * Takes off what the commands still on their way will take off, which no reading shows yet. A command to a
         * device that does not follow takes nothing off.
         */
        private void countReductionsUnderWay() {
            for (ParticipantState state : finishing) {
                ControlAction pending = state.pendingCommand();
                if (pending != null && !unanswered.contains(state.id())) {
                    double draw = Load.of(state, estimator, false).draw;
                    book(state, Math.min(0, estimator.loadWatts(state, pending).orElse(draw) - draw));
                }
            }
        }

        private void turnDown() {
            walk(LARGEST_FIRST, key -> true, this::lowered);
        }

        private void switchOff() {
            giveBack(walk(LEAST_IMPORTANT_FIRST, key -> true, this::shed));
        }

        /**
         * Cuts what is protected, for the budgets whose excess has lasted or is still more than a quarter of the
         * budget. A budget waits while a setpoint load on it is finishing a command and can be turned down after that.
         */
        private void lastResort(Set<Integer> lasting) {
            giveBack(
                    walk(LEAST_IMPORTANT_FIRST,
                            key -> (lasting.contains(key)
                                    || excessOf(key) > AT_ONCE_SHARE * budgets.getOrDefault(key, 0.0))
                                    && finishing.stream()
                                            .noneMatch(state -> shareOn(key, state) > 0
                                                    && !unanswered.contains(state.id()) && canBeTurnedDown(state)),
                            this::cut));
        }

        /**
         * Takes back the steps that turn out not to be needed, the most important load first. What was asked of a
         * device that does not follow stays asked.
         */
        private void giveBack(List<Taken> steps) {
            steps.sort(Comparator.comparing(Taken::load, LEAST_IMPORTANT_FIRST).reversed());
            for (Taken step : steps) {
                ParticipantState state = step.load().state;
                if (step.load().unanswered || !decisions.contains(step.decision())) {
                    continue;
                }
                book(state, step.watts());
                if (used.keySet().stream().anyMatch(key -> shareOn(key, state) > 0 && excessOf(key) > margin(key))) {
                    book(state, -step.watts());
                    continue;
                }
                decisions.remove(step.decision());
                Decision earlier = step.earlier();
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

        /** Takes a step, and books what it takes off unless the device does not follow. */
        private Taken take(Load load, Step step) {
            double watts = load.unanswered ? 0 : load.draw - step.after();
            book(load.state, -watts);
            if (!load.unanswered) {
                load.draw = step.after();
                load.setpoint = step.setpoint();
            }
            Optional<Decision> earlier = decisions.stream().filter(made -> made.participantId().equals(load.state.id()))
                    .findFirst();
            earlier.ifPresent(decisions::remove);
            decisions.add(step.decision());
            return new Taken(load, step.decision(), watts, earlier.orElse(null));
        }

        private List<Integer> overloaded() {
            return used.keySet().stream().filter(key -> excessOf(key) > margin(key))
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
         * setpoint it reports, never below its minimum. The setpoint is worked out at the nominal power of a unit, so
         * that it also takes effect on a load that draws less than its setpoint allows.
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
            double setpoint = Math.floor(wanted / load.nominal / step + EngineUnits.EPSILON) * step;
            if (!Double.isNaN(load.setpoint)) {
                setpoint = Math.min(setpoint, load.setpoint - step);
            }
            setpoint = Math.max(minimum.getAsDouble(), setpoint);
            // a setpoint that is no limit at the nominal figure only takes effect on a load that draws on fewer phases
            double after = setpoint * (setpoint * load.nominal < load.draw ? load.nominal : load.wattsPerUnit);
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
                    if (load.holdsItsMinimum()) {
                        return Optional.empty();
                    }
                    action = ControlAction.stop();
                }
                case SimpleProfile profile -> {
                    if (load.heldBy(context).isPresent() || profile.maxOff() != null) {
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
         * Switches off a load inside its minimum on time or one that declares a maximum off time, or stops a charger
         * that holds its minimum, which a tripped fuse would do as well.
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
            if (load.consumer.profile() instanceof SimpleProfile profile && profile.maxOff() != null) {
                return Optional.of(new Step(decision(load.state, ControlAction.off(),
                        still + "it is switched off to protect the fuse although it declares a maximum off time")
                        .withReasonCode(ReasonCodes.OVERLOAD_MAX_OFF_CUT, params), 0, Double.NaN));
            }
            if (load.holdsItsMinimum()) {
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
        private final boolean unanswered;
        private final double nominal;
        private final double wattsPerUnit;
        private double draw;
        private double setpoint;

        private Load(ParticipantState state, boolean unanswered, double draw, double setpoint, double nominal,
                double wattsPerUnit) {
            this.state = state;
            this.consumer = state.consumer().orElseThrow();
            this.unanswered = unanswered;
            this.draw = draw;
            this.setpoint = setpoint;
            this.nominal = nominal;
            this.wattsPerUnit = wattsPerUnit;
        }

        /**
         * Reads a load. A setpoint load draws no more than its reported setpoint stands for, whatever a meter that lags
         * still shows. An ampere of its setpoint is worth what the meter shows of it, never more than the nominal
         * figure: a car may charge on fewer phases than its wallbox has. A watt of a setpoint is a watt.
         */
        static Load of(ParticipantState state, PowerEstimator estimator, boolean unanswered) {
            double measured = Math.max(0, state.measuredWatts());
            if (!(state.consumer().orElseThrow().profile() instanceof ControllableProfile profile)) {
                return new Load(state, unanswered,
                        state.hasMeasurement() ? measured : estimator.currentDrawWatts(state), Double.NaN, 1, 1);
            }
            double nominal = profile.isCurrentBased() ? estimator.wattsPerAmpere(state) : 1;
            OptionalDouble reported = EngineProhibitions.reportedSetpoint(state, profile);
            if (reported.isEmpty()) {
                return new Load(state, unanswered, measured, Double.NaN, nominal, nominal);
            }
            double set = reported.getAsDouble();
            if (set <= EngineUnits.EPSILON) {
                return new Load(state, unanswered, 0, 0, nominal, nominal);
            }
            double draw = state.hasMeasurement() ? Math.min(measured, set * nominal) : set * nominal;
            return new Load(state, unanswered, draw, set, nominal, profile.isCurrentBased() ? draw / set : 1);
        }

        /** Tells whether an on/off load reports being off, so that a switch-off would change nothing. */
        boolean reportsOff() {
            return consumer.profile() instanceof SimpleProfile && state.reportedState() != null
                    && !state.isReportedOn();
        }

        boolean holdsItsMinimum() {
            return consumer.profile() instanceof ControllableProfile profile
                    && PhaseOverloadAlgorithm.holdsItsMinimum(state, profile);
        }

        /** Returns why the minimum on time of this load keeps it on, empty when it does not. */
        Optional<String> heldBy(EnergyContext context) {
            return EngineProhibitions.protectionHolding(state, context);
        }
    }
}
