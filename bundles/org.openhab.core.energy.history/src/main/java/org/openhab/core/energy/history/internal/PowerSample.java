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
package org.openhab.core.energy.history.internal;

import java.time.Instant;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * A persisted power reading.
 *
 * @param time when the Item took the value
 * @param watts the power in watts, or {@code null} if the state was not a power
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record PowerSample(Instant time, @Nullable Double watts) {
}
