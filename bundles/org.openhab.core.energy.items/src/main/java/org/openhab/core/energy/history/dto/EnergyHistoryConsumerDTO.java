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
 * A consumer with figures in the history.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistoryConsumerDTO {

    /** The participant id, the key of the consumer figures. */
    public String id = "";

    /** The name of the consumer's Item, until a caller replaces it with a label for people. */
    public String label = "";

    /** The name of the semantic Equipment the participant's Item belongs to; set by callers that resolve it. */
    public String equipmentName;

    /** The meter or measurement Item the figures are computed from. */
    public String itemName = "";
}
