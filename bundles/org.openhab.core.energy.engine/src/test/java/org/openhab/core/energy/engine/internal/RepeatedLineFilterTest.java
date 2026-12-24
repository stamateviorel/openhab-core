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
import static org.hamcrest.Matchers.is;

import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RepeatedLineFilterTest {

    @Test
    public void aRepeatedLineIsNotNewAndAChangedOneIs() {
        RepeatedLineFilter filter = new RepeatedLineFilter();

        assertThat(filter.isNew("boiler", "ON"), is(true));
        assertThat(filter.isNew("boiler", "ON"), is(false));
        assertThat(filter.isNew("boiler", "OFF"), is(true));
    }

    @Test
    public void twoSubjectsOfOneParticipantDoNotReplaceEachOther() {
        RepeatedLineFilter filter = new RepeatedLineFilter();

        filter.isNew("boiler\nprotection", "ON");
        filter.isNew("boiler\nsurplus", "ON");

        assertThat(filter.isNew("boiler\nprotection", "ON"), is(false));
        assertThat(filter.isNew("boiler\nsurplus", "ON"), is(false));
    }

    @Test
    public void aParticipantThatLeavesIsReportedAgainWhenItComesBack() {
        RepeatedLineFilter filter = new RepeatedLineFilter();
        filter.isNew("boiler\nprotection", "ON");
        filter.isNew("sauna", "ON");

        filter.retainOnly(Set.of("sauna"));

        assertThat(filter.isNew("boiler\nprotection", "ON"), is(true));
        assertThat(filter.isNew("sauna", "ON"), is(false));
    }
}
