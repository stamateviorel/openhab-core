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

import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;

/**
 * What the script tests of this bundle have in common.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class Fixtures {

    static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    static final EnergyConsumer CAR = EnergyConsumer.of("car", "Car_Current", ControllableProfile.amperes(6, 32), 10);
    static final EnergyConsumer BOILER = EnergyConsumer.of("boiler", "Boiler_Switch", SimpleProfile.plain(), 20);

    private Fixtures() {
    }

    static EnergyContext context(ParticipantState... states) {
        EnergyContext.Builder builder = EnergyContext.builder(T0, EnergyLevel.NORMAL).gridWatts(-1500).pvWatts(3200);
        for (ParticipantState state : states) {
            builder.participant(state);
        }
        return builder.build();
    }

    static EnergyContext context() {
        return context(ParticipantState.of(CAR), ParticipantState.of(BOILER));
    }

    static ExecutorService executor() {
        return Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "energy-script-test");
            thread.setDaemon(true);
            return thread;
        });
    }
}
