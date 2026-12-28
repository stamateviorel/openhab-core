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

import java.time.Duration;
import java.util.Locale;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.metering.dto.MeterDTO;

/**
 * One meter as the site declared it.
 *
 * @param itemName the Item that carries the reading
 * @param label the label of the meter
 * @param commodity what is metered
 * @param reading how the Item reports
 * @param itemUnit the unit of the Item, {@code null} for a plain number
 * @param unit the unit the use is given in, {@code null} for a plain number
 * @param price the fixed price of one unit, {@code null} when none
 * @param priceItem the Item that gives the price of one unit, {@code null} when none
 * @param maxAge how long a reading of a flow holds at most, {@code null} when it holds until the next one
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record MeterDeclaration(String itemName, String label, String commodity, Reading reading, @Nullable Unit<?> itemUnit,
        @Nullable Unit<?> unit, @Nullable Double price, @Nullable String priceItem, @Nullable Duration maxAge) {

    /** Creates a meter whose readings hold until the next one. */
    MeterDeclaration(String itemName, String label, String commodity, Reading reading, @Nullable Unit<?> itemUnit,
            @Nullable Unit<?> unit, @Nullable Double price, @Nullable String priceItem) {
        this(itemName, label, commodity, reading, itemUnit, unit, price, priceItem, null);
    }

    /**
     * How a meter Item reports.
     *
     * @author Stamate Viorel - Initial contribution
     */
    enum Reading {
        /** A total that only goes up, like the dial of a gas meter. */
        COUNTER,
        /** A rate, like litres per minute, that is added up over time. */
        FLOW;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** Returns the meter as it is shown to a client. */
    MeterDTO toDTO() {
        MeterDTO dto = new MeterDTO();
        dto.id = itemName;
        dto.label = label;
        dto.commodity = commodity;
        Unit<?> shown = unit;
        dto.unit = shown == null ? "" : shown.toString();
        dto.reading = reading.id();
        dto.price = price;
        dto.priceItem = priceItem;
        return dto;
    }
}
