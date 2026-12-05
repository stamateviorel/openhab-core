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
package org.openhab.core.energy.forecast.store.internal;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.forecast.DerivedDemand;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.ForecastTimeSeries;
import org.openhab.core.energy.forecast.HeatingDemandDerivation;
import org.openhab.core.energy.forecast.HeatingDemandParameters;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.types.TimeSeries;
import org.osgi.framework.Constants;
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
 * The derived heating demand as a {@link ForecastSeriesSource}, optionally published as a time series onto the Item
 * named in {@code demandItem}. The derivation is {@link HeatingDemandDerivation}; the series is published with
 * {@link TimeSeries.Policy#ADD} so that stored baseline entries are not deleted.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = ForecastSeriesSource.class, configurationPid = DerivedHeatingDemandSource.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=" + DerivedHeatingDemandSource.CONFIGURATION_PID)
@ConfigurableService(category = "energy", label = "Energy Heating Demand", description_uri = DerivedHeatingDemandSource.CONFIG_URI)
public class DerivedHeatingDemandSource implements ForecastSeriesSource {

    public static final String CONFIGURATION_PID = "org.openhab.core.energy.demand";

    public static final String CONFIG_URI = "system:energy-demand";

    public static final String CONFIG_DEMAND_ITEM = "demandItem";

    public static final String SOURCE_ID = "derived-heating-demand";

    private static final String EVENT_SOURCE = DerivedHeatingDemandSource.class.getSimpleName();

    private final Logger logger = LoggerFactory.getLogger(DerivedHeatingDemandSource.class);

    /** How often the derivation is repeated: the forecast moves on one slot at a time. */
    static final Duration REFRESH_INTERVAL = Duration.ofMinutes(15);

    private static final long FIRST_REFRESH_SECONDS = 10;

    private volatile @Nullable ForecastRegistry registry;
    private final EventPublisher eventPublisher;
    private final ScheduledExecutorService scheduler;
    private final @Nullable ScheduledFuture<?> periodicRefresh;

    private volatile HeatingDemandParameters parameters = HeatingDemandParameters.unconfigured();
    private volatile @Nullable String demandItem;
    private volatile Set<ForecastPlaneCondition> conditions = Set.of();

    @Activate
    public DerivedHeatingDemandSource(final @Reference EventPublisher eventPublisher, Map<String, Object> properties) {
        this(eventPublisher, properties, ThreadPoolManager.getScheduledPool("energy-heating-demand"));
    }

    DerivedHeatingDemandSource(EventPublisher eventPublisher, Map<String, Object> properties,
            ScheduledExecutorService scheduler) {
        this.eventPublisher = eventPublisher;
        this.scheduler = scheduler;
        configure(properties);
        periodicRefresh = scheduler.scheduleWithFixedDelay(this::refreshQuietly, FIRST_REFRESH_SECONDS,
                REFRESH_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    /** Stops the periodic derivation. */
    @Deactivate
    public void deactivate() {
        ScheduledFuture<?> job = periodicRefresh;
        if (job != null) {
            job.cancel(false);
        }
    }

    /**
     * Binds the plane the temperature and solar series are read from. Optional and dynamic because the plane itself
     * binds every source, this one included.
     *
     * @param registry the forecast plane
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setForecastRegistry(ForecastRegistry registry) {
        this.registry = registry;
        // the plane binds this source while it is itself being bound: derive once that is over
        scheduler.execute(this::refreshQuietly);
    }

    public void unsetForecastRegistry(ForecastRegistry registry) {
        this.registry = null;
    }

    /**
     * Re-reads the configuration and republishes.
     *
     * @param properties the component properties
     */
    @Modified
    public void modified(Map<String, Object> properties) {
        configure(properties);
        scheduler.execute(this::refreshQuietly);
    }

    private void configure(Map<String, Object> properties) {
        parameters = HeatingDemandParameters.fromProperties(properties,
                rejected -> logger.warn("Energy derived-demand configuration: {}", rejected));
        String item = ConfigParser.valueAsOrElse(properties.get(CONFIG_DEMAND_ITEM), String.class, "").trim();
        demandItem = item.isEmpty() ? null : item;
    }

    /** Derives again; a failure is logged, since a throwing task would end the periodic refresh. */
    private void refreshQuietly() {
        try {
            refresh();
        } catch (RuntimeException e) {
            logger.warn("The derived heating demand could not be refreshed: {}", e.getMessage(), e);
        }
    }

    @Override
    public String getSourceId() {
        return SOURCE_ID;
    }

    @Override
    public ForecastRole getRole() {
        return ForecastRole.HEATING_DEMAND;
    }

    @Override
    public Optional<ForecastSeries> getSeries() {
        return derive().series();
    }

    @Override
    public int getServiceRanking() {
        return ItemForecastSource.CORE_DEFAULT_RANKING;
    }

    /**
     * Returns what the last derivation had to report.
     *
     * @return the conditions of the last derivation
     */
    public Set<ForecastPlaneCondition> getConditions() {
        return conditions;
    }

    /**
     * Derives the series again and publishes it where the site named an Item for it.
     *
     * @return what was derived
     */
    public DerivedDemand refresh() {
        DerivedDemand derived = derive();
        String item = demandItem;
        if (item != null) {
            derived.series().ifPresent(series -> publish(item, series));
        }
        return derived;
    }

    private DerivedDemand derive() {
        ForecastRegistry plane = registry;
        Optional<ForecastSeries> temperature = plane == null ? Optional.empty()
                : plane.getSeries(ForecastRole.TEMPERATURE);
        if (plane == null || temperature.isEmpty()) {
            conditions = Set.of(ForecastPlaneCondition.SOURCE_UNAVAILABLE);
            return DerivedDemand.none(conditions);
        }
        @Nullable
        ForecastSeries solar = plane.getSeries(ForecastRole.SOLAR_PRODUCTION).orElse(null);
        DerivedDemand derived = HeatingDemandDerivation.derive(temperature.get(), solar, parameters, SOURCE_ID);
        conditions = derived.conditions();
        return derived;
    }

    private void publish(String itemName, ForecastSeries series) {
        TimeSeries timeSeries = ForecastTimeSeries.toTimeSeries(series, TimeSeries.Policy.ADD);
        eventPublisher.post(ItemEventFactory.createTimeSeriesEvent(itemName, timeSeries, EVENT_SOURCE));
        logger.debug("Published {} derived heating-demand entries to '{}'", timeSeries.size(), itemName);
    }
}
