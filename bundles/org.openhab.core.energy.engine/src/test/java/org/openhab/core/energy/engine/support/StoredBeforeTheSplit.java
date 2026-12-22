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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.OpenHAB;
import org.openhab.core.storage.json.internal.JsonStorageService;

/**
 * The JSON storage of a running installation over a folder of a test, to try what was stored before the split into
 * modules against the classes of today.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class StoredBeforeTheSplit extends JsonStorageService implements AutoCloseable {

    private static final String FORMER = "org.openhab.core.energy.engine.internal.";

    private final Path folder;

    /**
     * Starts the storage service over a folder.
     *
     * @param userData the folder that stands in for the user data folder
     */
    public StoredBeforeTheSplit(Path userData) {
        System.setProperty(OpenHAB.USERDATA_DIR_PROG_ARGUMENT, userData.toString());
        folder = userData.resolve("jsondb");
        activate(Map.of());
    }

    /**
     * Writes a storage file the way a build from before the split left it.
     *
     * @param name the name of the storage
     * @param key the key of the one entry
     * @param formerClass the name the class of the value had inside the engine's internal package
     * @param value the stored value, as JSON
     * @throws IOException if the file cannot be written
     */
    public void left(String name, String key, String formerClass, String value) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(name + ".json"), "{\n  \"" + key + "\": {\n    \"class\": \"" + FORMER
                + formerClass + "\",\n    \"value\": " + value + "\n  }\n}\n");
    }

    /**
     * Writes everything out and returns a storage file as it is on disk now.
     *
     * @param name the name of the storage
     * @return the content of the file
     * @throws IOException if the file cannot be read
     */
    public String onDisk(String name) throws IOException {
        deactivate();
        return Files.readString(folder.resolve(name + ".json"));
    }

    @Override
    public void close() {
        deactivate();
        System.clearProperty(OpenHAB.USERDATA_DIR_PROG_ARGUMENT);
    }
}
