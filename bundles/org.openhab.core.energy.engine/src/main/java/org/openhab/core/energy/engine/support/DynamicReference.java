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
package org.openhab.core.energy.engine.support;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The service of a dynamic 0..1 reference. When a service is replaced, the replacement is bound before the one it
 * replaces is unbound, so an unbind must only clear the reference when it still holds that very service.
 *
 * @param <T> the service type
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class DynamicReference<T> {

    private final AtomicReference<@Nullable T> service = new AtomicReference<>();

    /** Holds the service that was bound. */
    public void set(T bound) {
        service.set(bound);
    }

    /** Clears the reference if it still holds the given service, and tells whether it did. */
    public boolean unset(T unbound) {
        return service.compareAndSet(unbound, null);
    }

    /** Returns the service held, null when there is none. */
    @Nullable
    public T get() {
        return service.get();
    }
}
