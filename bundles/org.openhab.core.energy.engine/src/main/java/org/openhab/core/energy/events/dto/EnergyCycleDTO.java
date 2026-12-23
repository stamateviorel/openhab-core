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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openhab.core.energy.events.EnergyCycleEvent;

/**
 * The payload of an {@link EnergyCycleEvent}: what one evaluation cycle saw and concluded, without its decisions.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyCycleDTO {

    /** The instant the cycle's snapshot was taken at, ISO-8601. */
    public String timestamp;

    /** The energy level in force for the cycle. */
    public String level;

    /** Whether decisions were only logged rather than dispatched. */
    public boolean shadow;

    /** Whether the master stop was engaged, in which case nothing was read, evaluated or enforced. */
    public boolean stopped;

    /** Whether a safety input was too old to reason on. */
    public boolean measurementsStale;

    /** The inputs that made the measurements stale, empty when none did. */
    public List<StaleReadingDTO> staleReadings;

    /** How many participants the cycle knew about. */
    public int participants;

    /** How many decisions ended in each outcome, keyed by outcome name. */
    public Map<String, Integer> outcomes;

    /**
     * The participants steered with a gap in their declaration, keyed by participant id, each with the gap in words.
     */
    public Map<String, String> participantGaps;

    /**
     * How the solar forecast is corrected, absent when there is no solar forecast. Only the engine status carries it;
     * the cycle event leaves it out.
     */
    public SolarForecastDTO solarForecast;

    /** Creates an empty DTO. */
    public EnergyCycleDTO() {
        timestamp = "";
        level = "";
        outcomes = new LinkedHashMap<>();
        participantGaps = new LinkedHashMap<>();
        staleReadings = new ArrayList<>();
    }

    /** Returns a copy whose stale readings are the given ones. */
    public EnergyCycleDTO withStaleReadings(List<StaleReadingDTO> readings) {
        EnergyCycleDTO copy = new EnergyCycleDTO();
        copy.timestamp = timestamp;
        copy.level = level;
        copy.shadow = shadow;
        copy.stopped = stopped;
        copy.measurementsStale = measurementsStale;
        copy.staleReadings = new ArrayList<>(readings);
        copy.participants = participants;
        copy.outcomes = new LinkedHashMap<>(outcomes);
        copy.participantGaps = new LinkedHashMap<>(participantGaps);
        copy.solarForecast = solarForecast == null ? null : solarForecast.copy();
        return copy;
    }
}
