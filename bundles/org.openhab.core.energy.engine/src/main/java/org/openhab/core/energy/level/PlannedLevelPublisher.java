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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Holds the planned level schedule in force: a price component, add-on or script either installs a schedule or hands
 * over a price series to be classified by the configured {@link LevelDerivation}. A re-plan replaces the schedule
 * wholesale.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface PlannedLevelPublisher {

    /**
     * Returns the planned schedule currently in force.
     *
     * @return the plan, empty when nothing has supplied one
     */
    PlannedLevelSchedule getPlan();

    /**
     * Installs a planned schedule.
     *
     * @param schedule the new plan
     */
    void setPlan(PlannedLevelSchedule schedule);

    /**
     * Derives and installs a plan from a price series with the configured derivation.
     *
     * @param series the price series to classify
     * @return the plan that is now in force
     */
    PlannedLevelSchedule derivePlan(SlotSeries series);

    /**
     * Replaces the derivation used by {@link #derivePlan(SlotSeries)}.
     *
     * @param derivation the derivation future plans are derived with
     */
    void setDerivation(LevelDerivation derivation);

    /**
     * Replaces the surplus escalation policy.
     *
     * @param policy the policy applied to the planned level of the current slot
     */
    void setEscalation(SurplusEscalationPolicy policy);
}
