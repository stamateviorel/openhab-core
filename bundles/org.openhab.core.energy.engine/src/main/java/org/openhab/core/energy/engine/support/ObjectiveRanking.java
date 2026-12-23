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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Tells how good each coming slot is under the objective the site chose (cost, carbon, self consumption), which is
 * what a planner places its windows by.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ObjectiveRanking {

    /**
     * Returns the ranking of the coming slots.
     *
     * @return the ranking, or empty while the data it is derived from is missing
     */
    Optional<SlotSeries> ranking();
}
