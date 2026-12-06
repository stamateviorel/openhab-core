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
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.automation.module.script.ScriptExtensionProvider;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.energy.engine.EnergyAlgorithmRegistry;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.spi.EnergyParticipantRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Gives scripts the {@code energy} preset: {@code require('@runtime/energy')} in openhab-js, or
 * {@code scriptExtension.importPreset("energy")} in the other JSR223 languages.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = ScriptExtensionProvider.class)
public class EnergyScriptExtension implements ScriptExtensionProvider {

    static final String PRESET = "energy";
    static final String TYPE = "energy";
    static final String THREAD_POOL_NAME = "energyscripts";

    private final EnergyActionsImpl.Services services;
    private final Map<String, EnergyActionsImpl> actions = new ConcurrentHashMap<>();
    private final Map<String, ScriptEngine> engines = new ConcurrentHashMap<>();
    private volatile @Nullable EnergyPriceRegistry prices;
    private volatile @Nullable ForecastRegistry forecasts;

    @Activate
    public EnergyScriptExtension(@Reference EnergyOverrides overrides, @Reference EnergyAlgorithmRegistry registry,
            @Reference EnergyEngineStatus status, @Reference EnergyParticipantRegistry participantRegistry) {
        this(overrides, registry, status, participantRegistry, ThreadPoolManager.getPool(THREAD_POOL_NAME),
                ScriptedAlgorithm.DEFAULT_BUDGET, Clock.systemUTC());
    }

    EnergyScriptExtension(EnergyOverrides overrides, EnergyAlgorithmRegistry registry, EnergyEngineStatus status,
            EnergyParticipantRegistry participantRegistry, ExecutorService executor, java.time.Duration budget,
            Clock clock) {
        this.services = new EnergyActionsImpl.Services(overrides, registry, status, participantRegistry, () -> prices,
                () -> forecasts, executor, budget, clock);
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPrices(EnergyPriceRegistry registry) {
        prices = registry;
    }

    protected void unsetPrices(EnergyPriceRegistry registry) {
        prices = null;
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecasts(ForecastRegistry registry) {
        forecasts = registry;
    }

    protected void unsetForecasts(ForecastRegistry registry) {
        forecasts = null;
    }

    @Override
    public Collection<String> getDefaultPresets() {
        return Set.of();
    }

    @Override
    public Collection<String> getPresets() {
        return Set.of(PRESET);
    }

    @Override
    public Collection<String> getTypes() {
        return Set.of(TYPE);
    }

    @Override
    public @Nullable Object get(String scriptIdentifier, String type) throws IllegalArgumentException {
        if (!TYPE.equals(type)) {
            throw new IllegalArgumentException("unknown type '" + type + "'");
        }
        return actions.computeIfAbsent(scriptIdentifier,
                id -> new EnergyActionsImpl(id, services, () -> engines.get(id)));
    }

    @Override
    public Map<String, @Nullable Object> importPreset(String scriptIdentifier, String preset) {
        if (!PRESET.equals(preset)) {
            return Map.of();
        }
        Object energy = get(scriptIdentifier, TYPE);
        return energy == null ? Map.of() : Map.of(TYPE, energy);
    }

    @Override
    public void scriptEngineCreated(String scriptIdentifier, ScriptEngine scriptEngine) {
        engines.put(scriptIdentifier, scriptEngine);
    }

    @Override
    public void unload(String scriptIdentifier) {
        engines.remove(scriptIdentifier);
        EnergyActionsImpl removed = actions.remove(scriptIdentifier);
        if (removed != null) {
            removed.dispose();
        }
    }
}
