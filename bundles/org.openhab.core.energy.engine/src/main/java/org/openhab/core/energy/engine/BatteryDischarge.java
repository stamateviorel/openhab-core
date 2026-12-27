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
package org.openhab.core.energy.engine;

import java.util.Locale;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Whether a discharging battery counts against the surplus a consumer may claim.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum BatteryDischarge {

    /** The discharge is not subtracted: a consumer may run on what the battery delivers. */
    IGNORE,

    /** The discharge is subtracted for every consumer, so surplus means what the panels deliver. */
    SUBTRACT,

    /**
     * The discharge is subtracted for a consumer that does not outrank the battery: only a consumer
     * with a better priority may run on what the battery delivers.
     */
    PRIORITY;

    /** Returns the configuration value of this choice. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses a configuration value, ignoring case and surrounding blanks. */
    public static Optional<BatteryDischarge> parse(String text) {
        String key = text.trim();
        for (BatteryDischarge choice : values()) {
            if (choice.key().equalsIgnoreCase(key)) {
                return Optional.of(choice);
            }
        }
        return Optional.empty();
    }
}
