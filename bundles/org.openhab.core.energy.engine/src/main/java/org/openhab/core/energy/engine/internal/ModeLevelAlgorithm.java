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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.level.SgReadyMode;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Drives mode consumers - an SG-ready heat pump being the archetype - from the site energy level.
 * <p>
 * The level selects a position in the consumer's ordered mode list, most restricted first. A list of four modes
 * follows {@link SgReadyMode}: blocked, normal, encouraged and overcapacity select the first to the fourth mode. Any
 * other length is spread evenly over the same scale: blocked always selects the most restricted mode, overcapacity
 * the least restricted, and the two levels between select the nearest position, so three modes give blocked,
 * normal and encouraged the first, second and second mode and overcapacity the third.
 * <p>
 * A mode is held for at least the mode dwell time after the control Item last changed, which protects a compressor
 * against a level that flips between two slots. A consumer that is hands-off, not ready or still waiting for an
 * earlier command to be acknowledged is left alone.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class ModeLevelAlgorithm implements EnergyAlgorithm {

    /**
     * The id of this algorithm, as it appears in decisions and log lines.
     */
    public static final String ID = "mode-level";

    private volatile SteeringSettings settings;

    /**
     * Creates the algorithm with the default settings.
     */
    public ModeLevelAlgorithm() {
        this(SteeringSettings.defaults());
    }

    /**
     * Creates the algorithm as OSGi activates it.
     *
     * @param properties the engine configuration
     */
    @Activate
    public ModeLevelAlgorithm(Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties));
    }

    ModeLevelAlgorithm(SteeringSettings settings) {
        this.settings = settings;
    }

    /**
     * Re-reads the settings.
     *
     * @param properties the engine configuration
     */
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
                    || EngineProhibitions.isHandsOff(state) || !state.ready() || state.commandPending()) {
                continue;
            }
            EnergyConsumer consumer = maybeConsumer.get();
            ControlAction target = ControlAction.mode(modeFor(profile, context.level()));
            String reported = state.reportedState();
            if (reported != null) {
                if (EngineAcknowledgementTracker.reportsExactly(target, reported)) {
                    continue;
                }
                Optional<Duration> held = state.protectionElapsed(context.timestamp());
                if (held.isPresent() && held.get().compareTo(settings.modeDwell()) < 0) {
                    continue;
                }
            }
            decisions.add(new Decision(consumer.id(), target, ID, consumer.priority(), DecisionKind.OPTIMIZATION,
                    "the site level is " + context.level()));
        }
        return decisions;
    }

    /**
     * Returns the mode a site level selects out of a consumer's ordered modes.
     *
     * @param profile the mode profile, most restricted mode first
     * @param level the site level
     * @return the selected mode
     */
    static String modeFor(ModeControllableProfile profile, EnergyLevel level) {
        List<String> modes = profile.modes();
        if (modes.size() == SgReadyMode.values().length) {
            return modes.get(SgReadyMode.of(level).mode() - 1);
        }
        double scale = (double) level.code() / EnergyLevel.OVERCAPACITY.code();
        return modes.get((int) Math.round(scale * (modes.size() - 1)));
    }
}
