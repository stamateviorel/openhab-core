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

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;

/**
 * An algorithm whose devices keep doing what they were last told, and so have to be brought to rest when the engine
 * stops steering: a battery left on its last setpoint keeps following a load nobody watches any more.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface NeutralOnStop extends EnergyAlgorithm {

    /**
     * Returns the decisions that bring every device this algorithm steers to rest.
     *
     * @param context a snapshot of the participants
     * @return one decision per device that is not at rest
     */
    List<Decision> neutralDecisions(EnergyContext context);

    /**
     * Learns that the engine sent one of the devices this algorithm steers to rest, outside the algorithm's own
     * decisions. What the algorithm last asked of the device is then no longer what the device does.
     *
     * @param participantId the device that was sent to rest
     * @param at when it was sent
     */
    default void neutralSent(String participantId, Instant at) {
    }
}
