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
 * What one meter shows now and what it counted today, this month and this year.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class MeterSummaryDTO {

    /** The meter. */
    public MeterDTO meter = new MeterDTO();

    /** What the Item shows now: the total of a counter, the rate of a flow. Absent when it has no state. */
    public Double state;

    /** Since local midnight. */
    public MeterFiguresDTO today = new MeterFiguresDTO();

    /** Since the first of the month. */
    public MeterFiguresDTO month = new MeterFiguresDTO();

    /** Since the first of January. */
    public MeterFiguresDTO year = new MeterFiguresDTO();
}
