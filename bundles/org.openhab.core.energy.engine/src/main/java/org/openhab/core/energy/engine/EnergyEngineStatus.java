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
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.events.EnergyCycleDTO;
import org.openhab.core.energy.events.EnergyDecisionDTO;

/**
 * A read-only view of the energy engine for whoever reports on it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface EnergyEngineStatus {

    /** Returns whether decisions are only logged rather than dispatched. */
    boolean isShadow();

    /** Returns whether the master stop is engaged. */
    boolean isStopped();

    /**
     * Returns whether the engine is really switching devices through the site-wide command target. It is not when
     * the master stop is engaged, shadow mode is on, or no command target that writes is selected and installed.
     */
    boolean isActuating();

    /** Returns why {@link #isActuating()} is {@code false}, or an empty text when it is {@code true}. */
    String getActuationNote();

    /** Returns the summary of the last cycle, or {@code null} before the first one has run. */
    @Nullable
    EnergyCycleDTO getLastCycle();

    /** Returns every decision of the last cycle and what became of it, empty before the first one has run. */
    List<EnergyDecisionDTO> getLastDecisions();

    /** Returns the algorithms of the next cycle, in evaluation order. */
    List<AlgorithmInfo> getAlgorithms();

    /**
     * Asks for a cycle outside the fixed tick.
     *
     * @return {@code true} if a cycle was submitted or queued behind the debounce window, {@code false} if the
     *         request was refused because the engine is stopped
     */
    boolean triggerEvaluation();
}
