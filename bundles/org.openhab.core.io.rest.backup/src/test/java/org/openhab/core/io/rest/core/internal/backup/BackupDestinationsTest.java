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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.backup.BackupDestination;
import org.openhab.core.backup.BackupDestination.State;
import org.openhab.core.io.rest.core.internal.backup.BackupDestinations.Status;
import org.openhab.core.test.storage.VolatileStorageService;

import jakarta.ws.rs.core.Response;

/**
 * Tests {@link BackupDestinations}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BackupDestinationsTest {

    private final Deque<Runnable> tasks = new ArrayDeque<>();
    private final VolatileStorageService storageService = new VolatileStorageService();
    private final ExecutorService executor = mock(ExecutorService.class);
    private @NonNullByDefault({}) BackupDestinations destinations;
    private final BackupDestination nas = createDestination("nas", State.READY);

    @BeforeEach
    public void setUp() {
        when(executor.submit(any(Runnable.class))).thenAnswer(invocation -> {
            FutureTask<?> task = new FutureTask<>(invocation.getArgument(0, Runnable.class), null);
            tasks.add(task);
            return task;
        });
        destinations = new BackupDestinations(storageService, executor);
        destinations.addDestination(nas);
    }

    private static BackupDestination createDestination(String id, State state) {
        BackupDestination destination = mock(BackupDestination.class);
        when(destination.getId()).thenReturn(id);
        when(destination.getLabel()).thenReturn(id);
        when(destination.getConfigurationPID()).thenReturn("org.openhab." + id);
        when(destination.getState()).thenReturn(state);
        return destination;
    }

    private void runTasks() {
        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }
    }

    private void uploadAutomatic(String name, int keep) {
        destinations.getAll()
                .forEach(destination -> destinations.uploadAutomatic(destination.getId(), Path.of(name), keep));
        runTasks();
    }

    private Status getStatus(String id) {
        return destinations.getStatus().stream().filter(status -> status.destination().getId().equals(id)).findFirst()
                .orElseThrow();
    }

    @Test
    public void onlyOldAutomaticCopiesAreDeleted() throws IOException {
        assertTrue(destinations.upload(nas, Path.of("manual.zip")));
        runTasks();
        uploadAutomatic("1.zip", 2);
        uploadAutomatic("2.zip", 2);
        verify(nas, never()).delete(any());

        uploadAutomatic("3.zip", 2);

        verify(nas).delete("1.zip");
        verify(nas, times(1)).delete(any());
    }

    @Test
    public void automaticBackupThatTheUserCopiedIsKept() throws IOException {
        uploadAutomatic("1.zip", 1);
        destinations.upload(nas, Path.of("1.zip"));
        runTasks();

        uploadAutomatic("2.zip", 1);

        verify(nas, never()).delete(any());
    }

    @Test
    public void copiesAreStillKnownAfterARestart() throws IOException {
        uploadAutomatic("1.zip", 1);
        destinations = new BackupDestinations(storageService, executor);
        destinations.addDestination(nas);

        assertEquals("1.zip", getStatus("nas").lastBackup());
        uploadAutomatic("2.zip", 1);

        verify(nas).delete("1.zip");
    }

    @Test
    public void failedDeletionIsTriedAgain() throws IOException {
        uploadAutomatic("1.zip", 1);
        doThrow(new IOException("offline")).when(nas).delete("1.zip");
        uploadAutomatic("2.zip", 1);
        assertNull(getStatus("nas").error());
        doNothing().when(nas).delete("1.zip");

        uploadAutomatic("3.zip", 1);

        verify(nas, times(2)).delete("1.zip");
        verify(nas).delete("2.zip");
    }

    @Test
    public void failureIsReportedDeletesNothingAndDoesNotAffectOthers() throws IOException {
        BackupDestination cloud = createDestination("cloud", State.READY);
        destinations.addDestination(cloud);
        uploadAutomatic("1.zip", 1);
        doThrow(new IOException("offline")).when(nas).upload(any());

        uploadAutomatic("2.zip", 1);

        assertEquals("offline", getStatus("nas").error());
        assertEquals("1.zip", getStatus("nas").lastBackup());
        verify(nas, never()).delete(any());
        assertNull(getStatus("cloud").error());
        assertEquals("2.zip", getStatus("cloud").lastBackup());
        verify(cloud).delete("1.zip");
    }

    @Test
    public void onlyReadyDestinationsAreUsed() throws IOException {
        BackupDestination unused = createDestination("unused", State.NOT_CONFIGURED);
        BackupDestination revoked = createDestination("revoked", State.AUTHORIZATION_REQUIRED);
        destinations.addDestination(unused);
        destinations.addDestination(revoked);

        uploadAutomatic("1.zip", 1);

        verify(unused, never()).upload(any());
        verify(revoked, never()).upload(any());
        assertNotNull(getStatus("unused").error());
        assertDoesNotThrow(() -> destinations.uploadAutomatic("removed", Path.of("1.zip"), 1));
        assertNotNull(getStatus("revoked").error());
    }

    @Test
    public void onlyOneUploadPerDestinationRunsAtATime() throws IOException {
        destinations.uploadAutomatic("nas", Path.of("1.zip"), 1);
        assertEquals("1.zip", getStatus("nas").uploading());
        assertFalse(destinations.upload(nas, Path.of("2.zip")));

        runTasks();

        assertNull(getStatus("nas").uploading());
        verify(nas, times(1)).upload(any());
    }

    @Test
    public void uploadInterruptedByARestartIsReported() throws IOException {
        doAnswer(invocation -> {
            BackupDestinations restarted = new BackupDestinations(storageService, executor);
            restarted.addDestination(nas);
            assertNotNull(restarted.getStatus().getFirst().error());
            return null;
        }).when(nas).upload(any());

        uploadAutomatic("1.zip", 1);

        verify(nas).upload(any());
        assertNull(getStatus("nas").error());
    }

    @Test
    public void requestsAreChecked() throws IOException {
        BackupService service = mock(BackupService.class);
        when(service.getDestinations()).thenReturn(destinations);
        when(service.getBackupFile(any())).thenReturn(Optional.empty());
        when(service.getBackupFile("1.zip")).thenReturn(Optional.of(Path.of("1.zip")));
        BackupResource resource = new BackupResource(service);
        destinations.addDestination(createDestination("unused", State.NOT_CONFIGURED));
        when(nas.authorize()).thenThrow(new UnsupportedOperationException());

        List<Response> responses = List.of(resource.copyBackup("2.zip", "nas"), resource.copyBackup("1.zip", null),
                resource.copyBackup("1.zip", "unused"), resource.copyBackup("1.zip", "nas"),
                resource.copyBackup("1.zip", "nas"), resource.authorizeDestination("nas"),
                resource.authorizeDestination("other"), resource.authorizeDestination("unused"));

        assertEquals(List.of(404, 404, 409, 202, 409, 409, 404, 409),
                responses.stream().map(Response::getStatus).toList());
    }
}
