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
package org.openhab.core.energy.automation.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.ControlAction;

/**
 * Reads what a script writes for an action.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@SuppressWarnings("null")
public class ActionParserTest {

    @Test
    public void currentsAndPowersAreReadWithTheirUnit() {
        assertThat(ActionParser.parse("16 A"), is(ControlAction.amperes(16)));
        assertThat(ActionParser.parse("16A"), is(ControlAction.amperes(16)));
        assertThat(ActionParser.parse("7.5 a"), is(ControlAction.amperes(7.5)));
        assertThat(ActionParser.parse("-2000 W"), is(ControlAction.watts(-2000)));
        assertThat(ActionParser.parse("2,5 kW"), is(ControlAction.watts(2500)));
    }

    @Test
    public void switchesStopsAndHoldsAreReadInAnyCase() {
        assertThat(ActionParser.parse("ON"), is(ControlAction.on()));
        assertThat(ActionParser.parse(" off "), is(ControlAction.off()));
        assertThat(ActionParser.parse("Stop"), is(ControlAction.stop()));
        assertThat(ActionParser.parse("HOLD"), is(ControlAction.hold()));
    }

    @Test
    public void aModeKeepsTheCaseOfItsName() {
        assertThat(ActionParser.parse("mode Boost"), is(ControlAction.mode("Boost")));
        assertThat(ActionParser.parse("MODE boost"), is(ControlAction.mode("boost")));
    }

    @Test
    public void anythingElseIsRefusedWithAnExample() {
        for (String text : new String[] { "", "16", "sixteen A", "16 V", "mode", "mode ", "ON now" }) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ActionParser.parse(text));
            assertThat(e.getMessage().contains("16 A"), is(true));
        }
    }
}
