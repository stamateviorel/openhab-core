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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.energy.forecast.ForecastRole;

/**
 * Site configuration of the forecast plane: the preferred source per role ({@code sources}, written
 * {@code role=sourceId}) and the maximum age of a forecast run ({@code staleAfter}, in hours). Unreadable entries are
 * reported and skipped.
 *
 * @param preferredSources the preferred source per role
 * @param staleAfter how old a run may be before it counts as stale, or {@code null} if undeclared
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record ForecastConfiguration(Map<ForecastRole, String> preferredSources, @Nullable Duration staleAfter) {

    static final String CONFIG_SOURCES = "sources";
    static final String CONFIG_STALE_AFTER = "staleAfter";

    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_SOURCES, CONFIG_STALE_AFTER);

    ForecastConfiguration {
        preferredSources = Map.copyOf(preferredSources);
    }

    static ForecastConfiguration defaults() {
        return new ForecastConfiguration(Map.of(), null);
    }

    static ForecastConfiguration fromProperties(Map<String, Object> properties, Consumer<String> rejected) {
        Map<ForecastRole, String> preferred = new LinkedHashMap<>();
        for (String entry : toList(properties.get(CONFIG_SOURCES))) {
            int separator = entry.indexOf('=');
            if (separator <= 0 || separator == entry.length() - 1) {
                rejected.accept("'" + entry + "' is not a 'role=sourceId' pair; ignoring it");
                continue;
            }
            String roleId = entry.substring(0, separator).trim();
            String sourceId = entry.substring(separator + 1).trim();
            Optional<ForecastRole> role = ForecastRole.fromId(roleId);
            if (role.isEmpty()) {
                rejected.accept("'" + roleId + "' is not a forecast role; ignoring it");
                continue;
            }
            preferred.put(role.get(), sourceId);
        }
        @Nullable
        Duration staleAfter = null;
        @Nullable
        Object age = properties.get(CONFIG_STALE_AFTER);
        if (age != null && !String.valueOf(age).isBlank()) {
            @Nullable
            Integer hours = ConfigParser.valueAs(age, Integer.class);
            if (hours == null || hours <= 0) {
                rejected.accept("'" + CONFIG_STALE_AFTER + "' (" + age
                        + ") must be a positive number of hours; leaving it undeclared");
            } else {
                staleAfter = Duration.ofHours(hours);
            }
        }
        return new ForecastConfiguration(preferred, staleAfter);
    }

    private static List<String> toList(@Nullable Object value) {
        if (value == null) {
            return List.of();
        }
        List<String> entries = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            collection.forEach(entry -> add(entries, String.valueOf(entry)));
        } else {
            for (String entry : value.toString().split(",")) {
                add(entries, entry);
            }
        }
        return List.copyOf(entries);
    }

    private static void add(List<String> entries, String value) {
        String trimmed = value.trim();
        if (!trimmed.isEmpty()) {
            entries.add(trimmed);
        }
    }
}
