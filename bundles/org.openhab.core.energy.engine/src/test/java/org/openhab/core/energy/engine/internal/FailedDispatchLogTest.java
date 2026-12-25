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

import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.library.types.DecimalType;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A command the sink cannot deliver is reported at warning level once, not on every cycle that retries it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class FailedDispatchLogTest {

    private final Logger engineLogger = (Logger) LoggerFactory.getLogger(EnergyEngine.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final MutableClock clock = new MutableClock(T0);
    private final MapItemStateReader reader = new MapItemStateReader();
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
    private final EnergyConsumer wallbox = wallbox("wallbox", 1, 6, 32);
    private volatile String failure = "Item 'wallbox_Current' does not exist";

    private final ActuationSink sink = new ActuationSink() {
        @Override
        public String getId() {
            return "recording";
        }

        @Override
        public void dispatch(Decision decision, EnergyContext context) {
            if (!failure.isEmpty()) {
                throw new IllegalStateException(failure);
            }
        }
    };

    @BeforeEach
    public void listen() {
        appender.start();
        engineLogger.addAppender(appender);
    }

    @AfterEach
    public void stopListening() {
        engineLogger.detachAppender(appender);
    }

    private EnergyEngine engine() {
        reader.putWatts("Grid_Power", 0).put("wallbox_Current", new DecimalType(6));
        EnergyEngine engine = new EnergyEngine(scheduler, clock, reader, withRecordingSink(Map.of("shadow", false)));
        engine.setParticipantSnapshotSource(new FixedParticipants(grid, wallbox));
        engine.addActuationSink(sink);
        engine.registerAlgorithm("trial", 1,
                context -> List.of(Decision.of("wallbox", ControlAction.amperes(10), "trial", 1)));
        return engine;
    }

    private List<String> warnings() {
        return appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).filter(line -> line.startsWith("Actuation of")).toList();
    }

    @Test
    public void aCommandThatKeepsFailingIsWarnedAboutOnce() {
        EnergyEngine engine = engine();

        for (int cycle = 0; cycle < 3; cycle++) {
            CycleOutcome outcome = engine.runCycleNow();
            assertThat(outcome.outcomes().getFirst().status(), is(DecisionStatus.REJECTED));
        }

        assertThat(warnings(), hasSize(1));
    }

    @Test
    public void anotherReasonOrAFailureAfterADeliveryIsWarnedAboutAgain() {
        EnergyEngine engine = engine();

        engine.runCycleNow();
        failure = "Item 'wallbox_Current' cannot take 10 A";
        engine.runCycleNow();
        failure = "";
        engine.runCycleNow();
        reader.put("wallbox_Current", new DecimalType(10));
        engine.runCycleNow();
        failure = "Item 'wallbox_Current' cannot take 10 A";
        reader.put("wallbox_Current", new DecimalType(6));
        clock.advance(java.time.Duration.ofMinutes(10));
        engine.runCycleNow();

        assertThat(warnings(), hasSize(3));
    }
}
