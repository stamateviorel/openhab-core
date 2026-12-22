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
package org.openhab.core.energy.history.internal;

import java.time.Duration;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The forecast energy of a stretch of time, in kWh.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record ForecastPiece(Instant start, Instant end, double kilowattHours) {

    /** Returns the part of this piece that lies within the range, its energy in proportion. */
    @Nullable
    ForecastPiece within(Instant lo, Instant hi) {
        Instant from = start.isBefore(lo) ? lo : start;
        Instant to = end.isAfter(hi) ? hi : end;
        if (!to.isAfter(from)) {
            return null;
        }
        double share = (double) Duration.between(from, to).toNanos() / Duration.between(start, end).toNanos();
        return new ForecastPiece(from, to, kilowattHours * share);
    }
}
