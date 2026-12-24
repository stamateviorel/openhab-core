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

import java.time.Duration;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;

/**
 * Lets a rule or add-on dictate what happens to one participant for a while. It replaces the engine's optimization
 * and level-gate decisions, but electrical limits, device protections, shadow mode and the master stop still apply.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyOverrides {

    /** The longest an override may last; a rule that needs longer renews it. */
    Duration MAXIMUM_DURATION = Duration.ofHours(24);

    /**
     * Overrides what the engine does to a participant, replacing an override already in force for it.
     *
     * @throws IllegalArgumentException if the participant id is blank or the duration is out of range
     */
    OverrideInfo override(String participantId, ControlAction action, Duration duration, String reason);

    /**
     * Ends the override of a participant before it expires.
     *
     * @return {@code true} if an override was in force
     */
    boolean release(String participantId);

    /** Returns the overrides in force now, ordered by participant id. */
    List<OverrideInfo> overrides();
}
