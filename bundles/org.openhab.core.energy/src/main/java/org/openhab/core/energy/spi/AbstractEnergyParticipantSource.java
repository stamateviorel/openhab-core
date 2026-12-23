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
package org.openhab.core.energy.spi;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.AbstractProvider;
import org.openhab.core.energy.EnergyParticipant;

/**
 * Base class for {@link EnergyParticipantSource} implementations.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public abstract class AbstractEnergyParticipantSource extends AbstractProvider<ParticipantDeclaration>
        implements EnergyParticipantSource {

    private final String sourceId;
    private final DeclarationOrigin origin;
    private final int serviceRanking;
    private final Map<String, ParticipantDeclaration> declarations = new ConcurrentHashMap<>();

    /** The identities this source has a declaration for that it cannot read, with the Item carrying each. */
    private final Map<String, String> blocked = new ConcurrentHashMap<>();

    /** Serializes changes, so a reader never sees a block and a declaration of one identity half-applied. */
    private final ReentrantLock lock = new ReentrantLock();

    /** What is still to be said about the changes made under the lock, in the order they were made. */
    private final Deque<Runnable> pending = new ArrayDeque<>();

    /** Whether a thread is saying what is pending, so that no second one overtakes it. Guarded by the lock. */
    private boolean announcing;

    /**
     * Creates a source registering at the OSGi default {@code service.ranking} of zero.
     *
     * @param sourceId the stable id of the source
     * @param origin the origin every declaration of this source carries
     * @throws IllegalArgumentException if the source id is blank
     */
    protected AbstractEnergyParticipantSource(String sourceId, DeclarationOrigin origin) {
        this(sourceId, origin, 0);
    }

    /**
     * Creates a source.
     *
     * @param sourceId the stable id of the source
     * @param origin the origin every declaration of this source carries
     * @param serviceRanking the {@code service.ranking} this source registers at, which breaks ties between two
     *            contributed statements about one participant
     * @throws IllegalArgumentException if the source id is blank
     */
    protected AbstractEnergyParticipantSource(String sourceId, DeclarationOrigin origin, int serviceRanking) {
        String trimmed = sourceId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        this.sourceId = trimmed;
        this.origin = origin;
        this.serviceRanking = serviceRanking;
    }

    @Override
    public String getSourceId() {
        return sourceId;
    }

    @Override
    public int getServiceRanking() {
        return serviceRanking;
    }

    @Override
    public DeclarationOrigin getOrigin() {
        return origin;
    }

    @Override
    public Set<String> getBlockedParticipants() {
        return Set.copyOf(blocked.keySet());
    }

    @Override
    public Map<String, String> getBlockedItems() {
        return Map.copyOf(blocked);
    }

    @Override
    public Collection<ParticipantDeclaration> getAll() {
        return List.copyOf(declarations.values());
    }

    /**
     * Returns this source's declaration of a participant.
     *
     * @param participantId the participant id
     */
    public @Nullable ParticipantDeclaration getDeclaration(String participantId) {
        return declarations.get(participantId);
    }

    /**
     * Declares a participant, replacing this source's previous declaration of the same participant id.
     *
     * @param participant the participant to declare
     * @return the resulting declaration
     */
    protected ParticipantDeclaration declare(EnergyParticipant participant) {
        ParticipantDeclaration declaration = new ParticipantDeclaration(sourceId, participant, origin, serviceRanking);
        atomically(() -> {
            ParticipantDeclaration previous = declarations.put(participant.id(), declaration);
            if (previous == null) {
                pending.add(() -> notifyListenersAboutAddedElement(declaration));
            } else if (!previous.equals(declaration)) {
                pending.add(() -> notifyListenersAboutUpdatedElement(previous, declaration));
            }
        });
        return declaration;
    }

    /**
     * Withdraws this source's declaration of a participant.
     *
     * @param participantId the participant id
     * @return {@code true} if a declaration was withdrawn, {@code false} if this source did not declare it
     */
    protected boolean withdraw(String participantId) {
        lock.lock();
        try {
            ParticipantDeclaration removed = declarations.remove(participantId);
            if (removed == null) {
                return false;
            }
            pending.add(() -> notifyListenersAboutRemovedElement(removed));
            return true;
        } finally {
            release();
        }
    }

    /**
     * Blocks a participant this source has a declaration for but cannot read, withdrawing whatever this source last
     * declared about it.
     *
     * @param participantId the identity the unreadable declaration claims
     * @return {@code true} if this source was not already blocking it
     */
    protected boolean block(String participantId) {
        return block(participantId, participantId);
    }

    /**
     * Blocks a participant this source has a declaration for but cannot read, withdrawing whatever this source last
     * declared about it. The block is in place before the declaration goes, so no lower-ranked statement is promoted
     * in between.
     *
     * @param participantId the identity the unreadable declaration claims
     * @param itemName the name of the Item carrying the unreadable declaration
     * @return {@code true} if this source was not already blocking it
     */
    protected boolean block(String participantId, String itemName) {
        lock.lock();
        try {
            boolean added = blocked.put(participantId, itemName) == null;
            withdraw(participantId);
            return added;
        } finally {
            release();
        }
    }

    /**
     * Lifts a block, which is what correcting a declaration means. Listeners hear of it as an update of this source's
     * own declaration of the identity, if there is one, since the block was what hid it.
     *
     * @param participantId the identity to stop blocking
     * @return {@code true} if this source was blocking it
     */
    protected boolean unblock(String participantId) {
        lock.lock();
        try {
            if (blocked.remove(participantId) == null) {
                return false;
            }
            ParticipantDeclaration own = declarations.get(participantId);
            if (own != null) {
                pending.add(() -> notifyListenersAboutUpdatedElement(own, own));
            }
            return true;
        } finally {
            release();
        }
    }

    /**
     * Withdraws every declaration of this source and lifts every block it holds.
     *
     * @return the number of withdrawn declarations
     */
    protected int withdrawAll() {
        lock.lock();
        try {
            blocked.clear();
            int count = 0;
            for (String participantId : List.copyOf(declarations.keySet())) {
                if (withdraw(participantId)) {
                    count++;
                }
            }
            return count;
        } finally {
            release();
        }
    }

    /**
     * Makes several changes as one. Listeners hear of them after the last one, in the order they were made and
     * never while this source holds its lock. When another thread is telling the listeners at that moment, it tells
     * them of these changes too, so they may hear of them shortly after this method returned.
     *
     * @param changes the changes to make
     */
    protected void atomically(Runnable changes) {
        lock.lock();
        try {
            changes.run();
        } finally {
            release();
        }
    }

    /**
     * Makes several changes as one, like {@link #atomically(Runnable)}, and returns what they produce.
     *
     * @param changes the changes to make
     * @return the result of the changes
     */
    protected <T> T atomicallyCompute(Supplier<T> changes) {
        lock.lock();
        try {
            return changes.get();
        } finally {
            release();
        }
    }

    /**
     * Makes a call once the changes under way are complete and this source no longer holds its lock, after the
     * listeners heard of the changes made before it.
     *
     * @param call the call to make
     */
    protected void afterChanges(Runnable call) {
        lock.lock();
        try {
            pending.add(call);
        } finally {
            release();
        }
    }

    /**
     * Gives the lock back and, when this was the outermost hold, says what is pending. One thread at a time does so,
     * without the lock, which keeps the order: a thread that changes something meanwhile leaves the saying to it.
     */
    private void release() {
        boolean announce = lock.getHoldCount() == 1 && !announcing && !pending.isEmpty();
        if (announce) {
            announcing = true;
        }
        lock.unlock();
        if (!announce) {
            return;
        }
        RuntimeException failure = null;
        for (;;) {
            Runnable next;
            lock.lock();
            try {
                if (pending.isEmpty()) {
                    announcing = false;
                    break;
                }
                next = pending.removeFirst();
            } finally {
                lock.unlock();
            }
            try {
                next.run();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
