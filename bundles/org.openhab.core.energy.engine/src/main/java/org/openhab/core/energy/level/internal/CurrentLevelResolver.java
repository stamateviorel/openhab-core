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

import java.time.Instant;
import java.util.Optional;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.SurplusEscalationPolicy;
import org.openhab.core.library.types.QuantityType;

/**
 * Reads the plan for a given moment and applies surplus escalation on top of it. The plan is never modified, so
 * {@link #plannedAt(Instant)} and {@link #currentAt(Instant, QuantityType)} may differ. Has no clock; time is always
 * an argument.
 *
 * @param plan the planned level schedule
 * @param escalation the policy applied to the planned level of the current slot
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record CurrentLevelResolver(PlannedLevelSchedule plan, SurplusEscalationPolicy escalation) {

    /**
     * Returns the planned level for the given moment, ignoring live conditions entirely.
     *
     * @param moment the moment to look up
     * @return the planned level, or {@link Optional#empty()} if the plan does not cover the moment
     */
    public Optional<EnergyLevel> plannedAt(Instant moment) {
        return plan.levelAt(moment);
    }

    /**
     * Returns the level for the given moment, escalated by the live surplus. Empty when the plan does not cover the
     * moment, which is not the same as {@code NORMAL}.
     *
     * @param moment the moment to look up
     * @param surplus the live surplus, or {@code null} when it is unknown
     * @return the current level, or {@link Optional#empty()} if the plan does not cover the moment
     */
    public Optional<EnergyLevel> currentAt(Instant moment, @Nullable QuantityType<Power> surplus) {
        return plannedAt(moment).map(planned -> {
            EnergyLevel escalated = escalation.escalate(planned, surplus);
            return escalated.atLeast(planned) ? escalated : planned;
        });
    }
}
