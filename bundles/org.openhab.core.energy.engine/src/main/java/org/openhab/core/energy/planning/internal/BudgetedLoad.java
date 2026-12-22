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
 * @param participantId the participant this load belongs to, which is also the tie-break when priorities are equal
 * @param powerW what it draws while running, as an unsigned magnitude in watts
 * @param priority the scheduling rank, where a lower number is the better one
 * @param request how much time it needs
 * @param weights its shape over that time, {@link CostWeights#flat()} for a rectangular load
 * @param powerFigure where {@code powerW} came from
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record BudgetedLoad(String participantId, double powerW, int priority, WindowRequest request,
        CostWeights weights, PowerFigure powerFigure) {

    /** The rank a participant gets when it declares none. */
    public static final int DEFAULT_PRIORITY = 100;

    /** Where a load's power figure came from. */
    public enum PowerFigure {
        /** The participant declared it. */
        DECLARED,
        /** No figure was declared and the on-threshold was used, so the booking is approximate. */
        BORROWED_FROM_THRESHOLD
    }

    /**
     * Validates the load.
     *
     * @throws IllegalArgumentException if the power is not a finite non-negative magnitude
     */
    public BudgetedLoad {
        if (!Double.isFinite(powerW) || powerW < 0) {
            throw new IllegalArgumentException("powerW must be a finite magnitude but was " + powerW);
        }
    }

    /** Creates a rectangular load with a declared power figure. */
    public static BudgetedLoad declared(String participantId, double powerW, int priority, WindowRequest request) {
        return new BudgetedLoad(participantId, powerW, priority, request, CostWeights.flat(), PowerFigure.DECLARED);
    }

    /** Creates a rectangular load booked at its on-threshold. */
    public static BudgetedLoad borrowed(String participantId, double thresholdW, int priority, WindowRequest request) {
        return new BudgetedLoad(participantId, thresholdW, priority, request, CostWeights.flat(),
                PowerFigure.BORROWED_FROM_THRESHOLD);
    }

    /** Returns whether the power figure was borrowed rather than declared. */
    public boolean isBorrowed() {
        return powerFigure == PowerFigure.BORROWED_FROM_THRESHOLD;
    }
}
