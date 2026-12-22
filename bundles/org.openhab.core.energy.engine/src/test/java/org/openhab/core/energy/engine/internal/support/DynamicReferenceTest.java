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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link DynamicReference}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class DynamicReferenceTest {

    @Test
    public void unbindingTheReplacedServiceKeepsItsReplacement() {
        DynamicReference<Object> reference = new DynamicReference<>();
        Object first = new Object();
        Object replacement = new Object();
        reference.set(first);
        reference.set(replacement);

        assertThat(reference.unset(first), is(false));
        assertThat(reference.get(), is(sameInstance(replacement)));
    }

    @Test
    public void unbindingTheBoundServiceClearsIt() {
        DynamicReference<Object> reference = new DynamicReference<>();
        Object service = new Object();
        reference.set(service);

        assertThat(reference.unset(service), is(true));
        assertThat(reference.get(), is(nullValue()));
    }
}
