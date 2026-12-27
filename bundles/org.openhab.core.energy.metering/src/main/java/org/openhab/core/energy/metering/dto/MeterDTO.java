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
package org.openhab.core.energy.metering.dto;

/**
 * One declared meter.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class MeterDTO {

    /** The name of the Item that carries the reading. */
    public String id = "";

    /** The label of the meter. */
    public String label = "";

    /** What is metered: {@code gas}, {@code water}, {@code heat} or any other name the site chose. */
    public String commodity = "";

    /** The unit the use is given in, empty when the Item has none. */
    public String unit = "";

    /** How the Item reports: {@code counter} for a total that only goes up, {@code flow} for a rate. */
    public String reading = "";

    /** The fixed price of one unit, absent when none or an Item gives it. */
    public Double price;

    /** The Item that gives the price of one unit, absent when none. */
    public String priceItem;
}
