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
package org.openhab.core.energy.engine;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Where a participant's protection clock comes from this cycle and, when it is not the device's own history, why.
 * Protection durations are measured from the steered Item's last state change.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public enum ProtectionHistory {

    /** The Item's own last state change is readable. The only case that is not degraded. */
    FROM_DEVICE(false),

    /**
     * No persistence service restores the Item on startup, so protections start over on every restart. Fixable by
     * persisting the Item with {@code restoreOnStartup}.
     */
    NOT_KEPT(true),

    /** The history is kept but holds no state change yet, as just after a restart. Nothing to fix. */
    NO_CHANGE_YET(true),

    /** The persistence configuration is not visible, so the cases cannot be told apart. */
    UNDETERMINED(true);

    private final boolean degraded;

    ProtectionHistory(boolean degraded) {
        this.degraded = degraded;
    }

    /**
     * Tells whether the protection is running on the first-observation clock rather than on the device's own history.
     *
     * @return {@code true} for every condition other than {@link #FROM_DEVICE}
     */
    public boolean isDegraded() {
        return degraded;
    }

    /**
     * Tells whether the site can fix this condition.
     *
     * @return {@code true} if a site can close this condition by configuring persistence
     */
    public boolean isFixable() {
        return this == NOT_KEPT;
    }
}
