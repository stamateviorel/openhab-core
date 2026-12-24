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

/**
 * What the site saved in a bucket or the whole range, in the currency of the totals. How each figure is reached is
 * stated in {@link EnergyHistoryDTO#savingsBasis}; a figure that cannot be reached from the data there is is absent
 * rather than estimated.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistorySavingsDTO {

    /** The basis key of {@link #loadShifting}. */
    public static final String LOAD_SHIFTING = "loadShifting";

    /** The basis key of {@link #selfConsumption}. */
    public static final String SELF_CONSUMPTION = "selfConsumption";

    /** The basis key of {@link #total}. */
    public static final String TOTAL = "total";

    /**
     * What buying when the import was bought saved over buying it evenly: {@code pricedImport} at
     * {@code averageImportPrice}, less the cost. Negative when the import fell in dearer than average hours.
     */
    public Double loadShifting;

    /** The time-weighted mean import price over the priced part of the period, per kWh. */
    public Double averageImportPrice;

    /** The imported energy that has a price, which is what {@code loadShifting} is about, in kWh. */
    public Double pricedImport;

    /** The solar energy used on site rather than exported, in kWh. */
    public Double selfConsumedSolar;

    /** What the self-consumed solar would have cost to import at the price of the hour it was produced in. */
    public Double selfConsumption;

    /** {@code loadShifting} and {@code selfConsumption} together; absent unless both are there. */
    public Double total;
}
