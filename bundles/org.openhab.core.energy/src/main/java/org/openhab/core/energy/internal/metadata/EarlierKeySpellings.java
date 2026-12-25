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
package org.openhab.core.energy.internal.metadata;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;

/**
 * Rewrites the key spellings that earlier builds read into the current ones, so that an Item declared with them keeps
 * working. The key of a named program is rewritten like the key it overrides.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class EarlierKeySpellings {

    private static final long MILLIS_PER_HOUR = 3_600_000;
    private static final String HANDS_OFF = "handsOff";

    private EarlierKeySpellings() {
    }

    /**
     * Returns the configuration with every earlier spelling replaced. Where an earlier spelling and the key it stands
     * for are both given, the key is kept and the earlier spelling dropped.
     *
     * @param configuration the configuration as declared
     * @param warnings receives what the user should know about a rewritten key
     */
    static Map<String, Object> rewrite(Map<String, Object> configuration, List<String> warnings) {
        Map<String, Object> current = new LinkedHashMap<>();
        Map<String, Object> earlier = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : configuration.entrySet()) {
            String key = entry.getKey();
            int separator = key.indexOf('_');
            String prefix = separator > 0 ? key.substring(0, separator + 1) : "";
            Object value = entry.getValue();
            switch (key.substring(prefix.length())) {
                case "demandKwh" -> earlier.put(prefix + "demand", value.toString().trim() + " kWh");
                case "deadlineHour" -> earlier.put(prefix + "deadline", timeOfDay(value));
                case "runtimeHours" -> earlier.put(prefix + "runtime", duration(value));
                case "ratedW" -> earlier.put(prefix + "ratedPower", value);
                case "level" -> level(prefix, value, current, earlier);
                default -> current.put(key, value);
            }
        }
        earlier.forEach((key, value) -> {
            boolean taken = current.putIfAbsent(key, value) == null;
            if (key.endsWith(HANDS_OFF)) {
                warnings.add(taken ? "'level=never' is read as '" + HANDS_OFF + "=true'"
                        : "'level=never' is ignored because '" + HANDS_OFF + "' is also given");
            }
        });
        return current;
    }

    private static Object timeOfDay(Object value) {
        try {
            double hour = Double.parseDouble(value.toString().trim());
            if (hour == Math.rint(hour) && hour >= 0 && hour <= 23) {
                return String.format(Locale.ROOT, "%02d:00", (int) hour);
            }
        } catch (NumberFormatException e) {
            // left as it is, for the parser to refuse
        }
        return value;
    }

    private static Object duration(Object value) {
        try {
            double hours = Double.parseDouble(value.toString().trim());
            if (Double.isFinite(hours)) {
                return Math.round(hours * MILLIS_PER_HOUR) + " ms";
            }
        } catch (NumberFormatException e) {
            // left as it is, for the parser to refuse
        }
        return value;
    }

    private static void level(String prefix, Object value, Map<String, Object> current, Map<String, Object> earlier) {
        String text = value.toString().trim();
        if ("never".equalsIgnoreCase(text)) {
            earlier.put(prefix + HANDS_OFF, true);
        } else if ("always".equalsIgnoreCase(text)) {
            current.put(prefix + "level", EnergyLevel.BLOCKED.name().toLowerCase(Locale.ROOT));
        } else if (text.length() == 1 && Character.isDigit(text.charAt(0))) {
            Optional<EnergyLevel> byCode = EnergyLevel.fromCode(Character.digit(text.charAt(0), 10));
            current.put(prefix + "level", byCode.isPresent() ? byCode.get().name().toLowerCase(Locale.ROOT) : value);
        } else {
            current.put(prefix + "level", value);
        }
    }
}
