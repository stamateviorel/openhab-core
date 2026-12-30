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
package org.openhab.core.io.rest.core.internal.backup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleException;

/**
 * Tests {@link Restarter}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RestarterTest {

    private final Bundle systemBundle = mock(Bundle.class);

    @BeforeEach
    public void setUp() {
        System.setProperty("karaf.restart.jvm.supported", "true");
    }

    @AfterEach
    public void tearDown() {
        System.clearProperty("karaf.restart.jvm.supported");
        System.clearProperty("karaf.restart.jvm");
        System.clearProperty("karaf.restart");
    }

    private boolean isSupported(Map<String, String> environment) {
        return new Restarter(systemBundle, environment).isSupported();
    }

    @Test
    public void restartIsOnlySupportedIfSomethingStartsOpenHabAgain() {
        assertTrue(isSupported(Map.of()));
        assertTrue(isSupported(Map.of("OPENHAB_STARTMODE", "daemon", "INVOCATION_ID", "1")));
        assertFalse(isSupported(Map.of("OPENHAB_STARTMODE", "daemon")));
        assertFalse(isSupported(Map.of("KARAF_EXEC", "exec")));

        System.clearProperty("karaf.restart.jvm.supported");
        assertFalse(isSupported(Map.of()));
    }

    @Test
    public void frameworkIsStoppedForRestart() throws BundleException {
        new Restarter(systemBundle, Map.of()).restart();

        verify(systemBundle).stop();
        assertTrue(Boolean.getBoolean("karaf.restart"));
        assertTrue(Boolean.getBoolean("karaf.restart.jvm"));
    }

    @Test
    public void laterShutdownIsNoRestartIfStoppingFailed() throws BundleException {
        doThrow(new BundleException("failed")).when(systemBundle).stop();
        new Restarter(systemBundle, Map.of()).restart();

        assertFalse(Boolean.getBoolean("karaf.restart"));
        assertFalse(Boolean.getBoolean("karaf.restart.jvm"));
    }
}
