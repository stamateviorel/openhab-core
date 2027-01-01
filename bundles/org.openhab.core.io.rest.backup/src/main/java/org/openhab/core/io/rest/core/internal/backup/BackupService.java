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

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.OpenHAB;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigParser;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.io.rest.core.internal.backup.RestorePreparation.Restore;
import org.openhab.core.scheduler.CronScheduler;
import org.openhab.core.scheduler.ScheduledCompletableFuture;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates and manages backups of the configuration and user data folders. The archives have the layout of those created
 * by the backup scripts of the distribution, so that its restore scripts accept them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = BackupService.class, configurationPid = BackupService.CONFIGURATION_PID, //
        property = Constants.SERVICE_PID + "=" + BackupService.CONFIGURATION_PID)
@ConfigurableService(category = "system", label = "Automatic Backups", description_uri = BackupService.CONFIG_URI)
public class BackupService {

    enum State {
        RUNNING,
        COMPLETED,
        FAILED
    }

    record Backup(String name, Instant created, long size, String version, boolean automatic) {
    }

    record Job(State state, @Nullable String name, @Nullable String error, List<String> skippedFiles) {
    }

    enum Frequency {
        OFF,
        DAILY,
        WEEKLY,
        MONTHLY,
        CUSTOM
    }

    private record Plan(ScheduledCompletableFuture<?> schedule, int keep) {
    }

    private record Source(Path path, BasicFileAttributes attributes) {
    }

    static final String CONFIGURATION_PID = "org.openhab.backup";
    static final String CONFIG_URI = "system:backup";

    /** The place for the backups on this server, for which the names of the settings have no prefix. */
    static final String LOCAL = "";

    static final String CONFIG_FREQUENCY = "frequency";
    static final String CONFIG_TIME = "time";
    static final String CONFIG_SCHEDULE = "schedule";
    static final String CONFIG_KEEP = "keep";
    static final String DEFAULT_TIME = "03:00";
    static final int DEFAULT_KEEP = 7;
    private static final int RETRY_DELAY_SECONDS = 60;
    /** Leaves clients the time to get to know that the restore has been prepared. */
    private static final int RESTART_DELAY_SECONDS = 5;

    private static final String BACKUPS_DIR_ENV = "OPENHAB_BACKUPS";
    private static final String DEFAULT_BACKUPS_FOLDER = "backups";
    private static final String PROPERTIES_ENTRY = "backup.properties";
    private static final String PROPERTY_AUTOMATIC = "automatic";
    private static final String TEMP_FILE_PREFIX = ".openhab-backup-";
    private static final String TEMP_FILE_SUFFIX = ".part";
    private static final String UPLOAD_FILE_PREFIX = ".openhab-upload-";
    private static final Pattern UPLOAD_NAME_PATTERN = Pattern.compile("\\w[\\w.() -]{0,200}\\.zip");
    private static final String ZIP_FILE_SYSTEM_TEMP_FILES = "zipfstmp*.tmp";
    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yy_MM_dd-HH_mm_ss");

    private static final Set<String> EXCLUDED_USERDATA = Set.of("tmp", "cache", DEFAULT_BACKUPS_FOLDER, "piper", "vosk",
            "whisper");

    /** The logs of the running installation are kept when a backup is restored. */
    private static final Set<String> EXCLUDED_FROM_RESTORE = Set.of("tmp", "cache", DEFAULT_BACKUPS_FOLDER, "logs",
            "piper", "vosk", "whisper");

    private final Logger logger = LoggerFactory.getLogger(BackupService.class);

    private final Path confFolder;
    private final Path userdataFolder;
    private final Path runtimeFolder;
    private final @Nullable String configuredBackupsFolder;
    private final String version;
    private final ExecutorService executor;
    private final CronScheduler cronScheduler;
    private final RestorePreparation restorePreparation;
    private final Restarter restarter;
    private final ScheduledExecutorService scheduler;
    private final BackupDestinations destinations;

    private final Map<String, Plan> plans = new HashMap<>();
    /** The places that wait for the next automatic backup. Places that are due at the same time share one backup. */
    private final Set<String> duePlaces = new HashSet<>();
    private int keep = DEFAULT_KEEP;
    private @Nullable Future<?> retry;
    private @Nullable Job job;
    private @Nullable Future<?> future;
    private @Nullable Future<?> restart;

    @Activate
    public BackupService(BundleContext bundleContext, @Reference CronScheduler cronScheduler,
            @Reference BackupDestinations destinations, Map<String, Object> config) {
        this(Path.of(OpenHAB.getConfigFolder()), Path.of(OpenHAB.getUserDataFolder()),
                Path.of(OpenHAB.getRuntimeFolder()), System.getenv(BACKUPS_DIR_ENV), OpenHAB.getVersion(),
                ThreadPoolManager.getPool("backup"), cronScheduler,
                ThreadPoolManager.getScheduledPool(ThreadPoolManager.THREAD_POOL_NAME_COMMON),
                new Restarter(bundleContext.getBundle(Constants.SYSTEM_BUNDLE_ID), System.getenv()), destinations);
        modified(config);
        executor.execute(() -> {
            try {
                restorePreparation.cleanUp();
                deleteFiles(getBackupsFolder(), UPLOAD_FILE_PREFIX + "*" + TEMP_FILE_SUFFIX);
            } catch (IOException e) {
                logger.warn("Failed to delete files that are not needed anymore: {}", e.toString());
            }
        });
    }

    BackupService(Path confFolder, Path userdataFolder, Path runtimeFolder, @Nullable String configuredBackupsFolder,
            String version, ExecutorService executor, CronScheduler cronScheduler, ScheduledExecutorService scheduler,
            Restarter restarter, BackupDestinations destinations) {
        this.confFolder = confFolder;
        this.userdataFolder = userdataFolder;
        this.runtimeFolder = runtimeFolder;
        this.configuredBackupsFolder = configuredBackupsFolder;
        this.version = version;
        this.executor = executor;
        this.cronScheduler = cronScheduler;
        this.scheduler = scheduler;
        this.restarter = restarter;
        this.destinations = destinations;
        this.restorePreparation = new RestorePreparation(confFolder, userdataFolder, version);
    }

    @Modified
    synchronized void modified(Map<String, Object> config) {
        cancelPlans();
        keep = getKeep(config, LOCAL);
        String suffix = getConfigName("x", CONFIG_FREQUENCY).substring(1);
        Stream.concat(Stream.of(LOCAL),
                config.keySet().stream().filter(name -> name.length() > suffix.length() && name.endsWith(suffix))
                        .map(name -> name.substring(0, name.length() - suffix.length())))
                .forEach(place -> schedulePlan(config, place));
        // A backup that is being created is still copied to the places that it was started for.
        duePlaces.retainAll(plans.keySet());
    }

    private void schedulePlan(Map<String, Object> config, String place) {
        try {
            String expression = getCronExpression(config, place);
            if (expression != null) {
                plans.put(place, new Plan(cronScheduler.schedule(() -> startAutomatic(place), expression),
                        getKeep(config, place)));
            }
        } catch (RuntimeException e) {
            logger.warn("No automatic backups are created for {}, because the settings are invalid: {}",
                    place.isEmpty() ? "this server" : "'" + place + "'", e.getMessage());
        }
    }

    /**
     * Returns the name of a setting for a place, such as {@code smbFrequency}.
     */
    static String getConfigName(String place, String name) {
        return place.isEmpty() ? name : place + Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static String getText(Map<String, Object> config, String place, String name, String defaultValue) {
        String value = ConfigParser.valueAsOrElse(config.get(getConfigName(place, name)), String.class, "").trim();
        return value.isEmpty() ? defaultValue : value;
    }

    private static int getKeep(Map<String, Object> config, String place) {
        return Math.max(1,
                ConfigParser.valueAsOrElse(config.get(getConfigName(place, CONFIG_KEEP)), Integer.class, DEFAULT_KEEP));
    }

    private static @Nullable String getCronExpression(Map<String, Object> config, String place) {
        LocalTime time = LocalTime.parse(getText(config, place, CONFIG_TIME, DEFAULT_TIME));
        String prefix = "0 " + time.getMinute() + " " + time.getHour() + " ";
        return switch (Frequency.valueOf(getText(config, place, CONFIG_FREQUENCY, Frequency.OFF.name()))) {
            case OFF -> null;
            case DAILY -> prefix + "* * ?";
            case WEEKLY -> prefix + "? * MON";
            case MONTHLY -> prefix + "1 * ?";
            case CUSTOM -> {
                String expression = getText(config, place, CONFIG_SCHEDULE, "");
                if (expression.isEmpty()) {
                    throw new IllegalArgumentException("The schedule is missing");
                }
                yield expression;
            }
        };
    }

    private void startAutomatic(String place) {
        synchronized (this) {
            duePlaces.add(place);
        }
        startDueBackup();
    }

    private synchronized void startDueBackup() {
        if (duePlaces.isEmpty()) {
            return;
        }
        try {
            if (!start(true)) {
                // An automatic backup that is being created is used for this place as well.
                Future<?> retry = this.retry;
                if (retry == null || retry.isDone()) {
                    this.retry = scheduler.schedule(this::retryDueBackup, RETRY_DELAY_SECONDS, TimeUnit.SECONDS);
                }
            }
        } catch (RuntimeException e) {
            // The scheduler does not run a job again after it has thrown an exception.
            logger.warn("Failed to start an automatic backup: {}", e.toString());
        }
    }

    private synchronized void retryDueBackup() {
        retry = null;
        startDueBackup();
    }

    private synchronized Set<String> takeDuePlaces() {
        Set<String> places = Set.copyOf(duePlaces);
        duePlaces.clear();
        return places;
    }

    private void cancelPlans() {
        plans.values().forEach(plan -> plan.schedule().cancel(false));
        plans.clear();
    }

    /**
     * Returns the time of the next automatic backup for a place or {@code null} if there are none for it.
     */
    synchronized @Nullable Instant getNextAutomaticBackup(String place) {
        Plan plan = plans.get(place);
        return plan == null ? null : plan.schedule().getScheduledTime().toInstant();
    }

    @Deactivate
    synchronized void deactivate() {
        cancelPlans();
        Future<?> retry = this.retry;
        if (retry != null) {
            retry.cancel(false);
        }
        Future<?> future = this.future;
        if (future != null) {
            future.cancel(true);
        }
        Future<?> restart = this.restart;
        if (restart != null) {
            restart.cancel(false);
        }
    }

    /**
     * Starts creating a backup in the background.
     *
     * @param automatic whether the backup is deleted when there are enough newer automatic backups
     * @return {@code false} if another job is running
     */
    boolean start(boolean automatic) {
        return start(() -> {
            if (!automatic) {
                return create(false);
            }
            Set<String> places;
            Job job;
            try {
                job = create(true);
            } finally {
                places = takeDuePlaces();
            }
            uploadAutomaticBackup(job, places);
            deleteOldAutomaticBackups();
            return job;
        });
    }

    /**
     * Starts preparing to restore a backup in the background. The files are replaced at the next start,
     * for which openHAB is restarted if that is possible.
     *
     * @param backupCurrentState whether the current state is backed up as well
     * @return {@code false} if another job is running
     */
    boolean startRestore(String name, boolean backupCurrentState) {
        return start(() -> prepareRestore(name, backupCurrentState));
    }

    private Job prepareRestore(String name, boolean backupCurrentState) throws IOException {
        Path file = getBackupFile(name).orElseThrow(() -> new NoSuchFileException(name));
        Backup backup = readBackup(file);
        if (backup == null) {
            throw new NoSuchFileException(name);
        }
        Job job;
        try {
            Path folder = getBackupsFolder();
            restorePreparation.unpack(file, backup.version(), folder, readSystemFiles(), EXCLUDED_FROM_RESTORE);
            job = backupCurrentState ? create(false) : new Job(State.COMPLETED, null, null, List.of());
            restorePreparation.setPending(name, folder);
        } catch (IOException | RuntimeException e) {
            restorePreparation.discard();
            throw e;
        }
        logger.info("Backup '{}' will be restored at the next start", name);
        if (restarter.isSupported()) {
            synchronized (this) {
                restart = scheduler.schedule(this::restartToRestore, RESTART_DELAY_SECONDS, TimeUnit.SECONDS);
            }
        }
        return job;
    }

    private synchronized void restartToRestore() {
        try {
            Restore restore = restorePreparation.getRestore();
            if (restore != null && restore.state() == RestorePreparation.State.PENDING) {
                restarter.restart();
            }
        } catch (IOException e) {
            logger.warn("openHAB has to be restarted manually to restore the backup: {}", e.toString());
        }
    }

    boolean isRestartSupported() {
        return restarter.isSupported();
    }

    RestorePreparation getRestorePreparation() {
        return restorePreparation;
    }

    /**
     * Cancels a restore that is waiting for the next start.
     *
     * @return {@code false} if there is none
     */
    synchronized boolean cancelRestore() throws IOException {
        Job job = this.job;
        return (job == null || job.state() != State.RUNNING) && restorePreparation.cancel();
    }

    private synchronized boolean start(Callable<Job> task) {
        Job job = this.job;
        if (job != null && job.state() == State.RUNNING) {
            return false;
        }
        future = executor.submit(() -> run(task));
        this.job = new Job(State.RUNNING, null, null, List.of());
        return true;
    }

    synchronized @Nullable Job getJob() {
        return job;
    }

    private void run(Callable<Job> task) {
        Job result = null;
        try {
            result = task.call();
            if (result.name() != null) {
                logger.info("Created backup '{}'", result.name());
            }
            if (!result.skippedFiles().isEmpty()) {
                logger.warn("Backup '{}' does not contain these unreadable files: {}", result.name(),
                        result.skippedFiles());
            }
        } catch (NoSuchFileException e) {
            result = failed("File not found: " + e.getMessage());
        } catch (Exception e) {
            logger.debug("Backup failed", e);
            result = failed(Objects.requireNonNullElse(e.getMessage(), e.toString()));
        } finally {
            // An error, such as running out of memory, must not leave the job running forever.
            Job finishedJob = result != null ? result : failed("Unexpected error");
            synchronized (this) {
                job = finishedJob;
            }
        }
    }

    private void uploadAutomaticBackup(Job job, Set<String> places) throws IOException {
        String name = job.name();
        if (name == null) {
            return;
        }
        Path file = getBackupsFolder().resolve(name);
        for (String place : places) {
            Plan plan;
            synchronized (this) {
                plan = plans.get(place);
            }
            if (!LOCAL.equals(place) && plan != null) {
                destinations.uploadAutomatic(place, file, plan.keep());
            }
        }
    }

    BackupDestinations getDestinations() {
        return destinations;
    }

    private void deleteOldAutomaticBackups() {
        int keep;
        synchronized (this) {
            keep = this.keep;
        }
        try {
            Path folder = getBackupsFolder();
            for (Backup backup : getBackups().stream().filter(Backup::automatic).skip(keep).toList()) {
                try {
                    Files.deleteIfExists(folder.resolve(backup.name()));
                    logger.info("Deleted old automatic backup '{}'", backup.name());
                } catch (IOException e) {
                    logger.warn("Failed to delete old automatic backup '{}': {}", backup.name(), e.toString());
                }
            }
        } catch (IOException | RuntimeException e) {
            logger.warn("Failed to delete old automatic backups: {}", e.toString());
        }
    }

    private Job failed(String error) {
        logger.warn("Failed to create or restore a backup: {}", error);
        return new Job(State.FAILED, null, error, List.of());
    }

    /**
     * Returns the folder the backups are stored in, which is created if necessary.
     */
    Path getBackupsFolder() throws IOException {
        String configuredBackupsFolder = this.configuredBackupsFolder;
        if (configuredBackupsFolder != null && !configuredBackupsFolder.isBlank()) {
            // Package installations pass a folder below /usr/share/openhab by default, which openHAB cannot create.
            try {
                Path folder = Files.createDirectories(Path.of(configuredBackupsFolder)).toRealPath();
                // Backups directly in one of the folders that are backed up would become part of the next backup.
                if (Files.isWritable(folder) && !isSameFolder(folder, confFolder)
                        && !isSameFolder(folder, userdataFolder)) {
                    return folder;
                }
            } catch (IOException | InvalidPathException e) {
                logger.debug("Cannot use backup folder '{}': {}", configuredBackupsFolder, e.toString());
            }
        }
        return Files.createDirectories(userdataFolder.resolve(DEFAULT_BACKUPS_FOLDER)).toRealPath();
    }

    private static boolean isSameFolder(Path folder, Path other) throws IOException {
        // Existing backups have to stay available if the other folder is missing.
        return Files.exists(other) && Files.isSameFile(folder, other);
    }

    /**
     * Returns the available backups, newest first.
     */
    List<Backup> getBackups() throws IOException {
        List<Backup> backups = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(getBackupsFolder(), "*.zip")) {
            for (Path file : files) {
                if (Files.isSymbolicLink(file)) {
                    // A link such as latest.zip would list the same backup twice.
                    continue;
                }
                Backup backup = readBackup(file);
                if (backup != null) {
                    backups.add(backup);
                }
            }
        }
        backups.sort(Comparator.comparing(Backup::created).thenComparing(Backup::name).reversed());
        return backups;
    }

    /**
     * Returns the file of the backup with the given name.
     */
    Optional<Path> getBackupFile(String name) throws IOException {
        // Only names that are in the list are resolved, so that a name cannot point outside the backup folder.
        Path folder = getBackupsFolder();
        return getBackups().stream().map(Backup::name).filter(name::equals).findFirst().map(folder::resolve);
    }

    private @Nullable Backup readBackup(Path file) {
        try {
            Properties properties = readProperties(file);
            return properties == null ? null
                    : new Backup(file.getFileName().toString(), Files.getLastModifiedTime(file).toInstant(),
                            Files.size(file), properties.getProperty("version", ""),
                            Boolean.parseBoolean(properties.getProperty(PROPERTY_AUTOMATIC)));
        } catch (IOException | IllegalArgumentException e) {
            logger.debug("Ignoring '{}', which is not a readable backup: {}", file, e.toString());
            return null;
        }
    }

    private static @Nullable Properties readProperties(Path file) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry(PROPERTIES_ENTRY);
            if (entry == null) {
                return null;
            }
            Properties properties = new Properties();
            try (InputStream in = zip.getInputStream(entry)) {
                properties.load(in);
            }
            return properties;
        }
    }

    private Job create(boolean automatic) throws IOException {
        Path folder = getBackupsFolder();
        deleteLeftovers(folder);

        SequencedMap<String, Source> sources = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();
        collect(confFolder, "conf/", folder, Set.of(), sources, skipped);
        collect(userdataFolder, "userdata/", folder, readSystemFiles(), sources, skipped);

        long required = sources.values().stream().mapToLong(source -> source.attributes().size()).sum();
        if (supportsPosix()) {
            // The zip file system writes a second copy of the archive when the permissions are added.
            required *= 2;
        }
        long usable = Files.getFileStore(folder).getUsableSpace();
        if (usable < required) {
            throw new IOException("Not enough free space in " + folder + ": up to " + (required >> 20)
                    + " MB required, " + (usable >> 20) + " MB available");
        }

        String timestamp = LocalDateTime.now(ZoneId.systemDefault()).format(TIMESTAMP_FORMAT);
        // The archive contains credentials. Temporary files can only be accessed by their owner.
        Path tempFile = Files.createTempFile(folder, TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX);
        try {
            writePermissions(tempFile,
                    writeArchive(tempFile, createProperties(timestamp, automatic), sources, skipped));
            checkNotInterrupted();
            Path archive = getUnusedFile(folder, "openhab-backup-" + timestamp);
            Files.move(tempFile, archive);
            return new Job(State.COMPLETED, archive.getFileName().toString(), null, List.copyOf(skipped));
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static Path getUnusedFile(Path folder, String baseName) {
        Path file = folder.resolve(baseName + ".zip");
        for (int i = 2; Files.exists(file); i++) {
            file = folder.resolve(baseName + "-" + i + ".zip");
        }
        return file;
    }

    private static void checkNotInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("Interrupted");
        }
    }

    /**
     * Stores a backup that was created or downloaded before.
     *
     * @return {@code false} if there is already a file with that name
     * @throws IllegalArgumentException if the name or the content is not valid
     */
    boolean upload(String name, InputStream content) throws IOException {
        if (!UPLOAD_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("The name of the file is not valid, it has to end with .zip");
        }
        Path folder = getBackupsFolder();
        Path file = folder.resolve(name);
        if (Files.exists(file)) {
            return false;
        }
        Path tempFile = Files.createTempFile(folder, UPLOAD_FILE_PREFIX, TEMP_FILE_SUFFIX);
        try {
            Files.copy(content, tempFile, StandardCopyOption.REPLACE_EXISTING);
            setCreationTime(tempFile);
            Files.move(tempFile, file);
            logger.info("Added the uploaded backup '{}'", name);
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    /**
     * Sets the time of the file, which the list is sorted by, to the time the backup was created.
     */
    private void setCreationTime(Path file) throws IOException {
        Properties properties;
        try {
            properties = readProperties(file);
        } catch (ZipException e) {
            properties = null;
        }
        if (properties == null) {
            throw new IllegalArgumentException("The file is not a backup of openHAB");
        }
        try {
            LocalDateTime created = LocalDateTime.parse(properties.getProperty("timestamp", ""), TIMESTAMP_FORMAT);
            Files.setLastModifiedTime(file, FileTime.from(created.atZone(ZoneId.systemDefault()).toInstant()));
        } catch (DateTimeParseException e) {
            logger.debug("Unknown creation time of the uploaded backup: {}", e.getMessage());
        }
    }

    private void deleteLeftovers(Path folder) throws IOException {
        deleteFiles(folder, "{" + TEMP_FILE_PREFIX + "*" + TEMP_FILE_SUFFIX + "," + ZIP_FILE_SYSTEM_TEMP_FILES + "}");
    }

    private static void deleteFiles(Path folder, String pattern) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, pattern)) {
            for (Path file : files) {
                Files.delete(file);
            }
        }
    }

    /**
     * Returns the files in the user data folder that belong to the installed version and must not be restored.
     */
    private Set<String> readSystemFiles() throws IOException {
        Set<String> systemFiles = new HashSet<>();
        try (BufferedReader reader = Files
                .newBufferedReader(runtimeFolder.resolve("bin").resolve("userdata_sysfiles.lst"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    systemFiles.add("userdata/etc/" + line.trim());
                }
            }
        }
        return systemFiles;
    }

    private void collect(Path root, String prefix, Path backupsFolder, Set<String> excludedEntries,
            Map<String, Source> sources, List<String> skipped) throws IOException {
        boolean userdata = root.equals(userdataFolder);
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    private String entryName(Path path) {
                        return prefix + root.relativize(path).toString().replace('\\', '/');
                    }

                    private boolean isExcluded(Path path) {
                        if (excludedEntries.contains(entryName(path))) {
                            return true;
                        }
                        if (!root.equals(path.getParent())) {
                            return false;
                        }
                        String name = path.getFileName().toString();
                        // The restore scripts neither remove nor restore hidden files at the top level.
                        return name.startsWith(".") || (userdata && (EXCLUDED_USERDATA.contains(name)
                                || name.endsWith(".hprof") || name.startsWith("hs_err_pid")));
                    }

                    @Override
                    public FileVisitResult preVisitDirectory(@NonNullByDefault({}) Path dir,
                            @NonNullByDefault({}) BasicFileAttributes attrs) throws IOException {
                        if (dir.equals(root)) {
                            sources.put(prefix, new Source(dir, attrs));
                            return FileVisitResult.CONTINUE;
                        }
                        try {
                            if (isExcluded(dir) || dir.toRealPath().equals(backupsFolder)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        } catch (NoSuchFileException e) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        sources.put(entryName(dir) + "/", new Source(dir, attrs));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(@NonNullByDefault({}) Path file,
                            @NonNullByDefault({}) BasicFileAttributes attrs) {
                        if (attrs.isRegularFile() && !isExcluded(file)) {
                            sources.put(entryName(file), new Source(file, attrs));
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(@NonNullByDefault({}) Path file,
                            @NonNullByDefault({}) IOException e) throws IOException {
                        if (file.equals(root)) {
                            throw e;
                        }
                        if (!(e instanceof NoSuchFileException) && !isExcluded(file)) {
                            skipped.add(entryName(file));
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    /**
     * Writes the archive and returns the permissions of the files and folders in it, in the order they were written.
     */
    private SequencedMap<String, Set<PosixFilePermission>> writeArchive(Path archive, String properties,
            Map<String, Source> sources, List<String> skipped) throws IOException {
        SequencedMap<String, Set<PosixFilePermission>> written = new LinkedHashMap<>();
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(archive)))) {
            zip.putNextEntry(new ZipEntry(PROPERTIES_ENTRY));
            zip.write(properties.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            byte[] buffer = new byte[64 * 1024];
            for (Entry<String, Source> source : sources.entrySet()) {
                checkNotInterrupted();
                String name = source.getKey();
                Set<PosixFilePermission> permissions = Set.of();
                try {
                    // They are read before the content, as the file may be deleted at any time.
                    if (supportsPosix()) {
                        permissions = Files.getPosixFilePermissions(source.getValue().path());
                    }
                } catch (NoSuchFileException e) {
                    continue;
                } catch (IOException e) {
                    skipped.add(name);
                    continue;
                }
                if (writeEntry(zip, name, source.getValue(), buffer, skipped)) {
                    written.put(name, permissions);
                }
            }
        }
        return written;
    }

    private boolean writeEntry(ZipOutputStream zip, String name, Source source, byte[] buffer, List<String> skipped)
            throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setLastModifiedTime(source.attributes().lastModifiedTime());
        if (source.attributes().isDirectory()) {
            zip.putNextEntry(entry);
            zip.closeEntry();
            return true;
        }

        InputStream in;
        int length;
        try {
            in = Files.newInputStream(source.path());
        } catch (NoSuchFileException e) {
            // deleted since the files have been collected
            return false;
        } catch (IOException e) {
            skipped.add(name);
            return false;
        }
        try (in) {
            try {
                length = in.read(buffer);
            } catch (IOException e) {
                // On Windows, a file that is locked can be opened, but not read.
                skipped.add(name);
                return false;
            }
            zip.putNextEntry(entry);
            while (length > 0) {
                checkNotInterrupted();
                zip.write(buffer, 0, length);
                try {
                    length = in.read(buffer);
                } catch (IOException e) {
                    throw new IOException("Failed to read " + source.path() + ": " + e.getMessage(), e);
                }
            }
            zip.closeEntry();
        }
        return true;
    }

    private String createProperties(String timestamp, boolean automatic) throws IOException {
        String user = "openhab";
        String group = "openhab";
        if (supportsPosix()) {
            PosixFileAttributes attributes = Files.readAttributes(userdataFolder, PosixFileAttributes.class);
            user = attributes.owner().getName();
            group = attributes.group().getName();
        }
        String properties = "version=" + version + "\ntimestamp=" + timestamp + "\nuser=" + user + "\ngroup=" + group
                + "\n";
        return automatic ? properties + PROPERTY_AUTOMATIC + "=true\n" : properties;
    }

    /**
     * Adds the file permissions, which {@link ZipOutputStream} cannot store. Without them, scripts would not be
     * executable and private files would be accessible by other users after a restore.
     */
    private void writePermissions(Path archive, SequencedMap<String, Set<PosixFilePermission>> permissions)
            throws IOException {
        if (!supportsPosix()) {
            return;
        }
        try (FileSystem zip = FileSystems.newFileSystem(archive, Map.of("enablePosixFileAttributes", true))) {
            // The zip file system fails to update an entry after its parent folder, so parents have to come last.
            for (Entry<String, Set<PosixFilePermission>> entry : permissions.reversed().entrySet()) {
                Files.setPosixFilePermissions(zip.getPath(entry.getKey()), entry.getValue());
            }
        }
    }

    private boolean supportsPosix() {
        return userdataFolder.getFileSystem().supportedFileAttributeViews().contains("posix");
    }
}
