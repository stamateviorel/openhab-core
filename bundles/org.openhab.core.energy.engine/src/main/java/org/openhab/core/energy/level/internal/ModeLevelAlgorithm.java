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
package org.openhab.core.energy.level.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.ReasonCodes;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Drives mode consumers - an SG-ready heat pump being the archetype - from the site energy level.
 * The level selects a position in the consumer's ordered mode list, most restricted first. A consumer
 * its user put in {@link ChargeMode#OFF} is held at its most restricted mode whatever the level.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class ModeLevelAlgorithm implements EnergyAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "mode-level";

    private volatile SteeringSettings settings;

    /** Creates the algorithm with the default settings. */
    public ModeLevelAlgorithm() {
        this(SteeringSettings.defaults());
    }

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public ModeLevelAlgorithm(Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties));
    }

    ModeLevelAlgorithm(SteeringSettings settings) {
        this.settings = settings;
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        List<Decision> decisions = new ArrayList<>();
        for (ParticipantState state : context.consumers()) {
            Optional<EnergyConsumer> maybeConsumer = state.consumer();
            if (maybeConsumer.isEmpty() || !(maybeConsumer.get().profile() instanceof ModeControllableProfile profile)
                    || EngineProhibitions.isHandsOff(state) || state.commandPending()) {
                continue;
            }
            // the user's off holds the most restricted mode, which starts nothing, so it does not wait for readiness
            boolean off = state.chargeMode() == ChargeMode.OFF;
            if (!off && !state.ready()) {
                continue;
            }
            EnergyConsumer consumer = maybeConsumer.get();
            ControlAction target = ControlAction
                    .mode(off ? profile.mostRestricted() : modeFor(profile, context.level()));
            String reported = state.reportedState();
            if (reported != null) {
                if (EngineUnits.reportsExactly(target, reported)) {
                    continue;
                }
                Optional<Duration> held = state.protectionElapsed(context.timestamp());
                if (held.isPresent() && held.get().compareTo(settings.modeDwell()) < 0) {
                    continue;
                }
            }
            Decision decision = new Decision(consumer.id(), target, ID, consumer.priority(), DecisionKind.OPTIMIZATION,
                    off ? "its mode is off" : "the site level is " + context.level());
            decisions.add(off ? decision.withReasonCode(ReasonCodes.MODE_OFF, Map.of()) : decision);
        }
        return decisions;
    }

    /** Returns the mode a site level selects out of a consumer's ordered modes. */
    public static String modeFor(ModeControllableProfile profile, EnergyLevel level) {
        List<String> modes = profile.modes();
        if (modes.size() == SgReadyMode.values().length) {
            return modes.get(SgReadyMode.of(level).mode() - 1);
        }
        double scale = (double) level.code() / EnergyLevel.OVERCAPACITY.code();
        return modes.get((int) Math.round(scale * (modes.size() - 1)));
    }
}
