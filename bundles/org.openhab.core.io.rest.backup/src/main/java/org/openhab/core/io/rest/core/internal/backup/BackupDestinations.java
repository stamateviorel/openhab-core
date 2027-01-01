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
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.backup.BackupDestination;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Copies backups to {@link BackupDestination}s and deletes old copies there.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = BackupDestinations.class)
public class BackupDestinations {

    /** What is known about the copies at a destination. Only files listed here are ever deleted there. */
    static class History {
        List<String> automaticBackups = new ArrayList<>();
        @Nullable
        String lastBackup;
        long lastUpload;
        @Nullable
        String error;
    }

    record Status(BackupDestination destination, @Nullable String uploading, @Nullable String lastBackup,
            @Nullable Instant lastUpload, @Nullable String error) {
    }

    private record Upload(String name, Future<?> future) {
    }

    static final String STORAGE_NAME = "org.openhab.core.backup.destinations";
    private static final String INTERRUPTED = "The upload was interrupted";

    private final Logger logger = LoggerFactory.getLogger(BackupDestinations.class);

    private final Map<String, BackupDestination> destinations = new ConcurrentHashMap<>();
    private final Map<String, Upload> uploads = new HashMap<>();
    private final Storage<History> storage;
    private final ExecutorService executor;

    @Activate
    public BackupDestinations(@Reference StorageService storageService) {
        this(storageService, ThreadPoolManager.getPool("backup-upload"));
    }

    BackupDestinations(StorageService storageService, ExecutorService executor) {
        this.storage = storageService.getStorage(STORAGE_NAME, History.class.getClassLoader());
        this.executor = executor;
    }

    @Deactivate
    synchronized void deactivate() {
        uploads.values().forEach(upload -> upload.future().cancel(true));
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    void addDestination(BackupDestination destination) {
        destinations.put(destination.getId(), destination);
    }

    void removeDestination(BackupDestination destination) {
        destinations.remove(destination.getId(), destination);
        synchronized (this) {
            Upload upload = uploads.get(destination.getId());
            if (upload != null) {
                upload.future().cancel(true);
            }
        }
    }

    Optional<BackupDestination> get(String id) {
        return Optional.ofNullable(destinations.get(id));
    }

    synchronized List<Status> getStatus() {
        return getAll().stream().map(destination -> {
            History history = getHistory(destination);
            Upload upload = uploads.get(destination.getId());
            return new Status(destination, upload == null ? null : upload.name(), history.lastBackup,
                    history.lastUpload == 0 ? null : Instant.ofEpochMilli(history.lastUpload),
                    upload == null ? history.error : null);
        }).toList();
    }

    /**
     * Returns the destinations in the order in which they are shown.
     */
    List<BackupDestination> getAll() {
        return destinations.values().stream().sorted(Comparator.comparing(BackupDestination::getLabel)).toList();
    }

    /**
     * Copies an automatic backup to a destination.
     *
     * @param keep the number of automatic backups that are kept there
     */
    void uploadAutomatic(String id, Path file, int keep) {
        BackupDestination destination = destinations.get(id);
        if (destination == null) {
            logger.warn("Did not copy backup '{}' to '{}': The add-on is not installed", file.getFileName(), id);
            return;
        }
        try {
            switch (destination.getState()) {
                case NOT_CONFIGURED -> reject(destination, file, "The settings are missing");
                case AUTHORIZATION_REQUIRED -> reject(destination, file, "The access is not allowed");
                case READY -> {
                    if (!start(destination, file, keep)) {
                        reject(destination, file, "The previous upload was still running");
                    }
                }
            }
        } catch (RuntimeException e) {
            // One destination must not prevent the copies at the others.
            reject(destination, file, e.toString());
        }
    }

    /**
     * Copies a backup that is never deleted at the destination.
     *
     * @return {@code false} if another upload to the destination is running
     */
    boolean upload(BackupDestination destination, Path file) {
        return start(destination, file, null);
    }

    private synchronized boolean start(BackupDestination destination, Path file, @Nullable Integer keep) {
        String id = destination.getId();
        if (uploads.containsKey(id)) {
            return false;
        }
        Future<?> future = executor.submit(() -> run(destination, file, keep));
        uploads.put(id, new Upload(file.getFileName().toString(), future));
        return true;
    }

    private void run(BackupDestination destination, Path file, @Nullable Integer keep) {
        String name = file.getFileName().toString();
        String error = INTERRUPTED;
        try {
            // It stays like this if openHAB is stopped before the upload has finished.
            setError(destination, INTERRUPTED);
            destination.upload(file);
            error = null;
            logger.info("Copied backup '{}' to {}", name, destination.getLabel());
            uploaded(destination, name, keep != null);
            if (keep != null) {
                deleteOldBackups(destination, keep);
            }
        } catch (IOException | RuntimeException e) {
            error = Objects.requireNonNullElse(e.getMessage(), e.toString());
            logger.debug("Upload failed", e);
            logger.warn("Failed to copy backup '{}' to {}: {}", name, destination.getLabel(), error);
        } finally {
            synchronized (this) {
                uploads.remove(destination.getId());
                setError(destination, error);
            }
        }
    }

    private void deleteOldBackups(BackupDestination destination, int keep) {
        List<String> backups = getHistory(destination).automaticBackups;
        for (String name : List.copyOf(backups.subList(0, Math.max(0, backups.size() - keep)))) {
            try {
                destination.delete(name);
                forget(destination, name);
                logger.info("Deleted old automatic backup '{}' from {}", name, destination.getLabel());
            } catch (IOException | RuntimeException e) {
                // It is tried again after the next upload.
                logger.warn("Failed to delete old automatic backup '{}' from {}: {}", name, destination.getLabel(),
                        e.toString());
            }
        }
    }

    private void reject(BackupDestination destination, Path file, String reason) {
        logger.warn("Did not copy backup '{}' to {}: {}", file.getFileName(), destination.getLabel(), reason);
        setError(destination, reason);
    }

    private synchronized void uploaded(BackupDestination destination, String name, boolean automatic) {
        History history = getHistory(destination);
        history.lastBackup = name;
        history.lastUpload = System.currentTimeMillis();
        // A backup that was copied by the user as well is kept.
        history.automaticBackups.remove(name);
        if (automatic) {
            history.automaticBackups.add(name);
        }
        storage.put(destination.getId(), history);
    }

    private synchronized void forget(BackupDestination destination, String name) {
        History history = getHistory(destination);
        history.automaticBackups.remove(name);
        storage.put(destination.getId(), history);
    }

    private synchronized void setError(BackupDestination destination, @Nullable String error) {
        History history = getHistory(destination);
        history.error = error;
        storage.put(destination.getId(), history);
    }

    private History getHistory(BackupDestination destination) {
        return Objects.requireNonNullElseGet(storage.get(destination.getId()), History::new);
    }
}
