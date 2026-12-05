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
import java.util.ArrayList;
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
import org.openhab.core.energy.Deadline;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.LoadCurve;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.CostWeights;
import org.openhab.core.energy.window.SelectionStrategy;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.WindowRequest;
import org.openhab.core.energy.window.WindowSelection;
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
 * Starts program consumers - a dishwasher, a washing machine - once, at the start that suits the site best.
 * <p>
 * A program with a deadline ({@link EnergyConsumer#demand()}) is placed with the shared window calculation: the best
 * uninterrupted window for its runtime, weighed by its load curve, between now and the deadline, over the ranking
 * of the optimization objective in force (cheapest, most self-consumed or least carbon) or, without one, over the
 * solar production forecast. It is switched on when that window starts now. Without either series it is started as
 * soon as the surplus covers its rated power, and otherwise at the latest start that still finishes by the
 * deadline. A program without a deadline is started on surplus, or once it has waited the batch maximum wait.
 * The surplus a program is offered is what the walk of the shared allocation leaves at its priority; the walk asks
 * for each program in priority order and books one that starts at the first sample of its load curve times its rated
 * power, so the consumers after it are not offered the same watts in that cycle.
 * <p>
 * A program is switched on only, never off, so a running program is never interrupted; the plan is made again every
 * cycle until it starts. A program with a readiness Item is started once each time it becomes ready. Without one it
 * counts as always ready: it is started once per deadline, or, without a deadline, again after each run once the
 * surplus covers it or the maximum wait has passed since its Item was switched off. Whether a program has run is read
 * from the Items' own last state changes: a program with a readiness Item has run once its Item changed after the
 * readiness Item last did, and one with a daily deadline has run once its Item changed after the deadline of the day
 * before. A site that persists both Items with {@code restoreOnStartup} therefore keeps this across a restart; where
 * that history cannot be read the engine remembers it in memory only, and a restart while a finished program is
 * still marked ready can start it again. A program switched by hand counts as having run.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class BatchWindowAlgorithm implements EnergyAlgorithm, ProgramPlanner {

    /**
     * The id of this algorithm, as it appears in decisions and log lines.
     */
    public static final String ID = "batch-window";

    private final Supplier<ZoneId> zone;
    private final SurplusAllocation allocation;
    private final Map<String, Instant> readySince = new ConcurrentHashMap<>();
    private final Set<String> ranThisReadiness = ConcurrentHashMap.newKeySet();
    private final Map<String, Instant> servedDeadline = new ConcurrentHashMap<>();

    private volatile SteeringSettings settings;
    private volatile Supplier<Optional<SlotSeries>> ranking = Optional::empty;
    private volatile Supplier<Optional<SlotSeries>> solarForecast = Optional::empty;

    /**
     * Creates the algorithm as OSGi activates it.
     *
     * @param timeZoneProvider the site time zone, which a daily deadline is resolved in
     * @param properties the engine configuration
     */
    @Activate
    public BatchWindowAlgorithm(@Reference TimeZoneProvider timeZoneProvider, @Reference SurplusAllocation allocation,
            Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties), timeZoneProvider::getTimeZone, allocation);
    }

    BatchWindowAlgorithm(SteeringSettings settings, Supplier<ZoneId> zone, SurplusAllocation allocation) {
        this.settings = settings;
        this.zone = zone;
        this.allocation = allocation;
        allocation.join(ID);
        allocation.joinPrograms(this);
    }

    /**
     * Leaves the shared allocation.
     */
    @Deactivate
    public void deactivate() {
        allocation.leavePrograms(this);
        allocation.leave(ID);
    }

    /**
     * Re-reads the settings.
     *
     * @param properties the engine configuration
     */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    /**
     * Binds the plan coordinator whose objective ranking places the windows.
     *
     * @param coordinator the coordinator
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPlanCoordinator(EnergyPlanCoordinator coordinator) {
        ranking = coordinator::ranking;
    }

    /**
     * Unbinds the plan coordinator.
     *
     * @param coordinator the coordinator
     */
    protected void unsetPlanCoordinator(EnergyPlanCoordinator coordinator) {
        ranking = Optional::empty;
    }

    /**
     * Binds the forecast plane whose solar forecast places the windows when no objective ranking exists.
     *
     * @param registry the forecast plane
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecastRegistry(ForecastRegistry registry) {
        solarForecast = () -> registry.getSeries(ForecastRole.SOLAR_PRODUCTION).map(ForecastSeries::values);
    }

    /**
     * Unbinds the forecast plane.
     *
     * @param registry the forecast plane
     */
    protected void unsetForecastRegistry(ForecastRegistry registry) {
        solarForecast = Optional::empty;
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
                servedDeadline.put(consumer.id(), deadline);
            }
            return Optional.empty();
        }
        Instant anchor;
        if (consumer.hasReadinessInterlock()) {
            if (!state.ready()) {
                readySince.remove(consumer.id());
                ranThisReadiness.remove(consumer.id());
                return Optional.empty();
            }
            if (ranThisReadiness.contains(consumer.id()) || ranSinceReady(state)) {
                return Optional.empty();
            }
            Instant since = readySince.putIfAbsent(consumer.id(), now);
            Instant readyChanged = state.readyChangedAt();
            anchor = readyChanged != null ? readyChanged : since == null ? now : since;
        } else {
            if (deadline != null && (deadline.equals(servedDeadline.get(consumer.id()))
                    || ranForDailyDeadline(state, demand, deadline))) {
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
        return startReason(now, profile, deadline, anchor, surplusCovers);
    }

    /**
     * Tells from the Items' own history whether the program has run since it became ready: its Item has changed
     * since the readiness Item last did. A site that persists both Items with {@code restoreOnStartup} keeps this
     * across a restart.
     */
    private static boolean ranSinceReady(ParticipantState state) {
        Instant changed = state.lastChangedAt();
        Instant ready = state.readyChangedAt();
        return changed != null && ready != null && changed.isAfter(ready);
    }

    /**
     * Tells from the Item's own history whether the program has run for a daily deadline: its Item has changed since
     * the deadline of the day before.
     */
    private boolean ranForDailyDeadline(ParticipantState state, @Nullable Demand demand, Instant deadline) {
        Instant changed = state.lastChangedAt();
        if (changed == null || demand == null || !(demand.deadline() instanceof Deadline.Daily)) {
            return false;
        }
        return changed.isAfter(deadline.atZone(zone.get()).minusDays(1).toInstant());
    }

    @Override
    public void retain(Set<String> ids) {
        readySince.keySet().retainAll(ids);
        ranThisReadiness.retainAll(ids);
        servedDeadline.keySet().retainAll(ids);
    }

    private Optional<String> startReason(Instant now, BatchProfile profile, @Nullable Instant deadline, Instant anchor,
            boolean surplusCovers) {
        if (deadline == null) {
            if (surplusCovers) {
                return Optional.of("the surplus covers its rated power of " + profile.ratedPower());
            }
            Instant latest = anchor.plus(settings.batchMaxWait());
            return now.isBefore(latest) ? Optional.empty()
                    : Optional.of("it has waited " + settings.batchMaxWait() + " for surplus");
        }
        Instant latestStart = deadline.minus(profile.runtime());
        if (!now.isBefore(latestStart)) {
            return Optional.of("it has to start now to finish by " + deadline);
        }
        Optional<Window> window = bestWindow(profile, now, deadline);
        if (window.isPresent()) {
            return window.get().start().isAfter(now) ? Optional.empty()
                    : Optional.of(
                            "the best window before " + deadline + " on the " + window.get().source() + " starts now");
        }
        return surplusCovers ? Optional.of("the surplus covers its rated power of " + profile.ratedPower())
                : Optional.empty();
    }

    private Optional<Window> bestWindow(BatchProfile profile, Instant now, Instant deadline) {
        Optional<Window> byObjective = bestWindow(ranking.get(), "objective ranking", profile, now, deadline);
        return byObjective.isPresent() ? byObjective
                : bestWindow(solarForecast.get(), "solar forecast", profile, now, deadline);
    }

    private static Optional<Window> bestWindow(Optional<SlotSeries> source, String name, BatchProfile profile,
            Instant now, Instant deadline) {
        Optional<SlotSeries> between = source.flatMap(series -> between(series, now, deadline));
        if (between.isEmpty()) {
            return Optional.empty();
        }
        SlotSeries series = between.get();
        LoadCurve curve = profile.loadCurve();
        WindowSelection selection = SelectionStrategy.bestConsecutiveWindow().select(series,
                WindowRequest.ofDuration(profile.runtime()),
                curve == null ? CostWeights.flat() : CostWeights.ofCurve(curve));
        if (!selection.isComplete() || selection.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Window(series.slotAt(selection.indices().getFirst()).start(), name));
    }

    /**
     * Returns the part of a series between two moments, its first slot cut to start at the first moment so that a
     * window may start now.
     *
     * @param series the series
     * @param from the first moment
     * @param to the last moment
     * @return the part, or empty when the series has nothing in between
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
     * The start of the best window and the series it was chosen on.
     *
     * @param start when the window starts
     * @param source the series it was chosen on, for the log line
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Window(Instant start, String source) {
    }
}
