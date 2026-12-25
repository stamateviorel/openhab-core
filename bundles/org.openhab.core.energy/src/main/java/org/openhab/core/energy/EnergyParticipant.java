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
package org.openhab.core.energy;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.QuantityType;

/**
 * Anything that takes part in energy management: an {@link EnergyProvider} or an {@link EnergyConsumer}.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public sealed interface EnergyParticipant permits EnergyProvider, EnergyConsumer {

    /** The priority a participant carries when its declaration names none. */
    int DEFAULT_PRIORITY = 100;

    /** Returns the stable identifier of this participant, unique across all participants of a site. */
    String id();

    /**
     * Returns the name of the Item this participant is attached to: the power reading for a provider, the control Item
     * for a consumer.
     */
    String itemName();

    /**
     * Returns the priority of this participant on the one site-wide scale, where a numerically lower value is the
     * better priority.
     */
    int priority();

    /** Returns the id of the sink that carries commands to this participant, or {@code null} if it declares none. */
    @Nullable
    String sinkId();

    /**
     * Returns how long a command to this participant may go unacknowledged before it lapses, or {@code null} if it
     * declares no window.
     */
    @Nullable
    Duration ackWindow();

    /**
     * Returns how far a reported value may sit from the commanded one and still acknowledge it, or {@code null} if an
     * exact match is required.
     */
    @Nullable
    QuantityType<?> ackTolerance();

    /** Returns how old a reading from this participant may be before it counts as stale, or {@code null} if none. */
    @Nullable
    Duration maxReadingAge();
}
