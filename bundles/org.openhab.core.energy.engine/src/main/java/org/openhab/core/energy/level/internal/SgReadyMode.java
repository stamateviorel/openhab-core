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
package org.openhab.core.energy.level.internal;

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyLevel;

/**
 * The Smart-Grid-ready operating modes of a heat pump, and their one-to-one correspondence with
 * {@link EnergyLevel}. SG-ready modes are numbered 1-4 while level codes are 0-3, so the mapping is stated per
 * constant and never computed.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public enum SgReadyMode {

    /** Mode 1, the utility block signal. */
    BLOCKED_OPERATION(1, EnergyLevel.BLOCKED),

    /** Mode 2, normal operation. */
    NORMAL_OPERATION(2, EnergyLevel.NORMAL),

    /** Mode 3, the switch-on recommendation. */
    RECOMMENDED_ON(3, EnergyLevel.ENCOURAGED),

    /** Mode 4, the forced start command. */
    FORCED_ON(4, EnergyLevel.OVERCAPACITY);

    private final int mode;
    private final EnergyLevel level;

    SgReadyMode(int mode, EnergyLevel level) {
        this.mode = mode;
        this.level = level;
    }

    /**
     * Returns the SG-ready mode number, 1 through 4.
     *
     * @return the mode number
     */
    public int mode() {
        return mode;
    }

    /**
     * Returns the energy level this mode corresponds to.
     *
     * @return the matching level
     */
    public EnergyLevel level() {
        return level;
    }

    /**
     * Maps an energy level onto its SG-ready mode.
     *
     * @param level the current or planned site level
     * @return the matching mode
     */
    public static SgReadyMode of(EnergyLevel level) {
        for (SgReadyMode candidate : values()) {
            if (candidate.level == level) {
                return candidate;
            }
        }
        throw new IllegalStateException("no SG-ready mode for level " + level);
    }

    /**
     * Resolves an SG-ready mode number back to its constant.
     *
     * @param mode the mode number, 1 through 4
     * @return the matching mode, or {@link Optional#empty()} if the number is out of range
     */
    public static Optional<SgReadyMode> fromMode(int mode) {
        for (SgReadyMode candidate : values()) {
            if (candidate.mode == mode) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}
