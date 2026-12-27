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
package org.openhab.core.energy.history.dto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The energy history of the site: kWh per source in buckets aligned to the local time.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistoryDTO {

    /** The start of the requested range, ISO-8601. */
    public String from = "";

    /** The end of the requested range, ISO-8601. */
    public String to = "";

    /** The bucket width: {@code hour}, {@code day} or {@code month}. */
    public String interval = "";

    /** The persistence service the figures were read from. */
    public String serviceId = "";

    /** The unit of every energy figure. */
    public String unit = "kWh";

    /** The buckets, oldest first. */
    public List<EnergyHistoryBucketDTO> buckets = new ArrayList<>();

    /** The figures of the whole range. */
    public EnergyHistoryTotalsDTO totals = new EnergyHistoryTotalsDTO();

    /** The consumers that have figures. */
    public List<EnergyHistoryConsumerDTO> consumers = new ArrayList<>();

    /** The forecast PV production in the range, absent when the forecast plane has none. */
    public List<SolarForecastSlotDTO> solarForecast;

    /**
     * Whether some buckets are missing hours that are still being prepared in the background: the figures of those
     * buckets (see {@code pending}) are low, and the request is worth repeating a little later.
     */
    public boolean incomplete;

    /** How each figure of {@code saved} is worked out, keyed by its name. */
    public Map<String, String> savingsBasis = new LinkedHashMap<>();

    /** What was left out of the figures, for example sources without data in part of the range. */
    public List<String> warnings = new ArrayList<>();
}
