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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The energy figures of one bucket or of the whole range, in kWh. A figure is absent when the source is not declared
 * or there is no data for it.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistoryFiguresDTO {

    /** The energy taken from the grid. */
    public Double gridImport;

    /** The energy delivered to the grid. */
    public Double gridExport;

    /** The PV production. */
    public Double solar;

    /** What the producers other than PV delivered (wind, a generator). Absent when none is declared. */
    public Double production;

    /** The energy put into the battery. */
    public Double batteryCharge;

    /** The energy taken out of the battery. */
    public Double batteryDischarge;

    /**
     * The load of the site: {@code solar + production - gridExport + gridImport - batteryCharge +
     * batteryDischarge}. Counts only the time in which every source it is made of has data.
     */
    public Double home;

    /**
     * The forecast PV production, within the part of the bucket that has passed so that it compares with {@code solar}.
     * Absent when no forecast was stored for it.
     */
    public Double solarForecast;

    /** The energy of each consumer that declares a measurement Item, keyed by participant id. */
    public Map<String, Double> consumers = new LinkedHashMap<>();

    /** The price of the imported energy, in the currency of the totals. */
    public Double cost;

    /**
     * The imported energy that has no price and so no part in {@code cost}, in kWh. Absent when all of it was priced.
     */
    public Double unpricedImport;

    /** The exported energy that has no price and so no part in {@code compensation}, in kWh. */
    public Double unpricedExport;

    /** The payment for the exported energy, in the currency of the totals. */
    public Double compensation;

    /** What the site saved, see {@link EnergyHistoryDTO#savingsBasis}; absent when nothing could be worked out. */
    public EnergyHistorySavingsDTO saved;
}
