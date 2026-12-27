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
import static org.hamcrest.Matchers.*;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Reading the capacity tariff settings.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class CapacitySettingsTest {

    private static boolean limits(Object action) {
        return CapacitySettings.fromProperties(Map.of("capacityAction", action)).limit();
    }

    @Test
    public void aSiteThatNamesNoActionLimits() {
        assertThat(CapacitySettings.defaults().limit(), is(true));
        assertThat(limits(" "), is(true));
    }

    @Test
    public void theTwoActionsAreReadWhateverTheirCase() {
        assertThat(limits("limit"), is(true));
        assertThat(limits(" Limit "), is(true));
        assertThat(limits("observe"), is(false));
        assertThat(limits("OBSERVE"), is(false));
    }

    @Test
    public void anActionThatIsNeitherOfTheTwoLimitsNothing() {
        for (Object mistyped : List.<Object> of("observ", "limt", "limit loads", "true", true, 1)) {
            assertThat(String.valueOf(mistyped), limits(mistyped), is(false));
        }
    }

    @Test
    public void onlyAnActionThatIsNeitherOfTheTwoIsReported() {
        Map<String, String> rejected = new TreeMap<>();

        CapacitySettings.fromProperties(Map.of(), rejected::put);
        CapacitySettings.fromProperties(Map.of("capacityAction", "Observe"), rejected::put);
        CapacitySettings.fromProperties(Map.of("capacityAction", "limit"), rejected::put);

        assertThat(rejected, is(anEmptyMap()));

        CapacitySettings.fromProperties(Map.of("capacityAction", "observ"), rejected::put);

        assertThat(rejected.keySet(), contains("capacityAction"));
        assertThat(rejected.get("capacityAction"), containsString("'observ'"));
        assertThat(rejected.get("capacityAction"), containsString("nothing is limited"));
    }
}
