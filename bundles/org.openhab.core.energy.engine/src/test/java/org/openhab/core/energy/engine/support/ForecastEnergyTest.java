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
package org.openhab.core.energy.engine.support;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.is;

import java.time.Duration;
import java.time.Instant;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.library.unit.Units;

/**
 * The energy read out of a forecast, and the forecast that holds none.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ForecastEnergyTest {

    private static final Instant START = Instant.parse("2026-07-01T10:00:00Z");

    private static ForecastSeries solar(Unit<?> unit, double... values) {
        return ForecastSeries.of(ForecastRole.SOLAR_PRODUCTION, "fixture", unit, START,
                SlotSeries.hourly(START, values));
    }

    @Test
    public void aPowerAndAnEnergyForecastCarryEnergy() {
        assertThat(ForecastEnergy.carriesEnergy(solar(Units.WATT, 2000)), is(true));
        assertThat(ForecastEnergy.carriesEnergy(solar(Units.KILOWATT_HOUR, 2)), is(true));
        assertThat(ForecastEnergy.energyOf(solar(Units.WATT, 2000), 0), is(closeTo(2.0, 1e-9)));
    }

    @Test
    public void anIrradianceForecastCarriesNoEnergyAndCountsAsNone() {
        ForecastSeries irradiance = solar(Units.IRRADIANCE, 400, 800);

        assertThat(ForecastEnergy.carriesEnergy(irradiance), is(false));
        assertThat(ForecastEnergy.energyOf(irradiance, 1), is(0.0));
        assertThat(ForecastEnergy.kilowattHours(irradiance, START, START.plus(Duration.ofHours(2))), is(0.0));
    }

    @Test
    public void theEnergyOfASpanTakesTheShareOfASlotThatOverlaps() {
        ForecastSeries power = solar(Units.WATT, 2000, 4000);

        assertThat(ForecastEnergy.kilowattHours(power, START.plus(Duration.ofMinutes(30)),
                START.plus(Duration.ofMinutes(90))), is(closeTo(3.0, 1e-9)));
    }
}
