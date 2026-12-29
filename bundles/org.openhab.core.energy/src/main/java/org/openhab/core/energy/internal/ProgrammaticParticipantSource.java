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
package org.openhab.core.energy.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyParticipantContributor;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Declaration mechanism (b): participants described programmatically, by an add-on or a user script.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { EnergyParticipantSource.class, EnergyParticipantContributor.class })
public class ProgrammaticParticipantSource implements EnergyParticipantSource, EnergyParticipantContributor {

    /** The id under which this source is enabled and ordered in the registry configuration. */
    public static final String SOURCE_ID = "programmatic";

    private final Logger logger = LoggerFactory.getLogger(ProgrammaticParticipantSource.class);

    /**
     * Every statement made about a participant, by participant id and then by contributor id ascending, so that the
     * first entry of the inner map is the effective one. No inner map is empty. Guarded by this.
     */
    private final Map<String, NavigableMap<String, EnergyParticipant>> statementsByParticipantId = new TreeMap<>();

    private volatile DeclarationSnapshot snapshot = DeclarationSnapshot.EMPTY;

    /** Withdraws every contribution, so that stopping the framework does not leave participants behind. */
    @Deactivate
    protected synchronized void deactivate() {
        statementsByParticipantId.clear();
        publish();
    }

    @Override
    public String getSourceId() {
        return SOURCE_ID;
    }

    @Override
    public DeclarationSnapshot getSnapshot() {
        return snapshot;
    }

    @Override
    public synchronized boolean declare(String contributorId, EnergyParticipant participant) {
        String contributor = requireContributorId(contributorId);
        NavigableMap<String, EnergyParticipant> statements = Objects
                .requireNonNull(statementsByParticipantId.computeIfAbsent(participant.id(), id -> new TreeMap<>()));
        statements.put(contributor, participant);
        publish();
        logger.debug("Contributor '{}' declares energy participant '{}'", contributor, participant.id());
        return contributor.equals(statements.firstKey());
    }

    @Override
    public synchronized boolean withdraw(String contributorId, String participantId) {
        boolean withdrawn = remove(requireContributorId(contributorId), participantId);
        publish();
        return withdrawn;
    }

    @Override
    public synchronized int withdrawAll(String contributorId) {
        String contributor = requireContributorId(contributorId);
        int count = 0;
        for (String participantId : List.copyOf(statementsByParticipantId.keySet())) {
            if (remove(contributor, participantId)) {
                count++;
            }
        }
        publish();
        logger.debug("Contributor '{}' withdrew {} energy participants", contributor, count);
        return count;
    }

    @Override
    public synchronized Collection<EnergyParticipant> getContributions(String contributorId) {
        String contributor = requireContributorId(contributorId);
        Collection<EnergyParticipant> contributions = new ArrayList<>();
        for (NavigableMap<String, EnergyParticipant> statements : statementsByParticipantId.values()) {
            EnergyParticipant contributed = statements.get(contributor);
            if (contributed != null) {
                contributions.add(contributed);
            }
        }
        return contributions;
    }

    /** Returns the contributor whose statement about a participant is the effective one. */
    @Nullable
    String getContributor(String participantId) {
        List<String> contributors = getContributors(participantId);
        return contributors.isEmpty() ? null : contributors.getFirst();
    }

    /** Returns every contributor that has made a statement about a participant, effective one first. */
    synchronized List<String> getContributors(String participantId) {
        NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
        return statements == null ? List.of() : List.copyOf(statements.keySet());
    }

    private boolean remove(String contributor, String participantId) {
        NavigableMap<String, EnergyParticipant> statements = statementsByParticipantId.get(participantId);
        if (statements == null || statements.remove(contributor) == null) {
            return false;
        }
        if (statements.isEmpty()) {
            statementsByParticipantId.remove(participantId);
        }
        return true;
    }

    private void publish() {
        DeclarationSnapshot current = new DeclarationSnapshot(statementsByParticipantId.values().stream()
                .map(statements -> statements.firstEntry().getValue()).toList(), Map.of());
        if (!snapshot.equals(current)) {
            snapshot = current;
        }
    }

    private static String requireContributorId(String contributorId) {
        String trimmed = contributorId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("contributorId must not be blank");
        }
        return trimmed;
    }
}
