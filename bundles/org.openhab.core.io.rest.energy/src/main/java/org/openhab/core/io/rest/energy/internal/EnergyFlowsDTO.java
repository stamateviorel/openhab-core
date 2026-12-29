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
import org.eclipse.jdt.annotation.Nullable;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO that is used on the REST API to report the present power of the site and of every participant.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "EnergyFlows")
@NonNullByDefault
public record EnergyFlowsDTO(
        @Schema(description = "Grid power in watts, positive = export. Like every total it adds up the participants of this answer, and it is absent when there is none or a reading is missing") @Nullable Double grid,
        @Schema(description = "Solar production in watts") @Nullable Double pv,
        @Schema(description = "Battery power in watts, positive = charging") @Nullable Double battery,
        @Schema(description = "Production other than solar in watts") @Nullable Double production,
        @Schema(description = "What the site consumes in watts, the declared consumers included: pv + production - battery - grid. Absent without a grid, when the reading of any provider is missing, or while a declaration is refused") @Nullable Double house,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<EnergyParticipantFlowDTO> participants) {
}
