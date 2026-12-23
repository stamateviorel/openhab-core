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
package org.openhab.core.energy.events.dto;

/**
 * An input that made the measurements of a cycle stale. It carries when the Item last changed rather than how old it
 * is, so that the same reading yields the same payload from one cycle to the next.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class StaleReadingDTO {

    /** The Item that is too old or holds no usable value. */
    public String item = "";

    /** The participant the Item was declared for. */
    public String participantId = "";

    /** The name people know the participant by; the engine leaves it empty and the REST API fills it in. */
    public String label = "";

    /** What the site uses the Item for: GRID, PV, BATTERY, PRODUCTION, GRID_PHASE or PHASE_CURRENT. */
    public String role = "";

    /** The phase of a per-phase reading, absent for any other role. */
    public Integer phase;

    /** When the Item last received a state, ISO-8601; absent when it never has. */
    public String lastUpdate;

    /** How old the reading may be, in seconds; absent when no age applies. */
    public Long allowedAgeSeconds;

    /** Whether the Item never received a state. */
    public boolean neverUpdated;

    /** Whether the Item holds no usable value at all, as opposed to a value that is merely old. */
    public boolean noValue;

    /** Returns a copy of this reading. */
    public StaleReadingDTO copy() {
        StaleReadingDTO copy = new StaleReadingDTO();
        copy.item = item;
        copy.participantId = participantId;
        copy.label = label;
        copy.role = role;
        copy.phase = phase;
        copy.lastUpdate = lastUpdate;
        copy.allowedAgeSeconds = allowedAgeSeconds;
        copy.neverUpdated = neverUpdated;
        copy.noValue = noValue;
        return copy;
    }
}
