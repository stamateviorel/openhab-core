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
package org.openhab.core.energy.engine.support;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The ids of the algorithms that share one walk over the flexible consumers. A decision carries the id of the
 * algorithm it is made for, so the walk and the algorithm have to agree on it.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class AlgorithmIds {

    /** Switches simple consumers on the surplus. */
    public static final String DEFAULT_SURPLUS = "default-surplus";

    /** Steers setpoint consumers on the surplus. */
    public static final String CONTROLLABLE_SURPLUS = "controllable-surplus";

    /** Starts programs in their planned window. */
    public static final String BATCH_WINDOW = "batch-window";

    /** Runs energy demands in their planned hours. */
    public static final String DEMAND_WINDOW = "demand-window";

    private AlgorithmIds() {
    }
}
