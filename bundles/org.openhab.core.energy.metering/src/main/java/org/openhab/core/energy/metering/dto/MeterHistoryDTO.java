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

import java.util.ArrayList;
import java.util.List;

/**
 * The use and the cost of every meter in a range of time.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class MeterHistoryDTO {

    /** The start of the range, ISO-8601. */
    public String from = "";

    /** The end of the range, ISO-8601. */
    public String to = "";

    /** The bucket width: {@code hour}, {@code day} or {@code month}. */
    public String interval = "";

    /** The persistence service the readings were read from. */
    public String serviceId = "";

    /** One entry per meter. */
    public List<MeterSeriesDTO> meters = new ArrayList<>();

    /** What is wrong with a declaration or with the readings, in plain words. */
    public List<String> warnings = new ArrayList<>();
}
