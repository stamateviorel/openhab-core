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

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * What to do when the selected objective's data is not available, for example the carbon objective on a site
 * without a carbon source.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum AbsentDataPlanePolicy {

    /** Fall back to the cost objective and report the degradation. */
    FALL_BACK_TO_COST("fall-back"),

    /** Do not offer an objective whose data is absent; fall back if it is selected anyway. */
    HIDE_UNAVAILABLE("hide"),

    /** Rank nothing rather than rank on a metric the user did not choose. */
    REFUSE_SELECTION("refuse");

    private final String id;

    AbsentDataPlanePolicy(String id) {
        this.id = id;
    }

    /**
     * Returns the stable configuration id of this policy.
     *
     * @return the policy id
     */
    public String id() {
        return id;
    }

    /**
     * Resolves a policy from its configuration id.
     *
     * @param text the id, case-insensitive, surrounding whitespace ignored
     * @return the policy, or empty if no policy carries that id
     */
    public static Optional<AbsentDataPlanePolicy> parse(String text) {
        String normalised = text.trim().toLowerCase(Locale.ROOT);
        for (AbsentDataPlanePolicy policy : values()) {
            if (policy.id.equals(normalised)) {
                return Optional.of(policy);
            }
        }
        return Optional.empty();
    }
}
