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
package org.openhab.core.energy.internal;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Base class for {@link EnergyParticipantSource} implementations.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public abstract class AbstractEnergyParticipantSource implements EnergyParticipantSource {

    private final Logger logger = LoggerFactory.getLogger(AbstractEnergyParticipantSource.class);

    private final String sourceId;
    private final DeclarationOrigin origin;
    private final int serviceRanking;
    private final Map<String, EnergyParticipant> declarations = new ConcurrentHashMap<>();

    /** The identities this source has a declaration for that it cannot read, with the Item carrying each. */
    private final Map<String, String> blocked = new ConcurrentHashMap<>();

    /** What this source states since the last complete change, replaced while the lock is held. */
    private volatile DeclarationSnapshot snapshot = DeclarationSnapshot.EMPTY;

    /** Serializes the changes of this source. */
    private final ReentrantLock lock = new ReentrantLock();

    /** The calls still to be made about the changes made under the lock, in the order the changes were made. */
    private final Deque<Runnable> pending = new ArrayDeque<>();

    /** Whether a thread is making the pending calls, so that no second one overtakes it. Guarded by the lock. */
    private boolean announcing;

    /**
     * Creates a source that states a ranking of zero.
     *
     * @param sourceId the stable id of the source
     * @param origin the origin every declaration of this source carries
     * @throws IllegalArgumentException if the source id is blank or contains a colon, the character of the separator in
     *             a declaration UID
     */
    protected AbstractEnergyParticipantSource(String sourceId, DeclarationOrigin origin) {
        this(sourceId, origin, 0);
    }

    /**
     * Creates a source.
     *
     * @param sourceId the stable id of the source
     * @param origin the origin every declaration of this source carries
     * @param serviceRanking the ranking this source states for its declarations, which breaks ties between two
     *            contributed statements about one participant; keep it equal to the {@code service.ranking} it
     *            registers at
     * @throws IllegalArgumentException if the source id is blank or contains a colon, the character of the separator in
     *             a declaration UID
     */
    protected AbstractEnergyParticipantSource(String sourceId, DeclarationOrigin origin, int serviceRanking) {
        String trimmed = sourceId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
        if (trimmed.indexOf(':') >= 0) {
            throw new IllegalArgumentException("sourceId must not contain ':' but was " + trimmed);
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
    public DeclarationSnapshot getSnapshot() {
        return snapshot;
    }

    /**
     * Declares a participant, replacing this source's previous declaration of the same participant id.
     *
     * @param participant the participant to declare
     */
    protected void declare(EnergyParticipant participant) {
        atomically(() -> declarations.put(participant.id(), participant));
    }

    /**
     * Withdraws this source's declaration of a participant.
     *
     * @param participantId the participant id
     * @return {@code true} if a declaration was withdrawn, {@code false} if this source did not declare it
     */
    protected boolean withdraw(String participantId) {
        return atomicallyCompute(() -> declarations.remove(participantId) != null);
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
     * declared about it.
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
     * Lifts a block, which is what correcting a declaration means.
     *
     * @param participantId the identity to stop blocking
     * @return {@code true} if this source was blocking it
     */
    protected boolean unblock(String participantId) {
        return atomicallyCompute(() -> blocked.remove(participantId) != null);
    }

    /** Tells whether this source blocks an identity, as of the last change under way. */
    protected boolean isBlocked(String participantId) {
        return blocked.containsKey(participantId);
    }

    /**
     * Names another Item as the one carrying the unreadable declaration of an identity that stays blocked.
     *
     * @param participantId the blocked identity
     * @param itemName the name of the Item that still carries an unreadable declaration of it
     */
    protected void blockedBy(String participantId, String itemName) {
        atomically(() -> blocked.replace(participantId, itemName));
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
            int count = declarations.size();
            declarations.clear();
            return count;
        } finally {
            release();
        }
    }

    /**
     * Makes several changes as one: a reader sees all of them or none.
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
     * Makes a call once the changes under way are complete and this source no longer holds its lock.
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
     * Gives the lock back. When this was the outermost hold, the changes become visible and the pending calls are made,
     * by one thread at a time and without the lock, which keeps their order. A call that fails is logged, so that the
     * thread that happens to make it is not handed its exception.
     */
    private void release() {
        if (lock.getHoldCount() == 1) {
            snapshot = new DeclarationSnapshot(declarations.values(), blocked);
        }
        boolean announce = lock.getHoldCount() == 1 && !announcing && !pending.isEmpty();
        if (announce) {
            announcing = true;
        }
        lock.unlock();
        if (!announce) {
            return;
        }
        boolean done = false;
        try {
            for (;;) {
                Runnable next;
                lock.lock();
                try {
                    if (pending.isEmpty()) {
                        announcing = false;
                        done = true;
                        return;
                    }
                    next = pending.removeFirst();
                } finally {
                    lock.unlock();
                }
                try {
                    next.run();
                } catch (RuntimeException e) {
                    logger.warn("Energy participant source '{}' could not tell of a change: {}", sourceId,
                            e.getMessage(), e);
                }
            }
        } finally {
            if (!done) {
                lock.lock();
                try {
                    announcing = false;
                } finally {
                    lock.unlock();
                }
            }
        }
    }
}
