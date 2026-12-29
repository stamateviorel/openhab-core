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

import java.math.BigDecimal;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.level.internal.GradedSurplusEscalation;
import org.openhab.core.energy.level.internal.UnconfiguredSurplusEscalation;
import org.openhab.core.library.types.QuantityType;

/**
 * Raises the planned level of the current slot as live site surplus rises. A policy only ever raises a level.
 * <p>
 * Surplus here is the site's grid export plus the battery charging that could be reclaimed, in watts and never below
 * zero. While a load runs behind a level gate, the policy is also asked with its measured draw counted back. That
 * answer
 * only holds the level that was reached, so that the level does not fall because of the load it started.
 * <p>
 * The graded policy reaches {@code ENCOURAGED} at {@code encouragedFrom} and {@code OVERCAPACITY} at
 * {@code overcapacityFrom}. There is no default threshold: a site that declares none gets {@link #unconfigured()}.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface SurplusEscalationPolicy {

    /**
     * Returns the level to publish given the planned level and the live surplus.
     *
     * @param plannedLevel the level the plan holds for the current slot
     * @param surplus the live site surplus, or {@code null} when unknown; an unknown surplus never escalates
     * @return the planned level or a more permissive one
     */
    EnergyLevel escalate(EnergyLevel plannedLevel, @Nullable QuantityType<Power> surplus);

    /**
     * Tells whether this policy has the thresholds it needs to escalate at all.
     *
     * @return {@code true} if the policy can escalate, {@code false} if it is waiting for configuration
     */
    default boolean isConfigured() {
        return true;
    }

    /**
     * Returns the policy of a site that declared no threshold: it never escalates and {@link #isConfigured()} is
     * {@code false}.
     *
     * @return the unconfigured policy
     */
    static SurplusEscalationPolicy unconfigured() {
        return new UnconfiguredSurplusEscalation();
    }

    /**
     * Returns the graded policy with {@code overcapacityFrom} at twice {@code encouragedFrom}.
     *
     * @param encouragedFrom the surplus from which the level is raised to {@code ENCOURAGED}
     * @return the policy
     * @throws IllegalArgumentException if the threshold is not a power or is negative
     */
    static SurplusEscalationPolicy graded(QuantityType<Power> encouragedFrom) {
        return graded(encouragedFrom,
                new QuantityType<>(encouragedFrom.toBigDecimal().multiply(BigDecimal.TWO), encouragedFrom.getUnit()));
    }

    /**
     * Returns the graded policy: {@code ENCOURAGED} from one threshold, {@code OVERCAPACITY} from a higher one.
     *
     * @param encouragedFrom the surplus from which the level is raised to {@code ENCOURAGED}
     * @param overcapacityFrom the surplus from which the level is raised to {@code OVERCAPACITY}
     * @return the policy
     * @throws IllegalArgumentException if a threshold is not a power, is negative, or the thresholds are out of order
     */
    static SurplusEscalationPolicy graded(QuantityType<Power> encouragedFrom, QuantityType<Power> overcapacityFrom) {
        return new GradedSurplusEscalation(encouragedFrom, overcapacityFrom);
    }
}
