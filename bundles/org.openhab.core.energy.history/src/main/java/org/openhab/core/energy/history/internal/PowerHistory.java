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

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Reads the persisted power and the persisted energy counters of the Items.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
interface PowerHistory {

    /**
     * Returns the samples of the Item in ascending time order: the last one before {@code from}, if there is one,
     * then those from {@code from} to {@code to}.
     */
    List<PowerSample> read(String itemName, Instant from, Instant to);

    /** Returns the samples of an energy counter, ordered and bounded like those of {@link #read}. */
    List<EnergySample> readEnergy(String itemName, Instant from, Instant to);
}
