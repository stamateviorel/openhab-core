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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The configuration PIDs of energy management and the URIs of their configuration descriptions.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class EnergyConstants {

    /** The PID of the energy management settings. */
    public static final String CONFIGURATION_PID = "org.openhab.core.energy";

    /** The URI of the configuration description of the energy management settings. */
    public static final String CONFIG_URI = "system:energy";

    /** The PID of the energy price settings. */
    public static final String PRICE_CONFIGURATION_PID = "org.openhab.core.energy.price";

    /** The URI of the configuration description of the energy price settings. */
    public static final String PRICE_CONFIG_URI = "system:energy-price";

    /** The PID of the energy forecast settings. */
    public static final String FORECAST_CONFIGURATION_PID = "org.openhab.core.energy.forecast";

    /** The URI of the configuration description of the energy forecast settings. */
    public static final String FORECAST_CONFIG_URI = "system:energy-forecast";

    /** The source of the Item events energy management posts, before the actor is appended. */
    public static final String EVENT_SOURCE = "org.openhab.core.energy";

    private EnergyConstants() {
    }
}
