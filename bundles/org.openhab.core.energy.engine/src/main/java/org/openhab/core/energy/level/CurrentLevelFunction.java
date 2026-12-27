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
package org.openhab.core.energy.level;

import java.time.Instant;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;

/**
 * The level plane as the engine uses it: a pure function of one cycle's own instant and surplus. Implementations must
 * not read a clock or a published Item.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
@FunctionalInterface
public interface CurrentLevelFunction {

    /**
     * Returns the site energy level for one cycle, from that cycle's own moment and surplus.
     *
     * @param moment the instant the cycle's snapshot was taken at
     * @param surplusWatts the measured surplus in watts, or empty when there is no usable reading
     * @return the level in force for that cycle, never {@code null}
     */
    EnergyLevel levelAt(Instant moment, OptionalDouble surplusWatts);
}
