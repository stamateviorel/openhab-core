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
package org.openhab.core.energy.forecast.internal;

import static java.util.stream.Collectors.joining;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.engine.internal.Durations;
import org.openhab.core.energy.engine.internal.EnergyConfigStatus;
import org.openhab.core.energy.engine.internal.SourceRanking;
import org.openhab.core.energy.forecast.ForecastDerivation;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.forecast.ForecastSeriesSource;
import org.osgi.framework.Constants;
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
 * Aggregates the registered {@link ForecastSeriesSource}s and answers one series per role. The site's preferred source
 * wins, then the highest {@code service.ranking}, then the source id. A role's conditions are available through
 * {@link #getConditions(ForecastRole)}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = ForecastRegistry.class, configurationPid = ForecastRegistryImpl.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=" + ForecastRegistryImpl.CONFIGURATION_PID)
@ConfigurableService(category = "energy", label = "Energy Forecasts", description_uri = ForecastRegistryImpl.CONFIG_URI)
public class ForecastRegistryImpl implements ForecastRegistry {

    public static final String CONFIGURATION_PID = "org.openhab.core.energy.forecast";

    public static final String CONFIG_URI = "system:energy-forecast";

    private final Logger logger = LoggerFactory.getLogger(ForecastRegistryImpl.class);

    private final Map<String, ForecastSeriesSource> sources = new ConcurrentHashMap<>();
    private final Map<ForecastRole, String> answering = new ConcurrentHashMap<>();
    private final Map<ForecastRole, Set<ForecastPlaneCondition>> conditions = new ConcurrentHashMap<>();
    private final ThreadLocal<Set<ForecastRole>> deriving = ThreadLocal
            .withInitial(() -> EnumSet.noneOf(ForecastRole.class));
    private final Clock clock;

    private volatile @Nullable EnergyConfigStatus configStatus;

    private volatile ForecastConfiguration configuration = ForecastConfiguration.defaults();

    @Activate
    public ForecastRegistryImpl(Map<String, Object> properties) {
        this(Clock.systemUTC(), properties);
    }

    /**
     * Creates the registry with the given clock for measuring run age.
     *
     * @param clock the clock
     * @param properties the component properties
     */
    public ForecastRegistryImpl(Clock clock, Map<String, Object> properties) {
        this.clock = clock;
        modified(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        configuration = ForecastConfiguration.fromProperties(properties,
                rejected -> logger.warn("Energy forecast configuration: {}", rejected));
        conditions.clear();
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setEnergyConfigStatus(EnergyConfigStatus status) {
        configStatus = status;
        report();
    }

    public void unsetEnergyConfigStatus(EnergyConfigStatus status) {
        configStatus = null;
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addForecastSeriesSource(ForecastSeriesSource source) {
        @Nullable
        ForecastSeriesSource previous = sources.put(source.getSourceId(), source);
        if (previous != null && !previous.equals(source)) {
            logger.warn("Two forecast sources call themselves '{}'; the one registered later answers for role {}",
                    source.getSourceId(), source.getRole().id());
        }
        logger.debug("Forecast source '{}' registered for role {}", source.getSourceId(), source.getRole().id());
    }

    public void removeForecastSeriesSource(ForecastSeriesSource source) {
        sources.remove(source.getSourceId(), source);
        logger.debug("Forecast source '{}' for role {} went away", source.getSourceId(), source.getRole().id());
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addForecastDerivation(ForecastDerivation derivation) {
        ForecastRole role = derivation.getRole();
        if (derivation.getRequiredRoles().contains(role) || derivation.getOptionalRoles().contains(role)) {
            logger.warn("Forecast derivation '{}' reads the role {} it derives, so it is not used",
                    derivation.getSourceId(), role.id());
            return;
        }
        addForecastSeriesSource(new DerivedSource(derivation));
    }

    public void removeForecastDerivation(ForecastDerivation derivation) {
        if (sources.get(derivation.getSourceId()) instanceof DerivedSource derived
                && derived.derivation.equals(derivation)) {
            removeForecastSeriesSource(derived);
        }
    }

    @Override
    public Optional<ForecastSeries> getSeries(ForecastRole role) {
        Set<ForecastPlaneCondition> reported = EnumSet.noneOf(ForecastPlaneCondition.class);
        List<ForecastSeriesSource> candidates = ranked(role, reported);
        Optional<ForecastSeries> answer = Optional.empty();
        for (ForecastSeriesSource candidate : candidates) {
            Optional<ForecastSeries> series = candidate.getSeries();
            if (series.isEmpty()) {
                continue;
            }
            ForecastSeries found = series.get();
            if (!role.accepts(found.unit())) {
                reported.add(ForecastPlaneCondition.UNIT_MISMATCH);
                logger.warn("Forecast source '{}' published {} under role {}, which does not carry that quantity",
                        candidate.getSourceId(), found.unit(), role.id());
                continue;
            }
            answer = series;
            answering.put(role, candidate.getSourceId());
            break;
        }
        if (answer.isEmpty()) {
            // a role nothing is installed for is a feature the site does not use, not a failing source
            if (candidates.stream().anyMatch(ForecastSeriesSource::isInstalled)) {
                reported.add(ForecastPlaneCondition.SOURCE_UNAVAILABLE);
            }
            answering.remove(role);
        } else {
            reportAge(answer.get(), reported);
        }
        Set<ForecastPlaneCondition> previous = conditions.put(role, Set.copyOf(reported));
        if (!Set.copyOf(reported).equals(previous)) {
            report();
        }
        return answer;
    }

    @Override
    public Optional<ForecastSeries> getSeries(ForecastRole role, String sourceId) {
        @Nullable
        ForecastSeriesSource source = sources.get(sourceId);
        if (source == null || source.getRole() != role) {
            return Optional.empty();
        }
        return source.getSeries().filter(series -> role.accepts(series.unit()));
    }

    @Override
    public List<String> getSourceIds(ForecastRole role) {
        return ranked(role, EnumSet.noneOf(ForecastPlaneCondition.class)).stream()
                .map(ForecastSeriesSource::getSourceId).toList();
    }

    @Override
    public Optional<String> getAnsweringSourceId(ForecastRole role) {
        return Optional.ofNullable(answering.get(role));
    }

    @Override
    public Set<ForecastPlaneCondition> getConditions(ForecastRole role) {
        return conditions.getOrDefault(role, Set.of());
    }

    @Override
    public Set<ForecastPlaneCondition> getConditions() {
        Set<ForecastPlaneCondition> all = EnumSet.noneOf(ForecastPlaneCondition.class);
        conditions.values().forEach(all::addAll);
        return Set.copyOf(all);
    }

    private void report() {
        @Nullable
        EnergyConfigStatus status = configStatus;
        if (status == null) {
            return;
        }
        Map<String, String> reported = new LinkedHashMap<>();
        conditions.forEach((role, roleConditions) -> {
            if (!roleConditions.isEmpty()) {
                reported.put(role.id(), roleConditions.stream().map(Enum::name).sorted().collect(joining(", ")));
            }
        });
        status.forecastConditions(reported);
    }

    private List<ForecastSeriesSource> ranked(ForecastRole role, Set<ForecastPlaneCondition> reported) {
        List<ForecastSeriesSource> candidates = new ArrayList<>();
        for (ForecastSeriesSource source : sources.values()) {
            if (source.getRole() == role) {
                candidates.add(source);
            }
        }
        candidates.sort(SourceRanking.byPrecedence());
        @Nullable
        String preferred = configuration.preferredSources().get(role);
        if (preferred == null) {
            return List.copyOf(candidates);
        }
        Optional<ForecastSeriesSource> named = candidates.stream()
                .filter(source -> preferred.equals(source.getSourceId())).findFirst();
        if (named.isEmpty()) {
            reported.add(ForecastPlaneCondition.PREFERRED_SOURCE_ABSENT);
            return List.copyOf(candidates);
        }
        List<ForecastSeriesSource> ordered = new ArrayList<>();
        ordered.add(named.get());
        candidates.stream().filter(source -> !preferred.equals(source.getSourceId())).forEach(ordered::add);
        return List.copyOf(ordered);
    }

    private void reportAge(ForecastSeries series, Set<ForecastPlaneCondition> reported) {
        @Nullable
        Duration staleAfter = configuration.staleAfter();
        if (staleAfter == null) {
            reported.add(ForecastPlaneCondition.STALENESS_UNCONFIGURED);
            return;
        }
        if (series.isStale(clock.instant(), staleAfter)) {
            reported.add(ForecastPlaneCondition.SOURCE_STALE);
            logger.debug("Forecast '{}' for role {} was generated at {}, which is older than the declared {}",
                    series.sourceId(), series.role().id(), series.generatedAt(), Durations.describe(staleAfter));
        }
    }

    Map<ForecastRole, Integer> registeredSourceCounts() {
        Map<ForecastRole, Integer> counts = new EnumMap<>(ForecastRole.class);
        for (ForecastSeriesSource source : sources.values()) {
            counts.merge(source.getRole(), 1, Integer::sum);
        }
        return counts;
    }

    /** A derivation as a source of its role: the registry reads the inputs and the derivation works on them. */
    private final class DerivedSource implements ForecastSeriesSource {

        private final ForecastDerivation derivation;

        DerivedSource(ForecastDerivation derivation) {
            this.derivation = derivation;
        }

        @Override
        public String getSourceId() {
            return derivation.getSourceId();
        }

        @Override
        public ForecastRole getRole() {
            return derivation.getRole();
        }

        @Override
        public int getServiceRanking() {
            return CORE_DEFAULT_RANKING;
        }

        @Override
        public boolean isInstalled() {
            return derivation.getRequiredRoles().stream().noneMatch(role -> getSourceIds(role).isEmpty());
        }

        @Override
        public Optional<ForecastSeries> getSeries() {
            Set<ForecastRole> resolving = deriving.get();
            if (!resolving.add(derivation.getRole())) {
                // two derivations that read each other's role: neither has an answer
                return Optional.empty();
            }
            try {
                Map<ForecastRole, ForecastSeries> inputs = new EnumMap<>(ForecastRole.class);
                for (ForecastRole role : derivation.getRequiredRoles()) {
                    ForecastRegistryImpl.this.getSeries(role).ifPresent(series -> inputs.put(role, series));
                }
                for (ForecastRole role : derivation.getOptionalRoles()) {
                    ForecastRegistryImpl.this.getSeries(role).ifPresent(series -> inputs.put(role, series));
                }
                return derivation.derive(inputs);
            } finally {
                resolving.remove(derivation.getRole());
            }
        }
    }
}
