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
package org.openhab.core.energy.publish.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The names of the two Items this package provides: reports of the engine's last cycle. Writing to either steers
 * nothing.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EnergyItems {

    /** The engine's status line: what the last cycle saw and concluded. */
    public static final String ENGINE_STATUS = "EnergyEngineStatus";

    /** The current energy level as the engine derived it. */
    public static final String CURRENT_LEVEL = "EnergyCurrentLevel";

    /** The state both Items carry until a cycle has been reported. */
    public static final String AWAITING_FIRST_CYCLE = "Awaiting the first reported cycle";

    /** The level while the engine's master stop is engaged. */
    public static final String UNKNOWN_WHILE_STOPPED = "Unknown - the master stop is engaged";

    private EnergyItems() {
    }
}
