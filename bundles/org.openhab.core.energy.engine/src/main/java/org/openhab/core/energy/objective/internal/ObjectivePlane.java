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
package org.openhab.core.energy.objective.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.engine.internal.EnergyConfigStatus;
import org.openhab.core.energy.engine.support.SourceRanking;
import org.openhab.core.energy.objective.CarbonSeries;
import org.openhab.core.energy.objective.CarbonSeriesSource;
import org.openhab.core.energy.objective.ObjectiveCondition;
import org.openhab.core.energy.objective.ObjectiveInput;
import org.openhab.core.energy.objective.ObjectiveInputs;
import org.openhab.core.energy.objective.ObjectiveRegistry;
import org.openhab.core.energy.objective.OptimizationObjective;
import org.openhab.core.energy.window.SlotSeries;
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
 * Resolves which optimization objective is in force and what it ranks, and reports degradations to the
 * configuration status. Also serves as the {@link ObjectiveRegistry}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = { ObjectiveRegistry.class,
        ObjectivePlane.class }, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class ObjectivePlane implements ObjectiveRegistry {

    private final Logger logger = LoggerFactory.getLogger(ObjectivePlane.class);

    private final Map<String, OptimizationObjective> objectives = new ConcurrentHashMap<>();
    private final List<CarbonSeriesSource> carbonSources = new ArrayList<>();

    /** Ids a second objective tried to take and was refused; a standing condition, not an event. */
    private final Set<String> refusedDuplicates = ConcurrentHashMap.newKeySet();

    private volatile ObjectivePlaneConfiguration configuration = ObjectivePlaneConfiguration.defaults();
    private volatile @Nullable EnergyConfigStatus configStatus;

    @Activate
    public ObjectivePlane(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    /** First registration wins; a taken id is refused even for the same instance. */
    @Override
    public boolean registerObjective(OptimizationObjective objective) {
        String id = objective.getId();
        OptimizationObjective incumbent = objectives.putIfAbsent(id, objective);
        if (incumbent != null) {
            logger.warn(
                    "An optimization objective with id '{}' exists already, contributed by {}; the registration "
                            + "by {} is refused and the existing objective keeps the id",
                    id, incumbent.getClass().getName(), objective.getClass().getName());
            refusedDuplicates.add(id);
            return false;
        }
        logger.debug("Optimization objective '{}' is available at ranking {}", id, objective.getServiceRanking());
        return true;
    }

    @Override
    public boolean unregisterObjective(String id) {
        refusedDuplicates.remove(id);
        return objectives.remove(id) != null;
    }

    @Override
    public List<OptimizationObjective> objectives() {
        List<OptimizationObjective> ordered = new ArrayList<>(objectives.values());
        ordered.sort(Comparator.comparingInt(OptimizationObjective::getServiceRanking).reversed()
                .thenComparing(OptimizationObjective::getId));
        return List.copyOf(ordered);
    }

    @Override
    public Optional<OptimizationObjective> objective(String id) {
        return Optional.ofNullable(objectives.get(id));
    }

    public Set<String> refusedDuplicateIds() {
        return Set.copyOf(refusedDuplicates);
    }

    /**
     * Returns the objectives a site may choose between: every registered one, minus those whose data is absent when
     * the hide policy is selected. A hidden objective still resolves if it is selected.
     */
    public List<OptimizationObjective> offeredObjectives(ObjectiveInputs inputs) {
        if (configuration.absentDataPlane() != AbsentDataPlanePolicy.HIDE_UNAVAILABLE) {
            return objectives();
        }
        return objectives().stream().filter(objective -> hasDataPlane(objective, inputs)).toList();
    }

    public Optional<CarbonSeries> carbonSeries() {
        return carbonSource().flatMap(CarbonSeriesSource::getSeries);
    }

    /**
     * Returns the carbon source in force: the site's preferred source if it named one that is installed, otherwise
     * the highest ranked, ties broken by source id.
     */
    public Optional<CarbonSeriesSource> carbonSource() {
        List<CarbonSeriesSource> candidates;
        synchronized (carbonSources) {
            candidates = new ArrayList<>(carbonSources);
        }
        String preferred = configuration.preferredCarbonSource();
        if (!preferred.isEmpty()) {
            Optional<CarbonSeriesSource> named = candidates.stream()
                    .filter(source -> preferred.equals(source.getSourceId())).findFirst();
            if (named.isPresent()) {
                return named;
            }
        }
        return SourceRanking.best(candidates);
    }

    public ObjectiveInputs withResolvedCarbon(ObjectiveInputs base) {
        Optional<CarbonSeries> resolved = carbonSeries();
        return resolved.isPresent() ? base.withCarbon(resolved.get()) : base;
    }

    public ObjectiveResolution resolve(ObjectiveInputs inputs) {
        String requested = configuration.objectiveId();
        Set<ObjectiveCondition> conditions = EnumSet.noneOf(ObjectiveCondition.class);
        if (!isConfigured()) {
            conditions.add(ObjectiveCondition.OBJECTIVE_UNCONFIGURED);
        }
        if (!refusedDuplicates.isEmpty()) {
            conditions.add(ObjectiveCondition.DUPLICATE_OBJECTIVE_REFUSED);
        }

        OptimizationObjective selected = objectives.get(requested);
        if (selected == null) {
            conditions.add(ObjectiveCondition.OBJECTIVE_UNKNOWN);
            return degrade(requested, inputs, conditions);
        }

        conditions.addAll(selected.conditionsFor(inputs));
        Optional<SlotSeries> ranking = rankSafely(selected, inputs);
        if (ranking.isPresent()) {
            return publish(new ObjectiveResolution(requested, Optional.of(selected), ranking, conditions));
        }
        conditions.add(ObjectiveCondition.DATA_PLANE_ABSENT);
        return degrade(requested, inputs, conditions);
    }

    /**
     * Returns the series the level bands are cut out of: the objective's ranking if configured so, otherwise the
     * consumption price. Empty when there is nothing to derive from.
     */
    public Optional<SlotSeries> levelDerivationInput(ObjectiveInputs inputs, ObjectiveResolution resolution) {
        return configuration.levelsFollowObjective() ? resolution.ranking() : inputs.consumptionPriceSeries();
    }

    public boolean isConfigured() {
        return !ObjectivePlaneConfiguration.DEFAULT_OBJECTIVE.equals(configuration.objectiveId());
    }

    public AbsentDataPlanePolicy absentDataPlanePolicy() {
        return configuration.absentDataPlane();
    }

    public static Set<ObjectiveInput> missingInputs(OptimizationObjective objective, ObjectiveInputs inputs) {
        Set<ObjectiveInput> missing = EnumSet.noneOf(ObjectiveInput.class);
        for (ObjectiveInput input : objective.requiredSeries()) {
            if (!inputs.has(input)) {
                missing.add(input);
            }
        }
        return missing;
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addObjective(OptimizationObjective objective) {
        registerObjective(objective);
    }

    protected void removeObjective(OptimizationObjective objective) {
        objectives.remove(objective.getId(), objective);
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addCarbonSource(CarbonSeriesSource source) {
        synchronized (carbonSources) {
            carbonSources.add(source);
        }
        logger.debug("Carbon series source '{}' is available at ranking {}", source.getSourceId(),
                source.getServiceRanking());
    }

    public void removeCarbonSource(CarbonSeriesSource source) {
        synchronized (carbonSources) {
            carbonSources.remove(source);
        }
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setConfigStatus(EnergyConfigStatus status) {
        configStatus = status;
    }

    protected void unsetConfigStatus(EnergyConfigStatus status) {
        configStatus = null;
    }

    private ObjectiveResolution degrade(String requested, ObjectiveInputs inputs, Set<ObjectiveCondition> conditions) {
        if (configuration.absentDataPlane() == AbsentDataPlanePolicy.REFUSE_SELECTION) {
            conditions.add(ObjectiveCondition.SELECTION_REFUSED);
            return publish(new ObjectiveResolution(requested, Optional.empty(), Optional.empty(), conditions));
        }
        OptimizationObjective fallback = objectives.get(CostObjective.ID);
        if (fallback == null) {
            return publish(new ObjectiveResolution(requested, Optional.empty(), Optional.empty(), conditions));
        }
        if (!CostObjective.ID.equals(requested)) {
            conditions.add(ObjectiveCondition.DEGRADED_TO_COST);
        }
        Optional<SlotSeries> ranking = rankSafely(fallback, inputs);
        if (ranking.isEmpty()) {
            conditions.add(ObjectiveCondition.DATA_PLANE_ABSENT);
            return publish(new ObjectiveResolution(requested, Optional.empty(), Optional.empty(), conditions));
        }
        return publish(new ObjectiveResolution(requested, Optional.of(fallback), ranking, conditions));
    }

    private boolean hasDataPlane(OptimizationObjective objective, ObjectiveInputs inputs) {
        return objective.requiredSeries().stream().allMatch(inputs::has);
    }

    private Optional<SlotSeries> rankSafely(OptimizationObjective objective, ObjectiveInputs inputs) {
        try {
            return objective.rank(inputs);
        } catch (RuntimeException e) {
            logger.warn("Optimization objective '{}' failed to rank and is treated as having no answer: {}",
                    objective.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    private ObjectiveResolution publish(ObjectiveResolution resolution) {
        Map<String, String> actionable = new LinkedHashMap<>();
        Map<String, String> notes = new LinkedHashMap<>();
        for (ObjectiveCondition condition : resolution.conditions()) {
            (isNote(condition) ? notes : actionable).put(condition.name(), describe(condition, resolution));
        }
        EnergyConfigStatus status = configStatus;
        if (status != null) {
            status.objectiveConditions(actionable);
            status.objectiveNotes(notes);
        }
        return resolution;
    }

    /** A note is informational and needs no action from the site. */
    private static boolean isNote(ObjectiveCondition condition) {
        return condition == ObjectiveCondition.OBJECTIVE_UNCONFIGURED
                || condition == ObjectiveCondition.EXPORT_SHARE_UNKNOWN
                || condition == ObjectiveCondition.CARBON_SERIES_NOT_INTENSITY;
    }

    private static String describe(ObjectiveCondition condition, ObjectiveResolution resolution) {
        return switch (condition) {
            case OBJECTIVE_UNCONFIGURED ->
                "no optimization objective is selected, so the site is optimizing for cost, which is what it did "
                        + "before the objective became selectable";
            case OBJECTIVE_UNKNOWN -> "no installed objective is called '" + resolution.requestedId() + "'";
            case DATA_PLANE_ABSENT -> "the '" + resolution.requestedId()
                    + "' objective has no series to rank on; install a source for its data or select another "
                    + "objective";
            case DEGRADED_TO_COST -> "the '" + resolution.requestedId()
                    + "' objective is selected but cannot rank, so the site is optimizing for cost instead";
            case SELECTION_REFUSED -> "the '" + resolution.requestedId()
                    + "' objective is selected but cannot rank, and this site refuses to optimize for anything else, "
                    + "so nothing is being planned";
            case EXPORT_SHARE_UNKNOWN ->
                "the carbon objective's export credit cannot be applied to a plan because nothing forecasts how much "
                        + "of a load's energy would otherwise have been exported; the ranking is the plain carbon "
                        + "series";
            case CARBON_SERIES_NOT_INTENSITY ->
                "the carbon series is not an emission intensity, so the export credit cannot be applied to it; the "
                        + "ranking is unaffected";
            case DUPLICATE_OBJECTIVE_REFUSED ->
                "a second optimization objective tried to register under an id that was taken and was refused";
        };
    }

    private void applyConfiguration(Map<String, Object> properties) {
        configuration = ObjectivePlaneConfiguration.fromProperties(properties, rejected -> logger.warn("{}", rejected));
        logger.debug(
                "Energy objective plane configured: objective '{}', absent data plane '{}', export credit '{}', "
                        + "level input '{}'",
                configuration.objectiveId(), configuration.absentDataPlane().id(), configuration.exportCarbonCreditId(),
                configuration.levelInput());
    }
}
