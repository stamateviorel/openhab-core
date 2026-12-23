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
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;

/**
 * Decides when an on/off consumer with a declared demand has to run to deliver it by its deadline, so that the surplus
 * walk can keep what it books consistent with what is planned.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface DemandPlanner {

    /**
     * Returns why the consumer has to be running now, or empty when the surplus alone may decide. Called once per
     * cycle for each on/off consumer that declares a demand, which is also when the delivered energy is booked.
     */
    Optional<String> mustRun(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            SimpleProfile profile);

    /**
     * Returns why the demand of the consumer is met for the current window although it was not delivered, because the
     * device took no more power by itself, or empty when it is not. Asked after {@link #mustRun} in the same cycle.
     */
    default Optional<String> satisfied(EnergyConsumer consumer) {
        return Optional.empty();
    }

    /** Returns the code and figures behind the last reason given for the consumer, none when there is none. */
    default ReasonDetail detail(String consumerId) {
        return ReasonDetail.NONE;
    }

    /** Forgets every consumer but the ones the last walk saw. */
    void retain(Set<String> ids);
}
