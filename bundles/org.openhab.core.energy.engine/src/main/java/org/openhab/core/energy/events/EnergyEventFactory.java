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
package org.openhab.core.energy.events;

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.events.AbstractEventFactory;
import org.openhab.core.events.Event;
import org.openhab.core.events.EventFactory;
import org.osgi.service.component.annotations.Component;

/**
 * Creates the two event types this bundle publishes, and re-creates them from a topic and a JSON
 * payload when they come back off the bus; without that, subscribers such as the {@code
 * org.openhab.core.energy.publish} package would receive an opaque payload.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
@Component(service = EventFactory.class, immediate = true)
public class EnergyEventFactory extends AbstractEventFactory {

    /** The topic one decision's outcome is published on, the participant id filling the placeholder. */
    public static final String DECISION_EVENT_TOPIC = "openhab/energy/{participantId}/decision";

    public static final String CYCLE_EVENT_TOPIC = "openhab/energy/engine/cycle";

    private static final Set<String> SUPPORTED_TYPES = Set.of(EnergyDecisionEvent.TYPE, EnergyCycleEvent.TYPE);

    public EnergyEventFactory() {
        super(SUPPORTED_TYPES);
    }

    @Override
    protected Event createEventByType(String eventType, String topic, String payload, @Nullable String source) {
        if (EnergyDecisionEvent.TYPE.equals(eventType)) {
            return new EnergyDecisionEvent(topic, payload, source,
                    deserializePayload(payload, EnergyDecisionDTO.class));
        }
        if (EnergyCycleEvent.TYPE.equals(eventType)) {
            return new EnergyCycleEvent(topic, payload, source, deserializePayload(payload, EnergyCycleDTO.class));
        }
        throw new IllegalArgumentException("The event type '" + eventType + "' is not supported by this factory.");
    }

    public static EnergyDecisionEvent createDecisionEvent(EnergyDecisionDTO decision) {
        String topic = DECISION_EVENT_TOPIC.replace("{participantId}", decision.participantId);
        return new EnergyDecisionEvent(topic, serializePayload(decision), null, decision);
    }

    public static EnergyCycleEvent createCycleEvent(EnergyCycleDTO cycle) {
        return new EnergyCycleEvent(CYCLE_EVENT_TOPIC, serializePayload(cycle), null, cycle);
    }
}
