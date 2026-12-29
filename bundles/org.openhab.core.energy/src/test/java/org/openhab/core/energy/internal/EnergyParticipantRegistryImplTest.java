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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.BlockedParticipant;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;

/**
 * Tests the aggregation seam: several declaration mechanisms coexisting, a configurable answer to which of them is
 * authoritative, and a site that keeps working when one of them goes away.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyParticipantRegistryImplTest {

    private static final EnergyConsumer HEATING = EnergyConsumer.of("heating", "Heating_Switch", SimpleProfile.plain(),
            1);
    private static final EnergyConsumer BOILER = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 2);
    private static final EnergyConsumer HEATING_AS_CONTRIBUTED = EnergyConsumer.of("heating", "Heating_Switch",
            SimpleProfile.plain(), 9);
    private static final EnergyProvider GRID = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);

    private @NonNullByDefault({}) EnergyParticipantRegistryImpl registry;
    private @NonNullByDefault({}) TestSource explicitSource;
    private @NonNullByDefault({}) TestSource contributedSource;

    /**
     * Stands in for any source a maintainer might pick: it is the mechanism-neutral SPI and nothing else.
     */
    private static final class TestSource implements EnergyParticipantSource {

        private final String sourceId;
        private final DeclarationOrigin origin;
        private final int serviceRanking;
        private final Map<String, EnergyParticipant> participants = new HashMap<>();
        private final Map<String, String> blocked = new HashMap<>();
        private volatile DeclarationSnapshot snapshot = DeclarationSnapshot.EMPTY;

        TestSource(String sourceId, DeclarationOrigin origin) {
            this(sourceId, origin, 0);
        }

        TestSource(String sourceId, DeclarationOrigin origin, int serviceRanking) {
            this.sourceId = sourceId;
            this.origin = origin;
            this.serviceRanking = serviceRanking;
        }

        @Override
        public String getSourceId() {
            return sourceId;
        }

        @Override
        public DeclarationOrigin getOrigin() {
            return origin;
        }

        @Override
        public int getServiceRanking() {
            return serviceRanking;
        }

        @Override
        public DeclarationSnapshot getSnapshot() {
            return snapshot;
        }

        synchronized void declare(EnergyParticipant participant) {
            participants.put(participant.id(), participant);
            snapshot = new DeclarationSnapshot(participants.values(), blocked);
        }

        synchronized void withdraw(String participantId) {
            participants.remove(participantId);
            snapshot = new DeclarationSnapshot(participants.values(), blocked);
        }

        synchronized void block(String participantId) {
            participants.remove(participantId);
            blocked.put(participantId, participantId);
            snapshot = new DeclarationSnapshot(participants.values(), blocked);
        }

        /** Declares what a corrected declaration says and lifts its block, as one change. */
        synchronized void correct(EnergyParticipant participant) {
            participants.put(participant.id(), participant);
            blocked.remove(participant.id());
            snapshot = new DeclarationSnapshot(participants.values(), blocked);
        }

        synchronized void unblock(String participantId) {
            blocked.remove(participantId);
            snapshot = new DeclarationSnapshot(participants.values(), blocked);
        }
    }

    private static Map<String, @Nullable Object> configuration(String key, Object value) {
        Map<String, @Nullable Object> configuration = new HashMap<>();
        configuration.put(key, value);
        return configuration;
    }

    private static List<String> idsOf(Iterable<? extends EnergyParticipant> participants) {
        List<String> ids = new ArrayList<>();
        participants.forEach(participant -> ids.add(participant.id()));
        return ids;
    }

    @BeforeEach
    public void setup() {
        registry = new EnergyParticipantRegistryImpl(Map.of());
        explicitSource = new TestSource("metadata", DeclarationOrigin.EXPLICIT);
        contributedSource = new TestSource("binding", DeclarationOrigin.CONTRIBUTED);
    }

    /**
     * Requirement: Runtime contribution - a source that appears while the framework runs brings its participants
     * with it, with no core change and no restart.
     */
    @Test
    public void participantsOfSeveralSourcesCoexist() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        assertThat(idsOf(registry.getParticipants()), containsInAnyOrder("heating", "grid"));
        assertThat(idsOf(registry.getProviders()), contains("grid"));
        assertThat(idsOf(registry.getConsumers()), contains("heating"));
    }

    /**
     * Scenario: Script-contributed consumer - a declaration made after the source is already registered is visible
     * immediately, exactly like one that was there from the start.
     */
    @Test
    public void aDeclarationMadeAfterRegistrationIsVisibleImmediately() {
        registry.addSource(contributedSource);
        assertThat(registry.getParticipants(), is(empty()));

        contributedSource.declare(BOILER);

        assertThat(idsOf(registry.getParticipants()), contains("boiler"));
    }

    /**
     * Requirement: Deterministic resolution between contributors - explicit metadata beats a contributed
     * declaration, which is kept rather than dropped.
     */
    @Test
    public void anExplicitDeclarationWinsOverAContributedOne() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        assertThat(registry.getAll(), hasSize(2));
        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("metadata"));
        assertThat(registry.getDeclarations("heating").stream().map(ParticipantDeclaration::sourceId).toList(),
                contains("metadata", "binding"));
    }

    /**
     * Scenario: A second declaration is a further statement, not a second participant - the site keeps exactly one
     * participant, the metadata wins wherever the two disagree, and no error is raised.
     */
    @Test
    public void aSecondDeclarationOfOneIdentityIsAFurtherStatementAndNeverAnError() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));

        explicitSource.declare(HEATING);
        registry.addSource(explicitSource);

        assertThat("one participant, two statements", idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getDeclarations("heating"), hasSize(2));
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    /**
     * Scenario: An add-on and a user script declare the same participant - two contributed statements break their
     * tie on the ranking each source states, so registering them in either order produces the same participant.
     */
    @Test
    public void tiesBetweenContributedDeclarationsBreakOnServiceRanking() {
        TestSource lowRanked = new TestSource("aaa-addon", DeclarationOrigin.CONTRIBUTED, 5);
        TestSource highRanked = new TestSource("zzz-script", DeclarationOrigin.CONTRIBUTED, 50);
        lowRanked.declare(HEATING_AS_CONTRIBUTED);
        highRanked.declare(HEATING);

        registry.addSource(lowRanked);
        registry.addSource(highRanked);
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("zzz-script"));

        // the same two sources, registered the other way round on a restart
        EnergyParticipantRegistryImpl restarted = new EnergyParticipantRegistryImpl(Map.of());
        restarted.addSource(highRanked);
        restarted.addSource(lowRanked);

        assertThat("registration order is not load-bearing",
                Objects.requireNonNull(restarted.getEffectiveDeclaration("heating")).sourceId(), is("zzz-script"));
    }

    /**
     * The ranking never lets a contributed declaration outrank explicit metadata: origin is the first term of the
     * chain, and the chain is fixed rather than configured.
     */
    @Test
    public void serviceRankingNeverLiftsAContributionOverExplicitMetadata() {
        TestSource loudContributor = new TestSource("binding", DeclarationOrigin.CONTRIBUTED, 1000);
        loudContributor.declare(HEATING_AS_CONTRIBUTED);
        explicitSource.declare(HEATING);
        registry.addSource(loudContributor);
        registry.addSource(explicitSource);

        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("metadata"));
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    /**
     * Scenario: A contributor leaves and comes back - the outcome is the one it was before that contributor left.
     */
    @Test
    public void aContributorThatLeavesAndComesBackRestoresTheSameOutcome() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));

        registry.removeSource(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));

        registry.addSource(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    /**
     * Requirement: Multiple contributors, user selection - a source the user did not select changes nothing.
     */
    @Test
    public void onlySelectedSourcesAreUsed() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, "metadata"));

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getParticipant("grid"), is(nullValue()));
        assertThat(registry.getAll(), hasSize(1));
    }

    /**
     * Requirement: Graceful degradation on contributor loss - losing the authoritative source falls back to the
     * declaration that was being shadowed rather than losing the participant.
     */
    @Test
    public void theShadowedDeclarationTakesOverWhenItsSourceDisappears() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        registry.removeSource(explicitSource);

        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
        assertThat(Objects.requireNonNull(registry.getEffectiveDeclaration("heating")).sourceId(), is("binding"));
    }

    /** A block withdraws the source's own declaration and hides the contributed one instead of promoting it. */
    @Test
    public void aMalformedExplicitDeclarationBlocksTheParticipantInsteadOfPromotingTheContributedOne() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        explicitSource.block("heating");

        assertThat("the participant is left out, not taken over by somebody else", registry.getParticipant("heating"),
                is(nullValue()));
        assertThat(idsOf(registry.getParticipants()), is(empty()));
        assertThat("only the contributed statement is still on file", registry.getDeclarations("heating"),
                contains(new ParticipantDeclaration("binding", HEATING_AS_CONTRIBUTED, DeclarationOrigin.CONTRIBUTED)));
    }

    @Test
    public void aSourceThatMakesANewSnapshotForEveryCallIsFollowed() {
        Set<String> blocks = new HashSet<>(Set.of("heating"));
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn("fresh");
        when(source.getOrigin()).thenReturn(DeclarationOrigin.EXPLICIT);
        when(source.getSnapshot()).thenAnswer(invocation -> new DeclarationSnapshot(List.of(),
                blocks.stream().collect(Collectors.toMap(id -> id, id -> id))));
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        contributedSource.declare(GRID);
        registry.addSource(source);
        registry.addSource(contributedSource);
        assertThat(idsOf(registry.getParticipants()), contains("grid"));

        blocks.remove("heating");
        blocks.add("grid");

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
    }

    @Test
    public void theResultIsKeptUntilASourceHandsOutAnotherSnapshot() {
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);
        Collection<ParticipantDeclaration> first = registry.getAll();

        assertThat(registry.getAll(), is(sameInstance(first)));

        explicitSource.declare(HEATING);

        assertThat(registry.getAll(), hasSize(2));
    }

    @Test
    public void theProblemsOfEverySourceAreListedByItemNameEvenOfOneThatIsNotEnabled() {
        DeclarationProblem boiler = new DeclarationProblem("Boiler_Switch", true, "unknown profile 'unicycle'");
        DeclarationProblem pump = new DeclarationProblem("Pool_Pump", false, "unknown key 'typo' is ignored");
        for (DeclarationProblem problem : List.of(pump, boiler)) {
            EnergyParticipantSource source = mock(EnergyParticipantSource.class);
            when(source.getSourceId()).thenReturn("source-of-" + problem.itemName());
            when(source.getOrigin()).thenReturn(DeclarationOrigin.CONTRIBUTED);
            when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(), Map.of(), List.of(problem)));
            registry.addSource(source);
        }
        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, "source-of-Pool_Pump"));

        assertThat(registry.getProblems(), contains(boiler, pump));
    }

    /** A participant that another source declares more authoritatively is in effect, so it is not left out. */
    @Test
    public void whatIsBlockedIsListedByIdWithoutWhatIsInEffect() {
        contributedSource.block("pool");
        contributedSource.block("heating");
        contributedSource.block("boiler");
        explicitSource.declare(HEATING);
        registry.addSource(contributedSource);
        registry.addSource(explicitSource);

        assertThat(registry.getBlockedParticipants(),
                contains(new BlockedParticipant("boiler", "boiler", List.of("binding")),
                        new BlockedParticipant("pool", "pool", List.of("binding"))));

        contributedSource.unblock("boiler");

        assertThat(registry.getBlockedParticipants(),
                contains(new BlockedParticipant("pool", "pool", List.of("binding"))));
    }

    @Test
    public void anIdThatSeveralSourcesBlockIsListedOnceWithTheItemOfTheMetadata() {
        for (String sourceId : List.of("script", "metadata", "binding")) {
            registry.addSource(sourceThatBlocks(sourceId, "boiler", "Item_Of_" + sourceId));
        }

        assertThat(registry.getBlockedParticipants(), contains(
                new BlockedParticipant("boiler", "Item_Of_metadata", List.of("script", "metadata", "binding"))));
    }

    @Test
    public void whatASourceThatIsNotEnabledBlocksIsListedToo() {
        registry.addSource(sourceThatBlocks("script", "boiler", "Boiler_Switch"));
        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, "metadata"));

        assertThat(registry.getBlockedParticipants(),
                contains(new BlockedParticipant("boiler", "Boiler_Switch", List.of("script"))));
    }

    @Test
    public void aSourceThatFailsDoesNotKeepTheBlockedParticipantsFromBeingListed() {
        EnergyParticipantSource failing = sourceThatBlocks("failing", "boiler", "Boiler_Switch");
        when(failing.getSnapshot()).thenThrow(new IllegalStateException("a source that fails"));
        contributedSource.block("pool");
        registry.addSource(failing);
        registry.addSource(contributedSource);

        assertThat(registry.getBlockedParticipants(),
                contains(new BlockedParticipant("pool", "pool", List.of("binding"))));
    }

    private static EnergyParticipantSource sourceThatBlocks(String sourceId, String participantId, String itemName) {
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn(sourceId);
        when(source.getOrigin()).thenReturn(DeclarationOrigin.CONTRIBUTED);
        when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(), Map.of(participantId, itemName)));
        return source;
    }

    @Test
    public void aSnapshotCannotHoldTwoParticipantsWithOneId() {
        assertThrows(IllegalArgumentException.class,
                () -> new DeclarationSnapshot(List.of(HEATING, HEATING_AS_CONTRIBUTED), Map.of()));
    }

    @Test
    public void aSnapshotDoesNotFollowTheCollectionsItWasMadeOf() {
        List<EnergyParticipant> participants = new ArrayList<>(List.of(HEATING));
        Map<String, String> blocked = new HashMap<>(Map.of("grid", "Grid_Power"));
        DeclarationSnapshot snapshot = new DeclarationSnapshot(participants, blocked);

        participants.clear();
        blocked.clear();

        assertThat(snapshot.participants(), contains(HEATING));
        assertThat(snapshot.blocked(), is(Map.of("grid", "Grid_Power")));
    }

    /**
     * Requirement scenario: <em>The block lifts when the declaration is fixed</em> - the contributed statement
     * resumes its ranked place beneath the corrected one, with nothing to acknowledge and nothing to restart.
     */
    @Test
    public void theBlockLiftsWhenTheDeclarationIsFixed() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);
        explicitSource.block("heating");
        assertThat(registry.getParticipant("heating"), is(nullValue()));

        explicitSource.unblock("heating");
        explicitSource.declare(HEATING);

        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(registry.getDeclarations("heating").stream().map(ParticipantDeclaration::sourceId).toList(),
                contains("metadata", "binding"));
    }

    /**
     * A block reaches only statements that are not strictly more authoritative than it. An add-on that cannot read
     * its own declaration therefore cannot disable a site's explicit one.
     */
    @Test
    public void aContributedBlockCannotDisableAnExplicitDeclaration() {
        explicitSource.declare(HEATING);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        contributedSource.block("heating");

        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    /**
     * Two equally authoritative statements, one of them unreadable, resolve to "nothing happens". The alphabetical
     * source-id clause that makes the precedence chain total decides which of two <em>readable</em> statements is
     * effective; it has no business deciding whether a device is steered at all.
     */
    @Test
    public void anEquallyAuthoritativeBlockStopsTheParticipant() {
        TestSource other = new TestSource("aaa-addon", DeclarationOrigin.CONTRIBUTED);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(contributedSource);
        registry.addSource(other);

        other.block("heating");

        assertThat(registry.getParticipant("heating"), is(nullValue()));
    }

    /**
     * A source that goes away takes its blocks with it, because a block is a statement it is making. Losing a
     * contributor is the <em>graceful degradation</em> case and stays exactly as it was.
     */
    @Test
    public void aBlockDisappearsWithTheSourceThatHeldIt() {
        explicitSource.declare(HEATING);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);
        explicitSource.block("heating");

        registry.removeSource(explicitSource);

        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
    }

    /**
     * Requirement: Runtime contribution - unregistering a contributor takes exactly its participants out.
     */
    @Test
    public void unregisteringASourceRemovesItsParticipants() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        registry.removeSource(contributedSource);

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getDeclarations("grid"), is(empty()));
    }

    @Test
    public void withdrawingOneDeclarationLeavesTheRest() {
        explicitSource.declare(HEATING);
        explicitSource.declare(BOILER);
        registry.addSource(explicitSource);

        explicitSource.withdraw("boiler");

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
    }

    /**
     * Scenario: Two consumers, limited surplus - the allocation order does not depend on incidental iteration order.
     */
    @Test
    public void consumersComeBackInPriorityOrder() {
        explicitSource.declare(BOILER);
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        assertThat(idsOf(registry.getConsumers()), contains("heating", "boiler"));
    }

    @Test
    public void anUndeclaredParticipantIsSimplyAbsent() {
        registry.addSource(explicitSource);

        assertThat(registry.getParticipant("nothing"), is(nullValue()));
        assertThat(registry.getEffectiveDeclaration("nothing"), is(nullValue()));
        assertThat(registry.getDeclarations("nothing"), is(empty()));
    }

    @Test
    public void changingTheEnabledSourcesFiltersEveryView() {
        explicitSource.declare(HEATING);
        contributedSource.declare(GRID);
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);

        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, "metadata"));

        assertThat(idsOf(registry.getParticipants()), contains("heating"));
        assertThat(registry.getAll(), hasSize(1));
        assertThat(registry.getDeclarations("grid"), is(empty()));
        assertThat(registry.getParticipant("grid"), is(nullValue()));

        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, ""));

        assertThat(idsOf(registry.getParticipants()), contains("grid", "heating"));
    }

    @Test
    public void aBlockTakesEffectOnTheNextRead() {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(contributedSource);
        registry.addSource(explicitSource);
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));

        explicitSource.block("heating");
        assertThat(registry.getParticipant("heating"), is(nullValue()));

        explicitSource.unblock("heating");
        assertThat(registry.getParticipant("heating"), is(HEATING_AS_CONTRIBUTED));
    }

    @Test
    public void participantsComeBackInIdOrder() {
        explicitSource.declare(HEATING);
        explicitSource.declare(BOILER);
        contributedSource.declare(GRID);
        registry.addSource(contributedSource);
        registry.addSource(explicitSource);

        assertThat(idsOf(registry.getParticipants()), contains("boiler", "grid", "heating"));
    }

    @Test
    public void whatASourceThatIsNotEnabledDeclaresLaterIsHiddenToo() {
        registry.addSource(explicitSource);
        registry.addSource(contributedSource);
        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, explicitSource.getSourceId()));

        contributedSource.declare(GRID);

        assertThat(registry.getAll(), is(empty()));
        assertThat(registry.getEffectiveDeclaration("grid"), is(nullValue()));
        assertThat(registry.getDeclarations("grid"), is(empty()));
    }

    @Test
    public void changesFromSeveralThreadsLeaveTheRegistryWithWhatTheSourceDeclares() throws InterruptedException {
        registry.addSource(explicitSource);
        int threads = 4;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            for (int thread = 0; thread < threads; thread++) {
                String id = "device" + thread % 2;
                executor.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    for (int round = 0; round < 500; round++) {
                        explicitSource.declare(EnergyConsumer.of(id, id + "_Switch", SimpleProfile.plain(), round));
                        explicitSource.withdraw(id);
                    }
                    explicitSource.declare(EnergyConsumer.of(id, id + "_Switch", SimpleProfile.plain(), 1));
                });
            }
            start.countDown();
        } finally {
            executor.shutdown();
        }
        assertThat(executor.awaitTermination(30, TimeUnit.SECONDS), is(true));

        assertThat(registry.getAll(), hasSize(2));
        assertThat(registry.getParticipants(),
                containsInAnyOrder(explicitSource.getSnapshot().participants().toArray(EnergyParticipant[]::new)));
    }

    @Test
    public void aSecondSourceWithASourceIdInUseIsIgnored() {
        TestSource second = new TestSource("metadata", DeclarationOrigin.CONTRIBUTED);
        second.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);

        registry.addSource(second);

        assertThat(registry.getAll(), is(empty()));

        registry.removeSource(second);
        explicitSource.declare(HEATING);

        assertThat(registry.getParticipant("heating"), is(HEATING));
    }

    @Test
    public void aSecondSourceWhoseIdDiffersOnlyInSurroundingSpacesIsIgnored() {
        TestSource second = new TestSource(" metadata ", DeclarationOrigin.CONTRIBUTED);
        second.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(explicitSource);

        registry.addSource(second);

        assertThat(registry.getAll(), is(empty()));
    }

    @Test
    public void theBlockOfASourceCountsWhenTheSourceHandsOutItsIdWithSpaces() {
        TestSource padded = new TestSource(" metadata ", DeclarationOrigin.EXPLICIT);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(padded);
        registry.addSource(contributedSource);

        padded.block("heating");

        assertThat(registry.getParticipant("heating"), is(nullValue()));
    }

    @Test
    public void theBlockOfAnEnabledSourceCountsWhenTheSourceHandsOutItsIdWithSpaces() {
        TestSource padded = new TestSource(" metadata ", DeclarationOrigin.EXPLICIT);
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        registry.addSource(padded);
        registry.addSource(contributedSource);
        registry.modified(configuration(EnergyParticipantRegistryImpl.CONFIG_SOURCES, "metadata,binding"));

        padded.block("heating");

        assertThat(registry.getParticipant("heating"), is(nullValue()));
    }

    @Test
    public void aSourceThatFailsKeepsWhatItSaidAndLeavesTheOthersAlone() {
        EnergyParticipantSource failing = mock(EnergyParticipantSource.class);
        when(failing.getSourceId()).thenReturn("failing");
        when(failing.getOrigin()).thenReturn(DeclarationOrigin.EXPLICIT);
        when(failing.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(HEATING), Map.of()))
                .thenThrow(new IllegalStateException("a source that fails"));
        registry.addSource(failing);
        registry.addSource(contributedSource);
        assertThat(registry.getParticipant("heating"), is(HEATING));

        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        contributedSource.declare(BOILER);

        assertThat(registry.getParticipant("heating"), is(HEATING));
        assertThat(registry.getParticipant("boiler"), is(BOILER));
    }

    @Test
    public void aSourceThatReturnsNoSnapshotKeepsWhatItSaidUntilItAnswersAgain() {
        EnergyParticipantSource failing = mock(EnergyParticipantSource.class);
        when(failing.getSourceId()).thenReturn("failing");
        when(failing.getOrigin()).thenReturn(DeclarationOrigin.EXPLICIT);
        when(failing.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(HEATING), Map.of()))
                .thenAnswer(invocation -> null).thenReturn(new DeclarationSnapshot(List.of(GRID), Map.of()));
        registry.addSource(failing);
        registry.addSource(contributedSource);
        contributedSource.declare(BOILER);

        assertThat(idsOf(registry.getParticipants()), contains("boiler", "heating"));
        assertThat(idsOf(registry.getParticipants()), contains("boiler", "heating"));
        assertThat(idsOf(registry.getParticipants()), contains("boiler", "grid"));
    }

    /** One reader and one writer: no answer mixes the state before a change with the state after it. */
    @Test
    public void aReaderSeesAChangeWholeOrNotAtAll() throws Exception {
        contributedSource.declare(HEATING_AS_CONTRIBUTED);
        explicitSource.block("heating");
        registry.addSource(contributedSource);
        registry.addSource(explicitSource);
        AtomicBoolean changing = new AtomicBoolean(true);
        CountDownLatch reading = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> neverTheContributedOne = executor.submit(() -> {
                reading.countDown();
                while (changing.get()) {
                    if (HEATING_AS_CONTRIBUTED.equals(registry.getParticipant("heating"))) {
                        return false;
                    }
                }
                return true;
            });
            assertThat(reading.await(10, TimeUnit.SECONDS), is(true));

            for (int round = 0; round < 20_000 && !neverTheContributedOne.isDone(); round++) {
                explicitSource.correct(HEATING);
                explicitSource.block("heating");
            }
            changing.set(false);

            assertThat(neverTheContributedOne.get(10, TimeUnit.SECONDS), is(true));
        } finally {
            changing.set(false);
            executor.shutdownNow();
        }
    }

    @Test
    public void aSourceWhoseIdHoldsAColonOrIsBlankIsIgnoredSoThatNoTwoPairsOfIdsShareAUid() {
        for (String sourceId : List.of("a::b", "a:", " ")) {
            TestSource source = new TestSource(sourceId, DeclarationOrigin.CONTRIBUTED);
            source.declare(GRID);
            registry.addSource(source);
        }

        assertThat(registry.getAll(), is(empty()));
        assertThrows(IllegalArgumentException.class, () -> new ParticipantDeclaration("a:",
                EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID), DeclarationOrigin.CONTRIBUTED));
    }
}
