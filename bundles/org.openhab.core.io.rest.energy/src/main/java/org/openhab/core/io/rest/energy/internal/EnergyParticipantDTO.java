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
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A DTO that is used on the REST API to describe an {@link EnergyParticipant}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Schema(name = "EnergyParticipant")
@NonNullByDefault
public record EnergyParticipantDTO(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {
                PROVIDER, CONSUMER }) String type,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Item with the power of a provider, or Item that controls a consumer") String itemName,
        @Schema(description = "Role of a provider, such as grid, pv or battery") @Nullable String role,
        @Schema(description = "Whether the Item of a provider counts the other way round to grid positive = export, production positive = producing, battery positive = charging") @Nullable Boolean invert,
        @Schema(description = "Item with the state of charge of a provider") @Nullable String socItemName,
        @Schema(description = "How a consumer is controlled, such as simple or controllable") @Nullable String profileType,
        @Schema(description = "Item with the power a consumer draws") @Nullable String measureItemName) {

    static final String PROVIDER = "provider";
    static final String CONSUMER = "consumer";

    static EnergyParticipantDTO of(EnergyParticipant participant) {
        return switch (participant) {
            case EnergyProvider provider -> new EnergyParticipantDTO(provider.id(), PROVIDER, provider.itemName(),
                    nameOf(provider), provider.invert(), provider.socItemName(), null, null);
            case EnergyConsumer consumer -> new EnergyParticipantDTO(consumer.id(), CONSUMER, consumer.itemName(), null,
                    null, null, consumer.profile().kind().names().getFirst(), consumer.measureItemName());
        };
    }

    /** Returns the role of a provider by the name a declaration uses. */
    static String nameOf(EnergyProvider provider) {
        return provider.role().names().getFirst();
    }
}
