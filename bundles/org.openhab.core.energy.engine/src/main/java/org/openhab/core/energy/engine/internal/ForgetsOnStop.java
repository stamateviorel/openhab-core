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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.EnergyAlgorithm;

/**
 * An algorithm that remembers what it saw and did in earlier cycles, none of which holds any more once the master stop
 * has kept the engine from looking.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
interface ForgetsOnStop extends EnergyAlgorithm {

    /** Drops everything remembered from the cycles before the stop. */
    void engineStopped();

    /** Drops what the last cycle expects of the devices: it ran with everything in shadow, so no command went out. */
    void nothingWasSent();
}
