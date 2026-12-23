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
package org.openhab.core.energy.price;

import java.io.Serial;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A price composition or adjustment that cannot be carried out, with a reason the user can act on. Checked, because
 * every instance is an expected outcome of a user's configuration.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public class PriceCompositionException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    private final PricePlaneCondition condition;

    /**
     * Creates the exception.
     *
     * @param condition the machine-readable condition
     * @param message what the user has to do about it
     */
    public PriceCompositionException(PricePlaneCondition condition, String message) {
        super(message);
        this.condition = condition;
    }

    /**
     * Returns the condition this exception reports.
     *
     * @return the condition
     */
    public PricePlaneCondition getCondition() {
        return condition;
    }
}
