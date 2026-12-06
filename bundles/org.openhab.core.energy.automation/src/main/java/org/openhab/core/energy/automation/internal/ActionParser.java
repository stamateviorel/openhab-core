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
package org.openhab.core.energy.automation.internal;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;

/**
 * Reads the text a script writes for an action: {@code 16 A}, {@code -2000 W}, {@code 2 kW}, {@code ON}, {@code OFF},
 * {@code mode boost}, {@code stop} or {@code hold}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ActionParser {

    private static final Pattern QUANTITY = Pattern.compile("(-?\\d+(?:[.,]\\d+)?)\\s*(kW|W|A)",
            Pattern.CASE_INSENSITIVE);

    private ActionParser() {
    }

    /**
     * Parses an action.
     *
     * @param text the text
     * @return the action
     * @throws IllegalArgumentException if the text is none of the forms above
     */
    static ControlAction parse(String text) {
        String trimmed = text.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "on":
                return ControlAction.on();
            case "off":
                return ControlAction.off();
            case "stop":
                return ControlAction.stop();
            case "hold":
                return ControlAction.hold();
            default:
                break;
        }
        if (lower.startsWith("mode ") && lower.length() > 5) {
            return ControlAction.mode(trimmed.substring(5).trim());
        }
        Matcher quantity = QUANTITY.matcher(trimmed);
        if (quantity.matches()) {
            double value = Double.parseDouble(quantity.group(1).replace(',', '.'));
            return switch (quantity.group(2).toLowerCase(Locale.ROOT)) {
                case "a" -> ControlAction.amperes(value);
                case "kw" -> ControlAction.watts(value * 1000);
                default -> ControlAction.watts(value);
            };
        }
        throw new IllegalArgumentException("'" + text
                + "' is not an action: write for example '16 A', '-2000 W', 'ON', 'OFF', 'mode boost', 'stop' or 'hold'");
    }
}
