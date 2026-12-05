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
package org.openhab.core.energy.history.internal;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.history.EnergyHistoryService;
import org.openhab.core.energy.history.EnergyHistoryUnavailableException;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.spi.EnergyParticipantRegistry;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Reads the history of the site from the persistence service the caller names, or the default one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyHistoryService.class)
public class EnergyHistoryServiceImpl implements EnergyHistoryService {

    private final EnergyParticipantRegistry registry;
    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final TimeZoneProvider timeZoneProvider;

    private volatile @Nullable EnergyPriceRegistry priceRegistry;
    private volatile @Nullable ForecastRegistry forecastRegistry;

    @Activate
    public EnergyHistoryServiceImpl(final @Reference EnergyParticipantRegistry registry,
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry,
            final @Reference TimeZoneProvider timeZoneProvider) {
        this.registry = registry;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.timeZoneProvider = timeZoneProvider;
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPriceRegistry(EnergyPriceRegistry priceRegistry) {
        this.priceRegistry = priceRegistry;
    }

    protected void unsetPriceRegistry(EnergyPriceRegistry priceRegistry) {
        this.priceRegistry = null;
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecastRegistry(ForecastRegistry forecastRegistry) {
        this.forecastRegistry = forecastRegistry;
    }

    protected void unsetForecastRegistry(ForecastRegistry forecastRegistry) {
        this.forecastRegistry = null;
    }

    @Override
    public EnergyHistoryDTO getHistory(Instant from, Instant to, @Nullable String interval, @Nullable String serviceId)
            throws EnergyHistoryUnavailableException {
        HistoryInterval bucketWidth;
        if (interval == null || interval.isBlank()) {
            bucketWidth = HistoryInterval.defaultFor(Duration.between(from, to));
        } else {
            bucketWidth = HistoryInterval.parse(interval).orElse(null);
            if (bucketWidth == null) {
                throw new IllegalArgumentException("'interval' must be hour, day or month");
            }
        }
        boolean byDefault = serviceId == null || serviceId.isBlank();
        PersistenceService service = byDefault ? persistenceServiceRegistry.getDefault()
                : persistenceServiceRegistry.get(serviceId);
        if (!(service instanceof QueryablePersistenceService queryable)) {
            throw new EnergyHistoryUnavailableException(byDefault ? "There is no queryable default persistence service"
                    : "The persistence service '" + serviceId + "' is not available or not queryable");
        }
        ZoneId zone = timeZoneProvider.getTimeZone();
        EnergyHistoryCalculator calculator = new EnergyHistoryCalculator(zone,
                new PersistencePowerHistory(queryable, zone), priceRegistry, forecastRegistry);
        EnergyHistoryDTO dto;
        try {
            dto = calculator.compute(registry.getParticipants(), from, to, bucketWidth, Instant.now());
            dto.from = EnergyHistoryCalculator.iso(from.atZone(zone));
            dto.to = EnergyHistoryCalculator.iso(to.atZone(zone));
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        dto.serviceId = service.getId();
        return dto;
    }
}
