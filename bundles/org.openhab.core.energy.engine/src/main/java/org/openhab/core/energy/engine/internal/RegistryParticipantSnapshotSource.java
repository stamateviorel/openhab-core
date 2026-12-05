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
package org.openhab.core.energy.engine.internal;

import java.util.Collection;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.engine.spi.ParticipantSnapshotSource;
import org.openhab.core.energy.spi.EnergyParticipantRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

/**
 * Feeds the engine from the participant registry - the whole coupling between the engine spine and
 * the declaration mechanism, in one delegating call. It exists as a separate component on purpose.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = ParticipantSnapshotSource.class)
public class RegistryParticipantSnapshotSource implements ParticipantSnapshotSource {

    private final EnergyParticipantRegistry registry;

    /** Creates the source. */
    @Activate
    public RegistryParticipantSnapshotSource(@Reference EnergyParticipantRegistry registry) {
        this.registry = registry;
    }

    @Override
    public Collection<EnergyParticipant> getParticipants() {
        return registry.getParticipants();
    }
}
