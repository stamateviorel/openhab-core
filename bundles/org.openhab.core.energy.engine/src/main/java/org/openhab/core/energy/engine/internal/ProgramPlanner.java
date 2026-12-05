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
package org.openhab.core.energy.engine.internal;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;

/**
 * Decides, for the shared {@link SurplusWalk}, whether a program consumer starts in this cycle.
 * <p>
 * The walk asks once per program per snapshot, in priority order, and books what a started program draws first, so
 * the consumers after it are not offered the same watts.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
interface ProgramPlanner {

    /**
     * Returns why a program should be switched on now.
     *
     * @param context the snapshot of the cycle
     * @param state the program's state
     * @param consumer the program
     * @param profile its profile
     * @param offered the surplus the walk offers it, empty without a grid reading
     * @return the reason to start it now, or empty to leave it
     */
    Optional<String> startReason(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            BatchProfile profile, OptionalDouble offered);

    /**
     * Forgets every program but the ones the last walk saw.
     *
     * @param ids the programs to remember
     */
    void retain(Set<String> ids);
}
