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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Stream;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.events.EnergyCycleEvent;
import org.openhab.core.energy.events.EnergyDecisionEvent;
import org.openhab.core.energy.internal.EnergyParticipantRegistryImpl;
import org.openhab.core.energy.internal.ProgrammaticParticipantSource;
import org.openhab.core.events.Event;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.test.java.JavaTest;

/**
 * THE SHADOW-MODE DEMONSTRATION of the requirement "decisions computed and logged, zero writes".
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ShadowModeDemonstrationTest extends JavaTest {

    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final RecordingSink sink = new RecordingSink();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    // the synthetic site
    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyProvider pv = EnergyProvider.of("pv", "PV_Power", ProviderRole.PV);
    private final EnergyProvider battery = EnergyProvider.controllable("battery", "Battery_Power", ProviderRole.BATTERY,
            "Battery_Setpoint", -5000, 5000, "Battery_SoC");
    private final EnergyConsumer boiler = EnergyConsumer
            .of("boiler", "Boiler_Switch", new SimpleProfile(new QuantityType<Power>(2000, Units.WATT), null, null,
                    null, null, null, LevelGate.always()), 2)
            .withMeasurement("Boiler_Power");
    private final EnergyConsumer wallbox = EnergyConsumer
            .of("wallbox", "Wallbox_Current", ControllableProfile.amperes(6, 32), 1).withMeasurement("Wallbox_Power");

    @BeforeEach
    public void captureTheEngineLog() {
        setupInterceptedLogger(EnergyEngine.class, LogLevel.INFO);
    }

    @AfterEach
    public void releaseTheEngineLog() {
        stopInterceptedLogger(EnergyEngine.class);
    }

    /**
     * Builds the site through the production wiring: contributor -> source -> registry -> snapshot source -> engine.
     */
    private EnergyEngine site(Map<String, Object> configuration) {
        ProgrammaticParticipantSource source = new ProgrammaticParticipantSource();
        for (EnergyParticipant participant : List.of(grid, pv, battery, boiler, wallbox)) {
            source.declare("demo", participant);
        }
        // addProvider is protected, and the registry now lives in another bundle's package
        EnergyParticipantRegistryImpl registry = new EnergyParticipantRegistryImpl(Map.of()) {
            {
                addProvider(source);
            }
        };

        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(configuration));
        engine.setParticipantSnapshotSource(new RegistryParticipantSnapshotSource(registry));
        engine.addActuationSink(sink);
        engine.addAlgorithm(instantSurplus());
        // a wallbox algorithm, so the demonstration also exercises a continuous action and the limit floor
        engine.registerAlgorithm("demo-wallbox", 1,
                context -> context.surplusWatts().isPresent() && context.surplusWatts().getAsDouble() > 1400
                        ? List.of(new Decision("wallbox", ControlAction.amperes(32), "demo-wallbox", 1,
                                DecisionKind.OPTIMIZATION, "surplus is worth charging on"))
                        : List.of());
        return engine;
    }

    /** Moves the synthetic day on one step: a new reading for every Item the site declares, and a new hour. */
    private void nextHour(double gridWatts, double pvWatts) {
        reader.putWatts("Grid_Power", gridWatts);
        reader.putWatts("PV_Power", pvWatts);
        reader.putWatts("Battery_Power", 0);
        reader.putWatts("Boiler_Power", 0);
        reader.putWatts("Wallbox_Power", 0);
        clock.advance(Duration.ofHours(1));
    }

    @Test
    public void aSyntheticSiteRunsSeveralCyclesAndWritesNothing() {
        EnergyEngine engine = site(Map.of());
        assertThat(engine.isShadow(), is(true));

        List<CycleOutcome> day = new ArrayList<>();
        // morning: nothing to spare -> afternoon: a real surplus -> evening: importing again
        for (double[] hour : new double[][] { { -200, 0 }, { 400, 900 }, { 3200, 5200 }, { 4800, 7000 }, { 1800, 4100 },
                { -900, 300 } }) {
            nextHour(hour[0], hour[1]);
            day.add(engine.runCycleNow());
        }

        // decisions were computed
        long decisions = day.stream().mapToLong(outcome -> outcome.outcomes().size()).sum();
        assertThat("the demonstration is worthless if the engine decided nothing", decisions, greaterThan(0L));

        // every one of them was shadowed, and nothing else
        List<DecisionOutcome> all = day.stream().flatMap(outcome -> outcome.outcomes().stream()).toList();
        assertThat(all.stream().map(DecisionOutcome::status).distinct().toList(), contains(DecisionStatus.SHADOWED));

        // nothing reached the sink - and the sink is a recorder, not a writer, so even this is a proof by margin
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void theShadowDecisionsAppearInTheLog() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800, 7000);

        CycleOutcome outcome = engine.runCycleNow();

        // every shadowed decision is in the log, verbatim - asserted per decision rather than by counting lines
        assertThat(outcome.shadowed(), hasSize(2));
        for (Decision shadowed : outcome.shadowed()) {
            assertLogMessage(EnergyEngine.class, LogLevel.INFO,
                    "Shadow mode: would have applied " + shadowed.describe());
        }
        assertThat(outcome.shadowed().stream().map(Decision::participantId).toList(),
                containsInAnyOrder("boiler", "wallbox"));
        // the log line carries the reasoning, which is what makes side-by-side validation possible
        Decision boilerDecision = outcome.shadowed().stream()
                .filter(decision -> "boiler".equals(decision.participantId())).findFirst().orElseThrow();
        assertThat(boilerDecision.describe(), containsString("surplus covers its threshold"));
        assertLogMessage(EnergyEngine.class, LogLevel.INFO,
                "Shadow mode: would have applied " + boilerDecision.describe());
    }

    @Test
    public void theSameShadowDecisionIsNotRepeatedOnEveryCycle() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800, 7000);

        CycleOutcome first = engine.runCycleNow();
        for (Decision shadowed : first.shadowed()) {
            assertLogMessage(EnergyEngine.class, LogLevel.INFO,
                    "Shadow mode: would have applied " + shadowed.describe());
        }

        // nothing about the site changes, so the next cycle reaches exactly the same decisions ...
        stopInterceptedLogger(EnergyEngine.class);
        setupInterceptedLogger(EnergyEngine.class, LogLevel.INFO);
        CycleOutcome second = engine.runCycleNow();
        assertThat(second.shadowed().stream().map(Decision::describe).toList(),
                is(first.shadowed().stream().map(Decision::describe).toList()));

        // ... and has nothing new to say about them
        assertNoLogMessage(EnergyEngine.class);
    }

    @Test
    public void theSameSiteStillWritesNothingWhenTheMasterStopIsEngaged() {
        EnergyEngine engine = site(Map.of("shadow", "false"));
        engine.setStopped(true);
        nextHour(4800, 7000);

        CycleOutcome outcome = engine.runCycleNow();

        assertThat(outcome.stopped(), is(true));
        assertThat(outcome.outcomes(), is(empty()));
        assertThat(outcome.applied(), is(empty()));
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void leavingShadowModeChangesOnlyWhichLineIsLoggedNotWhetherAnItemIsWritten() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800, 7000);
        engine.runCycleNow();
        assertThat(sink.dispatched(), is(empty()));

        engine.setShadow(false);
        reader.put("Boiler_Switch", OnOffType.OFF);
        CycleOutcome live = engine.runCycleNow();

        // decisions now reach the sink...
        assertThat(live.applied(), is(not(empty())));
        assertThat(sink.dispatched(), is(not(empty())));
        // ...but the only sink this bundle ships logs, which is the point of the next test
        assertThat(new LoggingActuationSink().getId(), is("log"));
    }

    @Test
    public void theSiteIsSteeredEntirelyFromDeclarationsAndReadings() {
        EnergyEngine engine = site(Map.of());
        nextHour(4800, 7000);

        CycleOutcome outcome = engine.runCycleNow();

        // the snapshot really was assembled from the declared providers of the registry
        assertThat(outcome.context().participants().keySet(),
                containsInAnyOrder("grid", "pv", "battery", "boiler", "wallbox"));
        assertThat(outcome.context().surplusWatts().getAsDouble(), is(4800.0));
        assertThat(outcome.context().providers(), hasSize(3));
        assertThat(outcome.context().consumers(), hasSize(2));
        // wallbox is priority 1, boiler priority 2: the consumer order is the declared one, not the map order
        assertThat(outcome.context().consumers().get(0).id(), is("wallbox"));
    }

    /**
     * Returns a source file with its comments removed, so that a structural scan judges the code rather than the prose
     * about the code - {@link LoggingActuationSink}'s own JavaDoc, for instance, names the very calls this test
     * forbids, in order to tell a reviewer to grep for them.
     */
    private static String codeOf(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$",
                " ");
    }

    /** Returns every main source file of this bundle. */
    private static List<Path> mainSources() throws IOException {
        Path main = Path.of("src", "main", "java");
        assertThat("the source tree must be where this test expects it", Files.isDirectory(main), is(true));
        try (Stream<Path> sources = Files.walk(main)) {
            return sources.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    @Test
    public void theBundleContainsNoCodePathThatWritesToAnItem() throws IOException {
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSources()) {
            String code = codeOf(file);
            for (String forbidden : List.of("sendCommand", "postUpdate", "ItemEventFactory", "ItemCommandEvent",
                    "ItemStateEvent", "ItemStateUpdatedEvent", "ItemTimeSeriesEvent", "setState(", "send(")) {
                if (code.contains(forbidden)) {
                    offenses.add(file.getFileName() + " calls " + forbidden);
                }
            }
        }

        assertThat(offenses, is(empty()));
    }

    @Test
    public void theOnlyPlaceThatPostsAnEventIsTheReporter() throws IOException {
        List<String> holdingAPublisher = new ArrayList<>();
        List<String> posting = new ArrayList<>();
        for (Path file : mainSources()) {
            String code = codeOf(file);
            if (code.contains("EventPublisher")) {
                holdingAPublisher.add(file.getFileName().toString());
            }
            if (code.contains(".post(")) {
                posting.add(file.getFileName().toString());
            }
        }

        // the engine, which receives one and hands it straight on, and the reporter, which is the only thing that
        // turns a finished cycle into events
        assertThat(holdingAPublisher, containsInAnyOrder("EnergyEngine.java", "CycleEventReporter.java"));
        assertThat(posting, contains("CycleEventReporter.java"));
    }

    @Test
    public void everyEventThisBundlePostsIsItsOwn() {
        EnergyEngine engine = site(Map.of());
        RecordingEventPublisher published = new RecordingEventPublisher();
        engine.setEventPublisher(published);

        for (double[] hour : new double[][] { { -200, 0 }, { 3200, 5200 }, { 4800, 7000 }, { -900, 300 } }) {
            nextHour(hour[0], hour[1]);
            engine.runCycleNow();
        }

        assertThat("the proof is worthless if nothing was published", published.events(), is(not(empty())));
        for (Event event : published.events()) {
            assertThat(event, is(anyOf(instanceOf(EnergyDecisionEvent.class), instanceOf(EnergyCycleEvent.class))));
            assertThat(event.getType(), is(in(List.of(EnergyDecisionEvent.TYPE, EnergyCycleEvent.TYPE))));
            assertThat(event.getTopic(), startsWith("openhab/energy/"));
        }
        assertThat(sink.dispatched(), is(empty()));
    }

    @Test
    public void theCompiledBundleCannotEvenResolveAnItemEventType() throws IOException {
        Path classes = Path.of("target", "classes");
        assertThat("the compiled classes must be where this test expects them", Files.isDirectory(classes), is(true));
        List<String> referencingItemEvents = new ArrayList<>();
        List<String> referencingItemRegistry = new ArrayList<>();
        try (Stream<Path> compiled = Files.walk(classes)) {
            for (Path file : compiled.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                // ISO-8859-1 maps bytes one-to-one onto chars, so an ASCII needle matches the constant pool verbatim
                String constantPool = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                if (constantPool.contains("org/openhab/core/items/events")) {
                    referencingItemEvents.add(file.getFileName().toString());
                }
                if (constantPool.contains("org/openhab/core/items/ItemRegistry")) {
                    referencingItemRegistry.add(file.getFileName().toString());
                }
            }
        }

        assertThat(referencingItemEvents, is(empty()));
        assertThat("the scan has to be able to see a reference at all, or it proves nothing", referencingItemRegistry,
                is(not(empty())));
    }

    @Test
    public void theOnlyItemAccessInTheBundleIsReading() throws IOException {
        List<String> touchingItems = new ArrayList<>();
        for (Path file : mainSources()) {
            if (codeOf(file).contains("org.openhab.core.items.")) {
                touchingItems.add(file.getFileName().toString());
            }
        }

        // The state reader, and the engine, which only passes its ItemRegistry on to the reader.
        assertThat(touchingItems, containsInAnyOrder("RegistryItemStateReader.java", "EnergyEngine.java"));

        String engine = codeOf(Path.of("src", "main", "java", "org", "openhab", "core", "energy", "engine", "internal",
                "EnergyEngine.java"));
        // The reader takes a second registry - the persistence configuration - and this pin covers exactly that
        // argument. The file list above did not: the new dependency is read in the file that already read Items.
        assertThat(engine, containsString("new RegistryItemStateReader(itemRegistry, persistenceConfigurations)"));
        // the engine never touches the registry other than to build the reader
        assertThat(engine.split("itemRegistry", -1).length - 1, is(2));
        assertThat(engine.split("persistenceConfigurations", -1).length - 1, is(2));
    }

    @Test
    public void theOnlyPersistenceAccessInTheBundleIsReadingTheConfiguration() throws IOException {
        List<String> touchingPersistence = new ArrayList<>();
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSources()) {
            String code = codeOf(file);
            if (code.contains("org.openhab.core.persistence")) {
                touchingPersistence.add(file.getFileName().toString());
            }
            // the two configuration types are the whole of the permitted surface, so they are taken out first and
            // whatever is left of the persistence API in this file is an offense
            String scanned = code.replace("PersistenceServiceConfigurationRegistry", "")
                    .replace("PersistenceServiceConfiguration", "");
            for (String forbidden : List.of("PersistenceService", "PersistenceManager", "FilterCriteria",
                    "HistoricItem", ".store(", ".query(")) {
                if (scanned.contains(forbidden)) {
                    offenses.add(file.getFileName() + " uses " + forbidden);
                }
            }
        }

        // the engine, which receives the registry in its DS constructor, and the reader it hands it to
        assertThat(touchingPersistence, containsInAnyOrder("RegistryItemStateReader.java", "EnergyEngine.java"));
        assertThat(offenses, is(empty()));
    }
}
