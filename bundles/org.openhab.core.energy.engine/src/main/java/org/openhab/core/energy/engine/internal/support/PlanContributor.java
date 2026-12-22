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
package org.openhab.core.energy.engine.internal.support;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.engine.internal.EnergyPlanServiceImpl;

/**
 * An algorithm that can say what it has planned, for {@link EnergyPlanServiceImpl}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface PlanContributor {

    /** Adds what the algorithm last planned between the two moments to the plan. */
    void contribute(Instant now, Instant until, EnergyPlanDTO plan);
}
