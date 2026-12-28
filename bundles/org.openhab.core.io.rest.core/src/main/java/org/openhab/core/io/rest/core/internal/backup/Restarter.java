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

import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Restarts the JVM of openHAB by stopping it with the exit code that lets the start script or systemd start it again.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class Restarter {

    private static final String KARAF_RESTART = "karaf.restart";
    private static final String KARAF_RESTART_JVM = "karaf.restart.jvm";
    private static final String KARAF_RESTART_JVM_SUPPORTED = "karaf.restart.jvm.supported";

    private final Logger logger = LoggerFactory.getLogger(Restarter.class);

    private final Bundle systemBundle;
    private final Map<String, String> environment;

    Restarter(Bundle systemBundle, Map<String, String> environment) {
        this.systemBundle = systemBundle;
        this.environment = environment;
    }

    boolean isSupported() {
        // The start script does not start openHAB again itself if it runs as a daemon or replaces the shell, as in
        // Docker.
        // Whether something else does is only known for systemd.
        boolean startedAgainByScript = !"daemon".equals(environment.get("OPENHAB_STARTMODE"))
                && !"exec".equals(environment.get("KARAF_EXEC"));
        return Boolean.getBoolean(KARAF_RESTART_JVM_SUPPORTED)
                && (startedAgainByScript || environment.containsKey("INVOCATION_ID"));
    }

    void restart() {
        logger.info("Restarting openHAB");
        // Karaf needs both, with only one of them it stops or restarts inside of the same JVM.
        System.setProperty(KARAF_RESTART, "true");
        System.setProperty(KARAF_RESTART_JVM, "true");
        try {
            systemBundle.stop();
        } catch (BundleException e) {
            System.setProperty(KARAF_RESTART, "false");
            System.setProperty(KARAF_RESTART_JVM, "false");
            logger.warn("Failed to restart openHAB: {}", e.getMessage());
        }
    }
}
