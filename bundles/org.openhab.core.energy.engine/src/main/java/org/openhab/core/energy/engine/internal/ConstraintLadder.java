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

import java.util.Comparator;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.DecisionKind;

/**
 * The one fixed constraint ladder, written out once so that the order is readable rather than
 * emergent. The master stop is not a rung here because it is not a decision kind: it is enforced in
 * {@link EnergyEngine#runCycleNow()}, which returns before a snapshot is taken, before any
 * algorithm is invoked and therefore before any decision of any kind exists.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class ConstraintLadder {

    /**
     * The total order the ladder induces on decisions: strongest rung first, then {@link
     * Decision#PRIORITY_ORDER}, which breaks every remaining tie on the decision's own content and
     * therefore carries nothing between cycles.
     */
    static final Comparator<Decision> STRENGTH_ORDER = (left, right) -> {
        int byRung = Integer.compare(rank(left.kind()), rank(right.kind()));
        return byRung != 0 ? byRung : Decision.PRIORITY_ORDER.compare(left, right);
    };

    private ConstraintLadder() {
    }

    /** Returns the rung a decision kind sits on. */
    static int rank(DecisionKind kind) {
        return switch (kind) {
            case ELECTRICAL_LIMIT -> 0;
            case DEVICE_PROTECTION -> 1;
            case LEVEL_GATE -> 2;
            case OPTIMIZATION -> 3;
        };
    }
}
