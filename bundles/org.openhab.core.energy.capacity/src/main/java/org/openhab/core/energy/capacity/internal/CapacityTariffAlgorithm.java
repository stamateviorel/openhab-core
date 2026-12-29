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
package org.openhab.core.energy.capacity.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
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

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CapacitySettings;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.engine.support.PlanContributor;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Keeps the site from setting a new demand peak under a capacity tariff. It integrates the grid import over each
 * metering slot, and when the slot in progress would close above the period's billed peak it lets the battery carry
 * the difference first and then limits flexible loads, lowest priority first. A limit lasts until a slot has room for
 * the load again: for good, or for the shortest run at the end of every slot, see {@link #release}. A load that no slot
 * has room for stays limited, says so, and keeps no other load waiting. With the action set to observe it only tracks
 * and reports.
 *
 * <p>
 * A new peak costs money and trips no fuse, so a limit is sent on the rung of the level gates: a device protection and
 * an override outrank it. What an override holds is out of reach then, so the next load is limited in its place.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { EnergyAlgorithm.class,
        ImportAllowance.class }, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class CapacityTariffAlgorithm
        implements EnergyAlgorithm, EngineOwnedAlgorithm, ImportAllowance, PlanContributor {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "capacity-tariff";

    /** Ranks before the gate of a load and after the overrides. */
    static final int PRIORITY = 10;

    /** The id of the algorithm that steers the batteries, which another bundle brings. */
    private static final String BATTERY_ALGORITHM = "battery";

    /** The id of the algorithm that sends the overrides. */
    private static final String OVERRIDE_ALGORITHM = "override";

    static final String STORAGE_NAME = "org.openhab.core.energy.capacity";
    static final String STATE_KEY = "period";

    /** The longest time between two cycles the energy of a run is reckoned with. */
    private static final Duration CYCLE = Duration.ofMinutes(1);

    /** How long the readings may take to show what a limit or a release changed. */
    private static final Duration SETTLE = Duration.ofMinutes(2);

    /** How long a load and the grid meter may take to follow a limit. */
    private static final Duration REACTION = Duration.ofSeconds(30);

    /** What a sum of energies may be off by, in watt-seconds. */
    private static final double ROUNDING = 1e-3;

    private final Object lock = new Object();

    private volatile CapacitySettings settings;
    private volatile SteeringSettings steering;
    private volatile BatterySettings batteries;
    private volatile Supplier<ZoneId> zone = ZoneId::systemDefault;
    private volatile @Nullable Storage<Object> storage;
    private volatile @Nullable TimeZoneProvider timeZoneProvider;
    private volatile @Nullable StorageService storageService;
    private volatile @Nullable EnergyOverrides overrides;

    // guarded by lock
    private @Nullable CapacityTracker tracker;
    private @Nullable Tracking trackedWith;
    private @Nullable Instant observedAt;
    private double importW;
    private double exportW;
    private List<Double> committed = List.of();
    private @Nullable Instant capsSlot;
    private final Map<String, Cap> caps = new LinkedHashMap<>();
    private @Nullable Instant limitedAt;
    private @Nullable Instant releasedAt;
    private @Nullable Instant changedAt;
    /** The import when a load was limited or released last. */
    private double changedImportW;
    /** What that adds to this import, negative for a limit. */
    private double changeW;
    /** What the site draws once the last released loads have started. */
    private double expectedW;
    /** The loads that were released in this slot. */
    private final Set<String> released = new HashSet<>();
    /** The limited loads that not even a part of a whole slot has room for. */
    private final Set<String> noRoom = new HashSet<>();
    /** The loads that run to the end of this slot only, with the energy of their share in watt-seconds. */
    private final Map<String, Double> runs = new HashMap<>();
    /** The loads whose run ended with the previous slot. */
    private final Set<String> overdue = new HashSet<>();

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public CapacityTariffAlgorithm(Map<String, Object> properties) {
        this(CapacitySettings.fromProperties(properties), SteeringSettings.fromProperties(properties),
                BatterySettings.fromProperties(properties));
    }

    CapacityTariffAlgorithm(CapacitySettings settings, SteeringSettings steering, BatterySettings batteries) {
        this.settings = settings;
        this.steering = steering;
        this.batteries = batteries;
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = CapacitySettings.fromProperties(properties);
        steering = SteeringSettings.fromProperties(properties);
        batteries = BatterySettings.fromProperties(properties);
    }

    @Reference
    protected void setTimeZoneProvider(TimeZoneProvider provider) {
        timeZoneProvider = provider;
        zone = provider::getTimeZone;
    }

    protected void unsetTimeZoneProvider(TimeZoneProvider provider) {
        if (provider.equals(timeZoneProvider)) {
            timeZoneProvider = null;
            zone = ZoneId::systemDefault;
        }
    }

    /** Binds the storage that keeps the period's peaks over a restart. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStorageService(StorageService service) {
        storageService = service;
        storage = service.getStorage(STORAGE_NAME, getClass().getClassLoader());
        synchronized (lock) {
            tracker = null;
        }
    }

    protected void unsetStorageService(StorageService service) {
        if (service.equals(storageService)) {
            storageService = null;
            storage = null;
        }
    }

    /** Binds the overrides, since what a rule holds is out of reach of a limit for the fee. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setEnergyOverrides(EnergyOverrides service) {
        overrides = service;
    }

    protected void unsetEnergyOverrides(EnergyOverrides service) {
        if (service.equals(overrides)) {
            overrides = null;
        }
    }

    /** Takes the time zone of a test. */
    void setZone(ZoneId timeZone) {
        zone = () -> timeZone;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public OptionalDouble allowedImportWatts(EnergyContext context) {
        CapacitySettings current = settings;
        if (!current.enabled() || !current.limit()) {
            return OptionalDouble.empty();
        }
        synchronized (lock) {
            CapacityTracker tracked = observe(context, current);
            if (tracked == null) {
                return OptionalDouble.empty();
            }
            OptionalDouble threshold = limitingThreshold(tracked, current);
            if (threshold.isEmpty()) {
                return OptionalDouble.empty();
            }
            double allowed = tracked.allowedDrawW(threshold.getAsDouble());
            return Double.isFinite(allowed) ? OptionalDouble.of(allowed) : OptionalDouble.empty();
        }
    }

    @Override
    public OptionalDouble plannedImportWatts() {
        CapacitySettings current = settings;
        if (!current.enabled() || !current.limit()) {
            return OptionalDouble.empty();
        }
        synchronized (lock) {
            CapacityTracker tracked = tracker;
            if (tracked == null || !Tracking.of(current).equals(trackedWith)) {
                return OptionalDouble.empty();
            }
            return limitingThreshold(tracked, current);
        }
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        CapacitySettings current = settings;
        if (!current.enabled()) {
            synchronized (lock) {
                tracker = null;
                caps.clear();
            }
            return List.of();
        }
        synchronized (lock) {
            CapacityTracker tracked = observe(context, current);
            if (tracked == null || !current.limit() || context.measurementsStale()) {
                caps.clear();
                return List.of();
            }
            OptionalDouble threshold = limitingThreshold(tracked, current);
            if (threshold.isEmpty()) {
                caps.clear();
                return List.of();
            }
            Set<String> overridden = overridden();
            // a load that may not be limited any more, or that nothing would start, needs no limit
            caps.keySet().removeIf(id -> context.participant(id)
                    .filter(state -> mayLimit(state, current, overridden) && state.ready()).isEmpty());
            Site site = new Site(context, current, overridden, new PowerEstimator(steering.nominalVoltage()), tracked,
                    threshold.getAsDouble(), tracked.allowedDrawW(threshold.getAsDouble()));
            Instant now = context.timestamp();
            Instant slot = tracked.slotStart();
            if (slot == null || !slot.equals(capsSlot)) {
                capsSlot = slot;
                released.clear();
                overdue.clear();
                overdue.addAll(runs.keySet());
                runs.clear();
            }
            double spare = spareDischargeWatts(context, overridden);
            double drawn = importW - spare + Math.min(0, unseenWatts(now));
            double excess = drawn - site.allowed();
            if (slot != null) {
                double left = seconds(Duration.between(now, slot.plus(current.slotLength())));
                if (excess > EngineUnits.EPSILON) {
                    // what is drawn until the limit takes effect has to be made up for in the rest of the slot
                    double reaction = REACTION.toSeconds();
                    limit(site, excess * left / Math.max(reaction, left - reaction), context.consumers(), true,
                            "this metering slot would set a new demand peak above "
                                    + format(tracked.fee().billedPeakW())
                                    + " W, so the least important load is limited until a slot has room for it again");
                } else if (left <= CYCLE.toSeconds() && drawn - site.line() > EngineUnits.EPSILON) {
                    // a setpoint that filled this slot would take the next one's room until the next cycle
                    limit(site, drawn - site.line(), context.consumers(), false,
                            "the next metering slot has no room for what was left of this one");
                } else if (settled(limitedAt, now)) {
                    release(site, spare, left);
                }
            }
            return caps.values().stream().map(Cap::decision).map(this::explained).toList();
        }
    }

    private static double seconds(Duration duration) {
        return duration.toMillis() / 1000.0;
    }

    private static boolean settled(@Nullable Instant changedAt, Instant now) {
        return changedAt == null || Duration.between(changedAt, now).compareTo(SETTLE) >= 0;
    }

    /**
     * What the last limits and releases changed that a late grid reading does not show yet. A reading that moved by
     * more than the margin is not taken as late: a missed jump of the house costs more than a load that is limited too
     * early.
     */
    private double unseenWatts(Instant now) {
        Instant changed = changedAt;
        return changed != null && Duration.between(changed, now).compareTo(CYCLE) < 0
                && Math.abs(importW - changedImportW) <= Math.min(Math.abs(changeW) / 2, settings.shedMarginW())
                        ? changeW
                        : 0;
    }

    /** Counts with what a limit, a negative number, or a release changes until a reading shows it. */
    private void expect(CapacityTracker tracked, Instant now, double watts) {
        changeW = unseenWatts(now) + watts;
        changedAt = now;
        changedImportW = importW;
        if (watts > 0) {
            tracked.expect(importW - exportW + changeW);
        } else {
            tracked.expectAfter(importW - exportW + changeW, REACTION.toSeconds());
        }
    }

    /**
     * Releases limited loads, each once in a slot at most. Every load gets its share of a slot, the most important
     * first:
     * <ul>
     * <li>room for good, if it fits beside the rest. What running loads that are less important draw counts as room,
     * since they are limited again when this one starts;
     * <li>or else the shortest run that is long enough, at the end of every slot. As many less important loads are
     * limited as it takes to keep it free;
     * <li>or else nothing, and the loads after it are not kept waiting.
     * </ul>
     * What nobody has a share in makes the runs longer.
     *
     * @param battery what the batteries can discharge in addition, in watts
     * @param left how long the slot still lasts, in seconds
     */
    private void release(Site site, double battery, double left) {
        double slot = site.settings().slotLength().toSeconds();
        double whole = site.line() * slot + ROUNDING;
        double net = importW - exportW;
        if (!settled(releasedAt, site.context().timestamp())) {
            net = Math.max(net, expectedW);
        }
        double running = runs.keySet().stream().map(site.context()::participant).flatMap(Optional::stream)
                .mapToDouble(site::draw).sum();
        double steady = net - running;
        double shared = runs.values().stream().mapToDouble(Double::doubleValue).sum();
        double waiting = 0;
        noRoom.clear();
        List<Share> shares = new ArrayList<>();
        for (ParticipantState state : caps.keySet().stream().map(site.context()::participant).flatMap(Optional::stream)
                .sorted(site.byImportance()).toList()) {
            Need need = need(site, state, caps.get(state.id()));
            if (need == null || need.waitSeconds() > 0 && left - need.waitSeconds() < need.shortestSeconds()) {
                // it does not follow its limit yet, or its minimum off time leaves this slot to the others
                continue;
            }
            double others = steady - lessImportantWatts(site, state, need.start());
            double shortest = need.shortestSeconds();
            double run = shortest + CYCLE.toSeconds();
            // the next cycle, which ends a run, comes a while after the slot has ended
            double late = need.watts() * CYCLE.toSeconds();
            double taken = need.overshoot() + shared;
            if (need.energy(others, battery, slot, slot) + shared <= whole
                    && (!need.savesUp() || need.energy(others, battery, run, slot) + site.settings().shedMarginW() * run
                            + taken <= whole)) {
                double saved = 0;
                // it starts at any setpoint, and the slot has to carry that until it is lowered
                if (need.savesUp() && !released.contains(state.id()) && left >= shortest) {
                    saved = need.overshoot();
                    waiting += saved;
                    shared += saved;
                    double excess = (need.energy(steady, battery, slot, slot) + taken - whole) / slot;
                    others = Math.max(others, steady - limitLessImportant(site, state, excess));
                    steady = others;
                }
                shares.add(new Share(state.id(), need, others, 0, saved));
                steady += need.watts();
            } else if (need.start() && need.energy(others, battery, run, slot) + late + taken <= whole) {
                double excess = (need.energy(steady, battery, run, slot) + late + taken - whole) / slot;
                steady -= importW > 0 ? limitLessImportant(site, state, excess) : 0;
                double energy = need.energy(0, 0, run, run) + need.overshoot();
                shares.add(new Share(state.id(), need, 0, energy, energy));
                shared += energy + late;
                if (!released.contains(state.id()) && left >= shortest) {
                    waiting += energy;
                }
            } else if (need.start()) {
                noRoom.add(state.id());
            }
        }
        for (Share share : shares) {
            Need need = share.need();
            boolean part = share.energy() > 0;
            if (released.contains(share.id()) || need.waitSeconds() > 0
                    || (part || need.savesUp()) && left < need.shortestSeconds()
                    || !need.start() && left <= CYCLE.toSeconds()) {
                continue;
            }
            double others = running + (part ? steady : share.others());
            double free = site.allowed() * left + ROUNDING - waiting + share.reserved() - need.overshoot();
            // the margin keeps the next small change of the draw from limiting it again at once
            if (need.energy(others, battery, left, left) <= free
                    && (need.energy(others + site.settings().shedMarginW(), battery, left, left) <= free
                            || part && left < need.shortestSeconds() + CYCLE.toSeconds())) {
                caps.remove(share.id());
                released.add(share.id());
                releasedAt = site.context().timestamp();
                if (part) {
                    runs.put(share.id(), share.energy() + need.watts() * CYCLE.toSeconds());
                    running += need.watts();
                }
                waiting -= share.reserved();
                expectedW = steady + running;
                expect(site.tracker(), site.context().timestamp(), need.watts() + need.overshootWatts());
            }
        }
    }

    /**
     * Takes power off the loads that are less important than the given one, to keep a part of the slot for it.
     *
     * @return what is taken off
     */
    private double limitLessImportant(Site site, ParticipantState important, double watts) {
        if (watts > EngineUnits.EPSILON) {
            limit(site, watts,
                    site.context().consumers().stream()
                            .filter(other -> site.byImportance().compare(important, other) < 0).toList(),
                    true, "a part of this metering slot is kept for '" + important.id() + "', which is more important");
            return watts;
        }
        return 0;
    }

    /** Adds to a limit that it will not end by itself, where that is so. */
    private Decision explained(Decision limit) {
        return noRoom.contains(limit.participantId())
                ? limit.withReason(limit.reason() + "; a slot has no room for even the shortest run of this load beside"
                        + " the rest, so it stays limited until the site exports or draws less")
                : limit;
    }

    /** What the running loads that are less important than the given one draw and would have to give up for it. */
    private double lessImportantWatts(Site site, ParticipantState important, boolean start) {
        double watts = 0;
        for (ParticipantState state : site.context().consumers()) {
            if (site.byImportance().compare(important, state) < 0 && !state.commandPending()
                    && !runs.containsKey(state.id()) && mayLimit(state, site.settings(), site.overridden())) {
                Cap cap = caps.get(state.id());
                // what was limited in this cycle still draws
                double draw = cap == null ? site.draw(state) : Math.min(site.draw(state), cap.heldWatts());
                Optional<ControlAction> action = start ? shed(site, state) : Optional.empty();
                double after = action.isPresent() ? site.estimator().loadWatts(state, action.get()).orElse(draw)
                        : site.estimator().minimumLoadWatts(state).orElse(draw);
                watts += Math.max(0, draw - after);
            }
        }
        return watts;
    }

    /**
     * What a limited load needs to be released. A setpoint load does not have to get back all it was limited by: it is
     * lowered again to what fits, so one that stands still needs its minimum and one that runs a single step. Until
     * it is lowered it may draw all of it.
     */
    private @Nullable Need need(Site site, ParticipantState state, @Nullable Cap cap) {
        if (cap == null || site.draw(state) > cap.heldWatts() + cap.shedWatts() / 2) {
            return null;
        }
        double watts = cap.shedWatts();
        double wait = 0;
        double shortest = site.settings().slotLength().dividedBy(5).toSeconds();
        PowerProfile profile = state.consumer().orElseThrow().profile();
        if (profile instanceof ControllableProfile controllable) {
            double minimum = site.estimator().minimumLoadWatts(state).orElse(watts);
            if (site.draw(state) < minimum - EngineUnits.EPSILON) {
                watts = Math.min(watts, minimum);
            } else {
                watts = Math.min(watts,
                        controllable.isCurrentBased() ? steering.currentStep() * site.estimator().wattsPerAmpere(state)
                                : steering.powerStep());
                shortest = Double.POSITIVE_INFINITY;
            }
        } else if (profile instanceof SimpleProfile simple) {
            Duration minOn = simple.minOn();
            Duration minOff = simple.minOff();
            if (minOn != null) {
                shortest = Math.max(shortest, minOn.toSeconds());
            }
            Duration off = state.protectionElapsed(site.context().timestamp()).orElse(null);
            if (minOff != null && off != null) {
                wait = Math.max(0, seconds(minOff.minus(off)));
            }
        }
        return new Need(watts, cap.shedWatts() - watts, shortest, wait);
    }

    @Override
    public void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
        CapacitySettings current = settings;
        if (!current.enabled()) {
            return;
        }
        synchronized (lock) {
            CapacityTracker tracked = tracker;
            if (tracked == null) {
                return;
            }
            EnergyPlanDTO.CapacityStatus status = new EnergyPlanDTO.CapacityStatus();
            status.tariff = current.tariff().value();
            status.action = current.limit() ? CapacitySettings.ACTION_LIMIT : CapacitySettings.ACTION_OBSERVE;
            Instant slot = tracked.slotStart();
            if (slot != null) {
                status.slotStart = slot.toString();
                status.slotEnd = slot.plus(current.slotLength()).toString();
            }
            YearMonth period = tracked.period();
            status.period = period == null ? null : period.toString();
            status.importW = ReasonCodes.round(importW);
            status.projectionW = ReasonCodes.round(tracked.projectionW());
            status.billedPeakW = ReasonCodes.round(tracked.fee().billedPeakW());
            status.allowanceW = ReasonCodes.round(tracked.fee().allowanceW());
            status.thresholdW = ReasonCodes.round(threshold(tracked, current));
            status.limited = new ArrayList<>(caps.keySet());
            plan.capacity = status;
        }
    }

    /** Feeds this cycle's grid reading to the tracker once, however many callers ask. Returns null without one. */
    private @Nullable CapacityTracker observe(EnergyContext context, CapacitySettings current) {
        CapacityTracker tracked = tracker;
        Tracking tracking = Tracking.of(current);
        if (tracked == null || !tracking.equals(trackedWith)) {
            tracked = restore(current);
            tracker = tracked;
            trackedWith = tracking;
            observedAt = null;
        }
        if (context.timestamp().equals(observedAt)) {
            return tracked;
        }
        QuantityType<Power> gridPower = context.gridPower();
        OptionalDouble grid = gridPower == null ? OptionalDouble.empty() : EngineUnits.watts(gridPower);
        if (grid.isEmpty() || context.measurementsStale()) {
            return observedAt == null ? null : tracked;
        }
        // the grid reading is positive while exporting; only import counts towards a peak
        importW = Math.max(0, -grid.getAsDouble());
        exportW = Math.max(0, grid.getAsDouble());
        tracked.observe(context.timestamp(), importW);
        double unseen = unseenWatts(context.timestamp());
        if (unseen > 0) {
            tracked.expect(importW - exportW + unseen);
        }
        observedAt = context.timestamp();
        save(tracked);
        return tracked;
    }

    private CapacityTracker restore(CapacitySettings current) {
        PeakFeeModel fee = newFee(current);
        CapacityTracker restored = new CapacityTracker(new MeteringSlots(zone.get(), current.slotLength()), fee);
        Storage<Object> opened = storage;
        if (opened != null && opened.get(STATE_KEY) instanceof State kept && kept.period != null) {
            try {
                YearMonth period = YearMonth.parse(kept.period);
                for (Double peak : kept.peaks) {
                    fee.commit(peak);
                }
                restored.resumePeriod(period);
            } catch (RuntimeException e) {
                // an unreadable record starts the period afresh, which can only make the limit stricter
            }
        }
        committed = recorded(fee);
        return restored;
    }

    private void save(CapacityTracker tracked) {
        List<Double> now = recorded(tracked.fee());
        YearMonth period = tracked.period();
        Storage<Object> opened = storage;
        if (now.equals(committed) || opened == null || period == null) {
            committed = now;
            return;
        }
        committed = now;
        State state = new State();
        state.period = period.toString();
        state.peaks = new ArrayList<>(now);
        opened.put(STATE_KEY, state);
    }

    private static List<Double> recorded(PeakFeeModel fee) {
        if (fee instanceof TopNAverageFee top) {
            return List.copyOf(top.recordedHighestW());
        }
        if (fee instanceof BucketPeakFee bucket && bucket.recordedPeakW() > 0) {
            return List.of(bucket.recordedPeakW());
        }
        return List.of();
    }

    private static double threshold(CapacityTracker tracked, CapacitySettings current) {
        return new CapacityBudget(tracked.fee(), current.shedMarginW()).shedThresholdW();
    }

    /**
     * The slot average that loads are held under, empty while the period has no peak and no minimum demand to stay
     * under: any import sets the first peak then, so nothing is gained by limiting.
     */
    private static OptionalDouble limitingThreshold(CapacityTracker tracked, CapacitySettings current) {
        double threshold = threshold(tracked, current);
        return Double.isFinite(threshold) && threshold > 0 ? OptionalDouble.of(threshold) : OptionalDouble.empty();
    }

    /**
     * What the steered batteries can still discharge on top of what they discharge now, which the battery algorithm
     * uses before any load is limited. What a battery charges with is not counted as spare, and nothing is while the
     * battery algorithm is only watched: what it decides is not sent then. A battery an override holds has none either.
     */
    private double spareDischargeWatts(EnergyContext context, Set<String> overridden) {
        if (steering.keepsInShadow(BATTERY_ALGORITHM)) {
            return 0;
        }
        double spare = 0;
        BatterySettings current = batteries;
        Double reading = context.batteryReservePercent();
        double reserve = current
                .effectiveReserve(reading == null ? OptionalDouble.empty() : OptionalDouble.of(reading));
        for (ParticipantState state : context.providers()) {
            Optional<EnergyProvider> provider = state.provider();
            Double soc = state.stateOfCharge();
            if (provider.isEmpty() || provider.get().role() != ProviderRole.BATTERY || !provider.get().isControllable()
                    || !state.hasMeasurement() || soc == null || soc <= reserve || overridden.contains(state.id())) {
                continue;
            }
            QuantityType<?> minPower = provider.get().minPower();
            OptionalDouble min = minPower == null ? OptionalDouble.empty() : EngineUnits.watts(minPower);
            if (min.isPresent()) {
                // a battery reads positive while charging, and its largest discharge is its negative minimum
                spare += Math.max(0, -min.getAsDouble() - Math.max(0, -state.measuredWatts()));
            }
        }
        return spare;
    }

    /** Returns the participants an override holds, none while the overrides are only watched. */
    private Set<String> overridden() {
        EnergyOverrides service = overrides;
        return service == null || steering.keepsInShadow(OVERRIDE_ALGORITHM) ? Set.of()
                : service.overrides().stream().map(OverrideInfo::participantId).collect(Collectors.toSet());
    }

    private boolean mayLimit(ParticipantState state, CapacitySettings current, Set<String> overridden) {
        if (state.consumer().isEmpty() || overridden.contains(state.id())
                || EngineProhibitions.isExemptFromShedding(state)) {
            return false;
        }
        ChargeMode mode = state.chargeMode();
        return mode != ChargeMode.OFF && (current.limitFast() || mode != ChargeMode.FAST);
    }

    /**
     * Takes power off loads, the least important first: setpoint loads are lowered before any load is switched off.
     *
     * @param stop whether loads may be stopped if lowering them is not enough
     */
    private void limit(Site site, double watts, Collection<ParticipantState> loads, boolean stop, String reason) {
        List<ParticipantState> candidates = loads.stream()
                .filter(state -> mayLimit(state, site.settings(), site.overridden()) && !state.commandPending()
                        && site.draw(state) > EngineUnits.EPSILON)
                .sorted(Comparator.<ParticipantState, Boolean> comparing(state -> !overdue.contains(state.id()))
                        .thenComparing(site.byImportance().reversed()))
                .toList();
        Map<String, Cap> before = new HashMap<>(caps);
        double taken = 0;
        double remaining = watts;
        for (int stage = 1; stage <= (stop ? 2 : 1) && remaining > EngineUnits.EPSILON; stage++) {
            for (ParticipantState state : candidates) {
                if (remaining <= EngineUnits.EPSILON) {
                    break;
                }
                double draw = site.draw(state);
                Optional<ControlAction> action = stage == 1
                        ? site.estimator().lower(state, draw, remaining, steering).map(PowerEstimator.Lowered::action)
                        : shed(site, state);
                if (action.isEmpty()) {
                    continue;
                }
                double after = site.estimator().loadWatts(state, action.get()).orElse(draw);
                if (after >= draw - EngineUnits.EPSILON) {
                    continue;
                }
                remaining -= draw - after;
                Cap cap = before.get(state.id());
                // a load that draws more than it is held to does not follow the limit, so its draw is not added to what
                // is off
                double unlimited = cap == null ? draw
                        : Math.max(draw, cap.shedWatts() + Math.min(draw, cap.heldWatts()));
                overdue.remove(state.id());
                runs.remove(state.id());
                caps.put(state.id(),
                        new Cap(decision(site, state, action.get(), watts, reason), after, unlimited - after));
                if (cap == null || !cap.decision().action().equals(action.get())) {
                    taken += draw - after;
                }
            }
        }
        if (taken > 0) {
            limitedAt = site.context().timestamp();
            expect(site.tracker(), site.context().timestamp(), -taken);
        }
    }

    /** Stops or switches off a load that cannot be lowered any further. */
    private static Optional<ControlAction> shed(Site site, ParticipantState state) {
        return switch (state.consumer().orElseThrow().profile()) {
            // a charger declared to hold its minimum keeps charging there; the next slot brings a new budget
            case ControllableProfile profile ->
                EngineProhibitions.stopsBelowMinimum(state, profile) ? Optional.of(ControlAction.stop())
                        : Optional.empty();
            case SimpleProfile profile ->
                EngineProhibitions.protectionHolding(state, site.context()).isPresent() ? Optional.empty()
                        : Optional.of(ControlAction.off());
            case ModeControllableProfile modes -> Optional.of(ControlAction.mode(modes.mostRestricted()));
            default -> Optional.empty();
        };
    }

    private static Decision decision(Site site, ParticipantState state, ControlAction action, double excess,
            String reason) {
        CapacityTracker tracked = site.tracker();
        return new Decision(state.id(), action, ID, PRIORITY, DecisionKind.LEVEL_GATE, reason).withReasonCode(
                ReasonCodes.CAPACITY_LIMIT,
                Map.of("excessW", ReasonCodes.round(excess), "billedPeakW",
                        ReasonCodes.round(tracked.fee().billedPeakW()), "projectionW",
                        ReasonCodes.round(tracked.projectionW()), "thresholdW", ReasonCodes.round(site.line())));
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
    }

    /**
     * The site in one cycle.
     *
     * @param line the slot average that loads are held under, in watts
     * @param allowed what may be drawn on average until the slot ends to stay under the line, in watts
     */
    private record Site(EnergyContext context, CapacitySettings settings, Set<String> overridden,
            PowerEstimator estimator, CapacityTracker tracker, double line, double allowed) {

        double draw(ParticipantState state) {
            return estimator.currentDrawWatts(state);
        }

        /** The most important load first, and of equal ones the smaller, whichever of them runs now. */
        Comparator<ParticipantState> byImportance() {
            return Comparator.<ParticipantState> comparingInt(state -> state.participant().priority())
                    .thenComparingDouble(state -> estimator.ratedLoadWatts(state).orElse(Double.MAX_VALUE))
                    .thenComparing(ParticipantState::id);
        }
    }

    /**
     * What a limited load needs to be released.
     *
     * @param watts what it needs to draw more than now
     * @param overshootWatts what it may draw on top of that until it is lowered again
     * @param shortestSeconds how long it has to be able to run, infinite for a load that runs already
     * @param waitSeconds how long its minimum off time still lasts
     */
    private record Need(double watts, double overshootWatts, double shortestSeconds, double waitSeconds) {

        /** Tells whether the load stands still. */
        boolean start() {
            return Double.isFinite(shortestSeconds);
        }

        /**
         * Returns what the site imports over a span at the end of which the load runs, in watt-seconds.
         *
         * @param others what the rest of the site draws, negative while it exports
         * @param battery what the batteries can take off that while the load runs
         */
        double energy(double others, double battery, double run, double span) {
            return Math.max(0, others - battery + watts) * run + Math.max(0, others) * (span - run);
        }

        /** Returns what it may draw too much in the slot it is released in, in watt-seconds. */
        double overshoot() {
            return overshootWatts * CYCLE.plus(REACTION).toSeconds();
        }

        /** Tells whether the slot it starts in has to have room for more than what it needs from then on. */
        boolean savesUp() {
            return start() && overshootWatts > EngineUnits.EPSILON;
        }
    }

    /**
     * What a limited load gets of a slot.
     *
     * @param others what the site draws beside it, for a load that fits for good
     * @param energy what its run takes in watt-seconds, 0 for a load that fits for good
     * @param reserved what no other load may use until this one has started, in watt-seconds
     */
    private record Share(String id, Need need, double others, double energy, double reserved) {
    }

    /**
     * A limit in force.
     *
     * @param decision what the load is held to
     * @param heldWatts what the load draws when it follows the limit
     * @param shedWatts what the limit took off the load's draw, which is what lifting it is expected to bring back
     */
    private record Cap(Decision decision, double heldWatts, double shedWatts) {
    }

    /** The settings the tracker is built from: a change of any other setting leaves the slot in progress alone. */
    private record Tracking(CapacitySettings.Tariff tariff, Duration slotLength, int peakSlots, double minimumDemandW) {

        static Tracking of(CapacitySettings settings) {
            return new Tracking(settings.tariff(), settings.slotLength(), settings.peakSlots(),
                    settings.minimumDemandW());
        }
    }

    /** The period's committed peaks as they are stored. */
    public static final class State {
        public @Nullable String period;
        public List<Double> peaks = new ArrayList<>();
    }

    /** Creates a fresh fee model for the configured tariff; only called when one is configured. */
    private static PeakFeeModel newFee(CapacitySettings settings) {
        return settings.tariff() == CapacitySettings.Tariff.TOP_SLOTS_AVERAGE
                ? new TopNAverageFee(settings.peakSlots(), settings.minimumDemandW())
                : new BucketPeakFee(settings.minimumDemandW());
    }
}
