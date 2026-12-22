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
package org.openhab.core.energy.series.internal;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;

/**
 * The price paid for energy delivered to the grid, read from the {@code feedIn} keys of the configuration shared with
 * {@link GridPriceSource}. It is inert while neither {@value GridPriceSource#CONFIG_FEED_IN_ITEM} nor
 * {@value GridPriceSource#CONFIG_FEED_IN_FIXED_PRICE} is set.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyPriceSource.class, configurationPid = EnergyConstants.PRICE_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_RANKING
        + ":Integer=" + GridPriceSource.CORE_DEFAULT_RANKING)
public class GridFeedInPriceSource implements EnergyPriceSource {

    private final GridPriceSource delegate;

    @Activate
    public GridFeedInPriceSource(@Reference PersistenceServiceRegistry persistenceServices,
            @Reference TimeZoneProvider timeZoneProvider, Map<String, Object> properties) {
        this(new ItemPriceSeriesReader(persistenceServices), timeZoneProvider, Clock.systemUTC(), properties);
    }

    public GridFeedInPriceSource(ItemPriceSeriesReader reader, TimeZoneProvider timeZoneProvider, Clock clock,
            Map<String, Object> properties) {
        delegate = new GridPriceSource(reader, timeZoneProvider, clock, properties, true);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        delegate.modified(properties);
    }

    @Override
    public String getSourceId() {
        return delegate.getSourceId();
    }

    @Override
    public PriceRole getRole() {
        return delegate.getRole();
    }

    @Override
    public int getServiceRanking() {
        return delegate.getServiceRanking();
    }

    @Override
    public Optional<EnergyPriceSeries> getSeries() {
        return delegate.getSeries();
    }

    /** Returns the pipeline as a user would read it back. */
    public String describe() {
        return delegate.describe();
    }
}
