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
 * The history of one meter.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class MeterSeriesDTO extends MeterFiguresDTO {

    /** The meter. */
    public MeterDTO meter = new MeterDTO();

    /** The figures per bucket, in time order. */
    public List<MeterBucketDTO> buckets = new ArrayList<>();
}
