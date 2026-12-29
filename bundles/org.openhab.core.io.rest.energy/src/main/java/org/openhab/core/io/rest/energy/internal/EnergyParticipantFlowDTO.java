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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO that is used on the REST API to report the present power of one participant.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "EnergyParticipantFlow")
@NonNullByDefault
public record EnergyParticipantFlowDTO(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {
                EnergyParticipantDTO.PROVIDER, EnergyParticipantDTO.CONSUMER }) String type,
        @Schema(description = "Role of a provider, such as grid, pv or battery") @Nullable String role,
        @Schema(description = "Item the power is read from, absent for a consumer that declares none") @Nullable String itemName,
        @Schema(description = "Power in watts: grid positive = export, production positive = producing, battery positive = charging, consumer positive = consuming. Absent when it is not known") @Nullable Double watts,
        @Schema(description = "State of charge in percent, absent when it is not known") @Nullable Double soc,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Whether there is an Item to read the power from, but it does not exist or its state is not a power") boolean stale) {
}
