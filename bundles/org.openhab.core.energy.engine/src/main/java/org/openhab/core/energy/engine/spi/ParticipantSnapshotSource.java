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
package org.openhab.core.energy.engine.spi;

import java.util.Collection;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyParticipant;

/**
 * Where the engine gets the participants of a cycle from, whatever way they were declared. Without a source the
 * engine evaluates an empty site.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface ParticipantSnapshotSource {

    /**
     * Returns the participants that take part in the next cycle.
     *
     * @return the participants, possibly empty, never {@code null}
     */
    Collection<EnergyParticipant> getParticipants();
}
