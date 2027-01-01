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
package org.openhab.core.backup;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A place outside the openHAB server that backups are copied to, such as a network share or a cloud storage. Add-ons
 * provide a destination by registering an OSGi service with this interface.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface BackupDestination {

    enum State {
        /** Required settings are missing. */
        NOT_CONFIGURED,
        /** The user has to allow the access with {@link BackupDestination#authorize()}. */
        AUTHORIZATION_REQUIRED,
        READY
    }

    /**
     * What a user has to do to allow the access to the destination.
     *
     * @param url the page to open in any browser
     * @param code the code to enter there
     * @param expires the time until which the code is valid
     */
    record Authorization(String url, String code, Instant expires) {
    }

    /**
     * Returns the unique ID, which must not change.
     */
    String getId();

    String getLabel();

    /**
     * Returns the PID of the service that has the settings of the destination.
     */
    String getConfigurationPID();

    State getState();

    /**
     * Stores a file under its name and returns when it is complete. If that fails, no incomplete file with that name
     * may remain.
     */
    void upload(Path file) throws IOException;

    /**
     * Deletes a file that was stored with {@link #upload(Path)}. It is not an error if it does not exist anymore.
     */
    void delete(String name) throws IOException;

    /**
     * Starts allowing the access. The state changes to {@link State#READY} after the user has confirmed it.
     *
     * @throws UnsupportedOperationException if the destination only needs its settings
     */
    default Authorization authorize() throws IOException {
        throw new UnsupportedOperationException();
    }
}
