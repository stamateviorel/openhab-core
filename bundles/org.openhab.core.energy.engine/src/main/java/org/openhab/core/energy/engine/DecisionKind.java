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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;

/**
 * Why a {@link Decision} was proposed. When decisions collide the engine ranks them as electrical limits, then
 * device protections, then level gates, then optimization; the declaration order of this enum carries no meaning.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum DecisionKind {

    /** Keeps the site within its declared electrical limits, e.g. a throttle that protects the fuse. */
    ELECTRICAL_LIMIT,

    /** Honors a declared device protection: minimum runtime, cooldown or {@link SimpleProfile#maxOff()}. */
    DEVICE_PROTECTION,

    /**
     * Honors a {@link LevelGate} against the current site {@link EnergyLevel}. An override and a limit for the fee of a
     * capacity tariff are on this rung as well.
     */
    LEVEL_GATE,

    /** Optimizes cost, self-consumption or comfort. The default kind. */
    OPTIMIZATION
}
