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

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.library.types.QuantityType;

/**
 * What "acknowledged" means for one participant: how long the engine waits, and how close is close
 * enough. Both are per participant, because devices differ in ways a site-wide number cannot
 * express - an OCPP charger confirms a current limit in tens of seconds and echoes it imprecisely,
 * an inverter setpoint lands in under a second and echoes it to the watt.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record AcknowledgementTerms(Duration window, @Nullable QuantityType<?> tolerance) {

    /**
     * Returns the terms a participant declares, falling back to the engine's default window and to
     * an exact comparison for anything it leaves unsaid.
     */
    public static AcknowledgementTerms declaredBy(EnergyParticipant participant, Duration defaultWindow) {
        Duration declaredWindow = participant.ackWindow();
        return new AcknowledgementTerms(declaredWindow == null ? defaultWindow : declaredWindow,
                participant.ackTolerance());
    }
}
