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
package org.openhab.core.energy.engine.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.EnergyAlgorithm;

/**
 * The algorithms add-ons contribute as OSGi services, at most one per id. Of two with one id the one bound last is
 * kept, and an unbind removes only the object it names, so the late unbind of a replaced algorithm leaves its
 * replacement in place.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ContributedAlgorithms {

    /** In the order they were bound; guarded by itself. */
    private final Map<String, EnergyAlgorithm> byId = new LinkedHashMap<>();

    /** Adds an algorithm and returns the one it replaces under its id, which may be the same object. */
    @Nullable
    EnergyAlgorithm add(EnergyAlgorithm algorithm) {
        String id = algorithm.getId();
        synchronized (byId) {
            EnergyAlgorithm previous = byId.remove(id);
            byId.put(id, algorithm);
            return previous;
        }
    }

    /** Removes this very object; returns false when it is not held, for instance because it was replaced. */
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    boolean remove(EnergyAlgorithm algorithm) {
        synchronized (byId) {
            return byId.values().removeIf(held -> held == algorithm);
        }
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    boolean holds(EnergyAlgorithm algorithm) {
        synchronized (byId) {
            return byId.values().stream().anyMatch(held -> held == algorithm);
        }
    }

    List<EnergyAlgorithm> all() {
        synchronized (byId) {
            return List.copyOf(byId.values());
        }
    }
}
