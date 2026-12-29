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
package org.openhab.core.energy.spi;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;

/**
 * Everything one {@link EnergyParticipantSource} states at one moment. It never changes, so whoever reads it sees
 * a change of the source whole or not at all.
 *
 * @param participants the declared participants, one per id
 * @param blocked the participant ids the source has a declaration for that it cannot read, each with the name of the
 *            Item that carries the declaration, or the id again for a source that cannot tell. The registry leaves
 *            such a participant out instead of promoting a less authoritative declaration.
 * @param problems what is wrong with the declarations of the source. The registry lists them
 *            ({@link org.openhab.core.energy.EnergyParticipantRegistry#getProblems()}) and the console command
 *            {@code energy problems} prints the refused ones. The config status, and with it the reason the REST API
 *            gives for a blocked participant, knows the problems of the Item metadata only.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record DeclarationSnapshot(Collection<EnergyParticipant> participants, Map<String, String> blocked,
        List<DeclarationProblem> problems) {

    /** The snapshot of a source that states nothing. */
    public static final DeclarationSnapshot EMPTY = new DeclarationSnapshot(List.of(), Map.of(), List.of());

    /**
     * Copies what it is given.
     *
     * @throws IllegalArgumentException if two participants have the same id
     */
    public DeclarationSnapshot {
        participants = List.copyOf(participants);
        blocked = Map.copyOf(blocked);
        problems = List.copyOf(problems);
        Set<String> ids = new HashSet<>();
        for (EnergyParticipant participant : participants) {
            if (!ids.add(participant.id())) {
                throw new IllegalArgumentException("two participants have the id '" + participant.id() + "'");
            }
        }
    }

    /**
     * Creates the snapshot of a source that knows of no problem.
     *
     * @param participants the declared participants, one per id
     * @param blocked the participant ids the source has a declaration for that it cannot read, each with an Item name
     * @throws IllegalArgumentException if two participants have the same id
     */
    public DeclarationSnapshot(Collection<EnergyParticipant> participants, Map<String, String> blocked) {
        this(participants, blocked, List.of());
    }
}
