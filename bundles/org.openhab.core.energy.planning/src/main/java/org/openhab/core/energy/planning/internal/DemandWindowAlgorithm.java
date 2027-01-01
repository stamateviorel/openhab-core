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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.AlgorithmIds;
import org.openhab.core.energy.engine.support.CorrectedSolarForecast;
import org.openhab.core.energy.engine.support.DemandPlanner;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.DynamicReference;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.ObjectiveRanking;
import org.openhab.core.energy.engine.support.PlanContributor;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.ReasonDetail;
import org.openhab.core.energy.engine.support.SharedAllocation;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.selection.SelectionStrategy;
import org.openhab.core.energy.window.selection.WindowRequest;
import org.openhab.core.energy.window.selection.WindowSelection;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Delivers the daily energy of an on/off consumer - a boiler - by its deadline. The window of a demand runs from the
 * previous deadline to the next, so what the consumer drew on spare solar counts towards it; the energy still missing
 * is run in the best slots of the objective ranking before the deadline, and without a ranking in the latest time that
 * still delivers it. Where the ranking has one value all through, as with a fixed price, the sunniest slots of the
 * solar forecast are the best ones. While the ranking ends before the deadline the part it does not cover counts as
 * time to run in later, so the boiler only starts in a priced hour when the missing energy no longer fits in that
 * remainder. A consumer in a charge mode other than auto is not planned.
 * <p>
 * What has been delivered is booked from the consumer's measurement, or from its rated power while it is reported on,
 * in every cycle and whatever its charge mode or level gate, and is kept in storage, so a restart in the middle of a
 * window continues the count.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class DemandWindowAlgorithm implements EnergyAlgorithm, DemandPlanner, PlanContributor {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    static final String ID = AlgorithmIds.DEMAND_WINDOW;

    /** The longest gap between two cycles that is booked as running time. */
    static final Duration MAX_BOOKED_GAP = Duration.ofMinutes(10);

    /** The share of its booked power below which a device that is on is taken as drawing nothing. */
    static final double IDLE_FRACTION = 0.1;

    /**
     * How far above the dearest slot the plan picked a running device's current slot may be and still keep it
     * running, as a share of that slot's value.
     */
    static final double KEEP_RUNNING_MARGIN = 0.05;

    static final String STORAGE_NAME = "org.openhab.core.energy.demand";

    /** How much more has to be delivered before the kept count is written again, in watt-hours. */
    static final double KEEP_STEP_WH = 100;

    private final Supplier<ZoneId> zone;
    private final SharedAllocation allocation;
    private volatile SteeringSettings settings;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Map<String, Instant> slotEnds = new ConcurrentHashMap<>();
    private final PlannedStarts starts = new PlannedStarts(ID);
    private final DynamicReference<ObjectiveRanking> planCoordinatorRef = new DynamicReference<>();
    private final DynamicReference<CorrectedSolarForecast> solarForecastCorrectorRef = new DynamicReference<>();
    private final Map<String, Account> kept = new ConcurrentHashMap<>();
    private final Object bookLock = new Object();

    // guarded by bookLock
    private boolean storageSeen;

    private volatile @Nullable Storage<Object> storage;
    private volatile @Nullable StorageService storageService;

    private volatile Supplier<Optional<SlotSeries>> ranking = Optional::empty;
    private volatile Supplier<Optional<SlotSeries>> solarForecast = Optional::empty;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public DemandWindowAlgorithm(@Reference TimeZoneProvider timeZoneProvider, @Reference SharedAllocation allocation,
            Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties), timeZoneProvider::getTimeZone, allocation);
    }

    DemandWindowAlgorithm(SharedAllocation allocation, Supplier<ZoneId> zone) {
        this(SteeringSettings.defaults(), zone, allocation);
    }

    DemandWindowAlgorithm(SteeringSettings settings, Supplier<ZoneId> zone, SharedAllocation allocation) {
        this.settings = settings;
        this.zone = zone;
        this.allocation = allocation;
        allocation.join(ID);
        allocation.joinDemands(this);
    }

    /** Leaves the shared allocation. */
    @Deactivate
    public void deactivate() {
        allocation.leaveDemands(this);
        allocation.leave(ID);
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    /** Binds the plan coordinator whose objective ranking places the hours. */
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

    /** Binds the corrected solar forecast, which picks the hours when the objective ranking tells none apart. */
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

    /** Binds the storage that keeps what was delivered over a restart. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStorageService(StorageService service) {
        storageService = service;
        Storage<Object> opened = service.getStorage(STORAGE_NAME, getClass().getClassLoader());
        synchronized (bookLock) {
            if (!storageSeen) {
                // a count made before the first storage was there started at nothing, so what the storage kept for
                // the same window is added to it; after that the memory is the newer of the two
                accounts.replaceAll((id,
                        account) -> opened.get(id) instanceof Kept record
                                && account.deadline().toString().equals(record.deadline) ? account.continuing(record)
                                        : account);
            }
            storageSeen = true;
            // nothing is known to be written to this storage yet
            kept.clear();
            storage = opened;
        }
    }

    protected void unsetStorageService(StorageService service) {
        if (service.equals(storageService)) {
            storageService = null;
            storage = null;
        }
    }

    void setRanking(Supplier<Optional<SlotSeries>> objectiveRanking) {
        ranking = objectiveRanking;
    }

    void setSolarForecast(Supplier<Optional<SlotSeries>> solar) {
        solarForecast = solar;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        List<Decision> decisions = allocation.allocate(context).stream()
                .filter(decision -> ID.equals(decision.algorithmId())).toList();
        bookUnplanned(context);
        return decisions;
    }

    /**
     * Books what the consumers with a demand drew that the walk did not ask about in this cycle. A device in another
     * charge mode or behind a closed level gate is not planned, and what it takes still counts towards its demand.
     * Booking a consumer a second time in one cycle adds nothing.
     */
    private void bookUnplanned(EnergyContext context) {
        Instant now = context.timestamp();
        for (ParticipantState state : context.consumers()) {
            EnergyConsumer consumer = state.consumer().orElse(null);
            if (consumer == null || EngineProhibitions.isHandsOff(state)
                    || !(consumer.profile() instanceof SimpleProfile profile)) {
                continue;
            }
            Demand demand = consumer.demand();
            if (demand == null) {
                continue;
            }
            Instant deadline = demand.deadline().resolve(now.atZone(zone.get()));
            if (now.isBefore(deadline)) {
                book(consumer.id(), state, deadline, now, EngineUnits.bookedWatts(profile));
            }
        }
    }

    @Override
    public Optional<String> mustRun(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            SimpleProfile profile) {
        Demand demand = consumer.demand();
        if (demand == null) {
            starts.forget(consumer.id());
            return Optional.empty();
        }
        Instant now = context.timestamp();
        Instant deadline = demand.deadline().resolve(now.atZone(zone.get()));
        if (!now.isBefore(deadline)) {
            starts.forget(consumer.id());
            return Optional.empty();
        }
        double ratedWatts = EngineUnits.bookedWatts(profile);
        Account account = book(consumer.id(), state, deadline, now, ratedWatts);
        if (account.satisfied()) {
            // the device has had all it takes today; whether solar surplus still runs it is the surplus walk's call
            starts.forget(consumer.id());
            return Optional.empty();
        }

        double missingWh = demand.kilowattHours() * 1000 - account.deliveredWh();
        if (missingWh <= 0 || ratedWatts <= 0) {
            starts.forget(consumer.id());
            return Optional.empty();
        }
        Run run = Run.of(now, deadline, missingWh, ratedWatts);
        String missing = run.missing();
        Map<String, Object> params = run.params();
        if (!now.isBefore(run.latestStart())) {
            return started(consumer, now, deadline,
                    "it has to run now to deliver the missing " + missing + " by " + deadline,
                    ReasonCodes.DEMAND_DEADLINE, params, List.of());
        }
        Instant slotEnd = slotEnds.get(consumer.id());
        if (slotEnd != null && state.isReportedOn() && now.isBefore(slotEnd)) {
            // what it delivered shrinks the remainder, which can drop the slot it is running in from the best ones
            // before that slot ends: switching it off for the few minutes left only adds a switching cycle
            params.put("slotEnd", slotEnd.toString());
            return started(consumer, now, deadline,
                    "it finishes the slot it was started in, until " + slotEnd + ", for the missing " + missing,
                    ReasonCodes.DEMAND_FINISH_SLOT, params, List.of());
        }
        return inBestHours(consumer, state, run);
    }

    /** Counts what the device has had in this window so far, and keeps the count. */
    private Account book(String id, ParticipantState state, Instant deadline, Instant now, double ratedWatts) {
        synchronized (bookLock) {
            Account account = accounts.get(id);
            if (account == null) {
                account = restored(id, deadline, now);
            }
            if (account == null || !account.deadline().equals(deadline)) {
                account = new Account(deadline, 0, now);
            } else {
                account = account.booked(now, drawOf(state, ratedWatts));
            }
            account = account.watched(now, state, ratedWatts, settings.demandSatisfiedAfter());
            accounts.put(id, account);
            keep(id, account);
            return account;
        }
    }

    /**
     * What is still to run before the deadline.
     *
     * @param now the moment of the cycle
     * @param deadline when the demand has to be met
     * @param needed how long the device still has to run
     * @param latestStart the last moment a run of that length can start
     * @param missing the missing energy as text
     * @param params the reason parameters, filled in as the decision is made
     */
    private record Run(Instant now, Instant deadline, Duration needed, Instant latestStart, String missing,
            Map<String, Object> params) {

        static Run of(Instant now, Instant deadline, double missingWh, double ratedWatts) {
            Duration needed = Duration.ofMillis(Math.round(missingWh / ratedWatts * 3_600_000));
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("missingKWh", ReasonCodes.round(missingWh / 1000));
            params.put("deadline", deadline.toString());
            params.put("neededS", ReasonCodes.seconds(needed));
            return new Run(now, deadline, needed, deadline.minus(needed),
                    String.format(java.util.Locale.ROOT, "%.1f kWh", missingWh / 1000), params);
        }
    }

    /** Starts the device when now is among the best hours left, and plans its start otherwise. */
    private Optional<String> inBestHours(EnergyConsumer consumer, ParticipantState state, Run run) {
        Instant now = run.now();
        Instant deadline = run.deadline();
        Instant latestStart = run.latestStart();
        Duration needed = run.needed();
        String missing = run.missing();
        Map<String, Object> params = run.params();
        Optional<SlotSeries> between = ranking.get()
                .flatMap(series -> BatchWindowAlgorithm.between(series, now, deadline));
        if (between.isEmpty()) {
            latest(consumer, now, deadline, latestStart, "nothing ranks the hours before " + deadline
                    + ", so it runs at the latest from " + latestStart + " for the missing " + missing, params);
            return Optional.empty();
        }
        SlotSeries ranked = between.get();
        // prices for the coming day arrive in the afternoon: what the ranking does not cover yet is unknown, not dear
        Instant coveredUntil = ranked.end();
        Duration uncovered = coveredUntil.isBefore(deadline) ? Duration.between(coveredUntil, deadline) : Duration.ZERO;
        if (uncovered.compareTo(needed) >= 0) {
            // the whole run still fits in the part nobody has priced: wait, and plan again in the next cycle
            params.put("rankedUntil", coveredUntil.toString());
            latest(consumer, now, deadline, latestStart,
                    "the hours after " + coveredUntil
                            + " are not ranked yet and still fit the run, so it runs at the latest from " + latestStart
                            + " for the missing " + missing,
                    params);
            return Optional.empty();
        }
        Duration inCovered = needed.minus(uncovered);
        Optional<SlotSeries> sun = BatchWindowAlgorithm.sunWhereTied(ranked, solarForecast);
        SlotSeries series = sun.orElse(ranked);
        WindowSelection selection = SelectionStrategy.bestSlots().select(series, WindowRequest.ofDuration(inCovered));
        OptionalInt current = series.indexAt(now);
        if (!selection.isComplete() || current.isEmpty()) {
            latest(consumer, now, deadline, latestStart, "no best hours could be picked before " + deadline
                    + ", so it runs at the latest from " + latestStart + " for the missing " + missing, params);
            return Optional.empty();
        }
        int index = current.getAsInt();
        List<Slot> picked = picked(series, selection);
        params.put("source", sun.isPresent() ? "solar forecast" : "objective ranking");
        String chosenBy = sun.isPresent() ? " on the solar forecast" : "";
        // the figures are the ranking's, which has one value all through where the sun chose
        params.put("rankingNow", ReasonCodes.round(sun.isPresent() ? ranked.valueAt(0) : series.valueAt(index)));
        double worst = sun.isPresent() ? ranked.valueAt(0) : worstPicked(series, selection);
        if (!Double.isNaN(worst)) {
            params.put("rankingWorstPicked", ReasonCodes.round(worst));
        }
        PlannedStarts.Start reached = starts.reached(consumer.id(), now, deadline);
        if (reached != null || selection.contains(index)) {
            slotEnds.put(consumer.id(), series.slotAt(index).end());
            return started(consumer, now, deadline,
                    "now is among the best hours before " + deadline + chosenBy + " for the missing " + missing,
                    ReasonCodes.DEMAND_BEST_SLOTS, params,
                    reached == null || selection.contains(index) ? picked : reached.slots());
        }
        if (state.isReportedOn() && nearlyAsGood(series, selection, index)) {
            // stopping now only moves this slot's energy to the dearest slot the plan picked, for next to no gain
            slotEnds.put(consumer.id(), series.slotAt(index).end());
            return started(
                    consumer, now, deadline, "it keeps running: now is nearly as good as the best hours before "
                            + deadline + chosenBy + " for the missing " + missing,
                    ReasonCodes.DEMAND_NEARLY_AS_GOOD, params, picked);
        }
        Instant first = picked.isEmpty() ? latestStart : picked.getFirst().start();
        starts.plan(consumer.id(),
                new PlannedStarts.Start(now, first, false, deadline,
                        "planned in the best hours before " + deadline + chosenBy + " for the missing " + missing,
                        new ReasonDetail(ReasonCodes.DEMAND_BEST_SLOTS, params), picked));
        return Optional.empty();
    }

    /** Returns the count kept for this window before a restart, or null when there is none. */
    private @Nullable Account restored(String id, Instant deadline, Instant now) {
        Storage<Object> opened = storage;
        if (opened == null || !(opened.get(id) instanceof Kept record)
                || !deadline.toString().equals(record.deadline)) {
            return null;
        }
        Account account = new Account(deadline, Math.max(0, record.deliveredWh), now, false, null, record.satisfied);
        kept.put(id, account);
        return account;
    }

    /** Writes the count when the window, the outcome or a worthwhile amount of energy changed. */
    private void keep(String id, Account account) {
        Storage<Object> opened = storage;
        if (opened == null) {
            return;
        }
        Account last = kept.get(id);
        if (last != null && last.deadline().equals(account.deadline()) && last.satisfied() == account.satisfied()
                && account.deliveredWh() - last.deliveredWh() < KEEP_STEP_WH) {
            return;
        }
        Kept record = new Kept();
        record.deadline = account.deadline().toString();
        record.deliveredWh = account.deliveredWh();
        record.satisfied = account.satisfied();
        opened.put(id, record);
        kept.put(id, account);
    }

    private Optional<String> started(EnergyConsumer consumer, Instant now, Instant deadline, String reason, String code,
            Map<String, Object> params, List<Slot> picked) {
        starts.startNow(consumer.id(), now, deadline, reason, new ReasonDetail(code, params), picked);
        return Optional.of(reason);
    }

    private void latest(EnergyConsumer consumer, Instant now, Instant deadline, Instant latestStart, String reason,
            Map<String, Object> params) {
        starts.plan(consumer.id(), new PlannedStarts.Start(now, latestStart, true, deadline, reason,
                new ReasonDetail(ReasonCodes.DEMAND_LATEST_START, params), List.of()));
    }

    /** Returns the slots a selection picked, the ones that touch merged, in time order. */
    static List<Slot> picked(SlotSeries series, WindowSelection selection) {
        List<Slot> chosen = new ArrayList<>();
        for (int index : selection.indices()) {
            chosen.add(series.slotAt(index));
        }
        chosen.sort(Comparator.comparing(Slot::start));
        List<Slot> merged = new ArrayList<>();
        for (Slot slot : chosen) {
            if (!merged.isEmpty() && merged.getLast().end().equals(slot.start())) {
                Slot last = merged.removeLast();
                merged.add(new Slot(last.start(), slot.end(), last.value()));
            } else {
                merged.add(slot);
            }
        }
        return List.copyOf(merged);
    }

    private static double worstPicked(SlotSeries series, WindowSelection selection) {
        boolean lowerIsBetter = series.sense() == SeriesSense.LOWER_IS_BETTER;
        double worst = Double.NaN;
        for (int picked : selection.indices()) {
            double value = series.valueAt(picked);
            if (Double.isNaN(worst) || (lowerIsBetter ? value > worst : value < worst)) {
                worst = value;
            }
        }
        return worst;
    }

    @Override
    public ReasonDetail detail(String consumerId) {
        return starts.detail(consumerId);
    }

    @Override
    public void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
        starts.contribute(now, until, plan);
    }

    /** Says whether a slot is within the margin of the worst slot a selection picked. */
    static boolean nearlyAsGood(SlotSeries series, WindowSelection selection, int index) {
        boolean lowerIsBetter = series.sense() == SeriesSense.LOWER_IS_BETTER;
        double worst = worstPicked(series, selection);
        if (Double.isNaN(worst)) {
            return false;
        }
        double margin = Math.abs(worst) * KEEP_RUNNING_MARGIN;
        double value = series.valueAt(index);
        return lowerIsBetter ? value <= worst + margin : value >= worst - margin;
    }

    @Override
    public Optional<String> satisfied(EnergyConsumer consumer) {
        Account account = accounts.get(consumer.id());
        if (account == null || !account.satisfied()) {
            return Optional.empty();
        }
        return Optional.of("it has drawn no power for " + Durations.describe(settings.demandSatisfiedAfter())
                + " since it ran, so its demand until " + account.deadline() + " is met");
    }

    @Override
    public void retain(Set<String> ids) {
        accounts.keySet().retainAll(ids);
        kept.keySet().retainAll(ids);
        slotEnds.keySet().retainAll(ids);
        starts.retain(ids);
    }

    private static double drawOf(ParticipantState state, double ratedWatts) {
        if (state.hasMeasurement()) {
            return Math.max(0, state.measuredWatts());
        }
        return state.isReportedOn() ? ratedWatts : 0;
    }

    /** The count of one window as it is stored. */
    static final class Kept {
        public @Nullable String deadline;
        public double deliveredWh;
        public boolean satisfied;
    }

    /**
     * The energy delivered in the window that ends at one deadline, and whether the device has stopped taking any.
     *
     * @param ran whether the device drew power in this window while it was on
     * @param idleSince since when it has been on and drawing nothing, after having run
     * @param satisfied whether it drew nothing for long enough that its demand for this window is taken as met
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Account(Instant deadline, double deliveredWh, @Nullable Instant lastBooked, boolean ran,
            @Nullable Instant idleSince, boolean satisfied) {

        Account(Instant deadline, double deliveredWh, @Nullable Instant lastBooked) {
            this(deadline, deliveredWh, lastBooked, false, null, false);
        }

        /** Returns this count on top of what the storage kept for the same window. */
        Account continuing(Kept record) {
            return new Account(deadline, deliveredWh + Math.max(0, record.deliveredWh), lastBooked, ran, idleSince,
                    satisfied || record.satisfied);
        }

        Account booked(Instant now, double watts) {
            Instant last = lastBooked;
            if (last == null) {
                return new Account(deadline, deliveredWh, now, ran, idleSince, satisfied);
            }
            Duration gap = Duration.between(last, now);
            double added = gap.isNegative() || gap.compareTo(MAX_BOOKED_GAP) > 0 ? 0
                    : watts * gap.toMillis() / 3_600_000.0;
            return new Account(deadline, deliveredWh + added, now, ran, idleSince, satisfied);
        }

        /**
         * Looks at what the device draws. One that is on and measured, has drawn power and then draws next to nothing
         * for the given time has cut itself out, as a boiler thermostat does when the tank is hot, and no energy is
         * coming: its demand for the window is met. Without a measurement nothing can be told, so nothing changes.
         */
        Account watched(Instant now, ParticipantState state, double ratedWatts, Duration after) {
            if (satisfied || after.isZero() || ratedWatts <= 0 || !state.hasMeasurement()) {
                return this;
            }
            if (!state.isReportedOn()) {
                return new Account(deadline, deliveredWh, lastBooked, ran, null, false);
            }
            if (state.measuredWatts() >= ratedWatts * IDLE_FRACTION) {
                return new Account(deadline, deliveredWh, lastBooked, true, null, false);
            }
            if (!ran) {
                return this;
            }
            Instant started = idleSince;
            Instant since = started == null ? now : started;
            boolean done = !now.isBefore(since.plus(after));
            return new Account(deadline, deliveredWh, lastBooked, true, since, done);
        }
    }
}
