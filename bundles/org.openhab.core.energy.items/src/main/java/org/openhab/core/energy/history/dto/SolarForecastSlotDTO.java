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
 * The forecast PV production of one slot.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class SolarForecastSlotDTO {

    /** The start of the slot, ISO-8601. */
    public String start = "";

    /** The forecast energy of the slot, in kWh. */
    public double kWh;
}
