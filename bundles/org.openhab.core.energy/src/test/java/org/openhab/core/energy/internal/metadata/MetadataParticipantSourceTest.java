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
package org.openhab.core.energy.internal.metadata;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.internal.EnergyParticipantRegistryImpl;
import org.openhab.core.energy.internal.ParticipantDeclarationStatus;
import org.openhab.core.energy.internal.ProgrammaticParticipantSource;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;

/**
 * Tests that item metadata is a live declaration mechanism: what the registry sees follows what the user declares,
 * while the framework runs, and one bad declaration costs only itself.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class MetadataParticipantSourceTest {

    private @Mock @NonNullByDefault({}) MetadataRegistry metadataRegistryMock;
    private final Map<String, String> programs = new HashMap<>();
    private final List<ProgramSelector.ProgramListener> programListeners = new ArrayList<>();
    private final List<String> askedProgramItems = new ArrayList<>();
    private final List<String> stoppedProgramItems = new ArrayList<>();
    private Runnable whileNextAsked = () -> {
    };
    private final ProgramSelector programSelector = new ProgramSelector() {
        @Override
        public @Nullable String selectedProgram(String itemName) {
            askedProgramItems.add(itemName);
            Runnable meanwhile = whileNextAsked;
            whileNextAsked = () -> {
            };
            meanwhile.run();
            return programs.get(itemName);
        }

        @Override
        public void stopFollowing(String itemName) {
            stoppedProgramItems.add(itemName);
        }

        @Override
        public void addProgramListener(ProgramListener listener) {
            programListeners.add(listener);
        }

        @Override
        public void removeProgramListener(ProgramListener listener) {
            programListeners.remove(listener);
        }
    };

    private final ParticipantDeclarationStatus configStatus = new ParticipantDeclarationStatus();

    private static final Map<String, Object> WALLBOX = Map.of("profile", "controllable", "min", "6 A", "max", "32 A",
            "priority", 1);

    private static Metadata energy(String itemName, String value, Map<String, Object> configuration) {
        return new Metadata(new MetadataKey(EnergyMetadataParser.NAMESPACE, itemName), value, configuration);
    }

    /** What the metadata registry holds, which is what the source believes when an event and the registry differ. */
    private final Map<MetadataKey, Metadata> held = new HashMap<>();

    private void tellAdded(MetadataParticipantSource source, Metadata metadata) {
        held.put(metadata.getUID(), metadata);
        source.added(metadata);
    }

    private void tellUpdated(MetadataParticipantSource source, Metadata oldMetadata, Metadata metadata) {
        held.put(metadata.getUID(), metadata);
        source.updated(oldMetadata, metadata);
    }

    private void tellRemoved(MetadataParticipantSource source, Metadata metadata) {
        held.remove(metadata.getUID());
        source.removed(metadata);
    }

    private MetadataParticipantSource start(Metadata... existing) {
        when(metadataRegistryMock.stream()).thenReturn(Stream.of(existing));
        for (Metadata metadata : existing) {
            held.put(metadata.getUID(), metadata);
        }
        when(metadataRegistryMock.get(any())).thenAnswer(invocation -> held.get(invocation.getArgument(0)));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, configStatus);
        source.activate();
        return source;
    }

    /** The registry that has these sources and no other. */
    private static EnergyParticipantRegistry registryOf(EnergyParticipantSource... sources) {
        return new EnergyParticipantRegistryImpl(Map.of()) {
            {
                for (EnergyParticipantSource source : sources) {
                    addSource(source);
                }
            }
        };
    }

    /** The reason of every declaration the registry says is refused, by Item name. */
    private static Map<String, String> rejections(MetadataParticipantSource source) {
        return registryOf(source).getProblems().stream().filter(DeclarationProblem::refused)
                .collect(Collectors.toMap(DeclarationProblem::itemName, DeclarationProblem::message));
    }

    /** The declarations the registry makes of what a source hands out. */
    private static Collection<ParticipantDeclaration> declarations(MetadataParticipantSource source) {
        return registryOf(source).getAll();
    }

    private static List<String> participantIds(MetadataParticipantSource source) {
        return declarations(source).stream().map(ParticipantDeclaration::participantId).sorted().toList();
    }

    private static final Map<String, Object> DISHWASHER = Map.of("profile", "batch", "ratedPower", "2000 W", "runtime",
            "2 h", "programs", "eco,intensive", "programItem", "Dishwasher_Program", "eco_ratedPower", "900 W",
            "intensive_ratedPower", "2400 W");

    private static double ratedWatts(MetadataParticipantSource source) {
        EnergyConsumer consumer = (EnergyConsumer) declarations(source).iterator().next().participant();
        return ((BatchProfile) consumer.profile()).ratedPower().doubleValue();
    }

    private void select(@Nullable String program) {
        if (program == null) {
            programs.remove("Dishwasher_Program");
        } else {
            programs.put("Dishwasher_Program", program);
        }
        List.copyOf(programListeners).forEach(listener -> listener.programSelected("Dishwasher_Program", program));
    }

    @Test
    public void theProgramItemSelectsTheProgramWhenTheDeclarationIsRead() {
        programs.put("Dishwasher_Program", "eco");
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);

        tellAdded(source, energy("Dishwasher_Start", "consumer", DISHWASHER));

        assertThat(ratedWatts(source), is(900.0));
    }

    @Test
    public void withoutASelectorOrAValueTheDeviceRunsAsDeclared() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));

        assertThat(ratedWatts(source), is(2000.0));

        source.setProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void aSelectorThatComesLaterAppliesTheProgramAndOneThatGoesTakesItAway() {
        programs.put("Dishwasher_Program", "intensive");
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));

        source.setProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2400.0));

        source.unsetProgramSelector(programSelector);

        assertThat(ratedWatts(source), is(2000.0));
        assertThat(programListeners, is(empty()));
    }

    @Test
    public void aChangeOfTheProgramItemDeclaresTheDeviceAnewAndAnotherItemDoesNot() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        source.setProgramSelector(programSelector);

        select("INTENSIVE");
        DeclarationSnapshot selected = source.getSnapshot();

        assertThat(ratedWatts(source), is(2400.0));

        programListeners.get(0).programSelected("Some_Other_Item", "eco");
        select("INTENSIVE");

        assertThat(source.getSnapshot(), is(selected));

        select(null);

        assertThat(ratedWatts(source), is(2000.0));
        assertThat(participantIds(source), contains("Dishwasher_Start"));
    }

    @Test
    public void aWithdrawnDeclarationNoLongerFollowsItsProgramItem() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        source.setProgramSelector(programSelector);

        tellRemoved(source, energy("Dishwasher_Start", "consumer", DISHWASHER));
        select("eco");

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void theProgramItemOfARemovedDeclarationIsLetGoAndFollowedAgainOnceDeclared() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        MetadataParticipantSource source = start(dishwasher);
        source.setProgramSelector(programSelector);

        assertThat(stoppedProgramItems, is(empty()));

        tellRemoved(source, dishwasher);

        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));

        askedProgramItems.clear();
        programs.put("Dishwasher_Program", "eco");
        tellAdded(source, dishwasher);

        assertThat(askedProgramItems, hasItem("Dishwasher_Program"));
        assertThat(ratedWatts(source), is(900.0));
        assertThat(stoppedProgramItems, hasSize(1));
    }

    @Test
    public void aProgramItemIsLetGoWhenItsDeclarationNamesAnotherOneOrNone() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        Map<String, Object> other = new HashMap<>(DISHWASHER);
        other.put("programItem", "Kitchen_Program");
        Metadata moved = energy("Dishwasher_Start", "consumer", other);
        MetadataParticipantSource source = start(dishwasher);
        source.setProgramSelector(programSelector);

        tellUpdated(source, dishwasher, moved);

        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));

        tellUpdated(source, moved,
                energy("Dishwasher_Start", "consumer", Map.of("profile", "batch", "ratedPower", "2000 W")));

        assertThat(stoppedProgramItems, contains("Dishwasher_Program", "Kitchen_Program"));
    }

    @Test
    public void aProgramItemIsLetGoWhenItsDeclarationCanNoLongerBeRead() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        MetadataParticipantSource source = start(dishwasher);
        source.setProgramSelector(programSelector);

        tellUpdated(source, dishwasher, energy("Dishwasher_Start", "consumer", Map.of("profile", "unicycle")));

        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));
    }

    @Test
    public void aProgramItemStaysFollowedWhileAnotherDeclarationNamesIt() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        Metadata second = energy("Second_Dishwasher_Start", "consumer", DISHWASHER);
        MetadataParticipantSource source = start(dishwasher, second);
        source.setProgramSelector(programSelector);

        tellRemoved(source, dishwasher);

        assertThat(stoppedProgramItems, is(empty()));

        select("eco");

        assertThat(ratedWatts(source), is(900.0));

        tellRemoved(source, second);

        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));
    }

    @Test
    public void aProgramItemIsNotLetGoWhileTheSelectorIsAskedAboutItForAnotherDeclaration() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        Metadata second = energy("Second_Dishwasher_Start", "consumer", DISHWASHER);
        MetadataParticipantSource source = start(dishwasher);
        source.setProgramSelector(programSelector);
        whileNextAsked = () -> tellRemoved(source, dishwasher);

        tellAdded(source, second);

        assertThat(participantIds(source), contains("Second_Dishwasher_Start"));
        assertThat(stoppedProgramItems, is(empty()));
    }

    @Test
    public void aProgramItemIsLetGoWhenTheDeclarationReadForItIsGoneByThen() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);
        whileNextAsked = () -> held.remove(dishwasher.getUID());

        tellAdded(source, dishwasher);

        assertThat(declarations(source), is(empty()));
        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));
    }

    @Test
    public void aSourceThatStopsLetsGoOfEveryProgramItem() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        source.setProgramSelector(programSelector);

        source.deactivate();

        assertThat(stoppedProgramItems, contains("Dishwasher_Program"));
    }

    /**
     * Scenario: Marking a wallbox consumer - declared on an existing item, discovered without binding-specific code.
     */
    @Test
    public void aWallboxDeclaredInMetadataIsDiscovered() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(source.getSourceId(), is(EnergyDeclarations.METADATA_SOURCE_ID));
        assertThat(source.getOrigin(), is(DeclarationOrigin.EXPLICIT));
        assertThat(participantIds(source), contains("Wallbox_Current"));
        ParticipantDeclaration declaration = declarations(source).iterator().next();
        assertThat(declaration.participant(), instanceOf(EnergyConsumer.class));
        assertThat(declaration.getUID(), is("metadata::Wallbox_Current"));
    }

    @Test
    public void aProgramItemWithoutProgramsIsNotFollowed() {
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);

        tellAdded(source,
                energy("Heater_Switch", "consumer", Map.of("profile", "simple", "programItem", "Heater_Program")));

        assertThat(participantIds(source), contains("Heater_Switch"));
        assertThat(askedProgramItems, not(hasItem("Heater_Program")));
    }

    @Test
    public void aSelectorThatFailsDuringActivationLeavesEveryDeviceDeclaredWithoutAProgram() {
        ProgramSelector failing = new ProgramSelector() {
            @Override
            public @Nullable String selectedProgram(String itemName) {
                throw new IllegalStateException("selector is broken");
            }

            @Override
            public void stopFollowing(String itemName) {
            }

            @Override
            public void addProgramListener(ProgramListener listener) {
            }

            @Override
            public void removeProgramListener(ProgramListener listener) {
            }
        };
        List<Metadata> existing = List.of(energy("Dishwasher_Start", "consumer", DISHWASHER),
                energy("Wallbox_Current", "consumer", WALLBOX));
        when(metadataRegistryMock.stream()).thenReturn(existing.stream());
        existing.forEach(metadata -> held.put(metadata.getUID(), metadata));
        when(metadataRegistryMock.get(any())).thenAnswer(invocation -> held.get(invocation.getArgument(0)));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, configStatus);
        source.setProgramSelector(failing);

        source.activate();

        assertThat(participantIds(source), contains("Dishwasher_Start", "Wallbox_Current"));
        EnergyConsumer dishwasher = (EnergyConsumer) declarations(source).stream()
                .filter(declaration -> declaration.participantId().equals("Dishwasher_Start")).findFirst().orElseThrow()
                .participant();
        assertThat(((BatchProfile) dishwasher.profile()).ratedPower().doubleValue(), is(2000.0));
    }

    /**
     * A defect in the parser that throws something other than a parse error refuses that one declaration, which is
     * reported like any other refusal, and the other declarations load.
     */
    @Test
    public void aDeclarationThatMakesTheParserFailIsRefusedAndTheOthersLoad() {
        Object unreadable = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("cannot be shown");
            }
        };

        MetadataParticipantSource source = start(
                energy("Broken_Switch", "consumer", Map.of("profile", "simple", "measure", unreadable)),
                energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(source), contains("Wallbox_Current"));
        assertThat(rejections(source).keySet(), contains("Broken_Switch"));
        assertThat(rejections(source).get("Broken_Switch"),
                is("an unexpected error occurred, the debug log has the details"));
    }

    /**
     * An id that cannot even be read refuses its declaration, which then blocks the Item name, and the other
     * declarations load, however the reading fails.
     */
    @Test
    public void aDeclarationWhoseIdCannotBeReadIsRefusedUnderItsItemName() {
        Object failsOddly = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("cannot be shown");
            }
        };
        Object failsPlainly = new Object() {
            @Override
            public String toString() {
                throw new IllegalArgumentException("cannot be shown either");
            }
        };

        MetadataParticipantSource source = start(
                energy("Broken_Switch", "consumer", Map.of("profile", "simple", "id", failsOddly)),
                energy("Broken_Heater", "consumer", Map.of("profile", "simple", "id", failsPlainly)),
                energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(source), contains("Wallbox_Current"));
        assertThat(rejections(source).keySet(), containsInAnyOrder("Broken_Heater", "Broken_Switch"));
        assertThat(source.getSnapshot().blocked(),
                is(Map.of("Broken_Heater", "Broken_Heater", "Broken_Switch", "Broken_Switch")));
    }

    @Test
    public void aDeclarationMadeWhileRunningAppearsWithoutARestart() {
        MetadataParticipantSource source = start();
        assertThat(declarations(source), is(empty()));

        tellAdded(source, energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(source), contains("Wallbox_Current"));
    }

    @Test
    public void anEditedDeclarationIsUpdatedInPlace() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 5)));

        assertThat(participantIds(source), contains("Boiler_Switch"));
        EnergyConsumer consumer = (EnergyConsumer) declarations(source).iterator().next().participant();
        assertThat(consumer.priority(), is(5));
    }

    @Test
    public void reApplyingAnUnchangedDeclarationChangesNothing() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));
        DeclarationSnapshot before = source.getSnapshot();

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 2)));

        assertThat(source.getSnapshot(), is(before));
    }

    @Test
    public void aDeletedDeclarationWithdrawsItsParticipant() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        tellRemoved(source, energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void anInvalidDeclarationIsSkippedAndTheValidOnesSurvive() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Mystery_Item", "manager", Map.of()),
                energy("Grid_Power", "provider", Map.of("role", "not-a-role")));

        assertThat(participantIds(source), contains("Wallbox_Current"));
    }

    /**
     * A refused declaration is reported machine-readably, not only to the log: the requirement is that a malformed
     * declaration skips the whole participant <em>and says so</em>, and a warning in a log file nobody was tailing at
     * the time is not a report an operator can act on.
     */
    @Test
    public void aRefusedDeclarationIsReportedAsAConfigurationError() {
        start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.ERROR));
        assertThat(status.getFirst().parameterName, is("Boiler_Switch"));
    }

    @Test
    public void theSnapshotCarriesTheProblemsInTheOrderOfTheItemNames() {
        MetadataParticipantSource source = start(
                energy("Pool_Pump", "consumer", Map.of("profile", "simple", "typo", 1)),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        List<DeclarationProblem> problems = source.getSnapshot().problems();

        assertThat(problems.stream().map(DeclarationProblem::itemName).toList(),
                contains("Boiler_Switch", "Pool_Pump"));
        assertThat(problems.stream().map(DeclarationProblem::refused).toList(), contains(true, false));
        assertThat(problems.getFirst().message(), containsString("unicycle"));
        assertThat(problems.getLast().message(), containsString("typo"));
    }

    /**
     * And it clears when the declaration is fixed or deleted, so the report says what is wrong now rather than what
     * was ever wrong.
     */
    @Test
    public void theConfigurationErrorClearsWhenTheDeclarationIsCorrected() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(configStatus.getConfigStatus(), hasSize(1));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(configStatus.getConfigStatus(), is(empty()));

        tellRemoved(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(configStatus.getConfigStatus(), is(empty()));
    }

    /**
     * Requirement: Malformed declarations are reported, never partially accepted - the block half. A refused
     * declaration does not merely withdraw its participant; it blocks the identity, so that no lower-ranked statement
     * about it can become effective while the text is wrong.
     */
    @Test
    public void aRefusedDeclarationBlocksTheIdentityItClaims() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), contains("Boiler_Switch"));
        assertThat(participantIds(source), is(empty()));
    }

    /**
     * The identity is the one the declaration <em>claims</em>, which is readable even when the rest of it is not:
     * blocking the item name instead would leave the identity an add-on actually contributed wide open.
     */
    @Test
    public void theBlockedIdentityIsTheOneTheDeclarationNames() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), contains("boiler"));
    }

    /**
     * A declaration edited into an unreadable one blocks both the identity it now claims and the one it last produced,
     * because that second one is what a contribution would otherwise inherit from a user who is mid-edit. The failure
     * mode of a block is "nothing happens", so over-blocking here is the deliberate direction to be wrong in.
     */
    @Test
    public void anEditThatBreaksTheIdKeyBlocksBothIdentities() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "simple")));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "simple")),
                energy("Boiler_Switch", "consumer", Map.of("id", "kettle", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), containsInAnyOrder("boiler", "kettle"));
        assertThat(participantIds(source), is(empty()));
    }

    /**
     * Requirement scenario: <em>The block lifts when the declaration is fixed</em> - and equally when it is deleted,
     * because a declaration that is gone is not a declaration in error.
     */
    @Test
    public void theBlockLiftsWhenTheDeclarationIsCorrectedOrDeleted() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getSnapshot().blocked().keySet(), contains("Boiler_Switch"));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "simple")));
        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
        assertThat(participantIds(source), contains("Boiler_Switch"));

        tellUpdated(source, energy("Boiler_Switch", "consumer", Map.of("profile", "simple")),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getSnapshot().blocked().keySet(), contains("Boiler_Switch"));

        tellRemoved(source, energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
    }

    /**
     * The report is a malformed declaration of that Item with the parser's reason; the message pattern of that key
     * says that the device is now unmanaged.
     */
    @Test
    public void theReportedErrorIsAMalformedDeclarationOfTheItemWithItsReason() {
        start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().toString(), allOf(containsString("malformed-declaration"),
                containsString("Boiler_Switch"), containsString("unicycle")));
    }

    /**
     * Deactivation is not an error condition: a source that goes away takes its blocks with it, so the ordinary
     * graceful-degradation path is untouched.
     */
    @Test
    public void deactivationLiftsEveryBlock() {
        MetadataParticipantSource source = start(energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));
        assertThat(source.getSnapshot().blocked().keySet(), hasSize(1));

        source.deactivate();

        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
    }

    /**
     * A declaration that parses with something redundant in it is kept, and reported as a warning rather than an
     * error - the device is managed, the remark is about the declaration.
     */
    @Test
    public void anAcceptedDeclarationWithARemarkIsReportedAsAWarning() {
        start(energy("Pool_Pump", "consumer", Map.of("profile", "simple", "typo", "1")));

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.WARNING));
        assertThat(status.getFirst().parameterName, is("Pool_Pump"));
    }

    @Test
    public void aDeclarationThatIsEditedIntoAnInvalidOneWithdrawsItsParticipant() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        tellUpdated(source, energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Wallbox_Current", "consumer", Map.of("profile", "controllable")));

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void renamingTheParticipantIdWithdrawsTheOldOne() {
        MetadataParticipantSource source = start(
                energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car")));

        tellUpdated(source, energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car")),
                energy("Wallbox_Current", "consumer", Map.of("profile", "simple", "id", "car2")));

        assertThat(participantIds(source), contains("car2"));
    }

    /**
     * Scenario: Identity survives a restart - the same declaration read again presents the same identity, which is
     * what lets engine-held state about a participant still refer to it.
     */
    @Test
    public void theSameDeclarationReadAgainPresentsTheSameIdentity() {
        MetadataParticipantSource before = start(energy("Wallbox_Current", "consumer", WALLBOX));
        List<String> firstRun = participantIds(before);
        String firstUid = declarations(before).iterator().next().getUID();
        before.deactivate();

        MetadataParticipantSource after = start(energy("Wallbox_Current", "consumer", WALLBOX));

        assertThat(participantIds(after), is(firstRun));
        assertThat(participantIds(after), contains("Wallbox_Current"));
        assertThat(declarations(after).iterator().next().origin(), is(DeclarationOrigin.EXPLICIT));
        assertThat("and it is still the same statement, not a new one", declarations(after).iterator().next().getUID(),
                is(firstUid));
    }

    /**
     * Scenario: Metadata read before its Item, and Scenario: Unresolved is not malformed. A declaration is a
     * statement about item <em>names</em>, so it is accepted whether or not those items exist yet - the source's
     * only collaborator is the {@link MetadataRegistry}, and it never asks whether a name resolves. Whether a
     * reading can be taken is the engine's question at evaluation time, and a different failure with a different
     * remedy from an unreadable declaration.
     */
    @Test
    public void aDeclarationNamingItemsThatDoNotExistIsStillAccepted() {
        MetadataParticipantSource source = start(
                energy("Not_Created_Yet", "consumer",
                        Map.of("profile", "simple", "measure", "Also_Missing", "ready", "Missing_Too")),
                energy("Wallbox_Current", "consumer", Map.of("profile", "controllable", "min", "6 A")));

        assertThat("the unresolved name is registered, the unreadable declaration is not", participantIds(source),
                contains("Not_Created_Yet"));
        EnergyConsumer accepted = (EnergyConsumer) declarations(source).iterator().next().participant();
        assertThat(accepted.measureItemName(), is("Also_Missing"));
        assertThat(accepted.readyItemName(), is("Missing_Too"));
    }

    @Test
    public void metadataInOtherNamespacesIsIgnored() {
        MetadataParticipantSource source = start();

        tellAdded(source, new Metadata(new MetadataKey("expire", "Wallbox_Current"), "5m", Map.of()));
        tellRemoved(source, new Metadata(new MetadataKey("expire", "Wallbox_Current"), "5m", Map.of()));

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void deactivationWithdrawsEveryDeclarationAndStopsListening() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX));

        source.deactivate();

        assertThat(declarations(source), is(empty()));
        verify(metadataRegistryMock).removeRegistryChangeListener(source);
    }

    @Test
    public void aBlockNamesTheItemThatCarriesTheBrokenDeclaration() {
        MetadataParticipantSource source = start(
                energy("Boiler_Switch", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked(), is(Map.of("boiler", "Boiler_Switch")));
    }

    /**
     * Correcting a declaration declares it and lifts its block in one change, so nobody takes the lower-ranked
     * statement of an add-on in between.
     */
    @Test
    public void aReaderNeverSeesTheContributedDeclarationWhileTheUsersOneIsBrokenAndCorrected() throws Exception {
        Metadata broken = energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle"));
        Metadata corrected = energy("Boiler_Switch", "consumer", Map.of("profile", "simple", "priority", 1));
        MetadataParticipantSource source = start(broken);
        ProgrammaticParticipantSource contributed = new ProgrammaticParticipantSource();
        contributed.declare("binding", EnergyConsumer.of("Boiler_Switch", "Boiler_Switch", SimpleProfile.plain(), 9));
        EnergyParticipantRegistry registry = registryOf(contributed, source);
        AtomicBoolean changing = new AtomicBoolean(true);
        CountDownLatch reading = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> neverTheContributedOne = executor.submit(() -> {
                reading.countDown();
                while (changing.get()) {
                    EnergyParticipant boiler = registry.getParticipant("Boiler_Switch");
                    if (boiler != null && boiler.priority() == 9) {
                        return false;
                    }
                }
                return true;
            });
            assertThat(reading.await(10, TimeUnit.SECONDS), is(true));

            for (int round = 0; round < 500 && !neverTheContributedOne.isDone(); round++) {
                tellUpdated(source, broken, corrected);
                tellUpdated(source, corrected, broken);
            }
            changing.set(false);

            assertThat(neverTheContributedOne.get(10, TimeUnit.SECONDS), is(true));
        } finally {
            changing.set(false);
            executor.shutdownNow();
        }
    }

    @Test
    public void aReadDoesNotWaitForAChangeThatIsUnderWay() throws Exception {
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        Metadata changed = energy("Wallbox_Current", "consumer", Map.of("profile", "simple"));
        MetadataParticipantSource source = start(wallbox);
        DeclarationSnapshot before = source.getSnapshot();
        CountDownLatch underWay = new CountDownLatch(1);
        CountDownLatch read = new CountDownLatch(1);
        when(metadataRegistryMock.get(changed.getUID())).thenReturn(changed).thenAnswer(invocation -> {
            underWay.countDown();
            read.await(10, TimeUnit.SECONDS);
            return changed;
        });
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> change = executor.submit(() -> source.updated(wallbox, changed));
            assertThat(underWay.await(10, TimeUnit.SECONDS), is(true));

            assertThat(executor.submit(source::getSnapshot).get(5, TimeUnit.SECONDS), is(before));

            read.countDown();
            change.get(10, TimeUnit.SECONDS);
            assertThat(source.getSnapshot(), is(not(before)));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void whenTwoItemsShareAnIdTheOtherTakesOverWhenOneIsDeleted() {
        Metadata first = energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "simple"));
        Metadata second = energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "simple", "priority", 2));
        MetadataParticipantSource source = start(first, second);
        assertThat(participantIds(source), contains("boiler"));

        tellRemoved(source, first);

        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
    }

    private static String ownerOfBoiler(MetadataParticipantSource source) {
        return ((EnergyConsumer) declarations(source).stream().filter(d -> "boiler".equals(d.participantId()))
                .findFirst().orElseThrow().participant()).itemName();
    }

    private static final Metadata BOILER_A = energy("Boiler_A", "consumer",
            Map.of("id", "boiler", "profile", "simple"));
    private static final Metadata BOILER_B = energy("Boiler_B", "consumer",
            Map.of("id", "boiler", "profile", "simple", "priority", 2));

    @Test
    public void whenTwoItemsShareAnIdTheFirstByNameHasItWhateverTheOrderTheyArriveIn() {
        assertThat(ownerOfBoiler(start(BOILER_A, BOILER_B)), is("Boiler_A"));
        assertThat(ownerOfBoiler(start(BOILER_B, BOILER_A)), is("Boiler_A"));
    }

    @Test
    public void theItemThatDoesNotGetASharedIdIsToldWhichItemHasIt() {
        start(BOILER_A, BOILER_B);

        List<ConfigStatusMessage> status = List.copyOf(configStatus.getConfigStatus());
        assertThat(status, hasSize(1));
        assertThat(status.getFirst().type, is(ConfigStatusMessage.Type.WARNING));
        assertThat(status.getFirst().parameterName, is("Boiler_B"));
    }

    @Test
    public void whenTheOwnerOfASharedIdTakesAnotherIdTheOtherItemHasIt() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_A, energy("Boiler_A", "consumer", Map.of("id", "kettle", "profile", "simple")));

        assertThat(participantIds(source), contains("boiler", "kettle"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
        assertThat(configStatus.getConfigStatus(), is(empty()));
    }

    @Test
    public void whenTheOtherItemOfASharedIdTakesAnotherIdTheOwnerKeepsIt() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "kettle", "profile", "simple")));

        assertThat(participantIds(source), contains("boiler", "kettle"));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void aSharedIdComesBackWhenTheItemWithTheBrokenDeclarationIsDeleted() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);
        Metadata broken = energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "unicycle"));

        tellUpdated(source, BOILER_A, broken);
        assertThat(source.getSnapshot().blocked().keySet(), contains("boiler"));

        tellRemoved(source, broken);

        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));
    }

    @Test
    public void aProgramChangeOnTheItemThatDoesNotHaveASharedIdLeavesTheOwnerInPlace() {
        Map<String, Object> second = new HashMap<>(DISHWASHER);
        second.put("id", "boiler");
        MetadataParticipantSource source = start(BOILER_A, energy("Boiler_Z", "consumer", second));
        source.setProgramSelector(programSelector);

        select("intensive");

        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void anIdentityStaysBlockedWhileASecondUnreadableDeclarationClaimsIt() {
        MetadataParticipantSource source = start();
        tellAdded(source, energy("Heater_A", "consumer", Map.of("id", "heater", "profile", "unicycle")));
        tellAdded(source, energy("Heater_B", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        tellRemoved(source, energy("Heater_A", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), contains("heater"));
        assertThat(source.getSnapshot().blocked().get("heater"), is("Heater_B"));

        tellRemoved(source, energy("Heater_B", "consumer", Map.of("id", "heater", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
    }

    @Test
    public void aDeclarationThatWentWhileStartingIsNotDeclared() {
        Metadata gone = energy("Wallbox_Current", "consumer", WALLBOX);
        when(metadataRegistryMock.stream()).thenReturn(Stream.of(gone));
        MetadataParticipantSource source = new MetadataParticipantSource(metadataRegistryMock, configStatus);

        source.activate();

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void aDurationTooLongToCountIsRefusedLikeAnyOtherUnreadableValue() {
        MetadataParticipantSource source = start();

        tellAdded(source,
                energy("Pool_Pump", "consumer", Map.of("profile", "simple", "minOn", "999999999999999999 d")));

        assertThat(declarations(source), is(empty()));
        assertThat(source.getSnapshot().blocked().keySet(), contains("Pool_Pump"));
    }

    @Test
    public void aBrokenDeclarationOnTheItemThatDoesNotHaveASharedIdLeavesTheOwnerInPlace() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
        assertThat(participantIds(source), contains("boiler"));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void aBrokenDeclarationBlocksASharedIdOnceTheOwnerBeforeItIsDeleted() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);
        tellUpdated(source, BOILER_B, energy("Boiler_B", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        tellRemoved(source, BOILER_A);

        assertThat(source.getSnapshot().blocked(), is(Map.of("boiler", "Boiler_B")));
        assertThat(participantIds(source), is(empty()));
    }

    @Test
    public void aBrokenDeclarationThatGoesFirstBlocksASharedIdAndTheOtherItemKeepsItsDeclaration() {
        MetadataParticipantSource source = start(BOILER_A, BOILER_B);

        tellUpdated(source, BOILER_A, energy("Boiler_A", "consumer", Map.of("id", "boiler", "profile", "unicycle")));

        assertThat(source.getSnapshot().blocked(), is(Map.of("boiler", "Boiler_A")));
        assertThat(ownerOfBoiler(source), is("Boiler_B"));

        tellUpdated(source, BOILER_A, BOILER_A);

        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
        assertThat(ownerOfBoiler(source), is("Boiler_A"));
    }

    @Test
    public void aProgramHeardOfWhileTheSelectorIsAskedIsNotOverwrittenByItsAnswer() {
        MetadataParticipantSource source = start(energy("Dishwasher_Start", "consumer", DISHWASHER));
        List<ProgramSelector.ProgramListener> listeners = new ArrayList<>();
        ProgramSelector overtaken = new ProgramSelector() {
            @Override
            public @Nullable String selectedProgram(String itemName) {
                listeners.forEach(listener -> listener.programSelected(itemName, "eco"));
                listeners.forEach(listener -> listener.programSelected(itemName, null));
                return "intensive";
            }

            @Override
            public void stopFollowing(String itemName) {
            }

            @Override
            public void addProgramListener(ProgramListener listener) {
                listeners.add(listener);
            }

            @Override
            public void removeProgramListener(ProgramListener listener) {
                listeners.remove(listener);
            }
        };

        source.setProgramSelector(overtaken);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void stoppingWithdrawsEveryDeclarationAndEveryReport() {
        MetadataParticipantSource source = start(energy("Wallbox_Current", "consumer", WALLBOX),
                energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle")));

        source.deactivate();

        assertThat(declarations(source), is(empty()));
        assertThat(source.getSnapshot().blocked().keySet(), is(empty()));
        assertThat(configStatus.getConfigStatus(), is(empty()));
    }

    @Test
    public void anUpdateThatArrivesAfterTheDeclarationWentIsDropped() {
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        MetadataParticipantSource source = start(wallbox);
        tellRemoved(source, wallbox);

        source.updated(wallbox, wallbox);

        assertThat(declarations(source), is(empty()));
    }

    @Test
    public void aRemovalThatArrivesAfterANewerDeclarationLeavesThatInPlace() {
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        MetadataParticipantSource source = start(wallbox);

        source.removed(wallbox);

        assertThat(participantIds(source), contains("Wallbox_Current"));
    }

    @Test
    public void aSelectorThatComesWhileADeclarationIsReadIsAskedForItsProgram() {
        MetadataParticipantSource source = start();
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        held.put(dishwasher.getUID(), dishwasher);
        programs.put("Dishwasher_Program", "eco");
        when(metadataRegistryMock.get(dishwasher.getUID())).thenAnswer(invocation -> {
            source.setProgramSelector(programSelector);
            return dishwasher;
        }).thenReturn(dishwasher);

        source.added(dishwasher);

        assertThat(ratedWatts(source), is(900.0));
    }

    @Test
    public void aProgramRememberedForADeclarationThatWentIsNotUsedWhenItReturns() {
        Metadata dishwasher = energy("Dishwasher_Start", "consumer", DISHWASHER);
        programs.put("Dishwasher_Program", "eco");
        MetadataParticipantSource source = start();
        source.setProgramSelector(programSelector);
        tellAdded(source, dishwasher);
        assertThat(ratedWatts(source), is(900.0));

        tellRemoved(source, dishwasher);
        source.unsetProgramSelector(programSelector);
        tellAdded(source, dishwasher);

        assertThat(ratedWatts(source), is(2000.0));
    }

    @Test
    public void aDeclarationThatArrivesAfterTheSourceStoppedChangesNothing() {
        MetadataParticipantSource source = start();
        source.deactivate();
        Metadata wallbox = energy("Wallbox_Current", "consumer", WALLBOX);
        Metadata broken = energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle"));

        tellAdded(source, wallbox);
        tellAdded(source, broken);

        assertThat(declarations(source), is(empty()));
        assertThat(rejections(source).keySet(), is(empty()));
    }

    @Test
    public void aSourceThatStopsTakesBackItsReportsAndMakesNoMore() {
        Metadata broken = energy("Boiler_Switch", "consumer", Map.of("profile", "unicycle"));
        MetadataParticipantSource source = start(broken);
        List<Integer> reported = new ArrayList<>();
        configStatus.setConfigStatusCallback(changed -> reported.add(configStatus.getConfigStatus().size()));

        source.deactivate();
        source.updated(broken, broken);

        assertThat(reported, contains(0));
    }
}
