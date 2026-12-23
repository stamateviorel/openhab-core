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
 * How the solar forecast is corrected by what the panels have actually produced here.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class SolarForecastDTO {

    /** What the forecast of this moment is multiplied by, today's production so far included. */
    public double factor;

    /** What the forecast of the days ahead is multiplied by, learned from the days before. */
    public double learnedFactor;

    /** How many finished days the learned factor rests on, at most the length of its memory. */
    public int learnedDays;

    /** The solar energy measured today so far, in kWh. */
    public double todayActualKwh;

    /**
     * The solar energy the forecast gives for the whole of today, as it came from the forecast source, in kWh: what it
     * gave for the hours already behind plus what it gives for the rest of the day.
     */
    public double todayForecastKwh;

    /** What today is expected to give: the solar energy measured so far plus the corrected forecast of the rest. */
    public double todayCorrectedKwh;

    /** The highest solar power measured here, which no forecast slot exceeds; absent until a few days have shown it. */
    public Double peakWatts;

    /** Returns a copy of this summary. */
    public SolarForecastDTO copy() {
        SolarForecastDTO copy = new SolarForecastDTO();
        copy.factor = factor;
        copy.learnedFactor = learnedFactor;
        copy.learnedDays = learnedDays;
        copy.todayActualKwh = todayActualKwh;
        copy.todayForecastKwh = todayForecastKwh;
        copy.todayCorrectedKwh = todayCorrectedKwh;
        copy.peakWatts = peakWatts;
        return copy;
    }
}
