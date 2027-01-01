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
package org.openhab.core.energy.planning.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.DoubleSummaryStatistics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.AlgorithmIds;
import org.openhab.core.energy.engine.support.CorrectedSolarForecast;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.DynamicReference;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.engine.support.ObjectiveRanking;
import org.openhab.core.energy.engine.support.PlanContributor;
import org.openhab.core.energy.engine.support.ProgramPlanner;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.ReasonDetail;
import org.openhab.core.energy.engine.support.SharedAllocation;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.CostWeights;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;
import org.openhab.core.i18n.TimeZoneProvider;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Starts program consumers - a dishwasher, a washing machine - once, at the start that suits the
 * site best. A program is switched on only, never off, so a running program is never interrupted,
 * and it is started once per readiness or deadline; one switched by hand counts as having run. A
 * program that declares neither a readiness Item nor a deadline gives no sign that it was loaded
 * again, so it is started once, and again only after its mode went to off and back, which takes a
 * mode Item; this planner does not remember the run over a restart. A program whose mode is off is
 * not started. A program with a deadline ({@link EnergyConsumer#demand()}) is placed with the shared
 * window calculation: the best uninterrupted window for its runtime, weighed by its load curve,
 * between now and the deadline, over the ranking of the optimization objective in force (cheapest,
 * most self-consumed or least carbon). The solar production forecast places the window where there is
 * no ranking, and where the ranking has one value all through that time, as with a fixed price. The
 * program starts when that window starts now, or at the latest start that still finishes by the
 * deadline; surplus covering its rated power starts it before that only where no window can be
 * placed, or where the forecast chose the window because every hour costs the same. Without a deadline it starts on
 * surplus or after the maximum wait.
 * <p>
 * Where an import allowance gives a planned import, the programs with a deadline are placed so that
 * their rated power, added up, stays under it. Only the programs are set against it: what the rest
 * of the site draws in those hours is not known here and is not counted.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class BatchWindowAlgorithm implements EnergyAlgorithm, ProgramPlanner, PlanContributor {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    static final String ID = AlgorithmIds.BATCH_WINDOW;

    /** Relative difference under which two values of a series count as the same. */
    private static final double SAME_VALUE_TOLERANCE = 1e-9;

    private final Supplier<ZoneId> zone;
    private final SharedAllocation allocation;
    private final Map<String, Instant> readySince = new ConcurrentHashMap<>();
    /** The programs that ran since they became ready or, without a readiness Item, since their mode was last off. */
    private final Set<String> ranThisReadiness = ConcurrentHashMap.newKeySet();
    private final Map<String, Instant> servedDeadline = new ConcurrentHashMap<>();
    private final Map<String, Instant> runDeadline = new ConcurrentHashMap<>();
    private final PlannedStarts starts = new PlannedStarts(ID);
    private final DynamicReference<ObjectiveRanking> planCoordinatorRef = new DynamicReference<>();
    private final DynamicReference<CorrectedSolarForecast> solarForecastCorrectorRef = new DynamicReference<>();
    private final DynamicReference<ImportAllowance> importAllowanceRef = new DynamicReference<>();

    private volatile SteeringSettings settings;
    private volatile Supplier<Optional<SlotSeries>> ranking = Optional::empty;
    private volatile Supplier<Optional<SlotSeries>> solarForecast = Optional::empty;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public BatchWindowAlgorithm(@Reference TimeZoneProvider timeZoneProvider, @Reference SharedAllocation allocation,
            Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties), timeZoneProvider::getTimeZone, allocation);
    }

    BatchWindowAlgorithm(SteeringSettings settings, Supplier<ZoneId> zone, SharedAllocation allocation) {
        this.settings = settings;
        this.zone = zone;
        this.allocation = allocation;
        allocation.join(ID);
        allocation.joinPrograms(this);
    }

    /** Leaves the shared allocation. */
    @Deactivate
    public void deactivate() {
        allocation.leavePrograms(this);
        allocation.leave(ID);
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    /** Binds the import allowance the planned programs have to share. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setImportAllowance(ImportAllowance allowance) {
        importAllowanceRef.set(allowance);
    }

    /** Unbinds the import allowance. */
    protected void unsetImportAllowance(ImportAllowance allowance) {
        importAllowanceRef.unset(allowance);
    }

    /** Binds the plan coordinator whose objective ranking places the windows. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPlanCoordinator(ObjectiveRanking coordinator) {
        planCoordinatorRef.set(coordinator);
        ranking = coordinator::ranking;
    }

    /** Unbinds the plan coordinator. */
    protected void unsetPlanCoordinator(ObjectiveRanking coordinator) {
        if (planCoordinatorRef.unset(coordinator)) {
            ranking = Optional::empty;
        }
    }

    /**
     * Binds the corrected solar forecast, which places the windows when no objective ranking
     * tells them apart.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setCorrectedSolarForecast(CorrectedSolarForecast corrector) {
        solarForecastCorrectorRef.set(corrector);
        solarForecast = () -> corrector.corrected().map(ForecastSeries::values);
    }

    /** Unbinds the corrected solar forecast. */
    protected void unsetCorrectedSolarForecast(CorrectedSolarForecast corrector) {
        if (solarForecastCorrectorRef.unset(corrector)) {
            solarForecast = Optional::empty;
        }
    }

    void setSeriesSources(Supplier<Optional<SlotSeries>> objectiveRanking, Supplier<Optional<SlotSeries>> solar) {
        ranking = objectiveRanking;
        solarForecast = solar;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        return allocation.allocate(context).stream().filter(decision -> ID.equals(decision.algorithmId())).toList();
    }

    @Override
    public Optional<String> startReason(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            BatchProfile profile, OptionalDouble offered) {
        Instant now = context.timestamp();
        Demand demand = consumer.demand();
        @Nullable
        Instant deadline = demand == null ? null : demand.deadline().resolve(now.atZone(zone.get()));
        if (state.isReportedOn()) {
            ranThisReadiness.add(consumer.id());
            if (deadline != null) {
                // the deadline a run serves is the one in force when it started, not the next one
                // it resolves to once the run overruns it
                Instant started = runDeadline.putIfAbsent(consumer.id(), deadline);
                servedDeadline.put(consumer.id(), started == null ? deadline : started);
            }
            starts.forget(consumer.id());
            return Optional.empty();
        }
        runDeadline.remove(consumer.id());
        if (state.chargeMode() == ChargeMode.OFF) {
            if (!consumer.hasReadinessInterlock()) {
                ranThisReadiness.remove(consumer.id());
            }
            starts.forget(consumer.id());
            return Optional.empty();
        }
        Instant anchor;
        if (consumer.hasReadinessInterlock()) {
            if (!state.ready()) {
                readySince.remove(consumer.id());
                ranThisReadiness.remove(consumer.id());
                starts.forget(consumer.id());
                return Optional.empty();
            }
            if (ranThisReadiness.contains(consumer.id()) || ranSinceReady(state)) {
                starts.forget(consumer.id());
                return Optional.empty();
            }
            Instant since = readySince.putIfAbsent(consumer.id(), now);
            Instant readyChanged = state.readyChangedAt();
            anchor = readyChanged != null ? readyChanged : since == null ? now : since;
        } else {
            if (deadline == null ? ranThisReadiness.contains(consumer.id())
                    : deadline.equals(servedDeadline.get(consumer.id()))
                            || ranForDeadline(state, demand, profile, deadline, now)) {
                starts.forget(consumer.id());
                return Optional.empty();
            }
            Optional<Duration> sinceOff = state.protectionElapsed(now);
            anchor = sinceOff.isPresent() ? now.minus(sinceOff.get()) : now;
        }
        if (state.commandPending()) {
            return Optional.empty();
        }
        OptionalDouble rated = EngineUnits.watts(profile.ratedPower());
        boolean surplusCovers = offered.isPresent() && rated.isPresent()
                && offered.getAsDouble() >= rated.getAsDouble();
        Map<String, Object> params = new LinkedHashMap<>();
        if (offered.isPresent()) {
            params.put("surplusW", ReasonCodes.round(offered.getAsDouble()));
        }
        if (rated.isPresent()) {
            params.put("ratedW", ReasonCodes.round(rated.getAsDouble()));
        }
        Program program = new Program(consumer, profile,
                deadline == null ? null : budgetFor(context, consumer, profile));
        return startReason(program, now, deadline, anchor, surplusCovers, params);
    }

    /**
     * Tells whether the program ran since it last became ready, from the Items' own last changes. A
     * site that persists both Items with {@code restoreOnStartup} keeps this across a restart.
     */
    private static boolean ranSinceReady(ParticipantState state) {
        Instant changed = state.lastChangedAt();
        Instant ready = state.readyChangedAt();
        return changed != null && ready != null && changed.isAfter(ready);
    }

    /**
     * Tells whether the program already ran for this deadline as far as its Items show, which is
     * what keeps a restart from running it twice. The last change of a program that is off is the
     * end of its run, so the run started a runtime before it and served the daily deadline that
     * was next at that moment. A one-off deadline that has passed is not run for any more: it can
     * no longer be met, and after a restart nothing tells whether it was.
     */
    private boolean ranForDeadline(ParticipantState state, @Nullable Demand demand, BatchProfile profile,
            Instant deadline, Instant now) {
        if (demand == null) {
            return false;
        }
        if (demand.deadline() instanceof Deadline.Daily daily) {
            Instant changed = state.lastChangedAt();
            return changed != null
                    && !daily.resolve(changed.minus(profile.runtime()).atZone(zone.get())).isBefore(deadline);
        }
        return !now.isBefore(deadline);
    }

    @Override
    public void retain(Set<String> ids) {
        readySince.keySet().retainAll(ids);
        ranThisReadiness.retainAll(ids);
        servedDeadline.keySet().retainAll(ids);
        runDeadline.keySet().retainAll(ids);
        starts.retain(ids);
    }

    private Optional<String> startReason(Program program, Instant now, @Nullable Instant deadline, Instant anchor,
            boolean surplusCovers, Map<String, Object> params) {
        String id = program.consumer().id();
        BatchProfile profile = program.profile();
        if (deadline == null) {
            if (surplusCovers) {
                return started(id, now, null, "the surplus covers its rated power of " + profile.ratedPower(),
                        ReasonCodes.PROGRAM_SURPLUS, params, List.of());
            }
            Instant latest = anchor.plus(settings.batchMaxWait());
            params.put("maxWaitS", ReasonCodes.seconds(settings.batchMaxWait()));
            if (now.isBefore(latest)) {
                starts.plan(id,
                        new PlannedStarts.Start(now, latest, true, null,
                                "it waits for surplus to cover it, and starts at the latest after "
                                        + Durations.describe(settings.batchMaxWait()),
                                new ReasonDetail(ReasonCodes.PROGRAM_MAX_WAIT, params), List.of()));
                return Optional.empty();
            }
            return started(id, now, null,
                    "it has waited " + Durations.describe(settings.batchMaxWait()) + " for surplus",
                    ReasonCodes.PROGRAM_MAX_WAIT, params, List.of());
        }
        params.put("deadline", deadline.toString());
        params.put("runtimeS", ReasonCodes.seconds(profile.runtime()));
        Instant latestStart = deadline.minus(profile.runtime());
        if (!now.isBefore(latestStart)) {
            return started(id, now, deadline, "it has to start now to finish by " + deadline,
                    ReasonCodes.PROGRAM_DEADLINE, params, List.of());
        }
        // with every hour costing the same, sun that is there now beats sun that is only forecast
        Optional<Window> window = reachedWindow(program, now, deadline).or(() -> bestWindow(program, now, deadline))
                .filter(found -> !(surplusCovers && found.sunOverTie() && found.start().isAfter(now)));
        if (window.isPresent()) {
            Instant start = window.get().start();
            params.put("source", window.get().source());
            Budget budget = program.budget();
            if (budget != null) {
                params.put("budgetW", ReasonCodes.round(budget.watts()));
            }
            List<Slot> run = List.of(new Slot(start, start.plus(profile.runtime()), 0));
            if (start.isAfter(now)) {
                starts.plan(id,
                        new PlannedStarts.Start(now, start, false, deadline,
                                "the best window before " + deadline + " on the " + window.get().source()
                                        + " starts then",
                                new ReasonDetail(ReasonCodes.PROGRAM_BEST_WINDOW, params), run));
                return Optional.empty();
            }
            return started(id, now, deadline,
                    "the best window before " + deadline + " on the " + window.get().source() + " starts now",
                    ReasonCodes.PROGRAM_BEST_WINDOW, params, run);
        }
        if (surplusCovers) {
            // its run holds the import budget against the programs placed after it in this cycle
            return started(id, now, deadline, "the surplus covers its rated power of " + profile.ratedPower(),
                    ReasonCodes.PROGRAM_SURPLUS, params, List.of(new Slot(now, now.plus(profile.runtime()), 0)));
        }
        starts.plan(id,
                new PlannedStarts.Start(now, latestStart, true, deadline,
                        "nothing places it before " + deadline + ", so it starts at the latest at " + latestStart,
                        new ReasonDetail(ReasonCodes.PROGRAM_DEADLINE, params), List.of()));
        return Optional.empty();
    }

    private Optional<String> started(String id, Instant now, @Nullable Instant deadline, String reason, String code,
            Map<String, Object> params, List<Slot> run) {
        starts.startNow(id, now, deadline, reason, new ReasonDetail(code, params), run);
        return Optional.of(reason);
    }

    @Override
    public ReasonDetail detail(String consumerId) {
        return starts.detail(consumerId);
    }

    @Override
    public void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
        starts.contribute(now, until, plan);
    }

    /**
     * Returns what a shared import budget leaves this program: the budget, and what the programs ranked before it
     * already hold of it at their rated power. The draw of the rest of the site is not part of it. Null when nothing
     * limits the import, and when the program is over the budget by itself:
     * no slot has room for it then, so the budget cannot place it and it takes its best window as if there were none.
     */
    private @Nullable Budget budgetFor(EnergyContext context, EnergyConsumer consumer, BatchProfile profile) {
        ImportAllowance allowance = importAllowanceRef.get();
        OptionalDouble limit = allowance == null ? OptionalDouble.empty() : allowance.plannedImportWatts();
        if (limit.isEmpty() || EngineUnits.watts(profile.ratedPower()).orElse(0) > limit.getAsDouble()) {
            return null;
        }
        Instant now = context.timestamp();
        List<Slot> held = new ArrayList<>();
        for (ParticipantState other : context.participants().values()) {
            EnergyConsumer ranked = other.consumer().orElse(null);
            if (ranked == null || !(ranked.profile() instanceof BatchProfile program)
                    || !ranksBefore(ranked, consumer)) {
                continue;
            }
            double watts = EngineUnits.watts(program.ratedPower()).orElse(0);
            if (other.isReportedOn()) {
                Instant since = other.lastChangedAt();
                Instant end = (since == null ? now : since).plus(program.runtime());
                if (end.isAfter(now)) {
                    held.add(new Slot(now, end, watts));
                }
            } else {
                PlannedStarts.Start planned = starts.get(ranked.id());
                if (planned != null) {
                    planned.slots().forEach(slot -> held.add(new Slot(slot.start(), slot.end(), watts)));
                }
            }
        }
        return new Budget(limit.getAsDouble(), held);
    }

    /** Tells whether one program is placed before another: by priority, then by id. */
    private static boolean ranksBefore(EnergyConsumer first, EnergyConsumer second) {
        return first.priority() != second.priority() ? first.priority() < second.priority()
                : first.id().compareTo(second.id()) < 0;
    }

    /** Returns the window planned to start about now, unless the import budget has filled up since. */
    private Optional<Window> reachedWindow(Program program, Instant now, Instant deadline) {
        PlannedStarts.Start planned = starts.reached(program.consumer().id(), now, deadline);
        Budget budget = program.budget();
        if (planned == null || budget != null && !budget.hasRoom(program.profile(), now)) {
            return Optional.empty();
        }
        return Optional.of(new Window(now, String.valueOf(planned.detail().params().get("source")), false));
    }

    private Optional<Window> bestWindow(Program program, Instant now, Instant deadline) {
        Optional<SlotSeries> ranked = ranking.get().flatMap(series -> between(series, now, deadline));
        return ranked.flatMap(series -> sunWhereTied(series, solarForecast))
                .flatMap(sun -> bestWindow(Optional.of(sun), "solar forecast", program, now, deadline))
                .map(Window::asSunOverTie).or(() -> bestWindow(ranked, "objective ranking", program, now, deadline))
                .or(() -> bestWindow(read(solarForecast).filter(solar -> !saysNothing(solar, now, deadline)),
                        "solar forecast", program, now, deadline));
    }

    /** Tells whether a forecast shows no sun to come and also stops more than a day short of the deadline. */
    private static boolean saysNothing(SlotSeries solar, Instant now, Instant deadline) {
        return solar.end().plus(Duration.ofDays(1)).isBefore(deadline)
                && solar.slots().stream().noneMatch(slot -> slot.end().isAfter(now) && slot.value() > 0);
    }

    /** Reads the forecast. A source is arbitrary code: one that fails counts as none, and the engine reports it. */
    private static Optional<SlotSeries> read(Supplier<Optional<SlotSeries>> forecast) {
        try {
            return forecast.get();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Optional<Window> bestWindow(Optional<SlotSeries> source, String name, Program program, Instant now,
            Instant deadline) {
        BatchProfile profile = program.profile();
        Budget budget = program.budget();
        Optional<SlotSeries> between = source.flatMap(series -> between(series, now, deadline));
        if (between.isEmpty()) {
            return Optional.empty();
        }
        SlotSeries series = between.get();
        LoadCurve curve = profile.loadCurve();
        WindowRequest request = WindowRequest.ofDuration(profile.runtime());
        CostWeights weights = curve == null ? CostWeights.flat() : CostWeights.ofCurve(curve);
        SelectionStrategy strategy = SelectionStrategy.bestConsecutiveWindow();
        WindowSelection selection = budget == null ? strategy.select(series, request, weights)
                : new BudgetScheduler(strategy).place(series, budget.watts(),
                        new BudgetedLoad(EngineUnits.watts(profile.ratedPower()).orElse(0), request, weights),
                        budget.heldIn(series));
        if (!selection.isComplete() || selection.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Window(series.slotAt(selection.indices().getFirst()).start(), name, false));
    }

    /**
     * Returns the part of a series between two moments, its first slot cut to start at the first
     * moment so that a window may start now.
     */
    static Optional<SlotSeries> between(SlotSeries series, Instant from, Instant to) {
        List<Slot> slots = new ArrayList<>();
        for (Slot slot : series.slots()) {
            Instant start = slot.start().isBefore(from) ? from : slot.start();
            Instant end = slot.end().isAfter(to) ? to : slot.end();
            if (end.isAfter(start)) {
                slots.add(new Slot(start, end, slot.value()));
            }
        }
        return slots.isEmpty() ? Optional.empty() : Optional.of(new SlotSeries(slots, series.sense()));
    }

    /**
     * Returns the solar forecast over the time of a ranking that has one value all through, and so puts no window
     * before another. Time the forecast says nothing about counts as dark. Empty when the ranking tells the time
     * apart, and when the sun does not.
     */
    static Optional<SlotSeries> sunWhereTied(SlotSeries ranked, Supplier<Optional<SlotSeries>> forecast) {
        if (!isFlat(ranked)) {
            return Optional.empty();
        }
        return read(forecast).flatMap(series -> between(series, ranked.start(), ranked.end()))
                .map(sun -> withDarkGaps(sun, ranked.start(), ranked.end())).filter(sun -> !isFlat(sun));
    }

    private static boolean isFlat(SlotSeries series) {
        DoubleSummaryStatistics values = series.slots().stream().mapToDouble(Slot::value).summaryStatistics();
        double magnitude = Math.max(1, Math.max(Math.abs(values.getMin()), Math.abs(values.getMax())));
        return values.getMax() - values.getMin() <= SAME_VALUE_TOLERANCE * magnitude;
    }

    private static SlotSeries withDarkGaps(SlotSeries series, Instant from, Instant to) {
        List<Slot> slots = new ArrayList<>();
        Instant covered = from;
        for (Slot slot : series.slots()) {
            addDark(slots, covered, slot.start());
            slots.add(slot);
            covered = slot.end();
        }
        addDark(slots, covered, to);
        return new SlotSeries(slots, series.sense());
    }

    /** Adds dark slots of at most an hour: a running device is kept on to the end of the slot it was started in. */
    private static void addDark(List<Slot> slots, Instant from, Instant to) {
        Instant start = from;
        while (start.isBefore(to)) {
            Instant hourEnd = start.truncatedTo(ChronoUnit.HOURS).plus(1, ChronoUnit.HOURS);
            Instant end = hourEnd.isBefore(to) ? hourEnd : to;
            slots.add(new Slot(start, end, 0));
            start = end;
        }
    }

    /**
     * A program to place.
     *
     * @param budget the import budget it shares with the others, null when nothing limits the import
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Program(EnergyConsumer consumer, BatchProfile profile, @Nullable Budget budget) {
    }

    /**
     * A shared import budget as one program sees it.
     *
     * @param watts the import the rated power of the planned programs should stay under together
     * @param held what the programs ranked before this one hold of it, as spans carrying watts
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Budget(double watts, List<Slot> held) {

        /** Tells whether a run that starts at a moment still fits beside what is held. */
        boolean hasRoom(BatchProfile profile, Instant from) {
            SlotSeries run = new SlotSeries(List.of(new Slot(from, from.plus(profile.runtime()), 0)));
            return heldIn(run)[0] + EngineUnits.watts(profile.ratedPower()).orElse(0) <= watts;
        }

        /** Returns the watts held in each slot of a series. */
        double[] heldIn(SlotSeries series) {
            double[] booked = new double[series.size()];
            for (int index = 0; index < booked.length; index++) {
                Slot slot = series.slotAt(index);
                for (Slot span : held) {
                    if (span.start().isBefore(slot.end()) && slot.start().isBefore(span.end())) {
                        booked[index] += span.value();
                    }
                }
            }
            return booked;
        }
    }

    /**
     * The start of the best window and the series it was chosen on.
     *
     * @param sunOverTie whether the sun chose it because every hour costs the same
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Window(Instant start, String source, boolean sunOverTie) {

        Window asSunOverTie() {
            return new Window(start, source, true);
        }
    }
}
