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
 * Lets a rule or an add-on say what should happen to one participant for a while, for the cases the engine's own
 * algorithms cannot know about. An override is a decision like any other: it takes the place of the engine's own
 * optimization and level-gate decisions for that participant, the limit of a capacity tariff included, but an
 * electrical limit and a device protection still outrank it, and shadow mode and the master stop still apply.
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
     * @param participantId the participant
     * @param action what to do
     * @param duration how long the override lasts, positive and at most {@link #MAXIMUM_DURATION}
     * @param reason why, shown in the decision reason and the engine status
     * @return the override in force
     * @throws IllegalArgumentException if the participant id is blank or the duration is out of range
     */
    OverrideInfo override(String participantId, ControlAction action, Duration duration, String reason);

    /**
     * Ends the override of a participant before it expires.
     *
     * @param participantId the participant
     * @return {@code true} if an override was in force
     */
    boolean release(String participantId);

    /**
     * Returns the overrides in force now, ordered by participant id.
     *
     * @return the overrides
     */
    List<OverrideInfo> overrides();
}
