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
package org.openhab.core.energy.automation.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.openhab.core.energy.automation.internal.Fixtures.*;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.module.script.LockableScriptEngine;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.automation.EnergyActions;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyAlgorithmRegistry;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * What a script can ask of the engine, and that it cannot leave anything behind when it is unloaded.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class EnergyActionsTest {

    /** Keeps what a script overrides, the way the engine does but without a clock. */
    private static final class RecordingOverrides implements EnergyOverrides {
        final List<OverrideInfo> kept = new ArrayList<>();

        @Override
        public OverrideInfo override(String participantId, ControlAction action, Duration duration, String reason) {
            OverrideInfo info = new OverrideInfo(participantId, action, T0.plus(duration), reason);
            kept.removeIf(each -> each.participantId().equals(participantId));
            kept.add(info);
            return info;
        }

        @Override
        public boolean release(String participantId) {
            return kept.removeIf(each -> each.participantId().equals(participantId));
        }

        @Override
        public List<OverrideInfo> overrides() {
            return List.copyOf(kept);
        }
    }

    /** Keeps the algorithms registered, the way the engine does. */
    private static final class RecordingRegistry implements EnergyAlgorithmRegistry {
        final Map<String, EnergyAlgorithm> registered = new ConcurrentHashMap<>();

        @Override
        public void registerAlgorithm(EnergyAlgorithm algorithm) {
            registered.put(algorithm.getId(), algorithm);
        }

        @Override
        public void registerAlgorithm(String id, int priority, EnergyAlgorithm algorithm) {
            registered.put(id, algorithm);
        }

        @Override
        public boolean unregisterAlgorithm(String id) {
            return registered.remove(id) != null;
        }

        @Override
        public List<EnergyAlgorithm> algorithms() {
            List<EnergyAlgorithm> all = new ArrayList<>();
            registered.forEach((id, algorithm) -> all.add(new EnergyAlgorithm() {
                @Override
                public List<Decision> evaluate(EnergyContext context) {
                    return algorithm.evaluate(context);
                }

                @Override
                public String getId() {
                    return id;
                }
            }));
            return all;
        }
    }

    private final RecordingOverrides overrides = new RecordingOverrides();
    private final RecordingRegistry registry = new RecordingRegistry();
    private final EnergyEngineStatus status = mock(EnergyEngineStatus.class);
    private final EnergyParticipantRegistry participants = mock(EnergyParticipantRegistry.class);
    private final ExecutorService executor = Fixtures.executor();
    private final LockableScriptEngine engine = mock(LockableScriptEngine.class);
    private EnergyScriptExtension extension = new EnergyScriptExtension(overrides, registry, status, participants,
            executor, Duration.ofSeconds(2), Clock.systemUTC());

    private final EnergyConsumer mode = EnergyConsumer.of("heatpump", "HP_Mode",
            ModeControllableProfile.of("normal", "boost"), 30);
    private final EnergyProvider battery = EnergyProvider.of("battery", "Battery_Power", ProviderRole.BATTERY);
    private final EnergyProvider inverter = EnergyProvider.controllable("inverter", "Inverter_Power",
            ProviderRole.BATTERY, "Inverter_Setpoint", -3000, 5000, null);
    private final EnergyProvider dcBattery = EnergyProvider.of("dcbattery", "Dc_Power", ProviderRole.BATTERY)
            .withControl("Dc_Setpoint", new QuantityType<>(-50, Units.AMPERE), new QuantityType<>(50, Units.AMPERE));

    @BeforeEach
    public void declareTheSite() {
        List<EnergyParticipant> all = List.of(CAR, BOILER, mode, battery, inverter, dcBattery);
        when(participants.getParticipants()).thenReturn(all);
        for (EnergyParticipant participant : all) {
            when(participants.getParticipant(participant.id())).thenReturn(participant);
        }
        when(status.getLastCycle()).thenReturn(EnergyEngineStatus.LastCycle.NONE);
        when(status.getOverrides()).thenAnswer(invocation -> overrides.overrides());
    }

    @AfterEach
    public void stopWorkers() {
        executor.shutdownNow();
    }

    private EnergyActions actionsOf(String script) {
        extension.scriptEngineCreated(script, engine);
        Object actions = extension.get(script, "energy");
        assertThat(actions, is(instanceOf(EnergyActions.class)));
        return (EnergyActions) actions;
    }

    @Test
    public void theEnergyPresetHandsOutTheActionsOfTheScript() {
        assertThat(extension.getPresets(), contains("energy"));
        assertThat(extension.getDefaultPresets(), is(empty()));
        Map<String, @Nullable Object> imported = extension.importPreset("a.js", "energy");
        assertThat(imported.keySet(), contains("energy"));
        assertThat(imported.get("energy"), is(sameInstance(extension.get("a.js", "energy"))));
        assertThat(extension.get("b.js", "energy"), is(not(sameInstance(imported.get("energy")))));
        assertThat(extension.importPreset("a.js", "media"), is(anEmptyMap()));
    }

    @Test
    public void anOverrideIsHandedToTheEngineForTheTimeAsked() {
        Map<String, @Nullable Object> result = actionsOf("a.js").override("car", "16 A", 7200, "early departure");

        assertThat(overrides.kept, hasSize(1));
        OverrideInfo info = overrides.kept.get(0);
        assertThat(info.participantId(), is("car"));
        assertThat(info.action(), is(ControlAction.amperes(16)));
        assertThat(info.expiresAt(), is(T0.plus(Duration.ofHours(2))));
        assertThat(info.reason(), is("early departure"));
        assertThat(result.get("participant"), is("car"));
        assertThat(result.get("action"), is("current=16 A"));
        assertThat(result.get("expiresAt"), is("2026-12-01T12:00:00Z"));
    }

    @Test
    public void anOverrideForAnUnknownParticipantNamesTheKnownOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> actionsOf("a.js").override("kar", "16 A", 60, ""));

        assertThat(e.getMessage(), allOf(containsString("kar"), containsString("car"), containsString("boiler")));
        assertThat(overrides.kept, is(empty()));
    }

    @Test
    public void anActionTheParticipantDoesNotTakeIsRefusedAtOnce() {
        EnergyActions actions = actionsOf("a.js");

        assertThrows(IllegalArgumentException.class, () -> actions.override("boiler", "16 A", 60, ""));
        assertThrows(IllegalArgumentException.class, () -> actions.override("car", "mode boost", 60, ""));
        assertThrows(IllegalArgumentException.class, () -> actions.override("heatpump", "ON", 60, ""));
        assertThrows(IllegalArgumentException.class, () -> actions.override("heatpump", "mode turbo", 60, ""));
        assertThrows(IllegalArgumentException.class, () -> actions.override("battery", "16 A", 60, ""));
        assertThrows(IllegalArgumentException.class, () -> actions.override("car", "sideways", 60, ""));
        assertThat(overrides.kept, is(empty()));

        actions.override("heatpump", "mode Boost", 60, "");
        actions.override("boiler", "OFF", 60, "");
        actions.override("car", "stop", 60, "");
        actions.override("car", "hold", 60, "");
        assertThat(overrides.kept, hasSize(3));
    }

    @Test
    public void aSetpointOutsideTheDeclaredRangeIsRefusedAtOnce() {
        EnergyActions actions = actionsOf("a.js");

        assertRefused(actions, "car", "40 A", "above the declared maximum of 32 A");
        assertRefused(actions, "car", "4 A", "below the declared minimum of 6 A");
        assertRefused(actions, "car", "-10 A", "takes no negative setpoint");
        assertRefused(actions, "car", "-2300 W", "takes no negative setpoint");
        assertRefused(actions, "inverter", "6 kW", "above the declared maximum of 5000 W");
        assertRefused(actions, "inverter", "-4 kW", "below the declared minimum of -3000 W");
        assertThat(overrides.kept, is(empty()));

        actions.override("car", "6 A", 60, "");
        actions.override("car", "32 A", 60, "");
        actions.override("car", "0 A", 60, "");
        actions.override("inverter", "-3 kW", 60, "");
        actions.override("inverter", "0 W", 60, "");
        assertThat(overrides.kept, hasSize(2));
    }

    @Test
    public void aPowerForACurrentRangeIsLeftToTheEngineToConvert() {
        actionsOf("a.js").override("car", "2300 W", 60, "");

        assertThat(overrides.kept.get(0).action(), is(ControlAction.watts(2300)));
    }

    @Test
    public void aProviderTakesOnlyTheDimensionOfItsRange() {
        EnergyActions actions = actionsOf("a.js");

        assertRefused(actions, "inverter", "10 A", "does not take");
        assertRefused(actions, "dcbattery", "1000 W", "does not take");
        assertRefused(actions, "dcbattery", "60 A", "above the declared maximum of 50 A");
        assertThat(overrides.kept, is(empty()));

        actions.override("dcbattery", "-20 A", 60, "");
        assertThat(overrides.kept.get(0).action(), is(ControlAction.amperes(-20)));
    }

    private static void assertRefused(EnergyActions actions, String participant, String action, String why) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> actions.override(participant, action, 60, ""));
        assertThat(e.getMessage(), allOf(containsString(participant), containsString(why)));
    }

    @Test
    public void aReleaseEndsTheOverrideAndAnEvaluationAsksForACycle() {
        EnergyActions actions = actionsOf("a.js");
        actions.override("car", "16 A", 60, "");
        when(status.triggerEvaluation()).thenReturn(true);

        assertThat(actions.release("car"), is(true));
        assertThat(actions.release("car"), is(false));
        assertThat(actions.evaluate(), is(true));
        verify(status).triggerEvaluation();
    }

    @Test
    public void theParticipantsAreListedWithTheirKind() {
        List<Map<String, @Nullable Object>> listed = actionsOf("a.js").participants();

        assertThat(listed.stream().map(each -> each.get("id")).toList(),
                contains("battery", "boiler", "car", "dcbattery", "heatpump", "inverter"));
        assertThat(listed.get(0).get("kind"), is("provider"));
        assertThat(listed.get(0).get("role"), is("battery"));
        assertThat(listed.get(2).get("kind"), is("consumer"));
        assertThat(listed.get(2).get("role"), is("controllable"));
    }

    @Test
    public void theStatusIsPlainValues() {
        when(status.isShadow()).thenReturn(true);
        when(status.getAlgorithms()).thenReturn(List.of(new AlgorithmInfo("surplus", 100)));
        EnergyActions actions = actionsOf("a.js");
        actions.override("car", "16 A", 60, "why");

        Map<String, @Nullable Object> view = actions.status();

        assertThat(view.get("shadow"), is(true));
        assertThat(view.get("stopped"), is(false));
        assertThat(view.get("level"), is(nullValue()));
        assertThat(view.get("overrides").toString(), containsString("why"));
        assertThat(view.get("algorithms").toString(), containsString("surplus"));
    }

    @Test
    public void aRegisteredAlgorithmIsKnownToTheEngineUnderItsId() {
        EnergyActions actions = actionsOf("a.js");

        actions.registerAlgorithm("sauna", 50, view -> List.of());

        assertThat(registry.registered.keySet(), contains("sauna"));
        assertThat(registry.registered.get("sauna").getPriority(), is(50));
    }

    @Test
    public void anAlgorithmIdOfAnotherScriptOrOfTheEngineIsRefused() {
        registry.registered.put("device-protection", context -> List.of());
        EnergyActions first = actionsOf("a.js");
        EnergyActions second = actionsOf("b.js");
        first.registerAlgorithm("sauna", 50, view -> List.of());

        assertThrows(IllegalArgumentException.class, () -> second.registerAlgorithm("sauna", 50, view -> List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> second.registerAlgorithm("device-protection", 50, view -> List.of()));
        assertThrows(IllegalArgumentException.class, () -> second.registerAlgorithm(" ", 50, view -> List.of()));
        // a script may register its own id again, which replaces it
        first.registerAlgorithm("sauna", 40, view -> List.of());
        assertThat(registry.registered.get("sauna").getPriority(), is(40));
    }

    @Test
    public void whenAScriptIsUnloadedItsAlgorithmsGoAndNoOneElsesDo() {
        EnergyActions first = actionsOf("a.js");
        EnergyActions second = actionsOf("b.js");
        first.registerAlgorithm("sauna", 50, view -> List.of());
        second.registerAlgorithm("garden", 60, view -> List.of());
        EnergyAlgorithm sauna = registry.registered.get("sauna");

        extension.unload("a.js");

        assertThat(registry.registered.keySet(), contains("garden"));
        // an engine cycle that already holds the algorithm gets nothing out of the unloaded script
        assertThat(sauna.evaluate(context()), is(empty()));
        // and the id is free for the script that is loaded next
        actionsOf("c.js").registerAlgorithm("sauna", 50, view -> List.of());
        assertThat(registry.registered.keySet(), containsInAnyOrder("sauna", "garden"));
    }

    @Test
    public void anOverrideOutlivesTheScriptThatAskedForIt() {
        actionsOf("a.js").override("car", "16 A", 7200, "early departure");

        extension.unload("a.js");

        assertThat(overrides.kept, hasSize(1));
    }

    @Test
    public void theAlgorithmCallsTheScriptUnderTheLockOfTheEngineItWasCreatedWith() {
        java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        when(engine.getLock()).thenReturn(lock);
        when(engine.getLockAcquisitionTimeoutMs()).thenReturn(1000L);
        boolean[] held = new boolean[1];
        actionsOf("a.js").registerAlgorithm("probe", 50, view -> {
            held[0] = lock.isHeldByCurrentThread();
            return List.of(Map.of("participant", "boiler", "action", "OFF"));
        });

        List<Decision> decisions = registry.registered.get("probe").evaluate(context());

        assertThat(decisions, hasSize(1));
        assertThat(held[0], is(true));
        assertThat(lock.isLocked(), is(false));
    }

    @Test
    public void aScriptEngineThatIsNotLockableIsCalledWithoutALock() {
        ScriptEngine plain = mock(ScriptEngine.class);
        extension.scriptEngineCreated("plain.py", plain);
        EnergyActions actions = (EnergyActions) extension.get("plain.py", "energy");
        actions.registerAlgorithm("probe", 50, view -> List.of(Map.of("participant", "boiler", "action", "ON")));

        assertThat(registry.registered.get("probe").evaluate(context()), hasSize(1));
    }

    @Test
    public void everyOtherTypeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> extension.get("a.js", "audio"));
        assertThat(extension.getTypes(), contains("energy"));
    }
}
