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

import java.util.Map;

import org.openhab.core.energy.events.EnergyDecisionEvent;

/**
 * The payload of an {@link EnergyDecisionEvent}: one decision and what the cycle did with it.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyDecisionDTO {

    /** The participant the decision addresses. */
    public String participantId;

    /** The algorithm that proposed it. */
    public String algorithmId;

    /** The strength of the proposal, lower is stronger. */
    public int priority;

    /** Why it was proposed, the name of its decision kind. */
    public String kind;

    /** What became of it, one of the engine's outcome names. */
    public String status;

    /** The action as it ended up, rendered. */
    public String action;

    /** The action as proposed, rendered, when it was trimmed to fit an electrical limit; otherwise {@code null}. */
    public String trimmedFrom;

    /** Why, in words. Never empty. */
    public String reason;

    /**
     * A stable, machine-readable name for the reason, such as {@code SURPLUS_SETPOINT}, so that a user interface can
     * word it itself; {@code null} when the algorithm gives none. {@code reason} stays the text to show otherwise.
     */
    public String reasonCode;

    /**
     * The figures behind the reason, keyed by name, such as {@code surplusW} or {@code priceNow}; {@code null} when
     * there are none. Watts end in {@code W}, amperes in {@code A}, energy in {@code KWh}, durations in {@code S};
     * prices are per kWh in the currency of the price plane; instants are ISO-8601 strings.
     */
    public Map<String, Object> reasonParams;

    /** The instant of the snapshot the deciding cycle ran against, ISO-8601. */
    public String cycle;

    /** Whether the cycle ran in shadow mode. */
    public boolean shadow;

    /** Creates an empty DTO. */
    public EnergyDecisionDTO() {
        participantId = "";
        algorithmId = "";
        kind = "";
        status = "";
        action = "";
        reason = "";
        cycle = "";
    }
}
