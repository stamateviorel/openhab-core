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
package org.openhab.core.boot.internal;

import java.io.IOException;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

/**
 * Applies a prepared restore. Karaf calls this from its boot class path, before it starts any bundle.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RestoreActivator implements BundleActivator {

    /** Tells the REST API that a prepared restore will be applied by the next start. */
    static final String SUPPORTED_PROPERTY = "openhab.restore.supported";

    private final Logger logger = Logger.getLogger(RestoreActivator.class.getName());

    @Override
    public void start(@NonNullByDefault({}) BundleContext context) {
        String conf = System.getProperty("openhab.conf");
        String userdata = System.getProperty("openhab.userdata");
        if (conf == null || userdata == null) {
            return;
        }
        System.setProperty(SUPPORTED_PROPERTY, "true");
        try {
            new RestoreRunner(Path.of(conf), Path.of(userdata)).run();
        } catch (IOException | RuntimeException e) {
            // openHAB has to start in any case.
            logger.log(Level.SEVERE, "Restoring the backup was interrupted and continues at the next start", e);
        }
    }

    @Override
    public void stop(@NonNullByDefault({}) BundleContext context) {
    }
}
