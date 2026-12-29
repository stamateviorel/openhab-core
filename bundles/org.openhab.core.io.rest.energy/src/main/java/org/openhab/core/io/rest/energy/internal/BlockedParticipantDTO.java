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
import org.openhab.core.energy.DeclarationProblem;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO that is used on the REST API to report a declaration that is refused.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "EnergyBlockedParticipant")
@NonNullByDefault
public record BlockedParticipantDTO(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Item that carries the declaration") String itemName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Why the declaration is refused, in English") String reason) {

    static BlockedParticipantDTO of(DeclarationProblem problem) {
        return new BlockedParticipantDTO(problem.itemName(), problem.message());
    }
}
