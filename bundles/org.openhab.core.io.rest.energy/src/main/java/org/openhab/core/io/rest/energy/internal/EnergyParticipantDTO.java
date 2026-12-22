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

    /** The participant id. */
    public String id = "";

    /** The label of the participant's Equipment, else of its Item, else the Item name. */
    public String label = "";

    /** The name of the semantic Equipment the participant's Item belongs to, where it belongs to one. */
    public String equipmentName;

    /** {@code provider} or {@code consumer}. */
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

    /** The priority on the site-wide scale, lower is better. */
    public int priority;

    /** Whether the engine leaves the consumer alone. Absent for a provider. */
    public Boolean handsOff;

    /**
     * The charge mode a consumer declares: {@code auto}, {@code off}, {@code surplus}, {@code minsurplus} or
     * {@code fast}.
     */
    public String chargeMode;

    /** The Item switching a consumer's charge mode at runtime, where one is declared. */
    public String modeItemName;

    /** Whether a provider's device counts the opposite way round. Absent for a consumer. */
    public Boolean invert;

    /** The phases a consumer draws from, or the phases a provider has a reading Item for. */
    public List<Integer> phases = new ArrayList<>();

    /** The Item accepting a setpoint, where one is declared. */
    public String controlItemName;

    /** The Item holding a consumer's own power measurement, where one is declared. */
    public String measureItemName;

    /** The Item holding a provider's state of charge, where one is declared. */
    public String socItemName;

    /** The Item holding the cumulative energy of a provider (imported, produced, charged) or of a consumer. */
    public String meterItemName;

    /** The Item holding the cumulative energy a provider returned (exported, discharged), where one is declared. */
    public String returnMeterItemName;

    /** How the effective declaration came to exist: {@code EXPLICIT}, {@code CONTRIBUTED} or {@code DISCOVERED}. */
    public String origin;

    /** The id of the source the effective declaration is taken from. */
    public String sourceId;
}
