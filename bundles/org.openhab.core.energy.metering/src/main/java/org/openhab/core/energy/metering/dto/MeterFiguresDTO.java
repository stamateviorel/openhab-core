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
package org.openhab.core.energy.metering.dto;

/**
 * What a meter counted in a span of time.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class MeterFiguresDTO {

    /** The use in the unit of the meter, absent when the readings do not tell. */
    public Double usage;

    /** The cost of the use, absent when the meter has no price or the use is not known. */
    public Double cost;
}
