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
package org.openhab.core.energy.price;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * One condition of a conditional grid tariff, for example winter, Monday to Saturday, 07:00 to 22:00. An empty month or
 * day set means every month or day; a period may wrap midnight.
 *
 * @param id the period's stable id
 * @param months the months the period applies in, empty meaning every month
 * @param days the days of the week the period applies on, empty meaning every day
 * @param from the local time the period starts at, inclusive
 * @param to the local time the period ends at, exclusive; equal to {@code from} meaning the whole day
 * @param amount what this period adds per unit of energy, in the series' currency and unit
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record TariffPeriod(String id, Set<Month> months, Set<DayOfWeek> days, LocalTime from, LocalTime to,
        double amount) {

    /**
     * Validates the period and takes immutable copies.
     *
     * @throws IllegalArgumentException if the id is blank or the amount is not finite
     */
    public TariffPeriod {
        if (id.isBlank()) {
            throw new IllegalArgumentException("a tariff period needs an id");
        }
        if (!Double.isFinite(amount)) {
            throw new IllegalArgumentException("the amount of tariff period '" + id + "' must be a finite number");
        }
        months = months.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(months));
        days = days.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(days));
    }

    /**
     * Creates a period that applies at every hour of the months it is in season.
     *
     * @param id the period's stable id
     * @param months the months, empty meaning every month
     * @param amount what the period adds per unit of energy
     * @return the period
     */
    public static TariffPeriod allDay(String id, Set<Month> months, double amount) {
        return new TariffPeriod(id, months, Set.of(), LocalTime.MIDNIGHT, LocalTime.MIDNIGHT, amount);
    }

    /**
     * Tells whether this period is in force at a moment.
     *
     * @param moment the moment, in the tariff calendar's zone
     * @return {@code true} if month, day and time all match
     */
    public boolean applies(ZonedDateTime moment) {
        if (!months.isEmpty() && !months.contains(moment.getMonth())) {
            return false;
        }
        if (!days.isEmpty() && !days.contains(moment.getDayOfWeek())) {
            return false;
        }
        return coversTime(moment.toLocalTime());
    }

    /**
     * Tells whether the time of day falls inside this period, midnight wrap included.
     *
     * @param time the local time
     * @return {@code true} if the period covers it
     */
    public boolean coversTime(LocalTime time) {
        if (from.equals(to)) {
            return true;
        }
        if (from.isBefore(to)) {
            return !time.isBefore(from) && time.isBefore(to);
        }
        return !time.isBefore(from) || time.isBefore(to);
    }
}
