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
package org.openhab.core.energy.engine.internal.support;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.time.Duration;
import java.util.Map;
import java.util.OptionalDouble;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Reading the battery settings.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatterySettingsTest {

    @Test
    public void anUnconfiguredSiteKeepsTenPercentAndChargesToTheTop() {
        BatterySettings settings = BatterySettings.defaults();

        assertThat(settings.reserveSoc(), is(10.0));
        assertThat(settings.maxSoc(), is(100.0));
        assertThat(settings.reserveItem(), is(nullValue()));
    }

    @Test
    public void gridChargingIsOnUnlessSwitchedOff() {
        assertThat(BatterySettings.defaults().gridCharge(), is(true));
        assertThat(BatterySettings.fromProperties(Map.of("batteryGridCharge", "false")).gridCharge(), is(false));
        assertThat(BatterySettings.fromProperties(Map.of("batteryGridCharge", false)).gridCharge(), is(false));
    }

    @Test
    public void textFromAConfigFileIsAccepted() {
        BatterySettings settings = BatterySettings.fromProperties(
                Map.of("batteryReserveSoc", "25", "batteryMaxSoc", "90.5", "batteryReserveItem", " Backup_Reserve "));

        assertThat(settings.reserveSoc(), is(25.0));
        assertThat(settings.maxSoc(), is(90.5));
        assertThat(settings.reserveItem(), is("Backup_Reserve"));
    }

    @Test
    public void aValueOutsideZeroToOneHundredFallsBackToTheDefault() {
        BatterySettings settings = BatterySettings
                .fromProperties(Map.of("batteryReserveSoc", "-5", "batteryMaxSoc", "140"));

        assertThat(settings, is(BatterySettings.defaults()));
    }

    @Test
    public void theReserveItemReplacesTheFixedReserveWhileItHasAReading() {
        BatterySettings settings = BatterySettings.fromProperties(Map.of("batteryReserveSoc", "20"));

        assertThat(settings.effectiveReserve(OptionalDouble.of(35)), is(35.0));
        assertThat(settings.effectiveReserve(OptionalDouble.of(0)), is(0.0));
        assertThat(settings.effectiveReserve(OptionalDouble.empty()), is(20.0));
        assertThat(settings.effectiveReserve(OptionalDouble.of(180)), is(20.0));
    }

    @Test
    public void theWriteProtectionDefaultsAreConservative() {
        BatterySettings settings = BatterySettings.defaults();

        assertThat(settings.setpointStep(), is(100.0));
        assertThat(settings.minInterval(), is(Duration.ofSeconds(30)));
        assertThat(settings.neutralTimeout(), is(Duration.ofMinutes(15)));
        assertThat(settings.shaveMargin(), is(500.0));
    }

    @Test
    public void nonsenseWriteProtectionFallsBackToTheDefaults() {
        BatterySettings settings = BatterySettings.fromProperties(
                Map.of("batterySetpointStep", "0", "batterySetpointInterval", "-3", "batteryNeutralTimeout", "x"));

        assertThat(settings, is(BatterySettings.defaults()));
    }

    @Test
    public void thePriceStrategyIsOffUnlessAskedFor() {
        assertThat(BatterySettings.defaults().priceAware(), is(false));
        assertThat(BatterySettings.fromProperties(Map.of("batteryStrategy", "price-aware")).priceAware(), is(true));
        assertThat(BatterySettings.fromProperties(Map.of("batteryStrategy", "nonsense")).priceAware(), is(false));
        assertThat(BatterySettings.defaults().capacityKwh(), is(nullValue()));
    }
}
