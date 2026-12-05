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

import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.engine.Decision;

/**
 * One proposal and what the cycle did with it, including the untrimmed original when the
 * electrical-limit floor reduced the action. Every outcome carries a status and a reason.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public record DecisionOutcome(Decision decision, @Nullable Decision original, DecisionStatus status, String detail) {

    /** Fills in a reason for an outcome that carries none of its own. */
    public DecisionOutcome {
        if (detail.isBlank()) {
            detail = decision.reason().isBlank() ? status.toString().toLowerCase(Locale.ROOT) : decision.reason();
        }
    }

    /** Creates an outcome for an unmodified decision. */
    public static DecisionOutcome of(Decision decision, DecisionStatus status, String detail) {
        return new DecisionOutcome(decision, null, status, detail);
    }

    /** Tests whether the electrical-limit floor changed the action before it was admitted. */
    public boolean trimmed() {
        return original != null;
    }

    /** Renders the outcome for a log line. */
    public String describe() {
        Decision proposed = original;
        String trim = proposed == null ? "" : " (trimmed from " + proposed.action().describe() + ")";
        return status + ": " + decision.describe() + trim + " - " + detail;
    }
}
