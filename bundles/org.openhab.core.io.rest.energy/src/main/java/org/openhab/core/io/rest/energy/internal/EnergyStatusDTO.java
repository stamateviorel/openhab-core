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
package org.openhab.core.io.rest.energy.internal;

import java.util.ArrayList;
import java.util.List;

import org.openhab.core.energy.events.dto.EnergyCycleDTO;

/**
 * The state of the energy engine.
 * <p>
 * Enumerated values in this and the related energy DTOs are the Java enum names and are written in capitals, for
 * example the {@code level} of the last cycle is {@code NORMAL} and a decision status is {@code APPLIED}. The
 * {@code energy} metadata keys and the user interface use lower-case names; the metadata parser reads either case.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class EnergyStatusDTO {

    /** Whether decisions are only logged rather than dispatched. */
    public boolean shadow;

    /** Whether the master stop is engaged. */
    public boolean stopped;

    /**
     * Whether the engine really switches devices through the site-wide command target. {@code false} while stopped,
     * in shadow mode, or when no command target that writes is selected and installed.
     */
    public boolean actuating;

    /** Why {@link #actuating} is {@code false}, empty when it is {@code true}. */
    public String actuationNote = "";

    /** The last cycle, absent before the first one has run. */
    public EnergyCycleDTO lastCycle;

    /** The decisions of the last cycle. */
    public List<DecisionDTO> lastDecisions = new ArrayList<>();

    /** The algorithms of the next cycle, in evaluation order. */
    public List<AlgorithmDTO> algorithms = new ArrayList<>();

    /** The overrides in force, which the engine applies instead of its own decision until they lapse. */
    public List<OverrideDTO> overrides = new ArrayList<>();
}
