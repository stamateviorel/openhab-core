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
package org.openhab.core.energy.engine.example;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Tests the example module of the module guide, and that the guide still shows the code that is tested here.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class HoldOffAlgorithmTest {

    private static final Instant NOW = Instant.parse("2026-07-01T10:00:00Z");

    private final HoldOffAlgorithm algorithm = new HoldOffAlgorithm(
            Map.of("running", "sauna", "waiting", "boiler", "threshold", 500));

    private static EnergyConsumer device(String id) {
        SimpleProfile profile = new SimpleProfile(new QuantityType<>(2000, Units.WATT), null, null, null, null, null,
                LevelGate.always());
        return EnergyConsumer.of(id, id + "_Switch", profile, 100);
    }

    private static EnergyContext site(ParticipantState... states) {
        EnergyContext.Builder context = EnergyContext.builder(NOW, EnergyLevel.NORMAL);
        for (ParticipantState state : states) {
            context.participant(state);
        }
        return context.build();
    }

    @Test
    public void theBoilerWaitsWhileTheSaunaRuns() {
        List<Decision> decisions = algorithm.evaluate(site(ParticipantState.of(device("sauna")).withMeasuredWatts(6000),
                ParticipantState.of(device("boiler")).withMeasuredWatts(2000)));

        assertThat(decisions, hasSize(1));
        assertThat(decisions.get(0).participantId(), is("boiler"));
        assertThat(decisions.get(0).action(), is(new ControlAction.Switch(false)));
        assertThat(decisions.get(0).algorithmId(), is(HoldOffAlgorithm.ID));
        assertThat(decisions.get(0).reason(), is("sauna is running"));
    }

    @Test
    public void belowTheThresholdNothingIsProposed() {
        assertThat(algorithm.evaluate(site(ParticipantState.of(device("sauna")).withMeasuredWatts(40),
                ParticipantState.of(device("boiler")))), is(empty()));
    }

    @Test
    public void withoutAReadingOfTheSaunaNothingIsProposed() {
        assertThat(
                algorithm.evaluate(site(ParticipantState.of(device("sauna")), ParticipantState.of(device("boiler")))),
                is(empty()));
    }

    @Test
    public void aDeviceTheSiteDoesNotHaveIsNoError() {
        assertThat(algorithm.evaluate(site(ParticipantState.of(device("sauna")).withMeasuredWatts(6000))), is(empty()));
        assertThat(algorithm.evaluate(site()), is(empty()));
    }

    @Test
    public void aChangedSettingCountsFromTheNextCycle() {
        algorithm.modified(Map.of("running", "sauna", "waiting", "boiler", "threshold", 8000));

        assertThat(algorithm.evaluate(site(ParticipantState.of(device("sauna")).withMeasuredWatts(6000),
                ParticipantState.of(device("boiler")))), is(empty()));
    }

    @Test
    public void theGuideShowsTheCodeThatIsTestedHere() throws IOException {
        String source = Files
                .readString(Path.of("src/test/java/org/openhab/core/energy/engine/example/HoldOffAlgorithm.java"));
        String guide = Files.readString(Path.of("README.md"));

        assertThat(guide.replace("\r\n", "\n"),
                containsString(source.substring(source.indexOf("@NonNullByDefault")).replace("\r\n", "\n").strip()));
    }
}
