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
package org.openhab.core.energy.metering;

import java.time.Instant;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.metering.dto.MeterDTO;
import org.openhab.core.energy.metering.dto.MeterHistoryDTO;
import org.openhab.core.energy.metering.dto.MeterOverviewDTO;

/**
 * Works out how much each declared meter counted in a range of time, and what that cost, from the readings the meter
 * Items persist.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface MeterUsageService {

    /**
     * Returns the meters that are declared.
     *
     * @return the meters, ordered by commodity and label
     */
    List<MeterDTO> getMeters();

    /**
     * Returns the use and the cost of every meter per bucket. Nothing after the present is counted.
     *
     * @param from the start of the range
     * @param to the end of the range
     * @param interval {@code hour}, {@code day} or {@code month}, or {@code null} to choose one from the length of the
     *            range
     * @param serviceId the persistence service to read, or {@code null} for the default one
     * @return the history
     * @throws IllegalArgumentException if the interval is unknown, or the range is empty or too long for it
     * @throws MeteringUnavailableException if there is no queryable persistence service to read
     */
    MeterHistoryDTO getHistory(Instant from, Instant to, @Nullable String interval, @Nullable String serviceId)
            throws MeteringUnavailableException;

    /**
     * Returns the use and the cost of every meter today, this month and this year.
     *
     * @param serviceId the persistence service to read, or {@code null} for the default one
     * @return the overview
     * @throws MeteringUnavailableException if there is no queryable persistence service to read
     */
    MeterOverviewDTO getOverview(@Nullable String serviceId) throws MeteringUnavailableException;
}
