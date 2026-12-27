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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.forecast.ForecastDerivation;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.events.AbstractEvent;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.events.ItemEventFactory;
import org.openhab.core.types.TimeSeries;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes the derived heating demand as a time series onto the Item named in {@code demandItem}, at activation,
 * on every configuration change and every {@link #REFRESH_INTERVAL}. The series is published with
 * {@link TimeSeries.Policy#ADD} so that stored baseline entries are not deleted.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, configurationPid = EnergyConstants.FORECAST_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class HeatingDemandPublisher {

    public static final String CONFIG_DEMAND_ITEM = "demandItem";

    static final Duration REFRESH_INTERVAL = Duration.ofMinutes(15);

    private static final long FIRST_REFRESH_SECONDS = 10;
    private static final String EVENT_SOURCE = AbstractEvent.buildSource(EnergyConstants.EVENT_SOURCE,
            "heating-demand");

    private final Logger logger = LoggerFactory.getLogger(HeatingDemandPublisher.class);

    private final ForecastRegistry registry;
    private final EventPublisher eventPublisher;
    private final ScheduledExecutorService scheduler;
    private final @Nullable ScheduledFuture<?> periodicRefresh;

    private volatile @Nullable String demandItem;

    @Activate
    public HeatingDemandPublisher(final @Reference ForecastRegistry registry,
            final @Reference EventPublisher eventPublisher, Map<String, Object> properties) {
        this(registry, eventPublisher, properties, ThreadPoolManager.getScheduledPool("energy-heating-demand"));
    }

    HeatingDemandPublisher(ForecastRegistry registry, EventPublisher eventPublisher, Map<String, Object> properties,
            ScheduledExecutorService scheduler) {
        this.registry = registry;
        this.eventPublisher = eventPublisher;
        this.scheduler = scheduler;
        configure(properties);
        // the derivation and its inputs may still be binding while this component activates
        scheduler.execute(this::refreshQuietly);
        periodicRefresh = scheduler.scheduleWithFixedDelay(this::refreshQuietly, FIRST_REFRESH_SECONDS,
                REFRESH_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    @Deactivate
    public void deactivate() {
        ScheduledFuture<?> job = periodicRefresh;
        if (job != null) {
            job.cancel(false);
        }
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        configure(properties);
        // the derivation is told of the same change: publish once it has taken it
        scheduler.execute(this::refreshQuietly);
    }

    private void configure(Map<String, Object> properties) {
        String item = ConfigParser.valueAsOrElse(properties.get(CONFIG_DEMAND_ITEM), String.class, "").trim();
        demandItem = item.isEmpty() ? null : item;
    }

    private void refreshQuietly() {
        try {
            refresh();
        } catch (RuntimeException e) {
            logger.warn("The derived heating demand could not be published: {}", e.getMessage(), e);
        }
    }

    /** Publishes the derived demand now, when an Item is named and the derivation has a series. */
    public void refresh() {
        String item = demandItem;
        if (item == null) {
            return;
        }
        Optional<ForecastSeries> derived = registry.getSeries(ForecastRole.HEATING_DEMAND,
                ForecastDerivation.DERIVED_HEATING_DEMAND);
        derived.ifPresent(series -> publish(item, series));
    }

    private void publish(String itemName, ForecastSeries series) {
        TimeSeries timeSeries = ForecastTimeSeries.toTimeSeries(series, TimeSeries.Policy.ADD);
        eventPublisher.post(ItemEventFactory.createTimeSeriesEvent(itemName, timeSeries, EVENT_SOURCE));
        logger.debug("Published {} derived heating-demand entries to '{}'", timeSeries.size(), itemName);
    }
}
