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
package org.openhab.core.energy.engine;

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A pure function from one cycle's {@link EnergyContext} to the decisions it proposes. Conflict resolution, limit
 * checks, shadow gating and the master stop stay with the engine and apply to every algorithm.
 * <p>
 * Implementations must not block, must not write to Items, and must tolerate an empty snapshot. An implementation
 * that throws is skipped for that cycle and logged.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@FunctionalInterface
@NonNullByDefault
public interface EnergyAlgorithm {

    /** The priority an algorithm gets when it declares none. */
    int DEFAULT_PRIORITY = 100;

    /**
     * Proposes what should happen this cycle.
     *
     * @param context the immutable snapshot of the cycle, shared with every other algorithm
     * @return the proposed decisions, possibly empty, never {@code null}
     */
    List<Decision> evaluate(EnergyContext context);

    /**
     * Returns the stable id of this algorithm. It orders algorithms, tags their decisions and addresses the
     * per-algorithm shadow configuration. The default is the simple class name, which is meaningless for a lambda;
     * register lambdas through {@link EnergyAlgorithmRegistry#registerAlgorithm(String, int, EnergyAlgorithm)}.
     *
     * @return the algorithm id
     */
    default String getId() {
        return getClass().getSimpleName();
    }

    /**
     * Returns the priority of decisions that do not state one. A numerically lower value is stronger.
     *
     * @return the default priority
     */
    default int getPriority() {
        return DEFAULT_PRIORITY;
    }
}
