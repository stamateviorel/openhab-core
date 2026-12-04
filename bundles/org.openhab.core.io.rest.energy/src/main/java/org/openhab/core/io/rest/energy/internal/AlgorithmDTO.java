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

/**
 * An algorithm the engine evaluates.
 *
 * @author Stamate Viorel - Initial contribution
 */
public class AlgorithmDTO {

    /** The algorithm id. */
    public String id = "";

    /** The priority its decisions carry, lower is stronger. */
    public int priority;
}
