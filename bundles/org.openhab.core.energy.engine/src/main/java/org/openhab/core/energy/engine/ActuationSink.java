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
package org.openhab.core.energy.engine;

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyParticipant;

/**
 * Where an admitted decision goes once every guardrail has passed.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ActuationSink {

    /**
     * Returns the stable id of this sink, used in log lines.
     *
     * @return the sink id
     */
    String getId();

    /**
     * Carries out one decision.
     *
     * @param decision the decision to carry out, already conflict-resolved, limit-checked and gate-approved
     * @param context the snapshot the decision was made against
     * @throws RuntimeException if the decision cannot be carried out, with a message that says why; the engine then
     *             records the decision as rejected and does not wait for it to be acknowledged
     */
    void dispatch(Decision decision, EnergyContext context);

    /**
     * Tells whether this sink handles command acknowledgement itself.
     *
     * @return {@code true} if the sink suppresses repeats of an unacknowledged command on its own, so the engine
     *         does not have to
     */
    default boolean tracksAcknowledgements() {
        return false;
    }

    /**
     * Tells what keeps this sink from seeing whether its commands for a participant reach the device.
     *
     * @param participant a participant whose commands go through this sink
     * @return a sentence for the site, or an empty optional when nothing is known to keep the sink from seeing it
     */
    default Optional<String> deliveryGap(EnergyParticipant participant) {
        return Optional.empty();
    }
}
