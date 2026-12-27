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
package org.openhab.core.energy.history.dto;

/**
 * The energy figures of the whole range.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistoryTotalsDTO extends EnergyHistoryFiguresDTO {

    /** The share of the home load that was not drawn from the grid, 0 to 1. Absent without a load or a grid. */
    public Double selfSufficiency;

    /** The share of the PV production that was not exported, 0 to 1. Absent without production or a grid. */
    public Double selfConsumption;

    /** The currency of the cost and the compensation, absent when there is no price. */
    public String currency;
}
