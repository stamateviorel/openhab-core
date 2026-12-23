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
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;

/**
 * Decides, for the shared surplus walk, whether a program consumer starts in this cycle. The
 * walk asks once per program per snapshot, in priority order, and books what a started program
 * draws first, so the consumers after it are not offered the same watts.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ProgramPlanner {

    /** Returns why a program should be switched on now. */
    Optional<String> startReason(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            BatchProfile profile, OptionalDouble offered);

    /** Returns the code and figures behind the last reason given for the consumer, none when there is none. */
    default ReasonDetail detail(String consumerId) {
        return ReasonDetail.NONE;
    }

    /** Forgets every program but the ones the last walk saw. */
    void retain(Set<String> ids);
}
