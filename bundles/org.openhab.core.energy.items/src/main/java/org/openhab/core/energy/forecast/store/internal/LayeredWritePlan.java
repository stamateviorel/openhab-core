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

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;

/**
 * The outcome of a layered write: what to apply, without performing the write.
 *
 * @param entries what to put into the prediction series, in the order to apply them
 * @param constraints what to put into the separate cap series, empty unless caps are kept out of the prediction
 * @param refused incoming entries that were not applied
 * @param collisions the timestamps where an incoming entry met an entry a different layer had written
 * @param conditions what has to be reported about this write
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record LayeredWritePlan(List<LayeredEntry> entries, List<LayeredEntry> constraints, List<LayeredEntry> refused,
        List<Instant> collisions, Set<ForecastPlaneCondition> conditions) {

    /**
     * Takes defensive immutable copies.
     */
    public LayeredWritePlan {
        entries = List.copyOf(entries);
        constraints = List.copyOf(constraints);
        refused = List.copyOf(refused);
        collisions = List.copyOf(collisions);
        conditions = Set.copyOf(conditions);
    }

    /**
     * Tells whether this plan writes anything at all.
     *
     * @return {@code true} if neither the prediction nor the constraint series receives an entry
     */
    public boolean isEmpty() {
        return entries.isEmpty() && constraints.isEmpty();
    }

    /**
     * Tells whether a cap and a refresh met on at least one entry.
     *
     * @return {@code true} if the plan had a collision to resolve
     */
    public boolean hasCollision() {
        return !collisions.isEmpty();
    }
}
