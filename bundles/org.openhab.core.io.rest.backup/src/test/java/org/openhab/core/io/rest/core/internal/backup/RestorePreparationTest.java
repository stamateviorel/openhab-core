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
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.openhab.core.io.rest.core.internal.backup.BackupService.Job;
import org.openhab.core.io.rest.core.internal.backup.RestorePreparation.Restore;
import org.openhab.core.io.rest.core.internal.backup.RestorePreparation.State;
import org.openhab.core.scheduler.CronScheduler;

/**
 * Tests preparing a restore with {@link BackupService} and {@link BackupResource}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RestorePreparationTest {

    private static final String SUPPORTED_PROPERTY = "openhab.restore.supported";
    private static final String BACKUP = "test.zip";

    private @TempDir @NonNullByDefault({}) Path root;
    private @NonNullByDefault({}) Path conf;
    private @NonNullByDefault({}) Path userdata;
    private @NonNullByDefault({}) BackupService service;
    private final Restarter restarter = mock(Restarter.class);
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private @Nullable Runnable pendingJob;

    @BeforeEach
    public void setUp() throws IOException {
        setUp(null);
    }

    private void setUp(@Nullable String backupsFolder) throws IOException {
        System.setProperty(SUPPORTED_PROPERTY, "true");
        conf = root.resolve("conf");
        userdata = root.resolve("userdata");
        write(root.resolve("runtime/bin/userdata_sysfiles.lst"), "version.properties\n");
        write(conf.resolve("items/demo.items"), "current");
        write(userdata.resolve("jsondb/users.json"), "current");
        write(userdata.resolve("etc/version.properties"), "current");
        ExecutorService executor = mock(ExecutorService.class);
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            FutureTask<?> task = new FutureTask<>(invocation.getArgument(0, Runnable.class), null);
            pendingJob = task;
            return task;
        });
        service = new BackupService(conf, userdata, root.resolve("runtime"), backupsFolder, "5.4.0", executor,
                mock(CronScheduler.class), scheduler, restarter, mock(BackupDestinations.class));
    }

    @AfterEach
    public void tearDown() {
        System.clearProperty(SUPPORTED_PROPERTY);
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private void writeBackup(String version, Map<String, String> files) throws IOException {
        Path file = service.getBackupsFolder().resolve(BACKUP);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            writeEntry(zip, "backup.properties", "version=" + version + "\n");
            for (Map.Entry<String, String> entry : files.entrySet()) {
                writeEntry(zip, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void writeEntry(ZipOutputStream zip, String name, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(bytes.length);
        CRC32 checksum = new CRC32();
        checksum.update(bytes);
        entry.setCrc(checksum.getValue());
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    private Job restore(String name) {
        assertTrue(service.startRestore(name, true));
        Runnable pendingJob = this.pendingJob;
        assertNotNull(pendingJob);
        pendingJob.run();
        Job job = service.getJob();
        assertNotNull(job);
        return job;
    }

    private @Nullable Restore getRestore() throws IOException {
        return service.getRestorePreparation().getRestore();
    }

    private Set<String> listFiles(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return Set.of();
        }
        try (Stream<Path> files = Files.walk(folder)) {
            return files.filter(Files::isRegularFile).map(folder::relativize)
                    .map(file -> file.toString().replace('\\', '/')).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private void assertNothingPrepared() throws IOException {
        assertNull(getRestore());
        assertEquals(Set.of(), listFiles(conf.resolve(".restore")));
        assertEquals(Set.of(), listFiles(userdata.resolve(".restore")));
        assertEquals("current", Files.readString(conf.resolve("items/demo.items")));
    }

    @Test
    public void backupIsUnpackedNextToCurrentFiles() throws IOException {
        writeBackup("5.4.0",
                Map.of("conf/items/demo.items", "backup", "conf/.hidden", "backup", "userdata/jsondb/users.json",
                        "backup", "userdata/etc/version.properties", "backup", "userdata/etc/custom.cfg", "backup",
                        "userdata/cache/file", "backup", "userdata/logs/openhab.log", "backup"));

        Job job = restore(BACKUP);

        assertEquals(BackupService.State.COMPLETED, job.state(), job.error());
        assertEquals(new Restore(State.PENDING, BACKUP, null), getRestore());
        assertEquals("current", Files.readString(conf.resolve("items/demo.items")));
        assertEquals("backup", Files.readString(conf.resolve(".restore/new/items/demo.items")));
        assertEquals(Set.of("new/items/demo.items"), listFiles(conf.resolve(".restore")));
        assertEquals(Set.of("new/jsondb/users.json", "new/etc/custom.cfg", "state.properties"),
                listFiles(userdata.resolve(".restore")));
        assertEquals(2, service.getBackups().size(), "The current state has to be backed up");

        Properties state = new Properties();
        try (InputStream in = Files.newInputStream(userdata.resolve(".restore/state.properties"))) {
            state.load(in);
        }
        assertEquals("READY", state.getProperty("phase"));
    }

    @Test
    public void folderWithBackupsIsKept() throws IOException {
        for (String folder : List.of("userdata/backup", "conf/backup")) {
            // the container images store backups in userdata/backup
            setUp(root.resolve(folder).toString());
            writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup",
                    folder + "/old.zip", "backup"));

            Job job = restore(BACKUP);

            assertEquals(BackupService.State.COMPLETED, job.state(), job.error());
            Properties state = new Properties();
            try (InputStream in = Files.newInputStream(userdata.resolve(".restore/state.properties"))) {
                state.load(in);
            }
            assertEquals(folder, state.getProperty("backupsFolder"));
            assertEquals(Set.of("new/items/demo.items"), listFiles(conf.resolve(".restore")));
            assertEquals(Set.of("new/uuid", "state.properties"), listFiles(userdata.resolve(".restore")));
        }

        setUp(userdata.resolve("deeper/backup").toString());
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        assertEquals(BackupService.State.FAILED, restore(BACKUP).state());
    }

    private Runnable getScheduledRestart() {
        ArgumentCaptor<Runnable> restart = ArgumentCaptor.captor();
        verify(scheduler).schedule(restart.capture(), anyLong(), any());
        return restart.getValue();
    }

    @Test
    public void openHabIsRestartedToRestore() throws IOException {
        when(restarter.isSupported()).thenReturn(true);
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        assertEquals(BackupService.State.COMPLETED, restore(BACKUP).state());

        verify(restarter, never()).restart();
        getScheduledRestart().run();
        verify(restarter).restart();
    }

    @Test
    public void openHabIsNotRestartedIfRestoreWasCancelled() throws IOException {
        when(restarter.isSupported()).thenReturn(true);
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        restore(BACKUP);
        assertTrue(service.cancelRestore());

        getScheduledRestart().run();
        verify(restarter, never()).restart();
    }

    @Test
    public void openHabIsNotRestartedIfRestoreFailedOrRestartIsNotSupported() throws IOException {
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        restore(BACKUP);
        when(restarter.isSupported()).thenReturn(true);
        assertEquals(BackupService.State.FAILED, restore("missing.zip").state());

        verifyNoInteractions(scheduler);
    }

    @Test
    public void backupOfCurrentStateCanBeSkipped() throws IOException {
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        assertEquals(202, new BackupResource(service).restoreBackup(BACKUP, false).getStatus());
        Runnable pendingJob = this.pendingJob;
        assertNotNull(pendingJob);
        pendingJob.run();

        assertEquals(new Job(BackupService.State.COMPLETED, null, null, List.of()), service.getJob());
        assertEquals(new Restore(State.PENDING, BACKUP, null), getRestore());
        assertEquals(1, service.getBackups().size());
    }

    @Test
    public void createdBackupCanBeRestored() throws IOException {
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path script = conf.resolve("scripts/run.sh");
        write(script, "run");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-x---"));
        Files.setPosixFilePermissions(userdata.resolve("jsondb/users.json"),
                PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(conf.resolve("items"), PosixFilePermissions.fromString("r-xr-x---"));
        assertTrue(service.start(false));
        Runnable pendingJob = this.pendingJob;
        assertNotNull(pendingJob);
        pendingJob.run();
        Job backup = service.getJob();
        assertNotNull(backup);
        String name = backup.name();
        assertNotNull(name);
        Files.setPosixFilePermissions(conf.resolve("items"), PosixFilePermissions.fromString("rwxr-x---"));

        Job job = restore(name);

        assertEquals(BackupService.State.COMPLETED, job.state(), job.error());
        Path unpacked = conf.resolve(".restore/new");
        assertEquals("run", Files.readString(unpacked.resolve("scripts/run.sh")));
        assertEquals("rwxr-x---", getPermissions(unpacked.resolve("scripts/run.sh")));
        assertEquals("rwxr-x---", getPermissions(unpacked.resolve("items")));
        assertEquals("rw-------", getPermissions(userdata.resolve(".restore/new/jsondb/users.json")));
        assertEquals("rwx------", getPermissions(userdata.resolve(".restore")));
        assertEquals(Files.getLastModifiedTime(script).toInstant().getEpochSecond() / 2,
                Files.getLastModifiedTime(unpacked.resolve("scripts/run.sh")).toInstant().getEpochSecond() / 2);
    }

    @Test
    public void restoreIsRefusedIfFolderCannotBeReplaced() throws IOException {
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("posix"));
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        Path readOnly = conf.resolve("scripts/shared");
        Path unreadable = userdata.resolve("addon");
        Path kept = userdata.resolve("cache/addon");
        for (Path folder : List.of(readOnly, unreadable, kept)) {
            write(folder.resolve("file"), "current");
        }
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"));
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));
        Files.setPosixFilePermissions(kept, PosixFilePermissions.fromString("---------"));
        try {
            // Root is allowed to do everything.
            assumeTrue(!Files.isWritable(readOnly));

            Job job = restore(BACKUP);

            assertEquals(BackupService.State.FAILED, job.state());
            assertEquals("openHAB has no permission to replace " + readOnly + ", " + unreadable, job.error());
            assertNothingPrepared();
        } finally {
            for (Path folder : List.of(readOnly, unreadable, kept)) {
                Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
            }
        }

        Job job = restore(BACKUP);

        assertEquals(BackupService.State.COMPLETED, job.state(), job.error());
    }

    private static String getPermissions(Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    @Test
    public void unusableBackupsAreRefused() throws IOException {
        Map<String, String> files = Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup");
        for (String version : List.of("5.4.1", "5.5.0", "6.0", "5.10.0", "", "unknown", "99999999999.0.0")) {
            writeBackup(version, files);
            assertEquals(BackupService.State.FAILED, restore(BACKUP).state(), version);
            assertNothingPrepared();
        }
        for (Map<String, String> incomplete : List.of(Map.of("conf/items/demo.items", "backup"),
                Map.of("userdata/uuid", "backup"), Map.of("conf/", "", "userdata/uuid", "backup"))) {
            writeBackup("5.4.0", incomplete);
            assertEquals(BackupService.State.FAILED, restore(BACKUP).state(), incomplete.toString());
            assertNothingPrepared();
        }
        assertEquals(1, service.getBackups().size());
    }

    @Test
    public void olderBackupsAreAccepted() throws IOException {
        Map<String, String> files = Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup");
        for (String version : List.of("5.4.0", "5.4.0-SNAPSHOT", "5.3.9", "4.10.1")) {
            writeBackup(version, files);
            Job job = restore(BACKUP);
            assertEquals(BackupService.State.COMPLETED, job.state(), job.error());
        }
    }

    @Test
    public void damagedBackupIsRefused() throws IOException {
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "content-to-damage", "userdata/uuid", "backup"));
        Path file = service.getBackupsFolder().resolve(BACKUP);
        String content = Files.readString(file, StandardCharsets.ISO_8859_1);
        Files.writeString(file, content.replace("content-to-damage", "content-tX-damage"), StandardCharsets.ISO_8859_1);

        Job job = restore(BACKUP);

        assertEquals(BackupService.State.FAILED, job.state());
        assertTrue(String.valueOf(job.error()).contains("damaged"), job.error());
        assertNothingPrepared();
    }

    @Test
    public void filesOutsideTheFoldersAreNotWritten() throws IOException {
        for (String name : List.of("conf/../../evil", "conf/items/../../../evil", "/conf/../evil", "../evil")) {
            writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup", name, "evil"));
            restore(BACKUP);
            try (Stream<Path> paths = Files.walk(root)) {
                assertEquals(List.of(), paths.filter(path -> path.endsWith("evil")).toList(), name);
            }
        }
    }

    @Test
    public void waitingRestoreCanBeCancelled() throws IOException {
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        restore(BACKUP);
        BackupResource resource = new BackupResource(service);

        assertEquals(200, resource.cancelRestore().getStatus());

        assertNothingPrepared();
        assertEquals(404, resource.cancelRestore().getStatus());
    }

    @Test
    public void replacedFilesAreDeletedAfterRestart() throws IOException {
        for (String phase : List.of("COMPLETED", "FAILED")) {
            write(conf.resolve(".restore/old/items/demo.items"), "old");
            write(userdata.resolve(".restore/old/uuid"), "old");
            setState(phase);

            service.getRestorePreparation().cleanUp();

            assertEquals(Set.of(), listFiles(conf.resolve(".restore")));
            assertEquals(Set.of("state.properties"), listFiles(userdata.resolve(".restore")));
            Restore restore = getRestore();
            assertNotNull(restore);
            assertEquals(State.valueOf(phase), restore.state());
        }
    }

    @Test
    public void filesOfUnfinishedRestoreAreNeverDeleted() throws IOException {
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        for (String phase : List.of("REMOVING_OLD", "ADDING_NEW", "UNDO_ADDING_NEW", "UNDO_REMOVING_OLD", "")) {
            write(conf.resolve(".restore/old/items/demo.items"), "old");
            setState(phase);

            service.getRestorePreparation().cleanUp();
            assertFalse(service.cancelRestore());
            assertEquals(BackupService.State.FAILED, restore(BACKUP).state());

            assertEquals(Set.of("old/items/demo.items"), listFiles(conf.resolve(".restore")), phase);
        }
    }

    private void setState(String phase) throws IOException {
        Properties state = new Properties();
        state.setProperty("phase", phase);
        state.setProperty("name", BACKUP);
        Files.createDirectories(userdata.resolve(".restore"));
        try (OutputStream out = Files.newOutputStream(userdata.resolve(".restore/state.properties"))) {
            state.store(out, null);
        }
    }

    @Test
    public void resourceStartsRestore() throws IOException {
        BackupResource resource = new BackupResource(service);
        assertEquals(404, resource.restoreBackup(BACKUP, true).getStatus());
        writeBackup("5.4.0", Map.of("conf/items/demo.items", "backup", "userdata/uuid", "backup"));
        assertEquals(202, resource.restoreBackup(BACKUP, true).getStatus());
        assertEquals(409, resource.restoreBackup(BACKUP, true).getStatus());
        assertEquals(409, resource.createBackup().getStatus());

        System.clearProperty(SUPPORTED_PROPERTY);
        assertEquals(409, resource.restoreBackup(BACKUP, true).getStatus());
    }
}
