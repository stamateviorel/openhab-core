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

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * How two writers of a layered prediction series resolve a collision on the same entry. Layer bookkeeping is kept in
 * memory only, so {@link #REAPPLY_CAPS_AFTER_REFRESH} and {@link #WRITER_PRECEDENCE} do not survive a restart.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum LayeredWritePolicy {

    /** The latest write wins; a refresh over a capped entry erases the cap and the erasure is reported. */
    FRESH_OVERWRITES_OLD("fresh-overwrites-old"),

    /** After a refresh, every cap it covered is written back on top. */
    REAPPLY_CAPS_AFTER_REFRESH("reapply-caps"),

    /** A write is refused where the entry is held by a layer of higher configured precedence. */
    WRITER_PRECEDENCE("writer-precedence"),

    /** Caps are kept in a series of their own and composed with the prediction at read time. */
    CAP_COMPOSED_AT_READ_TIME("cap-at-read-time");

    private final String id;

    LayeredWritePolicy(String id) {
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
    public static Optional<LayeredWritePolicy> fromId(String text) {
        String wanted = text.trim().toLowerCase(Locale.ROOT);
        for (LayeredWritePolicy policy : values()) {
            if (policy.id.equals(wanted)) {
                return Optional.of(policy);
            }
        }
        return Optional.empty();
    }
}
