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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Where an admitted decision goes once every guardrail has passed.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ActuationSink {

    /** Returns the stable id of this sink, used in log lines. */
    String getId();

    /** Carries out one decision. */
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
}
