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
package org.openhab.core.energy.metering.internal;

import java.time.Instant;
import java.util.function.BiConsumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.types.State;

/**
 * The persisted readings of the meter Items.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
interface MeterReadings {

    /**
     * Returns the last reading at or before a moment.
     *
     * @param itemName the Item
     * @param moment the moment
     * @return the reading, or {@code null} when the Item has none that old
     */
    @Nullable
    State at(String itemName, Instant moment);

    /**
     * Returns the first reading in a span.
     *
     * @param itemName the Item
     * @param from the start of the span
     * @param to the end of the span
     * @return the reading, or {@code null} when the Item has none in the span
     */
    @Nullable
    State firstIn(String itemName, Instant from, Instant to);

    /**
     * Feeds the last reading before a span, then every reading in it, in time order.
     *
     * @param itemName the Item
     * @param from the start of the span
     * @param to the end of the span
     * @param consumer takes the time and the state of each reading
     * @throws IllegalArgumentException if the Item has more readings in the span than can be taken in
     */
    void forEach(String itemName, Instant from, Instant to, BiConsumer<Instant, State> consumer);
}
