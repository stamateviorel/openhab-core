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

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openhab.core.boot.internal.RestoreRunner.Phase;

/**
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RestoreRunnerTest {

    private static final int MAX_MOVES = 100;

    private static class PowerFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private @TempDir @NonNullByDefault({}) Path tempDir;
    private @NonNullByDefault({}) Path conf;
    private @NonNullByDefault({}) Path userdata;

    @BeforeEach
    public void setUp() throws IOException {
        createInstallation("0");
    }

    private void createInstallation(String name) throws IOException {
        conf = tempDir.resolve(name).resolve("conf");
        userdata = tempDir.resolve(name).resolve("userdata");
        write(conf, "items/old.items", "old");
        write(conf, "things/both.things", "old");
        write(conf, ".env", "kept");
        write(userdata, "jsondb/items.json", "old");
        write(userdata, "onlyold/file", "old");
        write(userdata, "uuid", "old");
        write(userdata, "etc/version.properties", "kept");
        write(userdata, "etc/custom.cfg", "old");
        write(userdata, "etc/onlyold.cfg", "kept");
        write(userdata, "backups/backup.zip", "kept");
        write(userdata, "cache/bundle", "kept");
        write(userdata, "logs/openhab.log", "kept");
        write(userdata, "tmp/file", "kept");

        write(conf, ".restore/new/items/new.items", "new");
        write(conf, ".restore/new/things/both.things", "new");
        write(userdata, ".restore/new/jsondb/items.json", "new");
        write(userdata, ".restore/new/jsondb/things.json", "new");
        write(userdata, ".restore/new/uuid", "new");
        write(userdata, ".restore/new/etc/custom.cfg", "new");
        write(userdata, ".restore/new/etc/onlynew.cfg", "new");
        setPhase(Phase.READY);
    }

    private static final Map<String, String> RESTORED = Map.ofEntries(Map.entry("conf/items/new.items", "new"),
            Map.entry("conf/things/both.things", "new"), Map.entry("conf/.env", "kept"),
            Map.entry("userdata/jsondb/items.json", "new"), Map.entry("userdata/jsondb/things.json", "new"),
            Map.entry("userdata/uuid", "new"), Map.entry("userdata/etc/version.properties", "kept"),
            Map.entry("userdata/etc/custom.cfg", "new"), Map.entry("userdata/etc/onlyold.cfg", "kept"),
            Map.entry("userdata/etc/onlynew.cfg", "new"), Map.entry("userdata/backups/backup.zip", "kept"),
            Map.entry("userdata/cache/bundle", "kept"), Map.entry("userdata/logs/openhab.log", "kept"),
            Map.entry("userdata/tmp/file", "kept"));

    @Test
    public void filesAreReplaced() throws IOException {
        new RestoreRunner(conf, userdata).run();

        assertEquals(RESTORED, readInstallation());
        assertEquals(Phase.COMPLETED, getPhase());
        assertEquals("old", Files.readString(conf.resolve(".restore/old/items/old.items")));
        assertEquals("old", Files.readString(userdata.resolve(".restore/old/onlyold/file")));
    }

    @Test
    public void folderWithBackupsIsKept() throws IOException {
        for (String folder : new String[] { "userdata/backup", "conf/backup" }) {
            createInstallation(folder.replace('/', '-'));
            Path backup = conf.resolveSibling(folder).resolve("backup.zip");
            write(backup.getParent(), "backup.zip", "kept");
            Path stateFile = userdata.resolve(".restore/state.properties");
            Files.writeString(stateFile, "phase=READY\nbackupsFolder=" + folder + "\n");

            new RestoreRunner(conf, userdata).run();

            assertEquals(Phase.COMPLETED, getPhase());
            assertEquals("kept", Files.readString(backup));
        }
    }

    @Test
    public void nothingHappensWithoutPreparedRestore() throws IOException {
        Map<String, String> before = readInstallation();
        for (Phase phase : new Phase[] { Phase.COMPLETED, Phase.FAILED }) {
            setPhase(phase);
            new RestoreRunner(conf, userdata).run();
            assertEquals(before, readInstallation());
        }
        Files.delete(userdata.resolve(".restore/state.properties"));
        new RestoreRunner(conf, userdata).run();
        assertEquals(before, readInstallation());
    }

    @Test
    public void nothingIsRemovedIfNewFilesAreMissing() throws IOException {
        Map<String, String> before = readInstallation();
        Files.move(conf.resolve(".restore"), tempDir.resolve("moved"));

        assertThrows(IOException.class, () -> new RestoreRunner(conf, userdata).run());

        assertEquals(before, readInstallation());
    }

    @Test
    public void interruptedRestoreIsContinued() throws IOException {
        int moves = 0;
        for (boolean interrupted = true; interrupted; moves++) {
            assertTrue(moves < MAX_MOVES);
            createInstallation("interrupted" + moves);
            interrupted = runAndFail(moves, new PowerFailure(), null);
            new RestoreRunner(conf, userdata).run();

            assertEquals(RESTORED, readInstallation(), "interrupted after " + moves + " moves");
            assertEquals(Phase.COMPLETED, getPhase());
        }
        assertTrue(moves > 10);
    }

    @Test
    public void failedRestoreIsUndone() throws IOException {
        Map<String, String> before = readInstallation();
        for (int moves = 0;; moves++) {
            assertTrue(moves < MAX_MOVES);
            createInstallation("failed" + moves);
            runAndFail(moves, null, null);
            if (getPhase() == Phase.COMPLETED) {
                assertTrue(moves > 10);
                break;
            }
            assertEquals(before, readInstallation(), "failed after " + moves + " moves");
            assertEquals(Phase.FAILED, getPhase());
        }
    }

    @Test
    public void interruptedUndoIsContinued() throws IOException {
        Map<String, String> before = readInstallation();
        int failAfter = 11;
        for (int moves = 0;; moves++) {
            assertTrue(moves < MAX_MOVES);
            createInstallation("undo" + moves);
            boolean interrupted = runAndFail(failAfter, new PowerFailure(), failAfter + 1 + moves);
            new RestoreRunner(conf, userdata).run();

            assertEquals(before, readInstallation(), "undo interrupted after " + moves + " moves");
            assertEquals(Phase.FAILED, getPhase());
            if (!interrupted) {
                assertTrue(moves > 5);
                break;
            }
        }
    }

    /**
     * Runs a restore that is interrupted before a certain move. Without an error, or if the interruption comes later,
     * the first failure is an {@link IOException}.
     */
    private boolean runAndFail(int failAfter, @Nullable RuntimeException error, @Nullable Integer interruptAfter)
            throws IOException {
        RestoreRunner runner = new RestoreRunner(conf, userdata) {
            private int count;

            @Override
            void move(String restoreFolder, String file, boolean back) throws IOException {
                int current = count++;
                if (error != null && current == (interruptAfter != null ? interruptAfter : failAfter)) {
                    throw error;
                }
                if (current == failAfter) {
                    throw new IOException("Failed");
                }
                super.move(restoreFolder, file, back);
            }
        };
        try {
            runner.run();
            return false;
        } catch (PowerFailure e) {
            return true;
        }
    }

    private Map<String, String> readInstallation() throws IOException {
        Map<String, String> files = new TreeMap<>();
        for (Path root : new Path[] { conf, userdata }) {
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.filter(Files::isRegularFile).toList()) {
                    String name = root.getParent().relativize(path).toString().replace('\\', '/');
                    if (!name.contains("/.restore/")) {
                        files.put(name, Files.readString(path));
                    }
                }
            }
        }
        return files;
    }

    private void setPhase(Phase phase) throws IOException {
        Properties state = new Properties();
        state.setProperty("phase", phase.name());
        try (OutputStream out = Files.newOutputStream(userdata.resolve(".restore/state.properties"))) {
            state.store(out, null);
        }
    }

    private Phase getPhase() throws IOException {
        Properties state = new Properties();
        try (InputStream in = Files.newInputStream(userdata.resolve(".restore/state.properties"))) {
            state.load(in);
        }
        return Phase.valueOf(state.getProperty("phase", ""));
    }

    private static void write(Path root, String name, String content) throws IOException {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
