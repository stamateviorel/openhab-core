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

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.automation.EnergyActions;
import org.openhab.core.energy.engine.EnergyAlgorithmRegistry;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.price.EnergyPriceRegistry;

/**
 * The {@link EnergyActions} one script gets. It remembers the algorithms its script registered so that they go when the
 * script does.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class EnergyActionsImpl implements EnergyActions {

    /**
     * What every script's actions share.
     *
     * @param overrides the overrides the engine applies
     * @param registry where algorithms are registered
     * @param status the engine's read-only status
     * @param participantRegistry the participants the engine knows
     * @param prices the price registry, when one is bound
     * @param forecasts the forecast registry, when one is bound
     * @param executor where script algorithms are called
     * @param budget how long a script algorithm may take
     * @param clock the clock the warning limit reads
     * @param owners which script registered which algorithm id
     */
    record Services(EnergyOverrides overrides, EnergyAlgorithmRegistry registry, EnergyEngineStatus status,
            EnergyParticipantRegistry participantRegistry, Supplier<@Nullable EnergyPriceRegistry> prices,
            Supplier<@Nullable ForecastRegistry> forecasts, ExecutorService executor, Duration budget, Clock clock,
            Map<String, String> owners, RateLimitedWarnings warnings) {

        Services(EnergyOverrides overrides, EnergyAlgorithmRegistry registry, EnergyEngineStatus status,
                EnergyParticipantRegistry participantRegistry, Supplier<@Nullable EnergyPriceRegistry> prices,
                Supplier<@Nullable ForecastRegistry> forecasts, ExecutorService executor, Duration budget,
                Clock clock) {
            this(overrides, registry, status, participantRegistry, prices, forecasts, executor, budget, clock,
                    new ConcurrentHashMap<>(), new RateLimitedWarnings(clock));
        }
    }

    private final String scriptId;
    private final Services services;
    private final Supplier<@Nullable ScriptEngine> engine;
    private final Map<String, ScriptedAlgorithm> registered = new ConcurrentHashMap<>();

    EnergyActionsImpl(String scriptId, Services services, Supplier<@Nullable ScriptEngine> engine) {
        this.scriptId = scriptId;
        this.services = services;
        this.engine = engine;
    }

    @Override
    public Map<String, @Nullable Object> override(String participantId, String action, long durationSeconds,
            String reason) {
        EnergyParticipant participant = services.participantRegistry().getParticipant(participantId);
        if (participant == null) {
            throw new IllegalArgumentException("'" + participantId + "' is not an energy participant; known: "
                    + participants().stream().map(each -> String.valueOf(each.get("id"))).toList());
        }
        ControlAction parsed = ActionParser.parse(action);
        requireTakenBy(participant, parsed);
        DeclaredRange.require(participant, parsed);
        OverrideInfo info = services.overrides().override(participantId, parsed, Duration.ofSeconds(durationSeconds),
                reason);
        return overrideOf(info);
    }

    @Override
    public boolean release(String participantId) {
        return services.overrides().release(participantId);
    }

    @Override
    public boolean evaluate() {
        return services.status().triggerEvaluation();
    }

    @Override
    public Map<String, @Nullable Object> status() {
        EnergyEngineStatus status = services.status();
        Map<String, @Nullable Object> view = new LinkedHashMap<>();
        view.put("shadow", status.isShadow());
        view.put("stopped", status.isStopped());
        view.put("actuating", status.isActuating());
        EnergyEngineStatus.LastCycle last = status.getLastCycle();
        EnergyCycleDTO cycle = last.summary();
        view.put("level", cycle == null ? null : cycle.level);
        List<Map<String, @Nullable Object>> decisions = new ArrayList<>();
        for (EnergyDecisionDTO decision : last.decisions()) {
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("participant", decision.participantId);
            entry.put("algorithm", decision.algorithmId);
            entry.put("action", decision.action);
            entry.put("status", decision.status);
            entry.put("reason", decision.reason);
            decisions.add(entry);
        }
        view.put("decisions", decisions);
        view.put("overrides", status.getOverrides().stream().map(EnergyActionsImpl::overrideOf).toList());
        view.put("algorithms", status.getAlgorithms().stream().map(algorithm -> {
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("id", algorithm.id());
            entry.put("priority", algorithm.priority());
            return entry;
        }).toList());
        return view;
    }

    @Override
    public List<Map<String, @Nullable Object>> participants() {
        List<Map<String, @Nullable Object>> all = new ArrayList<>();
        for (EnergyParticipant participant : services.participantRegistry().getParticipants()) {
            Map<String, @Nullable Object> entry = new LinkedHashMap<>();
            entry.put("id", participant.id());
            if (participant instanceof EnergyConsumer consumer) {
                entry.put("kind", "consumer");
                entry.put("role", consumer.profile().kind().names().get(0));
            } else if (participant instanceof EnergyProvider provider) {
                entry.put("kind", "provider");
                entry.put("role", provider.role().names().get(0));
            }
            all.add(entry);
        }
        all.sort(Comparator.comparing(entry -> String.valueOf(entry.get("id"))));
        return all;
    }

    @Override
    public void registerAlgorithm(String id, int priority,
            Function<Map<String, @Nullable Object>, @Nullable Object> function) {
        if (id.isBlank()) {
            throw new IllegalArgumentException("an algorithm needs an id");
        }
        String owner = services.owners().get(id);
        boolean takenByOther = owner == null
                ? services.registry().algorithms().stream().anyMatch(each -> each.getId().equals(id))
                : !owner.equals(scriptId);
        if (takenByOther) {
            throw new IllegalArgumentException("the algorithm id '" + id + "' is already in use");
        }
        ScriptedAlgorithm algorithm = new ScriptedAlgorithm(id, priority, function, engine, this::view,
                services.executor(), services.budget(), services.warnings());
        ScriptedAlgorithm previous = registered.put(id, algorithm);
        if (previous != null) {
            previous.dispose();
        }
        services.owners().put(id, scriptId);
        services.registry().registerAlgorithm(id, priority, algorithm);
    }

    @Override
    public boolean unregisterAlgorithm(String id) {
        ScriptedAlgorithm algorithm = registered.remove(id);
        if (algorithm == null) {
            return false;
        }
        algorithm.dispose();
        services.owners().remove(id, scriptId);
        return services.registry().unregisterAlgorithm(id);
    }

    /** Removes everything this script registered; the script is gone. */
    void dispose() {
        for (String id : List.copyOf(registered.keySet())) {
            unregisterAlgorithm(id);
        }
    }

    private Map<String, @Nullable Object> view(EnergyContext context) {
        return ContextViews.of(context, services.prices().get(), services.forecasts().get());
    }

    private static Map<String, @Nullable Object> overrideOf(OverrideInfo info) {
        Map<String, @Nullable Object> entry = new LinkedHashMap<>();
        entry.put("participant", info.participantId());
        entry.put("action", info.action().describe());
        entry.put("expiresAt", info.expiresAt().toString());
        entry.put("reason", info.reason());
        return entry;
    }

    /** Refuses an action the participant's declaration has no way to carry out, so the script learns at once. */
    private static void requireTakenBy(EnergyParticipant participant, ControlAction action) {
        if (action instanceof ControlAction.Hold) {
            return;
        }
        boolean takes;
        if (participant instanceof EnergyConsumer consumer) {
            PowerProfile profile = consumer.profile();
            takes = switch (action) {
                case ControlAction.SetCurrent current -> profile.kind() == PowerProfile.Kind.CONTROLLABLE;
                case ControlAction.SetPower power -> profile.kind() == PowerProfile.Kind.CONTROLLABLE;
                case ControlAction.Stop stop -> profile.kind() == PowerProfile.Kind.CONTROLLABLE;
                case ControlAction.Switch onOff -> profile.kind() != PowerProfile.Kind.MODE_CONTROLLABLE;
                case ControlAction.SetMode mode -> profile instanceof ModeControllableProfile modes
                        && modes.modes().stream().anyMatch(each -> each.equalsIgnoreCase(mode.mode()));
                case ControlAction.Hold hold -> true;
            };
        } else if (participant instanceof EnergyProvider provider) {
            takes = provider.isControllable() && switch (action) {
                case ControlAction.SetPower power -> provider.isPowerClamped();
                case ControlAction.SetCurrent current -> !provider.isPowerClamped();
                case ControlAction.Stop stop -> true;
                default -> false;
            };
        } else {
            takes = false;
        }
        if (!takes) {
            throw new IllegalArgumentException(
                    "'" + participant.id() + "' does not take '" + action.describe() + "' as declared");
        }
    }
}
