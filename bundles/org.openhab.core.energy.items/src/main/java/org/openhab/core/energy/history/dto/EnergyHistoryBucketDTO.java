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
 * The energy figures of one bucket.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyHistoryBucketDTO extends EnergyHistoryFiguresDTO {

    /** The start of the bucket, ISO-8601, aligned to the local time. */
    public String start = "";

    /** The end of the bucket, exclusive, ISO-8601. */
    public String end = "";

    /**
     * Whether the figures cover only part of the bucket: it starts before the requested {@code from}, or reaches past
     * {@code to} or the present.
     */
    public boolean partial;

    /** Whether some hours of the bucket are not in the figures yet, because they are still being prepared. */
    public boolean pending;
}
