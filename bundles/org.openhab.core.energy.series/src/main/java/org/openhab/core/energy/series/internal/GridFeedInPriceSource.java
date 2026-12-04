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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;

/**
 * The price paid for energy delivered to the grid, read from the same configuration as {@link GridPriceSource}.
 * <p>
 * It is a second component on the same configuration PID rather than a second page, so a site sets its import price
 * and its feed-in price side by side. It reads the {@code feedIn} keys of that configuration and shares the
 * persistence service, currency, energy unit, market zone and horizon with the import price. It is inert while neither
 * {@value GridPriceSource#CONFIG_FEED_IN_ITEM} nor {@value GridPriceSource#CONFIG_FEED_IN_FIXED_PRICE} is set. It
 * carries no {@code ConfigurableService} of its own, so the page is listed once.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyPriceSource.class, configurationPid = GridPriceSource.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_RANKING
        + ":Integer=" + GridPriceSource.CORE_DEFAULT_RANKING)
public class GridFeedInPriceSource extends GridPriceSource {

    /**
     * Creates the provider as OSGi activates it.
     *
     * @param persistenceServices the persistence services a site has installed
     * @param timeZoneProvider the site's own zone
     * @param properties the component configuration
     */
    @Activate
    public GridFeedInPriceSource(@Reference PersistenceServiceRegistry persistenceServices,
            @Reference TimeZoneProvider timeZoneProvider, Map<String, Object> properties) {
        this(new ItemPriceSeriesReader(persistenceServices), timeZoneProvider, Clock.systemUTC(), properties);
    }

    /**
     * Creates the provider with its collaborators supplied, which is how it is tested without OSGi.
     *
     * @param reader the Item-backed reader
     * @param timeZoneProvider the site's own zone
     * @param clock the clock the horizon is measured from
     * @param properties the component configuration
     */
    public GridFeedInPriceSource(ItemPriceSeriesReader reader, TimeZoneProvider timeZoneProvider, Clock clock,
            Map<String, Object> properties) {
        super(reader, timeZoneProvider, clock, properties, true);
    }

    @Override
    @Modified
    public void modified(Map<String, Object> properties) {
        super.modified(properties);
    }
}
