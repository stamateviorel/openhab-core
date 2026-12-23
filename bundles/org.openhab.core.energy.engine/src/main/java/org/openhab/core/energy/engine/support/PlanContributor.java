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
package org.openhab.core.energy.engine.support;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;

/**
 * An algorithm that can say what it has planned, for the plan the engine shows.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface PlanContributor {

    /** Adds what the algorithm last planned between the two moments to the plan. */
    void contribute(Instant now, Instant until, EnergyPlanDTO plan);

    /** Rounds a figure of the plan to four decimals. */
    static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }
}
