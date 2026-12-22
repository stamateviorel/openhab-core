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

import java.time.Clock;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.openhab.core.energy.forecast.store.LayeredPredictionStore;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Registers one {@link ItemForecastSource} per Item the site named and removes them when it stops naming them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, configurationPid = EnergyConstants.FORECAST_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class ItemForecastSourceRegistrar {

    private final Logger logger = LoggerFactory.getLogger(ItemForecastSourceRegistrar.class);

    private final BundleContext bundleContext;
    private final LayeredPredictionStore store;
    private final List<ServiceRegistration<ForecastSeriesSource>> registrations = new ArrayList<>();

    @Activate
    public ItemForecastSourceRegistrar(BundleContext bundleContext, final @Reference LayeredPredictionStore store,
            Map<String, Object> properties) {
        this.bundleContext = bundleContext;
        this.store = store;
        register(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        unregister();
        register(properties);
    }

    @Deactivate
    public void deactivate() {
        unregister();
    }

    /** Registers from the properties this component was handed, not from the store's own, possibly older, copy. */
    private void register(Map<String, Object> configuration) {
        Map<ForecastRole, String> series = StoreConfiguration.fromProperties(configuration,
                rejected -> logger.debug("Energy forecast storage configuration: {}", rejected)).seriesItems();
        for (Map.Entry<ForecastRole, String> entry : series.entrySet()) {
            ItemForecastSource source = new ItemForecastSource(entry.getValue(), entry.getKey(), store,
                    Clock.systemUTC(), null);
            Dictionary<String, Object> properties = new Hashtable<>();
            properties.put(Constants.SERVICE_RANKING, ItemForecastSource.CORE_DEFAULT_RANKING);
            registrations.add(bundleContext.registerService(ForecastSeriesSource.class, source, properties));
            logger.debug("Item '{}' is now a {} forecast source", entry.getValue(), entry.getKey().id());
        }
    }

    private void unregister() {
        registrations.forEach(ServiceRegistration::unregister);
        registrations.clear();
    }
}
