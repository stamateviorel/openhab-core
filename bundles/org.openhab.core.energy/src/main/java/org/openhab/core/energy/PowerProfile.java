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
package org.openhab.core.energy;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * How an {@link EnergyConsumer} can be controlled. More profiles will follow, so a switch over them or over their
 * {@link Kind} needs a default.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface PowerProfile permits SimpleProfile, ControllableProfile {

    /** Returns the kind of this profile. */
    Kind kind();

    /**
     * The kinds of profiles, by the name a declaration uses.
     *
     * @author Stamate Viorel - Initial contribution
     */
    enum Kind {

        /** On and off only, see {@link SimpleProfile}. */
        SIMPLE("simple"),

        /** A setpoint between two bounds, see {@link ControllableProfile}. */
        CONTROLLABLE("controllable");

        private final List<String> names;

        Kind(String... names) {
            this.names = List.of(names);
        }

        /** Returns the canonical lower-case name of this kind, plus any accepted aliases, first entry first. */
        public List<String> names() {
            return names;
        }

        /**
         * Resolves a user-supplied name (canonical name or alias, case-insensitive) to a kind.
         *
         * @param name the name to resolve
         * @return the matching kind, or {@link Optional#empty()} if the name is unknown
         */
        public static Optional<Kind> parse(String name) {
            String normalized = name.trim().toLowerCase(Locale.ROOT);
            for (Kind kind : values()) {
                if (kind.names.contains(normalized)) {
                    return Optional.of(kind);
                }
            }
            return Optional.empty();
        }
    }
}
