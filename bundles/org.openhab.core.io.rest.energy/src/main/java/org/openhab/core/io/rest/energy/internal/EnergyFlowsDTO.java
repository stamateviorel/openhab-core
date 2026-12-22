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
package org.openhab.core.io.rest.energy.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * The present power of every participant and the site totals derived from them, all in watts on the site convention.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class EnergyFlowsDTO {

    /** The instant the flows were read at, ISO-8601. */
    public String timestamp = "";

    /** The grid power: positive = export, negative = import. Absent when there is no usable grid reading. */
    public Double grid;

    /** The PV production: positive = producing. Absent when there is no PV provider or a reading is stale. */
    public Double pv;

    /** The battery power: positive = charging, negative = discharging. Absent when there is no battery provider. */
    public Double battery;

    /**
     * What the producers other than PV deliver together (wind, a generator): positive = producing. Absent when there
     * is none or a reading is stale.
     */
    public Double production;

    /**
     * The load of the site, {@code pv + production - battery - grid}, positive = consuming. Absent unless the grid
     * reading and the reading of every other provider are usable.
     */
    public Double house;

    /** The participants, providers first. */
    public List<ParticipantFlowDTO> participants = new ArrayList<>();
}
