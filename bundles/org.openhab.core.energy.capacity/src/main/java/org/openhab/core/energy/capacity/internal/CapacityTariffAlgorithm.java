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
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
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
import org.openhab.core.energy.engine.support.Durations;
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
 * the difference first and then limits flexible loads, lowest priority first, for the rest of the slot. A limit is
 * carried into the next slot, and is lifted at the start of a slot whose budget has room for what the load was
 * limited by. A load limited by more than a whole slot allows would never be lifted that way, so it is lifted once in a
 * slot, as soon as what is left of the budget carries it until the slot ends. One that has to run for longer than that
 * once it is started stays limited, says so, and leaves the budget to the loads after it. With the action set to
 * observe it only tracks and reports.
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
    /** The loads larger than the line that were lifted in this slot. */
    private final Set<String> lifted = new HashSet<>();
    /** The loads no part of this slot carries, with how long they run at least once they are started. */
    private final Map<String, Duration> noPart = new HashMap<>();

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
            double allowed = tracked.allowedDrawW(threshold.getAsDouble());
            Set<String> overridden = overridden();
            double excess = importW - allowed - spareDischargeWatts(context, overridden);
            // a load that may not be limited any more, or that nothing would start, needs no limit
            caps.keySet().removeIf(id -> context.participant(id)
                    .filter(state -> mayLimit(state, current, overridden) && state.ready()).isEmpty());
            Instant slot = tracked.slotStart();
            boolean newSlot = slot == null || !slot.equals(capsSlot);
            if (newSlot) {
                capsSlot = slot;
                lifted.clear();
                noPart.clear();
            }
            Duration left = slot == null ? Duration.ZERO
                    : Duration.between(context.timestamp(), slot.plus(current.slotLength()));
            release(context, current, overridden, exportW - excess, threshold.getAsDouble(), newSlot, left);
            if (excess > EngineUnits.EPSILON) {
                limit(context, current, excess, tracked, overridden);
            }
            return caps.values().stream().map(Cap::decision).map(this::explained).toList();
        }
    }

    /**
     * Lifts limits, the most important load first, as far as there is room. At the start of a slot a load needs room
     * for what it was limited by. One that does not fit stays limited, and so does every load after it: they would use
     * the room it waits for.
     *
     * <p>
     * A load that was limited by more than the whole line can only run for a part of a slot, or at a lower setpoint. It
     * may also be lifted later in a slot, once in each, while enough of the slot is left for it to run. A setpoint load
     * that stands still then needs room for its minimum only. Where no part of the slot carries it for the time it has
     * to run, it waits for nothing in this slot and the loads after it are looked at. Since they may take the room it
     * would need later, what they draw counts as room for it: they are limited again when it starts.
     *
     * @param room how much more the site may draw until the slot ends, what it exports included
     * @param line the slot average the loads are held under
     * @param newSlot whether this is the first cycle of a slot
     * @param left how long the slot still lasts
     */
    private void release(EnergyContext context, CapacitySettings current, Set<String> overridden, double room,
            double line, boolean newSlot, Duration left) {
        List<String> ranked = new ArrayList<>(caps.keySet());
        ranked.sort(Comparator.<String> comparingInt(
                id -> context.participant(id).map(state -> state.participant().priority()).orElse(Integer.MAX_VALUE))
                .thenComparing(Comparator.naturalOrder()));
        double free = room + EngineUnits.EPSILON;
        for (String id : ranked) {
            Cap cap = caps.get(id);
            ParticipantState state = context.participant(id).orElse(null);
            if (cap == null || state == null) {
                return;
            }
            boolean oversized = cap.shedWatts() > line;
            if (!newSlot && (!oversized || lifted.contains(id))) {
                return;
            }
            double available = oversized ? free + lessImportantWatts(context, current, overridden, state) : free;
            double needed = cap.shedWatts();
            if (oversized && needed > available) {
                needed = Math.min(needed, wattsToRun(state).orElse(needed));
            }
            Duration shortest = shortestRun(state);
            boolean tooLate = !newSlot && left.compareTo(shortest) < 0;
            // while nothing else changes, the room grows as the slot runs out, and their product stays the same
            if (oversized
                    && (tooLate || needed > available && needed * shortest.toMillis() > available * left.toMillis())) {
                if (newSlot) {
                    noPart.put(id, shortest);
                }
                continue;
            }
            if (needed > available) {
                return;
            }
            if (oversized) {
                lifted.add(id);
                noPart.remove(id);
            }
            free -= needed;
            caps.remove(id);
        }
    }

    /** Adds to a limit that it will not end by itself, where that is so. */
    private Decision explained(Decision limit) {
        Duration shortest = noPart.get(limit.participantId());
        return shortest == null ? limit
                : limit.withReason(limit.reason() + "; once started it runs for at least "
                        + Durations.describe(shortest)
                        + ", for which a slot has no room, so it stays limited until the site exports or draws less");
    }

    /** What the running loads that are less important than the given one draw and could be made to give up. */
    private double lessImportantWatts(EnergyContext context, CapacitySettings current, Set<String> overridden,
            ParticipantState important) {
        PowerEstimator estimator = new PowerEstimator(steering.nominalVoltage());
        double watts = 0;
        for (ParticipantState state : context.consumers()) {
            if (state.participant().priority() <= important.participant().priority()
                    || !mayLimit(state, current, overridden) || state.commandPending()) {
                continue;
            }
            double draw = estimator.currentDrawWatts(state);
            Optional<ControlAction> action = shed(context, state, draw, estimator);
            if (action.isPresent()) {
                watts += Math.max(0, draw - estimator.loadWatts(state, action.get()).orElse(draw));
            }
        }
        return watts;
    }

    /** The minimum of a setpoint load that stands still: once lifted it is lowered to what fits. */
    private OptionalDouble wattsToRun(ParticipantState state) {
        PowerEstimator estimator = new PowerEstimator(steering.nominalVoltage());
        OptionalDouble minimum = estimator.minimumLoadWatts(state);
        return minimum.isPresent() && estimator.currentDrawWatts(state) < minimum.getAsDouble() - EngineUnits.EPSILON
                ? minimum
                : OptionalDouble.empty();
    }

    /**
     * The shortest rest of a slot a load is lifted for: a fifth of the slot, and the minimum on time of a switched
     * load, which would otherwise carry it into the next slot.
     */
    private Duration shortestRun(ParticipantState state) {
        Duration shortest = settings.slotLength().dividedBy(5);
        Duration minOn = state.consumer().map(EnergyConsumer::profile).filter(SimpleProfile.class::isInstance)
                .map(SimpleProfile.class::cast).map(SimpleProfile::minOn).orElse(null);
        return minOn != null && minOn.compareTo(shortest) > 0 ? minOn : shortest;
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

    private void limit(EnergyContext context, CapacitySettings current, double excess, CapacityTracker tracked,
            Set<String> overridden) {
        PowerEstimator estimator = new PowerEstimator(steering.nominalVoltage());
        List<ParticipantState> candidates = new ArrayList<>();
        for (ParticipantState state : context.consumers()) {
            if (mayLimit(state, current, overridden) && !state.commandPending()
                    && estimator.currentDrawWatts(state) > EngineUnits.EPSILON) {
                candidates.add(state);
            }
        }
        // the least important load first, and of equal ones the largest
        candidates.sort(Comparator.<ParticipantState> comparingInt(state -> -state.participant().priority())
                .thenComparingDouble(state -> -estimator.currentDrawWatts(state)).thenComparing(ParticipantState::id));
        Map<String, Cap> before = new HashMap<>(caps);
        double remaining = excess;
        for (int stage = 1; stage <= 2 && remaining > EngineUnits.EPSILON; stage++) {
            for (ParticipantState state : candidates) {
                if (remaining <= EngineUnits.EPSILON) {
                    break;
                }
                double draw = estimator.currentDrawWatts(state);
                Optional<ControlAction> action = stage == 1
                        ? estimator.lower(state, draw, remaining, steering).map(PowerEstimator.Lowered::action)
                        : shed(context, state, draw, estimator);
                if (action.isEmpty()) {
                    continue;
                }
                double after = estimator.loadWatts(state, action.get()).orElse(draw);
                if (after >= draw - EngineUnits.EPSILON) {
                    continue;
                }
                remaining -= draw - after;
                Cap cap = before.get(state.id());
                // a load that draws more than it is held to does not follow the limit, so its draw is not added to what
                // is off
                double unlimited = cap == null ? draw
                        : Math.max(draw, cap.shedWatts() + Math.min(draw, cap.heldWatts()));
                caps.put(state.id(),
                        new Cap(decision(state, action.get(), excess, tracked, current), after, unlimited - after));
            }
        }
    }

    /** Stops or switches off a load that cannot be lowered any further. */
    private Optional<ControlAction> shed(EnergyContext context, ParticipantState state, double draw,
            PowerEstimator estimator) {
        EnergyConsumer consumer = state.consumer().orElseThrow();
        return switch (consumer.profile()) {
            // a charger declared to hold its minimum keeps charging there; the next slot brings a new budget
            case ControllableProfile profile ->
                EngineProhibitions.stopsBelowMinimum(state, profile) ? Optional.of(ControlAction.stop())
                        : Optional.empty();
            case SimpleProfile profile ->
                EngineProhibitions.protectionHolding(state, context).isPresent() ? Optional.empty()
                        : Optional.of(ControlAction.off());
            case ModeControllableProfile modes -> Optional.of(ControlAction.mode(modes.mostRestricted()));
            default -> Optional.empty();
        };
    }

    private Decision decision(ParticipantState state, ControlAction action, double excess, CapacityTracker tracked,
            CapacitySettings current) {
        double billed = tracked.fee().billedPeakW();
        return new Decision(state.id(), action, ID, PRIORITY, DecisionKind.LEVEL_GATE,
                "this metering slot would set a new demand peak above " + format(billed)
                        + " W, so the least important load is limited until a slot has room for it again")
                .withReasonCode(ReasonCodes.CAPACITY_LIMIT,
                        Map.of("excessW", ReasonCodes.round(excess), "billedPeakW", ReasonCodes.round(billed),
                                "projectionW", ReasonCodes.round(tracked.projectionW()), "thresholdW",
                                ReasonCodes.round(threshold(tracked, current))));
    }

    private static String format(double watts) {
        return String.format(Locale.ROOT, "%.0f", watts);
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
