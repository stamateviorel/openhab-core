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

import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Registry of contributed optimization objectives. The first registration under an id wins and a duplicate is
 * refused. Which objective is selected is configuration and is not exposed here.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ObjectiveRegistry {

    /**
     * Registers an objective.
     *
     * @param objective the objective
     * @return {@code true} if it was registered, {@code false} if the id was taken
     */
    boolean registerObjective(OptimizationObjective objective);

    /**
     * Withdraws a previously registered objective.
     *
     * @param id the id it was registered under
     * @return {@code true} if an objective was withdrawn
     */
    boolean unregisterObjective(String id);

    /**
     * Returns every registered objective, ordered by {@code service.ranking} descending and then by id.
     *
     * @return the objectives, contributed and built-in alike
     */
    List<OptimizationObjective> objectives();

    /**
     * Returns one registered objective.
     *
     * @param id the objective id
     * @return the objective, or empty when nothing is registered under that id
     */
    Optional<OptimizationObjective> objective(String id);
}
