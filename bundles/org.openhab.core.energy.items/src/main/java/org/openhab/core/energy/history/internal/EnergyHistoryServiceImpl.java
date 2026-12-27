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

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.store.internal.LayeredPredictionStore;
import org.openhab.core.energy.history.EnergyHistoryService;
import org.openhab.core.energy.history.EnergyHistoryUnavailableException;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.component.annotations.ReferencePolicyOption;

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
    private volatile @Nullable LayeredPredictionStore predictionStore;

    private final Clock clock;
    private final @Nullable RollupStore rollups;
    private final @Nullable RollupWarmer warmer;

    /**
     * Creates a service that integrates every request from the persisted values, and keeps nothing.
     * Not a public constructor: the component runtime tries every public constructor with as many
     * arguments as the activating one.
     */
    public static EnergyHistoryServiceImpl withoutRollups(final EnergyParticipantRegistry registry,
            final PersistenceServiceRegistry persistenceServiceRegistry, final TimeZoneProvider timeZoneProvider) {
        return new EnergyHistoryServiceImpl(registry, persistenceServiceRegistry, timeZoneProvider);
    }

    /** Creates a service that integrates every request from the persisted values, and keeps nothing. */
    EnergyHistoryServiceImpl(final EnergyParticipantRegistry registry,
            final PersistenceServiceRegistry persistenceServiceRegistry, final TimeZoneProvider timeZoneProvider) {
        this(registry, persistenceServiceRegistry, timeZoneProvider, Clock.systemUTC());
    }

    /** Creates a service that keeps nothing and reads the time from the given clock. */
    EnergyHistoryServiceImpl(final EnergyParticipantRegistry registry,
            final PersistenceServiceRegistry persistenceServiceRegistry, final TimeZoneProvider timeZoneProvider,
            final Clock clock) {
        this.clock = clock;
        this.registry = registry;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.timeZoneProvider = timeZoneProvider;
        this.rollups = null;
        this.warmer = null;
    }

    @Activate
    public EnergyHistoryServiceImpl(final @Reference EnergyParticipantRegistry registry,
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry,
            final @Reference TimeZoneProvider timeZoneProvider,
            final @Reference(cardinality = ReferenceCardinality.OPTIONAL, policyOption = ReferencePolicyOption.GREEDY) @Nullable StorageService storageService) {
        this.registry = registry;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.timeZoneProvider = timeZoneProvider;
        this.clock = Clock.systemUTC();
        // without a storage service the hours are kept in memory and rolled up again after a restart
        this.rollups = new RollupStore(storageService == null ? null
                : storageService.<RollupChunk> getStorage(RollupStore.STORAGE_NAME,
                        RollupChunk.class.getClassLoader()));
        RollupWarmer rollupWarmer = new RollupWarmer(new WarmUpSource(), clock);
        this.warmer = rollupWarmer;
        rollupWarmer.start();
    }

    @Deactivate
    public void deactivate() {
        RollupWarmer rollupWarmer = warmer;
        if (rollupWarmer != null) {
            rollupWarmer.close();
        }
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

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPredictionStore(LayeredPredictionStore predictionStore) {
        this.predictionStore = predictionStore;
    }

    protected void unsetPredictionStore(LayeredPredictionStore predictionStore) {
        this.predictionStore = null;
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
        EnergyHistoryCalculator calculator = calculator(queryable, zone);
        RollupStore store = rollups;
        RollupWarmer rollupWarmer = warmer;
        EnergyHistoryDTO dto;
        try {
            if (store != null && rollupWarmer != null) {
                dto = new RolledHistory(calculator, zone, service.getId(), store, rollupWarmer::request)
                        .compute(registry.getParticipants(), from, to, bucketWidth, clock.instant());
            } else {
                dto = calculator.compute(registry.getParticipants(), from, to, bucketWidth, clock.instant());
            }
            dto.from = HistoryResponse.iso(from.atZone(zone));
            dto.to = HistoryResponse.iso(to.atZone(zone));
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(e.getMessage(), e);
        }
        dto.serviceId = service.getId();
        return dto;
    }

    private EnergyHistoryCalculator calculator(QueryablePersistenceService queryable, ZoneId zone) {
        return new EnergyHistoryCalculator(zone, new PersistencePowerHistory(queryable, zone), priceRegistry,
                forecastRegistry, new StoredForecast() {
                    @Override
                    public Optional<ForecastSeries> read(Instant from, Instant to) {
                        return storedForecast(from, to);
                    }

                    @Override
                    public boolean expected() {
                        LayeredPredictionStore store = predictionStore;
                        return store != null && store.isConfigured(ForecastRole.SOLAR_PRODUCTION);
                    }
                });
    }

    private Optional<ForecastSeries> storedForecast(Instant from, Instant to) {
        LayeredPredictionStore store = predictionStore;
        return store == null ? Optional.empty() : store.readConfigured(ForecastRole.SOLAR_PRODUCTION, from, to);
    }

    /** Finds what the background work rolls up. */
    private final class WarmUpSource implements RollupWarmer.Source {

        @Override
        public @Nullable String defaultServiceId() {
            return persistenceServiceRegistry.getDefault() instanceof QueryablePersistenceService queryable
                    ? queryable.getId()
                    : null;
        }

        @Override
        public RollupWarmer.@Nullable Rolling rolling(String serviceId) {
            RollupStore store = rollups;
            RollupWarmer rollupWarmer = warmer;
            if (store == null || rollupWarmer == null
                    || !(persistenceServiceRegistry.get(serviceId) instanceof QueryablePersistenceService queryable)) {
                return null;
            }
            ZoneId zone = timeZoneProvider.getTimeZone();
            Collection<EnergyParticipant> participants = new ArrayList<>(registry.getParticipants());
            return new RolledHistory(calculator(queryable, zone), zone, serviceId, store, rollupWarmer::request)
                    .rolling(participants);
        }

        @Override
        public void purge(long beforeEpochDay) {
            RollupStore store = rollups;
            if (store != null) {
                store.purgeBefore(beforeEpochDay);
            }
        }
    }
}
