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
package org.openhab.core.energy.planning.internal;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.selection.CostWeights;
import org.openhab.core.energy.window.selection.WindowRequest;

/**
 * One consumer asking for time under a shared power budget.
 *
 * @param powerW what it draws while running, as an unsigned magnitude in watts
 * @param request how much time it needs
 * @param weights its shape over that time, {@link CostWeights#flat()} for a rectangular load
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record BudgetedLoad(double powerW, WindowRequest request, CostWeights weights) {

    /**
     * Validates the load.
     *
     * @throws IllegalArgumentException if the power is not a finite non-negative magnitude
     */
    BudgetedLoad {
        if (!Double.isFinite(powerW) || powerW < 0) {
            throw new IllegalArgumentException("powerW must be a finite magnitude but was " + powerW);
        }
    }
}
