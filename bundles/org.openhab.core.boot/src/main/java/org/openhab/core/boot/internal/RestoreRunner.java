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
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Replaces the configuration and user data with those of a backup that was unpacked while openHAB was running.
 * <p>
 * Both folders contain a hidden folder with the new files, so that they only have to be renamed. Every step can be
 * repeated, so that a restore that was interrupted, for example by a power failure, continues at the next start. If a
 * step fails, all steps are undone.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RestoreRunner {

    enum Phase {
        /** The new files are complete, nothing has been changed yet. */
        READY,
        REMOVING_OLD,
        ADDING_NEW,
        UNDO_ADDING_NEW,
        UNDO_REMOVING_OLD,
        COMPLETED,
        FAILED
    }

    static final String RESTORE_FOLDER = ".restore";
    static final String NEW_FOLDER = "new";
    static final String OLD_FOLDER = "old";
    static final String STATE_FILE = "state.properties";
    static final String PHASE = "phase";
    static final String ERROR = "error";
    private static final String NEW_FILES = "files";
    /** The folder with the backups, if it is in one of the folders that are restored. */
    static final String BACKUPS_FOLDER = "backupsFolder";

    private static final String ETC = "etc";
    /** Folders that are not part of a backup or, like the logs, still needed after a restore. */
    private static final Set<String> KEPT_USERDATA = Set.of("backups", "cache", "tmp", "logs", "piper", "vosk",
            "whisper");

    private final Logger logger = Logger.getLogger(RestoreRunner.class.getName());

    private final Path conf;
    private final Path userdata;
    private final Path stateFile;
    private final Properties state = new Properties();

    RestoreRunner(Path conf, Path userdata) {
        this.conf = conf;
        this.userdata = userdata;
        this.stateFile = userdata.resolve(RESTORE_FOLDER).resolve(STATE_FILE);
    }

    void run() throws IOException {
        if (!Files.exists(stateFile)) {
            return;
        }
        try (InputStream in = Files.newInputStream(stateFile)) {
            state.load(in);
        }
        Phase phase = Phase.valueOf(state.getProperty(PHASE, ""));
        if (phase == Phase.COMPLETED || phase == Phase.FAILED) {
            return;
        }
        logger.info("Restoring a backup");
        if (phase == Phase.READY) {
            state.setProperty(NEW_FILES, String.join("\n", listNewFiles()));
            phase = enter(Phase.REMOVING_OLD);
        }
        List<String> newFiles = state.getProperty(NEW_FILES, "").lines().toList();

        if (phase == Phase.REMOVING_OLD) {
            try {
                removeOld(newFiles);
                phase = enter(Phase.ADDING_NEW);
            } catch (IOException e) {
                phase = undo(Phase.UNDO_REMOVING_OLD, e);
            }
        }
        if (phase == Phase.ADDING_NEW) {
            try {
                for (String file : newFiles) {
                    move(NEW_FOLDER, file, false);
                }
                enter(Phase.COMPLETED);
                logger.info("The backup has been restored");
                return;
            } catch (IOException e) {
                phase = undo(Phase.UNDO_ADDING_NEW, e);
            }
        }
        if (phase == Phase.UNDO_ADDING_NEW) {
            for (String file : newFiles) {
                move(NEW_FOLDER, file, true);
            }
            phase = enter(Phase.UNDO_REMOVING_OLD);
        }
        if (phase == Phase.UNDO_REMOVING_OLD) {
            for (String file : list(OLD_FOLDER)) {
                move(OLD_FOLDER, file, false);
            }
            enter(Phase.FAILED);
            logger.warning("The backup has not been restored, the previous files are in place again");
        }
    }

    private Phase undo(Phase phase, IOException e) throws IOException {
        logger.log(Level.SEVERE, "Failed to restore the backup", e);
        state.setProperty(ERROR, e.toString());
        return enter(phase);
    }

    private Phase enter(Phase phase) throws IOException {
        state.setProperty(PHASE, phase.name());
        Path temp = stateFile.resolveSibling(STATE_FILE + ".part");
        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING); OutputStream out = Channels.newOutputStream(channel)) {
            state.store(out, null);
            channel.force(true);
        }
        Files.move(temp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return phase;
    }

    private List<String> listNewFiles() throws IOException {
        List<String> files = list(NEW_FOLDER);
        if (files.stream().noneMatch(file -> file.startsWith("conf/"))
                || files.stream().noneMatch(file -> file.startsWith("userdata/"))) {
            throw new IOException("The files to restore are missing");
        }
        return files;
    }

    /**
     * Moves all files away that are replaced or do not exist in the backup. In the etc folder, which also contains
     * files of the installed version, only those that are replaced are moved.
     */
    private void removeOld(List<String> newFiles) throws IOException {
        List<String> files = new ArrayList<>();
        listFolder(conf, "conf/", Set.of(), files);
        listFolder(userdata, "userdata/", KEPT_USERDATA, files);
        files.removeIf(file -> file.startsWith("userdata/etc/") && !newFiles.contains(file));
        files.remove(state.getProperty(BACKUPS_FOLDER));
        for (String file : files) {
            move(OLD_FOLDER, file, true);
        }
    }

    private List<String> list(String folder) throws IOException {
        List<String> files = new ArrayList<>();
        listFolder(conf.resolve(RESTORE_FOLDER).resolve(folder), "conf/", Set.of(), files);
        listFolder(userdata.resolve(RESTORE_FOLDER).resolve(folder), "userdata/", KEPT_USERDATA, files);
        return files;
    }

    private static void listFolder(Path folder, String prefix, Set<String> ignored, List<String> files)
            throws IOException {
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (DirectoryStream<Path> children = Files.newDirectoryStream(folder)) {
            for (Path child : children) {
                String name = child.getFileName().toString();
                if (name.startsWith(".") && !prefix.endsWith("/etc/") || ignored.contains(name)) {
                    continue;
                }
                if (ETC.equals(name) && "userdata/".equals(prefix)) {
                    listFolder(child, prefix + ETC + "/", Set.of(), files);
                } else {
                    files.add(prefix + name);
                }
            }
        }
    }

    /**
     * Moves a file from a folder of the restore to its place, or back. A file that is not there anymore has already
     * been moved.
     */
    void move(String restoreFolder, String file, boolean back) throws IOException {
        int separator = file.indexOf('/');
        Path root = "conf".equals(file.substring(0, separator)) ? conf : userdata;
        String name = file.substring(separator + 1);
        Path stored = root.resolve(RESTORE_FOLDER).resolve(restoreFolder).resolve(name);
        Path source = back ? root.resolve(name) : stored;
        Path target = back ? stored : root.resolve(name);
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.createDirectories(target.getParent());
        // This fails if the target exists, which is never the case unless something else changed the files.
        Files.move(source, target);
    }
}
