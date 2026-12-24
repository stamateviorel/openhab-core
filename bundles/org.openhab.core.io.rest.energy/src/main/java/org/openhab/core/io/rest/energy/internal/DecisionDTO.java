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

import org.openhab.core.energy.events.dto.EnergyDecisionDTO;

/**
 * A decision of the last cycle, with the label of the participant it steers.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class DecisionDTO extends EnergyDecisionDTO {

    /** The label of the participant's Equipment, else of its Item, else the participant id when it is gone. */
    public String participantLabel = "";

    DecisionDTO(EnergyDecisionDTO source, String participantLabel) {
        participantId = source.participantId;
        algorithmId = source.algorithmId;
        priority = source.priority;
        kind = source.kind;
        status = source.status;
        action = source.action;
        trimmedFrom = source.trimmedFrom;
        reason = source.reason;
        reasonCode = source.reasonCode;
        reasonParams = source.reasonParams;
        cycle = source.cycle;
        shadow = source.shadow;
        this.participantLabel = participantLabel;
    }
}
