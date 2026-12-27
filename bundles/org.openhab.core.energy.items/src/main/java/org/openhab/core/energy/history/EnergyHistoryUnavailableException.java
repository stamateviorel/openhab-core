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
package org.openhab.core.energy.history;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Thrown when the history of the site cannot be read because no queryable persistence service is available.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public class EnergyHistoryUnavailableException extends Exception {

    private static final long serialVersionUID = 1L;

    public EnergyHistoryUnavailableException(String message) {
        super(message);
    }
}
