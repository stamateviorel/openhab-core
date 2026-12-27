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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.Decision;

/**
 * The machine-readable half of a reason: a stable code and the figures behind it, which a planner hands to the walk
 * that turns its answer into a decision.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record ReasonDetail(String code, Map<String, Object> params) {

    /** No code and no figures. */
    public static final ReasonDetail NONE = new ReasonDetail("", Map.of());

    public ReasonDetail {
        params = Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }

    /** Returns a detail with the code and the figures given as alternating names and values. */
    public static ReasonDetail of(String code, Object... namesAndValues) {
        Map<String, Object> params = new LinkedHashMap<>();
        for (int i = 0; i + 1 < namesAndValues.length; i += 2) {
            params.put(String.valueOf(namesAndValues[i]), namesAndValues[i + 1]);
        }
        return new ReasonDetail(code, params);
    }

    /** Returns the decision with this code and figures, or the decision itself when there is no code. */
    public Decision applyTo(Decision decision) {
        return code.isEmpty() ? decision : decision.withReasonCode(code, params);
    }
}
