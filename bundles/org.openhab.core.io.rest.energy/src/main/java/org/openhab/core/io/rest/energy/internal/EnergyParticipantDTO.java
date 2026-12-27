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
 * A resolved energy participant as the REST API reports it.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class EnergyParticipantDTO {

    public String id = "";

    public String label = "";

    public String equipmentName;

    public String type = "";

    /** The Item the participant is attached to: the power reading of a provider, the control Item of a consumer. */
    public String itemName = "";

    /**
     * The role of a provider: {@code grid}, {@code pv}, {@code battery}, {@code wind}, {@code generator} or
     * {@code producer}. Absent for a consumer.
     */
    public String role;

    /** The profile class of a consumer: {@code simple}, {@code controllable}, {@code mode} or {@code batch}. */
    public String profileType;

    public int priority;

    /** Whether the engine leaves the consumer alone. Absent for a provider. */
    public Boolean handsOff;

    /**
     * The charge mode a consumer declares: {@code auto}, {@code off}, {@code surplus}, {@code minsurplus} or
     * {@code fast}.
     */
    public String chargeMode;

    public String modeItemName;

    /** Whether a provider's device counts the opposite way round. Absent for a consumer. */
    public Boolean invert;

    /** The phases a consumer draws from, or the phases a provider has a reading Item for. */
    public List<Integer> phases = new ArrayList<>();

    public String controlItemName;

    public String measureItemName;

    public String socItemName;

    public String meterItemName;

    public String returnMeterItemName;

    /** How the effective declaration came to exist: {@code EXPLICIT}, {@code CONTRIBUTED} or {@code DISCOVERED}. */
    public String origin;

    public String sourceId;
}
