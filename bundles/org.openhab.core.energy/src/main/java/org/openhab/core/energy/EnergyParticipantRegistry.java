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
package org.openhab.core.energy;

import java.util.Collection;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * The single place to ask which energy participants exist. The answer changes when a declaration does and nobody is
 * told, so ask again instead of keeping it.
 * <p>
 * The {@code getParticipants()} family returns the effective participants, one per id. They are resolved by origin
 * rank, then by the ranking the source states
 * ({@link org.openhab.core.energy.spi.EnergyParticipantSource#getServiceRanking()}), then by source id; the OSGi
 * {@code service.ranking} property is not read. A source can also block an id whose declaration it cannot read. A
 * source the site did not enable is not part of the registry: its declarations are neither listed nor resolved.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantRegistry {

    /** Returns the effective participants in the order of their ids, one per id. */
    Collection<EnergyParticipant> getParticipants();

    /**
     * Returns the effective participant with the given id.
     *
     * @param participantId the participant id
     */
    @Nullable
    EnergyParticipant getParticipant(String participantId);

    /** Returns the effective providers in the order of their ids. */
    Collection<EnergyProvider> getProviders();

    /** Returns the effective consumers in {@link EnergyConsumer#PRIORITY_ORDER}. */
    List<EnergyConsumer> getConsumers();

    /** Returns every declaration of the enabled sources, effective or not, in the order of their UIDs. */
    Collection<ParticipantDeclaration> getAll();

    /**
     * Returns the declaration a participant is currently taken from.
     *
     * @param participantId the participant id
     */
    @Nullable
    ParticipantDeclaration getEffectiveDeclaration(String participantId);

    /**
     * Returns every declaration of a participant, from the most to the least authoritative.
     *
     * @param participantId the participant id
     */
    List<ParticipantDeclaration> getDeclarations(String participantId);

    /**
     * Returns the participants that are left out because a declaration cannot be read, in the order of their ids. An id
     * with an effective declaration is not among them. This includes what a source the site did not enable blocks.
     */
    List<BlockedParticipant> getBlockedParticipants();

    /**
     * Returns what is wrong with the declarations, in the order of the Item names. This includes the declarations of a
     * source the site did not enable.
     */
    List<DeclarationProblem> getProblems();
}
