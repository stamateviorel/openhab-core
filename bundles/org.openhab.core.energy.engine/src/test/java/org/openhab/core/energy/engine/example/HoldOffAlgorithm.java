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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.ConfigValues;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;

/**
 * Keeps one device off while another one runs: the boiler waits while the sauna heats.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = "org.openhab.energy.holdoff", configurationPolicy = ConfigurationPolicy.REQUIRE)
public class HoldOffAlgorithm implements EnergyAlgorithm {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "hold-off";

    /** Stronger than the surplus algorithms at 100, weaker than the limits and protections of the engine. */
    static final int PRIORITY = 50;

    private volatile Settings settings;

    /**
     * What the site configured.
     *
     * @param running the participant that is watched
     * @param waiting the participant that is kept off
     * @param thresholdW the draw of the watched participant from which the other one waits
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Settings(String running, String waiting, double thresholdW) {

        static Settings from(Map<String, Object> properties) {
            return new Settings(ConfigValues.text(properties, "running", ""),
                    ConfigValues.text(properties, "waiting", ""),
                    ConfigValues.notNegative(properties, "threshold", 500));
        }
    }

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public HoldOffAlgorithm(Map<String, Object> properties) {
        settings = Settings.from(properties);
    }

    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = Settings.from(properties);
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public int getPriority() {
        return PRIORITY;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        Settings now = settings;
        Optional<ParticipantState> running = context.participant(now.running());
        if (running.isEmpty() || context.participant(now.waiting()).isEmpty()) {
            return List.of();
        }
        // without a reading there is nothing to go by, and a guess would switch the other device for no reason
        if (!running.get().hasMeasurement() || running.get().measuredWatts() <= now.thresholdW()) {
            return List.of();
        }
        return List.of(Decision.of(now.waiting(), new ControlAction.Switch(false), ID, PRIORITY,
                now.running() + " is running"));
    }
}
