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

import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.openhab.core.io.rest.core.internal.backup.BackupService.Backup;
import org.openhab.core.io.rest.core.internal.backup.BackupService.Job;
import org.openhab.core.io.rest.core.internal.backup.BackupService.State;
import org.openhab.core.io.rest.core.internal.backup.BackupsDTO.BackupDownloadDTO;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.openhab.core.scheduler.SchedulerRunnable;

import com.google.gson.Gson;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;

/**
 * Tests {@link BackupService} and {@link BackupResource}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BackupServiceTest {

    private @TempDir @NonNullByDefault({}) Path root;
    private @NonNullByDefault({}) Path conf;
    private @NonNullByDefault({}) Path userdata;
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private @NonNullByDefault({}) BackupService service;

    private final CronScheduler cronScheduler = mock(CronScheduler.class);
    private final BackupDestinations destinations = mock(BackupDestinations.class);
    private @Nullable Runnable pendingJob;

    @BeforeEach
    public void setUp() throws IOException {
        conf = root.resolve("conf");
        userdata = root.resolve("userdata");
        write(root.resolve("runtime/bin/userdata_sysfiles.lst"), "version.properties\nprofile.cfg\n");
        write(conf.resolve("items/demo.items"), "Switch Demo");
        write(userdata.resolve("jsondb/users.json"), "{}");
        write(userdata.resolve("etc/version.properties"), "openhab-distro : 1");
        write(userdata.resolve("etc/org.ops4j.pax.logging.cfg"), "custom");
        service = createService(null);
    }

    private BackupService createService(@Nullable String backupsFolder) {
        ExecutorService executor = mock(ExecutorService.class);
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            FutureTask<?> task = new FutureTask<>(invocation.getArgument(0, Runnable.class), null);
            pendingJob = task;
            return task;
        });
        return new BackupService(conf, userdata, root.resolve("runtime"), backupsFolder, "5.4.0", executor,
                cronScheduler, scheduler, mock(Restarter.class), destinations);
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Job createBackup() {
        return createBackup(false);
    }

    private Job createBackup(boolean automatic) {
        assertTrue(service.start(automatic));
        runPendingJob();
        Job job = service.getJob();
        assertNotNull(job);
        return job;
    }

    private void runPendingJob() {
        Runnable pendingJob = this.pendingJob;
        assertNotNull(pendingJob);
        pendingJob.run();
    }

    private Path getArchive(Job job) throws IOException {
        assertEquals(State.COMPLETED, job.state(), job.error());
        String name = job.name();
        assertNotNull(name);
        return service.getBackupFile(name).orElseThrow();
    }

    private static Set<String> readFileNames(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Set<String> names = new TreeSet<>();
            zip.stream().map(ZipEntry::getName).filter(name -> !name.endsWith("/")).forEach(names::add);
            return names;
        }
    }

    private static String readEntry(Path archive, String name) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            return new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String readBody(Response response) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(output);
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    public void archiveHasLayoutOfDistributionScripts() throws IOException {
        Files.createDirectories(conf.resolve("sounds"));

        Path archive = getArchive(createBackup());

        assertEquals(Set.of("backup.properties", "conf/items/demo.items", "userdata/jsondb/users.json",
                "userdata/etc/org.ops4j.pax.logging.cfg"), readFileNames(archive));
        assertEquals("Switch Demo", readEntry(archive, "conf/items/demo.items"));
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            assertNotNull(zip.getEntry("conf/sounds/"));
        }
        List<String> properties = readEntry(archive, "backup.properties").lines().toList();
        assertEquals("version=5.4.0", properties.get(0));
        assertTrue(properties.get(1).matches("timestamp=\\d{2}_\\d{2}_\\d{2}-\\d{2}_\\d{2}_\\d{2}"));
        assertThat(properties.get(2), startsWith("user="));
        assertThat(properties.get(3), startsWith("group="));
    }

    @Test
    public void temporaryAndRecoverableDataIsExcluded() throws IOException {
        for (String name : List.of("tmp/a", "cache/a", "backups/old.zip", "piper/voice", "vosk/a", "whisper/a",
                "java_pid1.hprof", "hs_err_pid1.log", ".adb/key")) {
            write(userdata.resolve(name), "x");
        }
        write(conf.resolve(".git/config"), "x");
        write(conf.resolve("cache/a"), "x");
        write(userdata.resolve("marketplace/cache/a"), "x");

        Set<String> names = readFileNames(getArchive(createBackup()));

        assertEquals(Set.of("backup.properties", "conf/items/demo.items", "conf/cache/a", "userdata/jsondb/users.json",
                "userdata/etc/org.ops4j.pax.logging.cfg", "userdata/marketplace/cache/a"), names);
    }

    @Test
    public void configuredFolderInsideUserdataIsUsedAndExcluded() throws IOException {
        Path folder = userdata.resolve("backup");
        write(folder.resolve("other.zip"), "x");
        service = createService(folder.toString());

        Path archive = getArchive(createBackup());

        assertEquals(folder.toRealPath(), archive.getParent());
        assertFalse(readFileNames(archive).contains("userdata/backup/other.zip"));
    }

    @Test
    public void userdataIsUsedIfConfiguredFolderIsNotUsable() throws IOException {
        write(root.resolve("file"), "x");
        service = createService(root.resolve("file/backups").toString());

        Path archive = getArchive(createBackup());

        assertEquals(userdata.resolve("backups").toRealPath(), archive.getParent());
    }

    @Test
    public void userdataIsUsedIfConfiguredFolderIsBackedUpItself() throws IOException {
        for (Path folder : List.of(conf, userdata)) {
            service = createService(folder.toString());

            Path backupsFolder = service.getBackupsFolder();

            assertEquals(userdata.resolve("backups").toRealPath(), backupsFolder);
        }
    }

    @Test
    public void configuredFolderIsUsedIfConfigurationIsMissing() throws IOException {
        Path folder = root.resolve("archive");
        conf = root.resolve("missing");
        service = createService(folder.toString());

        Path backupsFolder = service.getBackupsFolder();

        assertEquals(folder.toRealPath(), backupsFolder);
    }

    @Test
    public void backupsCreatedInTheSameSecondAreKept() throws IOException {
        Path folder = service.getBackupsFolder();
        Set<Path> archives = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            archives.add(getArchive(createBackup()));
        }

        assertEquals(5, archives.size());
        try (var files = Files.list(folder)) {
            assertEquals(archives, files.collect(Collectors.toSet()));
        }
    }

    @Test
    public void filePermissionsArePreserved() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path script = conf.resolve("scripts/run.sh");
        write(script, "#!/bin/sh");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-x---"));
        Path secret = userdata.resolve("jsondb/users.json");
        Files.setPosixFilePermissions(secret, PosixFilePermissions.fromString("rw-------"));

        Files.setPosixFilePermissions(userdata.resolve("jsondb"), PosixFilePermissions.fromString("rwx------"));

        Path archive = getArchive(createBackup());

        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(archive)));
        try (FileSystem zip = FileSystems.newFileSystem(archive, Map.of("enablePosixFileAttributes", true))) {
            assertEquals("rwxr-x---",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(zip.getPath("conf/scripts/run.sh"))));
            assertEquals("rw-------", PosixFilePermissions
                    .toString(Files.getPosixFilePermissions(zip.getPath("userdata/jsondb/users.json"))));
            assertEquals("rwx------",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(zip.getPath("userdata/jsondb"))));
        }
        assertEquals("#!/bin/sh", readEntry(archive, "conf/scripts/run.sh"));
    }

    @Test
    public void linkedFoldersAreFollowedAndLoopsAreReported() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        write(root.resolve("git/rules/demo.rules"), "rule");
        Files.createSymbolicLink(conf.resolve("rules"), root.resolve("git/rules"));
        Files.createSymbolicLink(conf.resolve("items/loop"), conf);

        Job job = createBackup();

        assertEquals("rule", readEntry(getArchive(job), "conf/rules/demo.rules"));
        assertEquals(List.of("conf/items/loop"), job.skippedFiles());
    }

    @Test
    public void unreadableFilesAreReported() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path file = conf.resolve("secret.txt");
        write(file, "x");
        Files.setPosixFilePermissions(file, Set.of());
        assumeTrue(!Files.isReadable(file));

        Job job = createBackup();

        assertEquals(List.of("conf/secret.txt"), job.skippedFiles());
        assertFalse(readFileNames(getArchive(job)).contains("conf/secret.txt"));
    }

    @Test
    public void failureIsReportedAndLeavesNoFile() throws IOException {
        Files.delete(root.resolve("runtime/bin/userdata_sysfiles.lst"));

        Job job = createBackup();

        assertEquals(State.FAILED, job.state());
        assertThat(job.error(), containsString("userdata_sysfiles.lst"));
        try (var files = Files.list(service.getBackupsFolder())) {
            assertEquals(0, files.count());
        }
    }

    @Test
    public void jobIsNotRunningIfItCannotBeStarted() {
        ExecutorService executor = mock(ExecutorService.class);
        when(executor.submit(any(Runnable.class))).thenThrow(new RejectedExecutionException());
        BackupService rejectingService = new BackupService(conf, userdata, root.resolve("runtime"), null, "5.4.0",
                executor, cronScheduler, mock(ScheduledExecutorService.class), mock(Restarter.class), destinations);

        assertThrows(RejectedExecutionException.class, () -> rejectingService.start(false));
        assertNull(rejectingService.getJob());
    }

    @Test
    public void interruptionStopsTheBackup() throws IOException {
        assertTrue(service.start(false));
        Thread.currentThread().interrupt();
        runPendingJob();
        assertTrue(Thread.interrupted());

        Job job = service.getJob();
        assertNotNull(job);
        assertEquals(State.FAILED, job.state());
        assertEquals(List.of(), service.getBackups());
    }

    @Test
    public void leftoversOfAnAbortedBackupAreDeleted() throws IOException {
        Path folder = service.getBackupsFolder();
        write(folder.resolve(".openhab-backup-1.part"), "x");
        write(folder.resolve("zipfstmp1.tmp"), "x");
        write(folder.resolve("notes.tmp"), "x");

        Path archive = getArchive(createBackup());

        try (var files = Files.list(folder)) {
            assertEquals(Set.of(archive, folder.resolve("notes.tmp")), files.collect(Collectors.toSet()));
        }
    }

    @Test
    public void onlyOneBackupIsCreatedAtATime() throws IOException {
        BackupResource resource = new BackupResource(service);

        assertEquals(202, resource.createBackup().getStatus());
        assertEquals(409, resource.createBackup().getStatus());
        runPendingJob();
        assertEquals(202, resource.createBackup().getStatus());
    }

    @Test
    public void onlyBackupsAreListed() throws IOException {
        Path folder = service.getBackupsFolder();
        write(folder.resolve("broken.zip"), "x");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(folder.resolve("other.zip")))) {
            zip.putNextEntry(new ZipEntry("readme.txt"));
        }
        Path archive = getArchive(createBackup());

        List<Backup> backups = service.getBackups();

        assertEquals(1, backups.size());
        assertEquals(archive.getFileName().toString(), backups.get(0).name());
        assertEquals(Files.size(archive), backups.get(0).size());
        assertEquals("5.4.0", backups.get(0).version());
    }

    @SuppressWarnings("unchecked")
    private ScheduledCompletableFuture<Void> mockSchedule(String expression) {
        ScheduledCompletableFuture<Void> schedule = mock(ScheduledCompletableFuture.class);
        when(schedule.getScheduledTime()).thenReturn(ZonedDateTime.parse("2026-12-27T03:00:00Z"));
        when(cronScheduler.schedule(any(SchedulerRunnable.class), eq(expression))).thenReturn(schedule);
        return schedule;
    }

    @Test
    public void automaticBackupsAreOffByDefault() {
        service.modified(Map.of());

        verifyNoInteractions(cronScheduler);
        assertNull(service.getNextAutomaticBackup(BackupService.LOCAL));
    }

    @Test
    public void plansFollowTheConfiguration() {
        ScheduledCompletableFuture<?> nightly = mockSchedule("0 0 3 * * ?");
        ScheduledCompletableFuture<?> weekly = mockSchedule("0 30 4 ? * MON");
        ScheduledCompletableFuture<?> monthly = mockSchedule("0 15 22 1 * ?");
        ScheduledCompletableFuture<?> custom = mockSchedule("0 0 4 ? * SUN");

        service.modified(Map.of("frequency", "DAILY", "nasFrequency", "MONTHLY", "nasTime", "22:15", "offFrequency",
                "OFF", "ftpFrequency", "CUSTOM", "ftpSchedule", "0 0 4 ? * SUN"));
        assertEquals(Instant.parse("2026-12-27T03:00:00Z"), service.getNextAutomaticBackup(BackupService.LOCAL));
        assertNotNull(service.getNextAutomaticBackup("nas"));
        assertNotNull(service.getNextAutomaticBackup("ftp"));
        assertNull(service.getNextAutomaticBackup("off"));

        service.modified(Map.of("frequency", "WEEKLY", "time", "04:30:00"));
        verify(nightly).cancel(false);
        verify(monthly).cancel(false);
        verify(custom).cancel(false);
        assertNull(service.getNextAutomaticBackup("nas"));

        service.deactivate();
        verify(weekly).cancel(false);
        assertNull(service.getNextAutomaticBackup(BackupService.LOCAL));
    }

    @Test
    public void invalidPlanDoesNotAffectOthers() {
        mockSchedule("0 0 3 * * ?");
        when(cronScheduler.schedule(any(SchedulerRunnable.class), eq("x"))).thenThrow(new IllegalArgumentException());

        service.modified(Map.of("frequency", "CUSTOM", "schedule", "x", "aFrequency", "CUSTOM", "bFrequency", "DAILY",
                "bTime", "25:00", "cFrequency", "SOMETIMES", "nasFrequency", "DAILY"));

        assertNull(service.getNextAutomaticBackup(BackupService.LOCAL));
        List.of("a", "b", "c").forEach(place -> assertNull(service.getNextAutomaticBackup(place)));
        assertNotNull(service.getNextAutomaticBackup("nas"));
    }

    private SchedulerRunnable getRunnable(String expression) {
        ArgumentCaptor<SchedulerRunnable> runnable = ArgumentCaptor.forClass(SchedulerRunnable.class);
        verify(cronScheduler).schedule(runnable.capture(), eq(expression));
        return runnable.getValue();
    }

    @Test
    public void placesThatAreDueAtTheSameTimeShareABackup() throws Exception {
        mockSchedule("0 0 3 * * ?");
        mockSchedule("0 0 3 1 * ?");
        service.modified(Map.of("frequency", "DAILY", "nasFrequency", "MONTHLY", "nasKeep", BigDecimal.valueOf(3)));

        getRunnable("0 0 3 * * ?").run();
        getRunnable("0 0 3 1 * ?").run();
        runPendingJob();

        List<Backup> backups = service.getBackups();
        assertEquals(1, backups.size());
        assertTrue(backups.get(0).automatic());
        verify(destinations).uploadAutomatic("nas", service.getBackupFile(backups.get(0).name()).orElseThrow(), 3);
        verifyNoMoreInteractions(destinations);

        // Nothing is left to do for the retry.
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(retry.capture(), anyLong(), any());
        retry.getValue().run();
        assertEquals(State.COMPLETED, Objects.requireNonNull(service.getJob()).state());
    }

    @Test
    public void automaticBackupWaitsForAnotherJob() throws Exception {
        mockSchedule("0 0 3 1 * ?");
        service.modified(Map.of("nasFrequency", "MONTHLY"));
        assertTrue(service.start(false));

        getRunnable("0 0 3 1 * ?").run();
        runPendingJob();
        verifyNoInteractions(destinations);
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(retry.capture(), anyLong(), any());
        retry.getValue().run();
        runPendingJob();

        verify(destinations).uploadAutomatic(eq("nas"), any(), eq(7));
    }

    @Test
    public void changedSettingsDoNotAffectARunningBackup() throws Exception {
        mockSchedule("0 0 3 * * ?");
        mockSchedule("0 0 3 1 * ?");
        service.modified(Map.of("nasFrequency", "DAILY", "ftpFrequency", "MONTHLY"));
        getRunnable("0 0 3 * * ?").run();
        getRunnable("0 0 3 1 * ?").run();

        service.modified(Map.of("nasFrequency", "MONTHLY", "nasKeep", 2));
        runPendingJob();

        verify(destinations).uploadAutomatic(eq("nas"), any(), eq(2));
        verifyNoMoreInteractions(destinations);
    }

    @Test
    public void localBackupsAreNotCopied() throws Exception {
        mockSchedule("0 0 3 * * ?");
        mockSchedule("0 0 3 1 * ?");
        service.modified(Map.of("frequency", "DAILY", "nasFrequency", "MONTHLY"));

        getRunnable("0 0 3 * * ?").run();
        runPendingJob();

        assertEquals(1, service.getBackups().size());
        verifyNoInteractions(destinations);
    }

    @Test
    public void scheduleSurvivesARejectedStart() {
        mockSchedule("0 0 3 * * ?");
        ExecutorService executor = mock(ExecutorService.class);
        when(executor.submit(any(Runnable.class))).thenThrow(new RejectedExecutionException());
        BackupService rejectingService = new BackupService(conf, userdata, root.resolve("runtime"), null, "5.4.0",
                executor, cronScheduler, scheduler, mock(Restarter.class), destinations);
        rejectingService.modified(Map.of("frequency", "DAILY"));

        assertDoesNotThrow(() -> getRunnable("0 0 3 * * ?").run());
    }

    @Test
    public void onlyOldAutomaticBackupsAreDeleted() throws IOException {
        service.modified(Map.of("keep", new BigDecimal(2)));
        Path folder = service.getBackupsFolder();
        createOldBackup(true, 1);
        createOldBackup(false, 2);
        createOldBackup(true, 3);
        write(folder.resolve("other.zip"), "x");

        createBackup(false);
        assertEquals(4, service.getBackups().size());
        Files.move(service.getBackupFile(service.getBackups().get(0).name()).orElseThrow(),
                folder.resolve("manual.zip"));
        String newest = createBackup(true).name();

        assertEquals(Set.of(String.valueOf(newest), "manual.zip", "3.zip", "2.zip"),
                service.getBackups().stream().map(Backup::name).collect(Collectors.toSet()));
        assertTrue(Files.exists(folder.resolve("other.zip")));
    }

    @Test
    public void failedAutomaticBackupDeletesNothing() throws IOException {
        service.modified(Map.of("keep", 2));
        createOldBackup(true, 1);
        createOldBackup(true, 2);
        service.modified(Map.of("keep", 1));
        Files.delete(root.resolve("runtime/bin/userdata_sysfiles.lst"));

        assertEquals(State.FAILED, createBackup(true).state());

        assertEquals(2, service.getBackups().size());
    }

    private void createOldBackup(boolean automatic, int day) throws IOException {
        Path file = getArchive(createBackup(automatic));
        Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-01-0" + day + "T00:00:00Z")));
        Files.move(file, file.resolveSibling(day + ".zip"));
    }

    @Test
    public void spaceOfTheDiskIsReported() throws IOException {
        BackupsDTO dto = new Gson().fromJson(readBody(new BackupResource(service).getBackups()), BackupsDTO.class);

        assertNotNull(dto);
        assertTrue(dto.usableSpace > 0);
        assertTrue(dto.totalSpace >= dto.usableSpace);
    }

    @Test
    public void linkToTheLatestBackupIsNotListed() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path archive = getArchive(createBackup());
        Files.createSymbolicLink(archive.resolveSibling("latest.zip"), archive);

        assertEquals(List.of(archive.getFileName().toString()),
                service.getBackups().stream().map(Backup::name).toList());
    }

    @Test
    public void backupCanBeDownloadedAndDeleted() throws IOException {
        BackupResource resource = new BackupResource(service);
        Path archive = getArchive(createBackup());
        String name = archive.getFileName().toString();

        Response response = resource.downloadBackup(name);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(output);

        assertEquals(200, response.getStatus());
        assertArrayEquals(Files.readAllBytes(archive), output.toByteArray());
        assertEquals("attachment; filename=\"" + name + "\"",
                response.getHeaderString(HttpHeaders.CONTENT_DISPOSITION));
        assertEquals(200, resource.deleteBackup(name).getStatus());
        assertFalse(Files.exists(archive));
        assertEquals(404, resource.deleteBackup(name).getStatus());
    }

    @Test
    public void downloadTokenGivesAccessToOneBackupForOneMinute() throws IOException {
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        InstantSource clock = mock(InstantSource.class);
        when(clock.instant()).thenReturn(start);
        BackupResource resource = new BackupResource(service, clock);
        Path archive = getArchive(createBackup());

        BackupDownloadDTO download = new Gson().fromJson(
                readBody(resource.createBackupDownload(archive.getFileName().toString())), BackupDownloadDTO.class);
        assertNotNull(download);
        when(clock.instant()).thenReturn(start.plusSeconds(59));
        Response response = resource.downloadBackupByToken(download.token);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(output);

        assertEquals(200, response.getStatus());
        assertArrayEquals(Files.readAllBytes(archive), output.toByteArray());
        assertEquals(404, resource.downloadBackupByToken("other").getStatus());
        when(clock.instant()).thenReturn(start.plusSeconds(60));
        assertEquals(404, resource.downloadBackupByToken(download.token).getStatus());
    }

    @Test
    public void downloadTokenIsOnlyCreatedForAnExistingBackup() throws IOException {
        assertEquals(404, new BackupResource(service).createBackupDownload("../outside.zip").getStatus());
    }

    @Test
    public void filesOutsideTheBackupFolderAreNotAccessible() throws IOException {
        BackupResource resource = new BackupResource(service);
        Path archive = getArchive(createBackup());
        Path outside = Files.copy(archive, userdata.resolve("outside.zip"));

        assertEquals(404, resource.downloadBackup("../outside.zip").getStatus());
        assertEquals(404, resource.deleteBackup("../outside.zip").getStatus());
        assertEquals(404, resource.downloadBackup(outside.toString()).getStatus());
        assertTrue(Files.exists(outside));
    }

    private int upload(String name, byte[] content) throws IOException {
        return new BackupResource(service).uploadBackup(name, new ByteArrayInputStream(content)).getStatus();
    }

    @Test
    public void backupCanBeUploaded() throws IOException {
        Path archive = getArchive(createBackup());
        byte[] content = Files.readAllBytes(archive);
        Instant created = Files.getLastModifiedTime(archive).toInstant();

        assertEquals(409, upload(archive.getFileName().toString(), content));
        Files.delete(archive);
        assertEquals(201, upload("my backup (1).zip", content));

        List<Backup> backups = service.getBackups();
        assertEquals(1, backups.size());
        assertEquals("my backup (1).zip", backups.getFirst().name());
        assertTrue(Duration.between(backups.getFirst().created(), created).abs().toSeconds() <= 2);
        assertArrayEquals(content, Files.readAllBytes(service.getBackupFile("my backup (1).zip").orElseThrow()));
    }

    @Test
    public void invalidUploadsAreRefused() throws IOException {
        byte[] content = Files.readAllBytes(getArchive(createBackup()));
        for (String name : List.of("../evil.zip", "a/b.zip", "a\\b.zip", ".hidden.zip", "backup.txt", ".zip", "",
                "a:b.zip")) {
            assertEquals(400, upload(name, content), name);
        }
        ByteArrayOutputStream otherZip = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(otherZip)) {
            zip.putNextEntry(new ZipEntry("file"));
        }
        assertEquals(400, upload("other.zip", otherZip.toByteArray()));
        assertEquals(400, upload("text.zip", "no zip".getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, upload("empty.zip", new byte[0]));
        assertEquals(400, upload("cut.zip", Arrays.copyOf(content, content.length / 2)));

        try (Stream<Path> files = Files.list(service.getBackupsFolder())) {
            assertEquals(1, files.count());
        }
    }
}
