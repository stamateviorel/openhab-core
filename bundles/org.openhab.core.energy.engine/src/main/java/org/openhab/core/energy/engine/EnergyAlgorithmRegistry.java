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
 * Lets code without its own OSGi bundle, such as a script, contribute an {@link EnergyAlgorithm} and withdraw it
 * again. Add-ons publish an {@link EnergyAlgorithm} as an OSGi service instead. Shadow mode and the master stop
 * cannot be changed through this interface.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyAlgorithmRegistry {

    /** Registers an algorithm that carries its own identity. */
    void registerAlgorithm(EnergyAlgorithm algorithm);

    /** Registers an algorithm under an explicit id, replacing any registration under the same id. */
    void registerAlgorithm(String id, int priority, EnergyAlgorithm algorithm);

    /**
     * Removes a previously registered algorithm.
     *
     * @return {@code true} if an algorithm was removed
     */
    boolean unregisterAlgorithm(String id);

    /** Returns the algorithms of the next cycle, in evaluation order. */
    List<EnergyAlgorithm> algorithms();
}
