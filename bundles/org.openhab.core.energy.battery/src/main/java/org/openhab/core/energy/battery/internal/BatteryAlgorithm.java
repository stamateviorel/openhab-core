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
package org.openhab.core.energy.battery.internal;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.ToDoubleBiFunction;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CorrectedSolarForecast;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.DynamicReference;
import org.openhab.core.energy.engine.support.EngineOwnedAlgorithm;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.ForecastEnergy;
import org.openhab.core.energy.engine.support.ImportAllowance;
import org.openhab.core.energy.engine.support.NeutralOnStop;
import org.openhab.core.energy.engine.support.PlanContributor;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.ReasonDetail;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Steers every home battery that declares a control Item. See {@link BatteryPlanner} for what it asks of a battery
 * and {@link BatterySettings} for what can be configured. Like every algorithm it is silent in shadow mode: its
 * decisions are logged and published but nothing is written.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class BatteryAlgorithm implements EnergyAlgorithm, EngineOwnedAlgorithm, PlanContributor, NeutralOnStop {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    static final String ID = "battery";

    static final String STORAGE_NAME = "org.openhab.core.energy.battery";
    static final String LOAD_KEY = "houseLoad";

    private final Logger logger = LoggerFactory.getLogger(BatteryAlgorithm.class);

    private final BatteryWriteGuard guard = new BatteryWriteGuard();
    private final AtomicReference<@Nullable Instant> unusableSince = new AtomicReference<>();
    private final Map<String, Instant> readingLostSince = new ConcurrentHashMap<>();
    private final Map<String, Snapshot> plans = new ConcurrentHashMap<>();
    private final Set<String> notSteerable = ConcurrentHashMap.newKeySet();

    private volatile BatterySettings settings;
    private volatile Supplier<Optional<SlotSeries>> prices = Optional::empty;
    private volatile Supplier<Optional<ForecastSeries>> solar = Optional::empty;
    private volatile Supplier<ZoneId> zone = ZoneId::systemDefault;
    private volatile @Nullable Storage<Object> storage;
    private volatile @Nullable ImportAllowance importAllowance;
    private volatile @Nullable EnergyOverrides overrides;
    private final DynamicReference<EnergyPriceRegistry> priceRegistryRef = new DynamicReference<>();
    private final DynamicReference<CorrectedSolarForecast> solarForecastCorrectorRef = new DynamicReference<>();
    private final DynamicReference<TimeZoneProvider> timeZoneProviderRef = new DynamicReference<>();
    private final DynamicReference<StorageService> storageServiceRef = new DynamicReference<>();
    private volatile HouseLoadProfile load = new HouseLoadProfile();
    private volatile boolean restored;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public BatteryAlgorithm(Map<String, Object> properties) {
        this(BatterySettings.fromProperties(properties));
    }

    BatteryAlgorithm(BatterySettings settings) {
        this.settings = settings;
    }

    /** Binds the price plane that tells the cheap hours from the dear ones. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPriceRegistry(EnergyPriceRegistry registry) {
        priceRegistryRef.set(registry);
        prices = () -> {
            try {
                return Optional.of(registry.effectiveConsumptionPrice().toEnergyUnit(Units.KILOWATT_HOUR).values());
            } catch (PriceCompositionException e) {
                return Optional.empty();
            }
        };
    }

    /** Unbinds the price plane. */
    protected void unsetPriceRegistry(EnergyPriceRegistry registry) {
        if (priceRegistryRef.unset(registry)) {
            prices = Optional::empty;
        }
    }

    /** Binds the corrected solar forecast, which tells how much the battery will fill by itself. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setCorrectedSolarForecast(CorrectedSolarForecast corrector) {
        solarForecastCorrectorRef.set(corrector);
        solar = corrector::corrected;
    }

    /** Unbinds the corrected solar forecast. */
    protected void unsetCorrectedSolarForecast(CorrectedSolarForecast corrector) {
        if (solarForecastCorrectorRef.unset(corrector)) {
            solar = Optional::empty;
        }
    }

    /** Binds the capacity tariff, whose limit on the import the battery helps to keep. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setImportAllowance(ImportAllowance allowance) {
        importAllowance = allowance;
    }

    protected void unsetImportAllowance(ImportAllowance allowance) {
        if (allowance.equals(importAllowance)) {
            importAllowance = null;
        }
    }

    /** Binds the overrides, one of which may discharge the battery more than the fuse needs. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setEnergyOverrides(EnergyOverrides service) {
        overrides = service;
    }

    protected void unsetEnergyOverrides(EnergyOverrides service) {
        if (service.equals(overrides)) {
            overrides = null;
        }
    }

    /** Binds the time zone the house load is learned in. */
    @Reference
    protected void setTimeZoneProvider(TimeZoneProvider provider) {
        timeZoneProviderRef.set(provider);
        zone = provider::getTimeZone;
    }

    /** Unbinds the time zone provider. */
    protected void unsetTimeZoneProvider(TimeZoneProvider provider) {
        if (timeZoneProviderRef.unset(provider)) {
            zone = ZoneId::systemDefault;
        }
    }

    /** Binds the storage that keeps the learned house load over a restart. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setStorageService(StorageService service) {
        storageServiceRef.set(service);
        Storage<Object> opened = service.getStorage(STORAGE_NAME, getClass().getClassLoader());
        // only the first storage hands its state over: after that the memory is the newer of the two, and a storage
        // that comes back (its bundle was restarted) is written from it
        if (!restored && opened.get(LOAD_KEY) instanceof HouseLoadProfile.State kept) {
            load = new HouseLoadProfile(kept);
        }
        restored = true;
        storage = opened;
    }

    /** Unbinds the storage. */
    protected void unsetStorageService(StorageService service) {
        if (storageServiceRef.unset(service)) {
            storage = null;
        }
    }

    /** Returns the house load learned so far. */
    HouseLoadProfile learnedLoad() {
        return load;
    }

    /** Takes the learned house load of a test, and its time zone. */
    void setLearning(HouseLoadProfile profile, ZoneId timeZone) {
        load = profile;
        zone = () -> timeZone;
    }

    /** Takes the series of a test in place of the planes. */
    void setSeriesSources(Supplier<Optional<SlotSeries>> priceSource, Supplier<Optional<ForecastSeries>> solarSource) {
        prices = priceSource;
        solar = solarSource;
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = BatterySettings.fromProperties(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        QuantityType<?> grid = context.gridPower();
        OptionalDouble gridWatts = grid == null ? OptionalDouble.empty() : EngineUnits.watts(grid);
        BatterySettings current = settings;
        Set<String> ids = context.providers().stream().map(ParticipantState::id).collect(Collectors.toSet());
        guard.retain(ids);
        plans.keySet().retainAll(ids);
        readingLostSince.keySet().retainAll(ids);
        notSteerable.retainAll(ids);
        if (gridWatts.isEmpty() || context.measurementsStale()) {
            return unusableReadings(context, current);
        }
        unusableSince.set(null);
        // a provider reading left out of the snapshot leaves the uncontrolled load wrong by what it stood for
        if (context.providers().stream().allMatch(ParticipantState::hasMeasurement)) {
            learn(context);
        }
        List<Decision> decisions = new ArrayList<>();
        for (ParticipantState state : context.providers()) {
            Optional<EnergyProvider> maybeProvider = state.provider();
            if (maybeProvider.isEmpty() || maybeProvider.get().role() != ProviderRole.BATTERY
                    || !maybeProvider.get().isControllable()) {
                continue;
            }
            EnergyProvider battery = maybeProvider.get();
            OptionalDouble minimum = limitWatts(battery.minPower());
            OptionalDouble maximum = limitWatts(battery.maxPower());
            if (minimum.isEmpty() || maximum.isEmpty()) {
                leaveAlone(state, battery, context.timestamp(), current);
                continue;
            }
            notSteerable.remove(battery.id());
            if (!state.hasMeasurement()) {
                withoutReading(state, battery, context, current).ifPresent(decisions::add);
                continue;
            }
            readingLostSince.remove(battery.id());
            Double reading = context.batteryReservePercent();
            OptionalDouble reserve = reading == null ? OptionalDouble.empty() : OptionalDouble.of(reading);
            double minWatts = minimum.getAsDouble();
            double maxWatts = maximum.getAsDouble();
            BatteryFillPlanner.Now price = pricePlan(current, context, state, minWatts, maxWatts);
            BatteryPlanner.Input input = new BatteryPlanner.Input(gridWatts.getAsDouble(), state.measuredWatts(),
                    minWatts, maxWatts, state.stateOfCharge(), battery.hasStateOfCharge(), reserve, price,
                    context.limits().totalBudgetWatts(), capacityAllowance(context));
            BatteryPlanner planner = new BatteryPlanner(current);
            BatteryPlanner.Plan plan = planner.plan(input);
            double fuse = planner.fuseWatts(input);
            OptionalDouble forced = forcedWatts(battery.id());
            // said only when it changes, what the fuse needs would be replaced by an override a cycle later
            boolean claimed = fuse <= 0 && forced.orElse(Double.POSITIVE_INFINITY) > fuse + EngineUnits.EPSILON;
            if (claimed && forced.isPresent() && plan.watts() < fuse) {
                // the rest of the plan is not what the override asked for
                plan = planner.planForBudget(input);
            }
            observeReported(state, context.timestamp(), current);
            double running = setpointInForce(state, battery);
            boolean needed = fuseNeeds(battery.id(), running, fuse, forced.isPresent());
            Optional<BatteryWriteGuard.Admitted> admitted = needed
                    ? guard.admitForFuse(battery.id(), plan, running, state.commandPending(), context.timestamp(),
                            current)
                    : guard.admit(battery.id(), plan, context.timestamp(), current);
            if (admitted.isEmpty() && !claimed) {
                continue;
            }
            ControlAction action = admitted.isPresent() ? ControlAction.watts(plan.watts()) : ControlAction.hold();
            DecisionKind kind = needed || claimed ? DecisionKind.ELECTRICAL_LIMIT
                    : kindOf(admitted.get(), running, fuse);
            decisions.add(detailOf(plan, input)
                    .applyTo(new Decision(battery.id(), action, ID, battery.priority(), kind, plan.reason())));
        }
        return decisions;
    }

    /**
     * Tells whether the budget of the site needs the plan now, whatever the reason of the plan is: the setpoint in
     * force is above what the budget accepts. A charge that an override asked for is left to the engine, which trims it
     * in every cycle.
     */
    private boolean fuseNeeds(String id, double running, double fuse, boolean overridden) {
        Double sent = guard.lastWatts(id);
        return running > fuse + EngineUnits.EPSILON
                && (fuse <= 0 || !overridden && sent != null && sent > fuse + EngineUnits.EPSILON);
    }

    /** Returns the setpoint an override asks for, empty when none holds the battery. */
    private OptionalDouble forcedWatts(String id) {
        EnergyOverrides service = overrides;
        if (service == null) {
            return OptionalDouble.empty();
        }
        return service.overrides().stream().filter(info -> id.equals(info.participantId()))
                .map(info -> info.action() instanceof ControlAction.SetPower power ? EngineUnits.watts(power.power())
                        : OptionalDouble.empty())
                .filter(OptionalDouble::isPresent).mapToDouble(OptionalDouble::getAsDouble).min();
    }

    /**
     * Leaves a battery alone whose limits are not powers. Its setpoint is written in watts, and a setpoint in watts
     * cannot be kept inside limits in another unit.
     */
    private void leaveAlone(ParticipantState state, EnergyProvider battery, Instant now, BatterySettings current) {
        String note = "its limits " + battery.minPower() + " and " + battery.maxPower()
                + " are not powers, so a setpoint in watts cannot be kept inside them and the battery is not steered";
        plans.put(state.id(),
                new Snapshot(now, state.stateOfCharge(), current.capacityKwh(), null, null, note, List.of()));
        if (notSteerable.add(battery.id())) {
            logger.warn("Battery '{}' is left alone: {}", battery.id(), note);
        }
    }

    private OptionalDouble capacityAllowance(EnergyContext context) {
        ImportAllowance allowance = importAllowance;
        return allowance == null ? OptionalDouble.empty() : allowance.allowedImportWatts(context);
    }

    /** Names the reason of a plan and the figures behind it. */
    static ReasonDetail detailOf(BatteryPlanner.Plan plan, BatteryPlanner.Input input) {
        BatteryFillPlanner.Now price = input.price();
        Map<String, Object> params = new LinkedHashMap<>();
        String code;
        if (plan.shaving()) {
            code = ReasonCodes.BATTERY_PEAK_SHAVE;
            putFinite(params, "importW", -input.gridWatts() - input.batteryWatts());
            putFinite(params, "limitW", plan.limitWatts());
        } else if (price.chargeWatts() > 0) {
            code = ReasonCodes.BATTERY_GRID_CHARGE;
            putFinite(params, "chargeW", price.chargeWatts());
            putFinite(params, "priceNow", price.priceNow());
            putFinite(params, "priceCovered", price.coveredPrice());
            putFinite(params, "limitW", plan.limitWatts());
        } else if (Double.isFinite(price.dischargeLimitWatts())) {
            code = ReasonCodes.BATTERY_HOLD;
            putFinite(params, "dischargeLimitW", price.dischargeLimitWatts());
            putFinite(params, "priceNow", price.priceNow());
            putFinite(params, "priceCovered", price.coveredPrice());
        } else {
            code = ReasonCodes.BATTERY_SELF_CONSUMPTION;
        }
        putFinite(params, "setpointW", plan.watts());
        putFinite(params, "gridW", input.gridWatts());
        putFinite(params, "batteryW", input.batteryWatts());
        Double soc = input.soc();
        if (soc != null) {
            putFinite(params, "soc", soc);
        }
        if (plan.protective() && !plan.shaving() && !plan.chargeCapped()) {
            params.put("limitedBySoc", Boolean.TRUE);
        }
        return new ReasonDetail(code, params);
    }

    private static void putFinite(Map<String, Object> params, String name, double value) {
        if (Double.isFinite(value)) {
            params.put(name, ReasonCodes.round(value));
        }
    }

    /**
     * Returns the rung a plan is sent on. A repetition is on the lowest: its Item may show what an override put there,
     * and a protection that was overruled once would otherwise break the override again after every interval. A capped
     * charge keeps the budget only where it lowers the charge in force. Elsewhere the cap bounds a charge the price
     * plan wants, which must not outrank an override that asks for less. What only the capacity tariff asks for costs
     * money and trips no fuse, so it is on the rung of the level gates, where an override outranks it. A plan for the
     * budget asks for nothing more where the setpoint in force already does enough.
     *
     * @param admitted the plan
     * @param running the setpoint in force in watts, positive charging
     * @param fuse the highest setpoint the budget of the site accepts
     */
    private static DecisionKind kindOf(BatteryWriteGuard.Admitted admitted, double running, double fuse) {
        if (admitted.repeated()) {
            return DecisionKind.OPTIMIZATION;
        }
        BatteryPlanner.Plan plan = admitted.plan();
        if (plan.chargeCapped() && plan.watts() > running + EngineUnits.EPSILON) {
            return DecisionKind.OPTIMIZATION;
        }
        if (plan.shaving() || plan.chargeCapped()) {
            if (running > fuse + EngineUnits.EPSILON) {
                return DecisionKind.ELECTRICAL_LIMIT;
            }
            return plan.forFee() ? DecisionKind.LEVEL_GATE : DecisionKind.OPTIMIZATION;
        }
        return plan.protective() ? DecisionKind.DEVICE_PROTECTION : DecisionKind.OPTIMIZATION;
    }

    /**
     * Returns the setpoint a battery follows, whoever sent it: the command on its way, else what its Item reports, else
     * the last one sent from here, else what the battery does now.
     */
    private double setpointInForce(ParticipantState state, EnergyProvider battery) {
        if (state.pendingCommand() instanceof ControlAction.SetPower pending) {
            OptionalDouble watts = EngineUnits.watts(pending.power());
            if (watts.isPresent()) {
                return watts.getAsDouble();
            }
        }
        String reported = state.reportedState();
        OptionalDouble watts = reported == null ? OptionalDouble.empty() : EngineUnits.parse(reported, Units.WATT);
        if (watts.isPresent()) {
            return battery.normalize(watts.getAsDouble());
        }
        Double sent = guard.lastWatts(battery.id());
        return sent == null ? state.measuredWatts() : sent;
    }

    /**
     * Holds the batteries where they are while the readings are unusable, and sends them back to neutral once they
     * have been unusable for the configured time. Nothing is known about the site then, so the setpoint of a moment
     * ago is as likely to be harmful as helpful.
     */
    private List<Decision> unusableReadings(EnergyContext context, BatterySettings current) {
        Instant now = context.timestamp();
        Instant since = unusableSince.updateAndGet(previous -> previous == null ? now : previous);
        if (since == null || Duration.between(since, now).compareTo(current.neutralTimeout()) < 0) {
            return List.of();
        }
        String reason = "no usable readings for " + Durations.describe(Duration.between(since, now))
                + ", back to neutral";
        List<Decision> decisions = new ArrayList<>();
        context.providers().forEach(state -> observeReported(state, now, current));
        for (Decision decision : neutralDecisions(context, reason)) {
            if (!guard.isNeutral(decision.participantId())) {
                decisions.add(ranked(decision));
                guard.sentNeutral(decision.participantId(), now);
            }
        }
        return decisions;
    }

    /**
     * Holds a battery without a usable reading of its own where it is, and sends it back to neutral once that has
     * lasted the configured time. Its setpoint follows its own reading, so none can be worked out without one.
     */
    private Optional<Decision> withoutReading(ParticipantState state, EnergyProvider battery, EnergyContext context,
            BatterySettings current) {
        Instant now = context.timestamp();
        Instant since = Objects.requireNonNullElse(readingLostSince.computeIfAbsent(battery.id(), id -> now), now);
        Duration lasted = Duration.between(since, now);
        observeReported(state, now, current);
        if (lasted.compareTo(current.neutralTimeout()) < 0 || guard.isNeutral(battery.id())) {
            return Optional.empty();
        }
        Optional<Decision> neutral = neutralDecision(state, battery, "its reading " + battery.itemName()
                + " has been left out for " + Durations.describe(lasted) + ", back to neutral");
        neutral = neutral.map(this::ranked);
        neutral.ifPresent(decision -> guard.sentNeutral(battery.id(), now));
        return neutral;
    }

    /** Puts a neutral that is only sent again on the lowest rung, like a plan that is, see {@link #kindOf}. */
    private Decision ranked(Decision neutral) {
        return guard.wasSentNeutral(neutral.participantId()) ? neutral.withKind(DecisionKind.OPTIMIZATION) : neutral;
    }

    /**
     * Returns the decisions that send every steered battery that is not already at zero back to neutral, which is what
     * the engine asks for when it stops.
     *
     * @param context a snapshot of the participants
     * @return one decision per battery that is not at neutral
     */
    @Override
    public List<Decision> neutralDecisions(EnergyContext context) {
        return neutralDecisions(context, "the energy manager stopped, back to neutral");
    }

    /** Remembers the neutral, so that the setpoint of before is sent again once the guard lets a change through. */
    @Override
    public void neutralSent(String participantId, Instant at) {
        guard.sentNeutral(participantId, at);
    }

    /**
     * Shows the guard what the steered Item of a battery reports, so that a setpoint that never reached the Item is
     * not kept as sent. A command that is still on its way to the device says nothing yet.
     */
    private void observeReported(ParticipantState state, Instant now, BatterySettings current) {
        EnergyProvider battery = state.provider().orElse(null);
        String reported = state.reportedState();
        if (battery == null) {
            return;
        }
        OptionalDouble watts = reported == null || state.commandPending() ? OptionalDouble.empty()
                : EngineUnits.parse(reported, Units.WATT);
        guard.observe(battery.id(),
                watts.isPresent() ? OptionalDouble.of(battery.normalize(watts.getAsDouble())) : watts, now, current);
    }

    private List<Decision> neutralDecisions(EnergyContext context, String reason) {
        List<Decision> decisions = new ArrayList<>();
        for (ParticipantState state : context.providers()) {
            Optional<EnergyProvider> provider = state.provider();
            if (provider.isEmpty() || provider.get().role() != ProviderRole.BATTERY
                    || !provider.get().isControllable()) {
                continue;
            }
            neutralDecision(state, provider.get(), reason).ifPresent(decisions::add);
        }
        return decisions;
    }

    /** Returns the decision that sends one battery back to neutral, empty when it already reports zero. */
    private static Optional<Decision> neutralDecision(ParticipantState state, EnergyProvider battery, String reason) {
        ControlAction neutral = ControlAction.watts(0);
        String reported = state.reportedState();
        if (reported != null && EngineUnits.reportsExactly(neutral, reported)) {
            return Optional.empty();
        }
        return Optional
                .of(new Decision(battery.id(), neutral, ID, battery.priority(), DecisionKind.DEVICE_PROTECTION, reason)
                        .withReasonCode(ReasonCodes.BATTERY_NEUTRAL, Map.of()));
    }

    /** Learns the house load from what this cycle measured. */
    private void learn(EnergyContext context) {
        boolean changed = load.observe(context.timestamp(), houseLoadWatts(context), zone.get());
        Storage<Object> kept = storage;
        if (changed && kept != null) {
            kept.put(LOAD_KEY, load.state());
        }
    }

    /**
     * Returns the load the battery has to cover: the draw the engine does not steer, together with the metered
     * consumers it leaves alone, which draw the same whatever the battery plans.
     */
    static double houseLoadWatts(EnergyContext context) {
        double watts = context.uncontrolledLoadWatts();
        for (ParticipantState state : context.consumers()) {
            if (EngineProhibitions.isHandsOff(state) && state.hasMeasurement()) {
                watts += Math.max(0, state.measuredWatts());
            }
        }
        return watts;
    }

    /**
     * Plans the battery against the prices, if the site wants it. Without a state of charge, a capacity, prices or
     * a day of learned house load, the battery is left on self-consumption.
     */
    private BatteryFillPlanner.Now pricePlan(BatterySettings current, EnergyContext context, ParticipantState state,
            double minWatts, double maxWatts) {
        Double soc = state.stateOfCharge();
        Double capacity = current.capacityKwh();
        Instant now = context.timestamp();
        if (!current.priceAware()) {
            return unplanned(state, now, soc, capacity, "planning against prices is switched off");
        }
        if (soc == null) {
            return unplanned(state, now, null, capacity, "the battery reports no state of charge");
        }
        if (capacity == null) {
            return unplanned(state, now, soc, null, "no battery capacity is configured");
        }
        Optional<SlotSeries> series = prices.get();
        HouseLoadProfile profile = load;
        if (series.isEmpty()) {
            return unplanned(state, now, soc, capacity, "there are no prices to plan against");
        }
        if (!profile.isReady()) {
            return unplanned(state, now, soc, capacity, "the house load is still being learned");
        }
        ZoneId timeZone = zone.get();
        Optional<ForecastSeries> forecast = solar.get();
        ToDoubleBiFunction<Instant, Instant> solarKwh = forecast.isEmpty() ? (from, to) -> 0
                : (from, to) -> ForecastEnergy.kilowattHours(forecast.get(), from, to);
        Double reading = context.batteryReservePercent();
        double reserve = current
                .effectiveReserve(reading == null ? OptionalDouble.empty() : OptionalDouble.of(reading));
        BatteryFillPlanner.Battery battery = new BatteryFillPlanner.Battery(capacity, soc, reserve, current.maxSoc(),
                current.efficiencyPercent(), Math.max(0, maxWatts), Math.max(0, -minWatts), current.minSpread(),
                current.gridCharge());
        BatteryFillPlanner planner = new BatteryFillPlanner(now, series.get(), current.horizon(), solarKwh,
                (from, to) -> profile.kilowattHours(from, to, timeZone), battery);
        BatteryFillPlanner.Now planned = planner.plan();
        List<BatteryFillPlanner.PlannedSlot> slots = planner.slots();
        plans.put(state.id(), new Snapshot(now, soc, capacity, reserve, current.maxSoc(),
                slots.isEmpty() ? "there are too few prices ahead to plan against" : null, slots));
        return planned;
    }

    private BatteryFillPlanner.Now unplanned(ParticipantState state, Instant now, @Nullable Double soc,
            @Nullable Double capacity, String note) {
        plans.put(state.id(), new Snapshot(now, soc, capacity, null, null, note, List.of()));
        return BatteryFillPlanner.Now.selfConsumption("");
    }

    @Override
    public void contribute(Instant now, Instant until, EnergyPlanDTO plan) {
        plans.forEach((id, snapshot) -> plan.batteries.add(snapshot.toDto(id, now, until)));
    }

    /**
     * The plan of one battery as the last cycle made it.
     *
     * @param note why there is no price plan, {@code null} when there is one
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Snapshot(Instant plannedAt, @Nullable Double soc, @Nullable Double capacityKwh, @Nullable Double reserveSoc,
            @Nullable Double maxSoc, @Nullable String note, List<BatteryFillPlanner.PlannedSlot> slots) {

        EnergyPlanDTO.BatteryPlan toDto(String id, Instant now, Instant until) {
            EnergyPlanDTO.BatteryPlan dto = new EnergyPlanDTO.BatteryPlan();
            dto.participantId = id;
            dto.plannedAt = plannedAt.toString();
            dto.soc = rounded(soc);
            dto.capacityKWh = rounded(capacityKwh);
            dto.reserveSoc = rounded(reserveSoc);
            dto.maxSoc = rounded(maxSoc);
            dto.note = note;
            EnergyPlanDTO.BatteryWindow window = null;
            double energy = 0;
            double paid = 0;
            double covering = 0;
            double covered = 0;
            for (BatteryFillPlanner.PlannedSlot slot : slots) {
                if (!slot.end().isAfter(now) || !slot.start().isBefore(until)) {
                    continue;
                }
                if (window == null || !window.mode.equals(slot.mode().name())) {
                    close(window, energy, paid, covering, covered);
                    window = new EnergyPlanDTO.BatteryWindow();
                    window.mode = slot.mode().name();
                    window.start = slot.start().toString();
                    dto.windows.add(window);
                    energy = 0;
                    paid = 0;
                    covering = 0;
                    covered = 0;
                }
                window.end = slot.end().toString();
                window.targetSoc = Double.isFinite(slot.socAfter()) ? ReasonCodes.round(slot.socAfter()) : null;
                energy += slot.energyKwh();
                paid += slot.energyKwh() * slot.price();
                if (Double.isFinite(slot.coveredPrice())) {
                    covering += slot.energyKwh();
                    covered += slot.energyKwh() * slot.coveredPrice();
                }
                Instant coverFrom = slot.coveredFrom();
                Instant coverUntil = slot.coveredUntil();
                if (coverFrom != null && coverUntil != null
                        && !BatteryFillPlanner.Mode.SELF_CONSUMPTION.equals(slot.mode())) {
                    if (window.coveredFrom == null || coverFrom.isBefore(Instant.parse(window.coveredFrom))) {
                        window.coveredFrom = coverFrom.toString();
                    }
                    if (window.coveredUntil == null || coverUntil.isAfter(Instant.parse(window.coveredUntil))) {
                        window.coveredUntil = coverUntil.toString();
                    }
                }
            }
            close(window, energy, paid, covering, covered);
            return dto;
        }

        private static void close(EnergyPlanDTO.@Nullable BatteryWindow window, double energy, double paid,
                double covering, double covered) {
            if (window == null || BatteryFillPlanner.Mode.SELF_CONSUMPTION.name().equals(window.mode)) {
                return;
            }
            window.energyKWh = PlanContributor.round(energy);
            window.pricePaid = energy > 0 ? PlanContributor.round(paid / energy) : null;
            window.priceCovered = covering > 0 ? PlanContributor.round(covered / covering) : null;
        }

        private static @Nullable Double rounded(@Nullable Double value) {
            return value == null ? null : ReasonCodes.round(value);
        }
    }

    /** Returns a declared limit in watts, empty when it is not a power. */
    private static OptionalDouble limitWatts(@Nullable QuantityType<?> limit) {
        OptionalDouble watts = limit == null ? OptionalDouble.empty() : EngineUnits.watts(limit);
        return watts.isPresent() && Double.isFinite(watts.getAsDouble()) ? watts : OptionalDouble.empty();
    }
}
