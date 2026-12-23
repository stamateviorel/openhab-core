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
package org.openhab.core.energy.objective;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.window.SlotSeries;

/**
 * What "best" means when a load is placed: a ranking function over the slot series available in a planning run.
 * Implementations must be pure (no clock, Item access, network or blocking); one that throws is skipped and
 * reported.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface OptimizationObjective {

    /**
     * The {@code service.ranking} core's own objectives register at, below the default of a contributed one.
     */
    int CORE_DEFAULT_RANKING = -2;

    /**
     * Returns the stable id this objective is selected by in configuration. It must be unique among the installed
     * objectives.
     *
     * @return the objective id
     */
    String getId();

    /**
     * Returns the series this objective needs before it can rank anything.
     *
     * @return the required inputs, never empty for an objective that ranks on data
     */
    Set<ObjectiveInput> requiredSeries();

    /**
     * Ranks the future slots.
     *
     * @param inputs the series resolved for this run and the export share they are read with
     * @return the ranking, or empty when the inputs do not carry what {@link #requiredSeries()} asks for
     */
    Optional<SlotSeries> rank(ObjectiveInputs inputs);

    /**
     * Returns what this objective has to report about ranking on these inputs.
     *
     * @param inputs the inputs it would rank on
     * @return the conditions in force, empty for an objective with nothing to report
     */
    default Set<ObjectiveCondition> conditionsFor(ObjectiveInputs inputs) {
        return Set.of();
    }

    /**
     * Returns how much power this objective offers one consumer right now, from the cycle snapshot.
     *
     * @param context the cycle snapshot
     * @param consumerPriority the priority of the consumer asking, lower being better
     * @return the power on offer in watts, or empty when this objective has no instantaneous opinion
     */
    default OptionalDouble availableWattsFor(EnergyContext context, int consumerPriority) {
        return OptionalDouble.empty();
    }

    /**
     * Returns the {@code service.ranking} this objective registers at.
     *
     * @return the service ranking, higher winning, defaulting to the OSGi default of zero
     */
    default int getServiceRanking() {
        return 0;
    }
}
