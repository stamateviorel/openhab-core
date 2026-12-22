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

/**
 * The present power of one participant.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class ParticipantFlowDTO {

    /** The participant id. */
    public String id = "";

    /** The label of the participant's Equipment, else of its Item, else the Item name. */
    public String label = "";

    /** The name of the semantic Equipment the participant's Item belongs to, where it belongs to one. */
    public String equipmentName;

    /** {@code provider} or {@code consumer}. */
    public String type = "";

    /**
     * The role of a provider: {@code grid}, {@code pv}, {@code battery}, {@code wind}, {@code generator} or
     * {@code producer}. Absent for a consumer.
     */
    public String role;

    /** The Item the power was read from, absent for a consumer that declares no measurement Item. */
    public String itemName;

    /**
     * The power in watts on the site convention: grid positive = export, PV positive = producing, battery positive =
     * charging, consumer positive = consuming. Absent when the reading is stale or there is none.
     */
    public Double watts;

    /**
     * The state of charge in percent, 0 to 100, of a battery provider that declares a state of charge Item. Absent for
     * anything else, and when the Item is missing, undefined or outside that range.
     */
    public Double soc;

    /** Whether the Item is missing or its state is not a usable power. */
    public boolean stale;
}
