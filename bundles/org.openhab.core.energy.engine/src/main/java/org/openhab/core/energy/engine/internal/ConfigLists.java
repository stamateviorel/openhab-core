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

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Reads a multi-valued configuration parameter.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class ConfigLists {

    private ConfigLists() {
    }

    /**
     * Reads a multi-valued parameter as a set, in the configured order. A collection gives one entry per element, any
     * other value is split at commas; blank entries are dropped.
     */
    public static Set<String> toSet(@Nullable Object value) {
        if (value == null) {
            return Set.of();
        }
        Set<String> entries = new LinkedHashSet<>();
        if (value instanceof Collection<?> collection) {
            collection.forEach(entry -> add(entries, String.valueOf(entry)));
        } else {
            for (String entry : value.toString().split(",")) {
                add(entries, entry);
            }
        }
        return entries.isEmpty() ? Set.of() : Collections.unmodifiableSet(entries);
    }

    private static void add(Set<String> entries, String value) {
        String trimmed = value.trim();
        if (!trimmed.isEmpty()) {
            entries.add(trimmed);
        }
    }
}
