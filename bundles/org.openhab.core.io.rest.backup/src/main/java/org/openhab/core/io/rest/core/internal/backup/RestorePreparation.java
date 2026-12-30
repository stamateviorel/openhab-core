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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * Unpacks a backup into hidden folders next to the files it replaces. The files are only replaced by
 * <code>org.openhab.core.boot</code> at the next start, because add-ons write to them while openHAB is running. The
 * names of the folders and the state file have to match those used there.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class RestorePreparation {

    enum State {
        PENDING,
        COMPLETED,
        FAILED
    }

    record Restore(State state, String name, @Nullable String error) {
    }

    private static final String SUPPORTED_PROPERTY = "openhab.restore.supported";
    private static final String RESTORE_FOLDER = ".restore";
    private static final String NEW_FOLDER = "new";
    private static final String OLD_FOLDER = "old";
    private static final String STATE_FILE = "state.properties";
    private static final String PHASE = "phase";
    private static final String PHASE_READY = "READY";
    private static final String PHASE_COMPLETED = "COMPLETED";
    private static final String PHASE_FAILED = "FAILED";
    private static final String NAME = "name";
    private static final String ERROR = "error";
    private static final String BACKUPS_FOLDER = "backupsFolder";

    private static final int MAX_REPORTED_FOLDERS = 5;

    private static final Pattern VERSION_PATTERN = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?.*");

    private final Path confFolder;
    private final Path userdataFolder;
    private final String version;

    RestorePreparation(Path confFolder, Path userdataFolder, String version) {
        this.confFolder = confFolder;
        this.userdataFolder = userdataFolder;
        this.version = version;
    }

    /**
     * Returns whether the distribution applies a prepared restore when it starts.
     */
    boolean isSupported() {
        return Boolean.getBoolean(SUPPORTED_PROPERTY);
    }

    @Nullable
    Restore getRestore() throws IOException {
        Properties state = readState();
        if (state == null) {
            return null;
        }
        State result = switch (state.getProperty(PHASE, "")) {
            case PHASE_READY -> State.PENDING;
            case PHASE_COMPLETED -> State.COMPLETED;
            default -> State.FAILED;
        };
        return new Restore(result, state.getProperty(NAME, ""), state.getProperty(ERROR));
    }

    /**
     * Checks and unpacks a backup.
     *
     * @param excludedEntries files in the user data that belong to the installed version
     */
    void unpack(Path archive, String backupVersion, Path backupsFolder, Set<String> excludedEntries,
            Set<String> excludedUserdata) throws IOException {
        checkVersion(backupVersion);
        String backups = getBackupsEntry(backupsFolder);
        checkFolders(backups, excludedUserdata);
        if (!deleteFiles()) {
            throw new IOException("The previous restore has not been finished. Restart openHAB to continue it");
        }
        try (FileSystem zip = FileSystems.newFileSystem(archive)) {
            Set<String> excluded = new HashSet<>(excludedEntries);
            if (backups != null) {
                excluded.add(backups);
            }
            unpack(zip.getPath("/conf"), confFolder, excluded, Set.of());
            unpack(zip.getPath("/userdata"), userdataFolder, excluded, excludedUserdata);
        } catch (NoSuchFileException e) {
            throw new IOException("The backup is not complete, it does not contain " + e.getFile(), e);
        }
    }

    /**
     * Lets the next start replace the files.
     */
    void setPending(String name, Path backupsFolder) throws IOException {
        Properties state = new Properties();
        String backups = getBackupsEntry(backupsFolder);
        if (backups != null) {
            state.setProperty(BACKUPS_FOLDER, backups);
        }
        state.setProperty(PHASE, PHASE_READY);
        state.setProperty(NAME, name);
        Path file = getStateFile();
        Path temp = file.resolveSibling(STATE_FILE + ".part");
        try (OutputStream out = Files.newOutputStream(temp)) {
            state.store(out, null);
        }
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Deletes the files of a restore that could not be prepared.
     */
    void discard() throws IOException {
        if (readState() == null) {
            deleteFolders();
        }
    }

    /**
     * Cancels a restore that is waiting for the next start.
     *
     * @return {@code false} if there is none
     */
    boolean cancel() throws IOException {
        Restore restore = getRestore();
        return restore != null && restore.state() == State.PENDING && deleteFiles();
    }

    /**
     * Deletes the replaced files after a restart. The result is kept.
     */
    void cleanUp() throws IOException {
        Properties state = readState();
        if (state != null && isFinished(state)) {
            deleteFolders();
        }
    }

    private static boolean isFinished(Properties state) {
        String phase = state.getProperty(PHASE, "");
        return PHASE_COMPLETED.equals(phase) || PHASE_FAILED.equals(phase);
    }

    private boolean deleteFiles() throws IOException {
        Properties state = readState();
        if (state != null) {
            if (!isFinished(state) && !PHASE_READY.equals(state.getProperty(PHASE))) {
                // The only copy of the previous files may be in these folders.
                return false;
            }
            // It is deleted first, so that the files of a restore that is waiting are never incomplete.
            Files.delete(getStateFile());
        }
        deleteFolders();
        return true;
    }

    private void deleteFolders() throws IOException {
        for (Path root : new Path[] { confFolder, userdataFolder }) {
            delete(root.resolve(RESTORE_FOLDER).resolve(NEW_FOLDER));
            delete(root.resolve(RESTORE_FOLDER).resolve(OLD_FOLDER));
        }
    }

    private Path getStateFile() {
        return userdataFolder.resolve(RESTORE_FOLDER).resolve(STATE_FILE);
    }

    private @Nullable Properties readState() throws IOException {
        Properties state = new Properties();
        try (InputStream in = Files.newInputStream(getStateFile())) {
            state.load(in);
        } catch (NoSuchFileException e) {
            return null;
        }
        return state;
    }

    /**
     * Returns the name of the folder with the backups if it is in one of the restored folders, as the backups must not
     * be replaced.
     */
    private @Nullable String getBackupsEntry(Path backupsFolder) throws IOException {
        for (Path root : new Path[] { confFolder, userdataFolder }) {
            Path realRoot = root.toRealPath();
            if (backupsFolder.startsWith(realRoot)) {
                Path relative = realRoot.relativize(backupsFolder);
                if (relative.getNameCount() > 1) {
                    throw new IOException("Restoring is not possible while the backups are stored in " + backupsFolder);
                }
                return (root.equals(confFolder) ? "conf/" : "userdata/") + relative;
            }
        }
        return null;
    }

    /**
     * Checks that all replaced folders are writable, because otherwise they can neither be moved nor deleted. This is
     * often not the case if they have been created by another user.
     */
    private void checkFolders(@Nullable String backups, Set<String> excludedUserdata) throws IOException {
        List<Path> folders = new ArrayList<>();
        for (Path root : new Path[] { confFolder, userdataFolder }) {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(@NonNullByDefault({}) Path dir,
                        @NonNullByDefault({}) BasicFileAttributes attrs) {
                    if (root.equals(dir.getParent())) {
                        String name = dir.getFileName().toString();
                        if (name.startsWith(".") || (root.equals(userdataFolder) && excludedUserdata.contains(name))
                                || ((root.equals(confFolder) ? "conf/" : "userdata/") + name).equals(backups)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    if (!Files.isWritable(dir)) {
                        folders.add(dir);
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(@NonNullByDefault({}) Path file,
                        @NonNullByDefault({}) IOException e) {
                    if (e instanceof AccessDeniedException) {
                        folders.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        if (!folders.isEmpty()) {
            String names = folders.stream().limit(MAX_REPORTED_FOLDERS).map(Path::toString)
                    .collect(Collectors.joining(", "));
            throw new IOException("openHAB has no permission to replace " + names
                    + (folders.size() > MAX_REPORTED_FOLDERS ? ", ..." : ""));
        }
    }

    private void checkVersion(String backupVersion) throws IOException {
        int[] backup = parseVersion(backupVersion);
        if (Arrays.compare(backup, parseVersion(version)) > 0) {
            throw new IOException("The backup was created by the newer openHAB version " + backupVersion);
        }
    }

    private static int[] parseVersion(String version) throws IOException {
        Matcher matcher = VERSION_PATTERN.matcher(version);
        if (!matcher.matches()) {
            throw new IOException("Unknown openHAB version '" + version + "'");
        }
        String patch = matcher.group(3);
        try {
            return new int[] { Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                    patch == null ? 0 : Integer.parseInt(patch) };
        } catch (NumberFormatException e) {
            throw new IOException("Unknown openHAB version '" + version + "'", e);
        }
    }

    private void unpack(Path source, Path root, Set<String> excludedEntries, Set<String> excludedNames)
            throws IOException {
        checkSpace(source, root);
        Path restoreFolder = root.resolve(RESTORE_FOLDER);
        if (!Files.exists(restoreFolder)) {
            // The files contain credentials.
            if (supportsPosix(root)) {
                Files.createDirectory(restoreFolder,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectory(restoreFolder);
            }
        }
        Path target = restoreFolder.resolve(NEW_FOLDER);
        Files.createDirectory(target);
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            private boolean isExcluded(Path path) {
                String name = path.getFileName().toString();
                return excludedEntries.contains(path.toString().substring(1))
                        || (source.equals(path.getParent()) && (name.startsWith(".") || excludedNames.contains(name)));
            }

            private Path resolve(Path path) throws IOException {
                Path file = target.resolve(source.relativize(path).toString()).normalize();
                if (!file.startsWith(target)) {
                    throw new IOException("Invalid file name in the backup: " + path);
                }
                return file;
            }

            @Override
            public FileVisitResult preVisitDirectory(@NonNullByDefault({}) Path dir,
                    @NonNullByDefault({}) BasicFileAttributes attrs) throws IOException {
                if (!dir.equals(source)) {
                    if (isExcluded(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    Files.createDirectory(resolve(dir));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(@NonNullByDefault({}) Path file,
                    @NonNullByDefault({}) BasicFileAttributes attrs) throws IOException {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("Interrupted");
                }
                if (!isExcluded(file)) {
                    Path unpacked = resolve(file);
                    copy(file, unpacked);
                    copyPermissions(file, unpacked, false);
                    Files.setLastModifiedTime(unpacked, attrs.lastModifiedTime());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(@NonNullByDefault({}) Path dir, @Nullable IOException e)
                    throws IOException {
                if (e != null) {
                    throw e;
                }
                if (!dir.equals(source)) {
                    copyPermissions(dir, resolve(dir), true);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        try (DirectoryStream<Path> files = Files.newDirectoryStream(target)) {
            if (!files.iterator().hasNext()) {
                throw new IOException("The backup is not complete, there are no files in " + source);
            }
        }
    }

    private static void checkSpace(Path source, Path root) throws IOException {
        long[] required = new long[1];
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(@NonNullByDefault({}) Path file,
                    @NonNullByDefault({}) BasicFileAttributes attrs) {
                required[0] += attrs.size();
                return FileVisitResult.CONTINUE;
            }
        });
        long usable = Files.getFileStore(root).getUsableSpace();
        if (usable < required[0]) {
            throw new IOException("Not enough free space in " + root + ": " + (required[0] >> 20) + " MB required, "
                    + (usable >> 20) + " MB available");
        }
    }

    private static void copy(Path file, Path target) throws IOException {
        CRC32 checksum = new CRC32();
        // The zip file system does not verify checksums.
        try (InputStream in = new CheckedInputStream(Files.newInputStream(file), checksum)) {
            Files.copy(in, target);
        }
        if (!Long.valueOf(checksum.getValue()).equals(Files.getAttribute(file, "zip:crc"))) {
            throw new IOException("The backup is damaged: " + file);
        }
    }

    private static void copyPermissions(Path file, Path target, boolean folder) throws IOException {
        // The attribute is null if the archive was created on a system without permissions.
        if (!supportsPosix(target) || !(Files.getAttribute(file, "zip:permissions") instanceof Set<?> stored)) {
            return;
        }
        Set<PosixFilePermission> permissions = new HashSet<>();
        for (Object permission : stored) {
            if (permission instanceof PosixFilePermission posixPermission) {
                permissions.add(posixPermission);
            }
        }
        if (folder) {
            // A folder cannot be moved or deleted without them.
            permissions.addAll(PosixFilePermissions.fromString("rwx------"));
        }
        Files.setPosixFilePermissions(target, permissions);
    }

    private static boolean supportsPosix(Path path) {
        return path.getFileSystem().supportedFileAttributeViews().contains("posix");
    }

    private static void delete(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return;
        }
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(@NonNullByDefault({}) Path file,
                    @NonNullByDefault({}) BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(@NonNullByDefault({}) Path dir, @Nullable IOException e)
                    throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
