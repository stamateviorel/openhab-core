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
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;

/**
 * Tests the warning for bounds written as watts on an Item that holds a current.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ControlUnitCheckTest {

    private static EnergyConsumer wallbox(ControllableProfile profile) {
        return EnergyConsumer.of("EV_Charger_Current", profile);
    }

    @Test
    public void bareBoundsOnACurrentItemAreReportedWithTheFix() {
        String warning = ControlUnitCheck.mismatch(wallbox(ControllableProfile.watts(6, 16)), "Number:ElectricCurrent")
                .orElseThrow();

        assertThat(warning, allOf(containsString("read as watts"), containsString("EV_Charger_Current holds a current"),
                containsString("'6 A'")));
    }

    @Test
    public void boundsInTheUnitOfTheItemAreFine() {
        assertThat(ControlUnitCheck.mismatch(wallbox(ControllableProfile.amperes(6, 16)), "Number:ElectricCurrent"),
                is(java.util.Optional.empty()));
        assertThat(ControlUnitCheck.mismatch(wallbox(ControllableProfile.watts(500, 3000)), "Number:Power"),
                is(java.util.Optional.empty()));
        assertThat(ControlUnitCheck.mismatch(wallbox(ControllableProfile.watts(500, 3000)), "Number"),
                is(java.util.Optional.empty()));
        assertThat(ControlUnitCheck.mismatch(wallbox(ControllableProfile.watts(500, 3000)), null),
                is(java.util.Optional.empty()));
    }
}
