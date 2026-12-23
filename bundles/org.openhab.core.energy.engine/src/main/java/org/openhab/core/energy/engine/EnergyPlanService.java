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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;

/**
 * Tells what the energy management intends to do over the coming hours: the planned site levels and prices, the
 * battery plan, the planned starts of the devices that run by a deadline, and the solar forecast it plans with. It
 * reports what the planners last worked out and plans nothing of its own, so asking it changes nothing.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyPlanService {

    /** The longest horizon a plan is reported for. */
    Duration MAX_HORIZON = Duration.ofHours(72);

    /**
     * Returns the plan from now until the horizon, as far as the planners have data for it.
     *
     * @param horizon how far ahead to report, capped at {@link #MAX_HORIZON}
     * @return the plan; a section is empty when there is nothing to report in it
     */
    EnergyPlanDTO getPlan(Duration horizon);
}
