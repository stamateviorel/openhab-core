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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.osgi.service.component.annotations.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * This is the structural half of the shadow-only rule. There is no code path anywhere in the engine
 * that sends a command to an Item, which is a property a reviewer can check by grepping the bundle
 * for {@code sendCommand} and {@code postUpdate} and finding nothing: the only Item access is
 * {@code getState()} in {@link RegistryItemStateReader}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = ActuationSink.class)
public class LoggingActuationSink implements ActuationSink {

    /** The id of this sink, as it appears in log lines. */
    public static final String ID = "log";

    private final Logger logger = LoggerFactory.getLogger(LoggingActuationSink.class);
    private final RepeatedLineFilter dispatchedLines = new RepeatedLineFilter();

    @Override
    public String getId() {
        return ID;
    }

    /** Logs the decision. */
    @Override
    public void dispatch(Decision decision, EnergyContext context) {
        // the reason is left out of the comparison: it may carry an elapsed time that grows every
        // cycle
        if (dispatchedLines.isNew(decision.participantId() + "\n" + decision.algorithmId(),
                decision.participantId() + " " + decision.action().describe() + " " + decision.kind())) {
            logger.info("Energy decision dispatched at {}: {}", context.timestamp(), decision.describe());
        } else {
            logger.debug("Energy decision dispatched at {}: {}", context.timestamp(), decision.describe());
        }
    }
}
