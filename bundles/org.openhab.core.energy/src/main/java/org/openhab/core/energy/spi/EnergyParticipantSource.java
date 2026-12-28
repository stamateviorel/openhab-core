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

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * A place energy participant declarations come from. It is asked and announces nothing.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyParticipantSource {

    /**
     * Returns the stable id of this source, which is not blank, holds no colon, and which no other source has: a second
     * source with it is ignored, and is not taken up later when the first one goes; it has to register again.
     */
    String getSourceId();

    /**
     * Returns what this source states now. While nothing changed it hands out the same snapshot, which lets the
     * registry keep its result; a change shows as another snapshot. Any thread calls this at any time, so it returns
     * without waiting for a change that is under way.
     */
    DeclarationSnapshot getSnapshot();

    /** Returns the origin every declaration of this source carries. */
    default DeclarationOrigin getOrigin() {
        return DeclarationOrigin.CONTRIBUTED;
    }

    /**
     * Returns the ranking this source states for its declarations, which breaks ties between two contributed statements
     * about one participant. The registry orders by this ranking and does not read the OSGi {@code service.ranking}
     * property of the registration, so keep the two equal.
     */
    default int getServiceRanking() {
        return 0;
    }
}
