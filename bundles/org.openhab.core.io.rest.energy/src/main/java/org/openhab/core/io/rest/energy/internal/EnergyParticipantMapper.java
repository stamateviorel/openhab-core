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
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * Maps participants to their REST representation.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class EnergyParticipantMapper {

    static final String PROVIDER = "provider";
    static final String CONSUMER = "consumer";

    private EnergyParticipantMapper() {
    }

    static EnergyParticipantDTO map(ParticipantDeclaration declaration, ParticipantLabel label) {
        EnergyParticipant participant = declaration.participant();
        EnergyParticipantDTO dto = new EnergyParticipantDTO();
        dto.id = participant.id();
        dto.itemName = participant.itemName();
        dto.label = label.label();
        dto.equipmentName = label.equipmentName();
        dto.priority = participant.priority();
        dto.origin = declaration.origin().name();
        dto.sourceId = declaration.sourceId();
        if (participant instanceof EnergyProvider provider) {
            dto.type = PROVIDER;
            dto.role = provider.role().names().get(0);
            dto.invert = provider.invert();
            dto.controlItemName = provider.controlItemName();
            dto.socItemName = provider.socItemName();
            dto.meterItemName = provider.meterItemName();
            dto.returnMeterItemName = provider.returnMeterItemName();
            dto.phases.addAll(provider.phaseItemNames().keySet());
        } else if (participant instanceof EnergyConsumer consumer) {
            dto.type = CONSUMER;
            dto.profileType = consumer.profile().kind().names().get(0);
            dto.handsOff = consumer.handsOff();
            dto.chargeMode = consumer.chargeMode().key();
            dto.modeItemName = consumer.modeItemName();
            dto.controlItemName = consumer.itemName();
            dto.measureItemName = consumer.measureItemName();
            dto.meterItemName = consumer.meterItemName();
            dto.phases.addAll(consumer.phases().stream().sorted().toList());
        }
        return dto;
    }
}
