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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO that is used on the REST API to list what takes part in energy management.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "EnergyParticipants")
@NonNullByDefault
public record EnergyParticipantsDTO(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<EnergyParticipantDTO> participants,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The declarations that are refused and therefore not used") List<BlockedParticipantDTO> blocked) {
}
