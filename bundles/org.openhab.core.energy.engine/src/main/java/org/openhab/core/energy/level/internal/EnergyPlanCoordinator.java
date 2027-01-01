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
package org.openhab.core.energy.level.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.engine.internal.EnergyConfigStatus;
import org.openhab.core.energy.engine.internal.EnergyEngine;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.ForecastEnergy;
import org.openhab.core.energy.engine.support.ObjectiveRanking;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
import org.openhab.core.energy.level.PlannedLevelPublisher;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.internal.ObjectivePlane;
import org.openhab.core.energy.objective.internal.ObjectiveResolution;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one place the data planes become a level plan.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { EnergyPlanCoordinator.class,
        ObjectiveRanking.class }, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class EnergyPlanCoordinator implements ObjectiveRanking {

    /** The {@code refreshInterval} configuration key, in seconds. */
    public static final String CONFIG_REFRESH_INTERVAL = "refreshInterval";

    /** The {@code surplusForecast} configuration key. */
    public static final String CONFIG_SURPLUS_FORECAST = "surplusForecast";

    /**
     * Every configuration key this component reads, which the configuration description is held to.
     */
    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_REFRESH_INTERVAL, CONFIG_SURPLUS_FORECAST);

    /** How often the plan is re-derived when the site sets no {@code refreshInterval}. */
    public static final Duration DEFAULT_REFRESH_INTERVAL = Duration.ofMinutes(15);

    private final Logger logger = LoggerFactory.getLogger(EnergyPlanCoordinator.class);

    private final EnergyPriceRegistry priceRegistry;
    private final ForecastRegistry forecastRegistry;
    private final ObjectivePlane objectivePlane;
    private final PlannedLevelPublisher levelPlane;
    private final ScheduledExecutorService scheduler;
    private final @Nullable EnergyConfigStatus configStatus;

    private volatile @Nullable Duration refreshInterval;
    private volatile @Nullable Boolean surplusForecast;
    private volatile Set<PlanDerivationCondition> conditions = Set.of();
    private volatile @Nullable SlotSeries ranking;
    private volatile @Nullable ScheduledFuture<?> refreshHandle;
    private volatile @Nullable ScheduledFuture<?> retryHandle;
    private volatile Duration retryDelay = Duration.ofSeconds(30);
    private volatile @Nullable SolarForecastCorrector solarCorrector;

    /** Creates the coordinator as OSGi activates it. */
    @Activate
    public EnergyPlanCoordinator(@Reference EnergyPriceRegistry priceRegistry,
            @Reference ForecastRegistry forecastRegistry, @Reference ObjectivePlane objectivePlane,
            @Reference PlannedLevelPublisher levelPlane, @Reference EnergyConfigStatus configStatus,
            Map<String, Object> properties) {
        this(priceRegistry, forecastRegistry, objectivePlane, levelPlane, configStatus,
                ThreadPoolManager.getScheduledPool(EnergyEngine.THREAD_POOL_NAME), properties);
    }

    /** Creates the coordinator with an explicit scheduler, which is what a test drives it with. */
    EnergyPlanCoordinator(EnergyPriceRegistry priceRegistry, ForecastRegistry forecastRegistry,
            ObjectivePlane objectivePlane, PlannedLevelPublisher levelPlane, @Nullable EnergyConfigStatus configStatus,
            ScheduledExecutorService scheduler, Map<String, Object> properties) {
        this.priceRegistry = priceRegistry;
        this.forecastRegistry = forecastRegistry;
        this.objectivePlane = objectivePlane;
        this.levelPlane = levelPlane;
        this.configStatus = configStatus;
        this.scheduler = scheduler;
        applyConfiguration(properties);
    }

    /**
     * Re-reads the configuration and re-derives the plan.
     */
    @Modified
    public void modified(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    /** Stops the periodic refresh when OSGi deactivates the component. */
    @Deactivate
    public void deactivate() {
        refreshInterval = null;
        cancelRefresh();
        logger.debug("Energy plan coordinator deactivated");
    }

    /** Binds the solar forecast correction the surplus forecast is built on. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setSolarForecastCorrector(SolarForecastCorrector corrector) {
        solarCorrector = corrector;
    }

    /** Unbinds the solar forecast correction; the surplus forecast then takes the solar forecast as it comes. */
    public void unsetSolarForecastCorrector(SolarForecastCorrector corrector) {
        if (corrector.equals(solarCorrector)) {
            solarCorrector = null;
        }
    }

    /** Returns how often the plan is re-derived, {@code null} when only a configuration change re-derives it. */
    @Nullable
    public Duration getRefreshInterval() {
        return refreshInterval;
    }

    /** Returns what the last derivation had to say. */
    public Set<PlanDerivationCondition> getConditions() {
        return conditions;
    }

    /** Derives the level plan from whatever the data planes currently offer and installs it. */
    public Optional<PlannedLevelSchedule> derive() {
        Set<PlanDerivationCondition> found = EnumSet.noneOf(PlanDerivationCondition.class);
        if (refreshInterval == null) {
            found.add(PlanDerivationCondition.REFRESH_INTERVAL_UNCONFIGURED);
        }
        try {
            Optional<PlannedLevelSchedule> derived = deriveWith(found);
            conditions = Set.copyOf(found);
            report();
            if (derived.isEmpty()) {
                scheduleRetry();
            }
            return derived;
        } catch (RuntimeException e) {
            // a contributed objective or source is arbitrary code; it must not be able to stop the
            // refresh
            logger.warn("Deriving the energy level plan failed and the previous plan stands", e);
            conditions = Set.copyOf(found);
            report();
            return Optional.empty();
        }
    }

    /**
     * Returns the ranking the objective in force produced at the last derivation that had data to
     * rank, which is what a load is placed against.
     */
    @Override
    public Optional<SlotSeries> ranking() {
        return Optional.ofNullable(ranking);
    }

    private Optional<PlannedLevelSchedule> deriveWith(Set<PlanDerivationCondition> found) {
        Optional<EnergyPriceSeries> consumption = effectiveConsumptionPrice(found);
        if (consumption.isEmpty()) {
            found.add(PlanDerivationCondition.NO_SERIES_TO_DERIVE_FROM);
            return Optional.empty();
        }

        ObjectiveInputs inputs = ObjectiveInputs.fromPrices(consumption.get(),
                priceRegistry.feedInPrice().orElse(null));
        Optional<SlotSeries> surplus = resolveSurplusForecast(found);
        if (surplus.isPresent()) {
            inputs = inputs.withSurplusForecast(surplus.get());
        }
        inputs = objectivePlane.withResolvedCarbon(inputs);

        ObjectiveResolution resolution = objectivePlane.resolve(inputs);
        resolution.ranking().ifPresent(ranked -> ranking = ranked);
        if (!resolution.isAsRequested()) {
            found.add(PlanDerivationCondition.OBJECTIVE_DEGRADED);
        }

        Optional<SlotSeries> series = objectivePlane.levelDerivationInput(inputs, resolution);
        if (series.isEmpty()) {
            found.add(PlanDerivationCondition.NO_SERIES_TO_DERIVE_FROM);
            return Optional.empty();
        }

        if (EnergyLevelPlane.isFlat(series.get())) {
            found.add(PlanDerivationCondition.SERIES_FLAT);
        }
        boolean fixedTariff = series.equals(inputs.consumptionPriceSeries()) && priceRegistry.isConsumptionPriceFixed();
        PlannedLevelSchedule schedule = fixedTariff ? defaultLevels(series.get()) : levelPlane.derivePlan(series.get());
        logger.debug("Derived a level plan of {} slots from the {} objective", schedule.size(),
                resolution.effectiveId().orElse("unresolved"));
        return Optional.of(schedule);
    }

    // a contract's day and night price says when to run a load, not that some hours are to be kept free of it
    private PlannedLevelSchedule defaultLevels(SlotSeries series) {
        PlannedLevelSchedule schedule = LevelSchedules.build(series,
                Collections.nCopies(series.size(), EnergyLevelPlane.LEVEL_OUTSIDE_PLAN));
        levelPlane.setPlan(schedule);
        return schedule;
    }

    private Optional<EnergyPriceSeries> effectiveConsumptionPrice(Set<PlanDerivationCondition> found) {
        try {
            return Optional.of(priceRegistry.effectiveConsumptionPrice());
        } catch (PriceCompositionException e) {
            // the price plane reports which of its own conditions caused this; here it is only the
            // plan that suffered
            found.add(PlanDerivationCondition.PRICE_COMPOSITION_FAILED);
            logger.debug("No effective consumption price, so no level plan was derived: {}", e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Assembles the forecast surplus the self-consumption and carbon objectives ask for. Unset, the
     * forecast is used where the house's own demand can be netted out of the production figure and
     * withheld where it cannot, because a production forecast presented as surplus schedules a load
     * into hours the house uses first. {@code false} never uses it, {@code true} always does.
     */
    private Optional<SlotSeries> resolveSurplusForecast(Set<PlanDerivationCondition> found) {
        Boolean declared = surplusForecast;
        if (Boolean.FALSE.equals(declared)) {
            return Optional.empty();
        }
        Set<PlanDerivationCondition> assembling = EnumSet.noneOf(PlanDerivationCondition.class);
        Optional<SlotSeries> assembled = surplusForecast(assembling);
        if (assembled.isEmpty()) {
            found.addAll(assembling);
            return Optional.empty();
        }
        if (!Boolean.TRUE.equals(declared)
                && assembling.contains(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY)) {
            found.add(PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD);
            return Optional.empty();
        }
        found.addAll(assembling);
        return assembled;
    }

    /**
     * Assembles the surplus forecast from the solar and demand forecasts, without asking whether to use it. A solar
     * forecast that carries no energy counts as none.
     */
    public Optional<SlotSeries> surplusForecast(Set<PlanDerivationCondition> found) {
        Optional<ForecastSeries> solar = forecastRegistry.getSeries(ForecastRole.SOLAR_PRODUCTION);
        if (solar.isEmpty()) {
            return Optional.empty();
        }
        if (!ForecastEnergy.carriesEnergy(solar.get())) {
            found.add(PlanDerivationCondition.SOLAR_FORECAST_CARRIES_NO_ENERGY);
            return Optional.empty();
        }
        SolarForecastCorrector corrector = solarCorrector;
        ForecastSeries production = corrector == null ? solar.get() : corrector.correct(solar.get());
        Optional<ForecastSeries> demand = forecastRegistry.getSeries(ForecastRole.HEATING_DEMAND);
        if (demand.isEmpty()) {
            found.add(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY);
            return Optional.of(wattsOf(production));
        }
        if (!sameGeometry(production.values(), demand.get().values())) {
            found.add(PlanDerivationCondition.SURPLUS_FORECAST_UNALIGNED);
            found.add(PlanDerivationCondition.SURPLUS_FORECAST_IS_PRODUCTION_ONLY);
            return Optional.of(wattsOf(production));
        }
        SlotSeries producedWatts = wattsOf(production);
        SlotSeries demandWatts = wattsOf(demand.get());
        List<Slot> netted = new ArrayList<>(producedWatts.size());
        for (int index = 0; index < producedWatts.size(); index++) {
            Slot slot = producedWatts.slotAt(index);
            double surplus = Math.max(0, slot.value() - demandWatts.slotAt(index).value());
            netted.add(new Slot(slot.start(), slot.end(), surplus));
        }
        return Optional.of(new SlotSeries(netted, producedWatts.sense()));
    }

    /** Converts a forecast to average watts per slot, whatever unit it arrived in. */
    private static SlotSeries wattsOf(ForecastSeries series) {
        SlotSeries values = series.values();
        List<Slot> watts = new ArrayList<>(values.size());
        for (int index = 0; index < values.size(); index++) {
            Slot slot = values.slotAt(index);
            double hours = Duration.between(slot.start(), slot.end()).toMillis() / 3_600_000d;
            double kilowattHours = series.energyKilowattHoursAt(index);
            watts.add(new Slot(slot.start(), slot.end(), hours == 0 ? 0 : kilowattHours * 1000 / hours));
        }
        return new SlotSeries(watts, values.sense());
    }

    private static boolean sameGeometry(SlotSeries first, SlotSeries second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            Slot left = first.slotAt(index);
            Slot right = second.slotAt(index);
            if (!left.start().equals(right.start()) || !left.end().equals(right.end())) {
                return false;
            }
        }
        return true;
    }

    private void report() {
        EnergyConfigStatus status = configStatus;
        if (status == null) {
            return;
        }
        Map<String, String> reported = new LinkedHashMap<>();
        Map<String, String> notes = new LinkedHashMap<>();
        for (PlanDerivationCondition condition : conditions) {
            boolean note = condition == PlanDerivationCondition.SURPLUS_FORECAST_WITHHELD
                    || condition == PlanDerivationCondition.SERIES_FLAT;
            (note ? notes : reported).put(condition.name(), describe(condition));
        }
        status.planConditions(reported);
        status.planNotes(notes);
    }

    /**
     * Says in a sentence what a condition means for the site, which is the half of a status message
     * a person can act on.
     */
    private static String describe(PlanDerivationCondition condition) {
        return switch (condition) {
            case NO_SERIES_TO_DERIVE_FROM ->
                "no data plane could supply a series to cut the level bands out of, so the previous plan - possibly "
                        + "none at all - still stands";
            case PRICE_COMPOSITION_FAILED ->
                "the price components installed here do not compose into an effective consumption price; the price "
                        + "plane's own condition says which of them disagree";
            case OBJECTIVE_DEGRADED ->
                "the plan was derived, but not against the objective this site selected; the objective plane reports "
                        + "why it could not be used";
            case SURPLUS_FORECAST_IS_PRODUCTION_ONLY ->
                "no demand forecast is installed, so the surplus series handed to the objectives is solar production "
                        + "alone - an upper bound rather than a surplus";
            case SURPLUS_FORECAST_UNALIGNED ->
                "the production and demand forecasts do not share slot boundaries, so they were not netted; nothing "
                        + "is resampled here";
            case SURPLUS_FORECAST_WITHHELD ->
                "a solar forecast is installed but nothing predicts this house's own demand, so no surplus series was "
                        + "used at all rather than one that is really the roof figure; set the surplus forecast on "
                        + "explicitly to use it anyway";
            case SOLAR_FORECAST_CARRIES_NO_ENERGY ->
                "the solar forecast is an irradiance, which does not say how much energy the roof gives, so it is not "
                        + "used as a production forecast; publish the forecast as a power or an energy";
            case SERIES_FLAT ->
                "the series the level bands are cut out of has the same value in every slot, so no slot is better "
                        + "than another and every slot is normal";
            case REFRESH_INTERVAL_UNCONFIGURED ->
                "the plan refresh interval is set to 0 or to something that is not a number, so new prices published "
                        + "by an already-installed source are not picked up until the configuration changes - remove "
                        + "the setting for a refresh every 15 minutes, or set a number of seconds";
        };
    }

    private void applyConfiguration(Map<String, Object> properties) {
        refreshInterval = readInterval(properties.get(CONFIG_REFRESH_INTERVAL));
        Object declared = properties.get(CONFIG_SURPLUS_FORECAST);
        surplusForecast = declared == null || String.valueOf(declared).isBlank() ? null
                : Boolean.valueOf(Boolean.parseBoolean(String.valueOf(declared)));
        scheduleRefresh();
        derive();
    }

    private @Nullable Duration readInterval(@Nullable Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return DEFAULT_REFRESH_INTERVAL;
        }
        try {
            long seconds = Long.parseLong(String.valueOf(value).trim());
            return seconds > 0 ? Duration.ofSeconds(seconds) : null;
        } catch (NumberFormatException e) {
            logger.warn("'{}' is not a whole number of seconds, so the plan is re-derived on configuration change only",
                    value);
            return null;
        }
    }

    private void scheduleRefresh() {
        cancelRefresh();
        Duration interval = refreshInterval;
        if (interval == null) {
            return;
        }
        long millis = interval.toMillis();
        refreshHandle = scheduler.scheduleWithFixedDelay(this::derive, millis, millis, TimeUnit.MILLISECONDS);
        logger.debug("The energy level plan is re-derived every {}", Durations.describe(interval));
    }

    /** Sets how soon a derivation that found nothing to derive from is tried again; a test shortens it. */
    public synchronized void setRetryDelay(Duration delay) {
        retryDelay = delay;
        ScheduledFuture<?> pending = retryHandle;
        if (pending != null) {
            pending.cancel(false);
            retryHandle = null;
        }
    }

    // after a restart the price sources fetch in the background, so the first derivation usually finds nothing and
    // the plan would stay empty until the next refresh
    private synchronized void scheduleRetry() {
        Duration interval = refreshInterval;
        Duration delay = retryDelay;
        ScheduledFuture<?> pending = retryHandle;
        if (interval == null || delay.compareTo(interval) >= 0 || (pending != null && !pending.isDone())) {
            return;
        }
        retryHandle = scheduler.schedule(this::retry, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void retry() {
        synchronized (this) {
            // this very task would otherwise count as the pending retry and no other one would follow it
            retryHandle = null;
        }
        derive();
    }

    private synchronized void cancelRefresh() {
        ScheduledFuture<?> handle = refreshHandle;
        if (handle != null) {
            handle.cancel(false);
            refreshHandle = null;
        }
        ScheduledFuture<?> retry = retryHandle;
        if (retry != null) {
            retry.cancel(false);
            retryHandle = null;
        }
    }
}
