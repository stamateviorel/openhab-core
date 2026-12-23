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

import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.price.internal.FinestComponentAlignment;
import org.openhab.core.energy.price.internal.StrictAlignment;
import org.openhab.core.energy.price.internal.UnionBoundaryAlignment;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Brings price components whose slots do not line up onto one geometry before they are summed. A resulting slot
 * survives only where every component has a value; gaps are never filled.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface SeriesAlignment {

    /**
     * Returns the stable id of this alignment, as named in configuration.
     *
     * @return the alignment id
     */
    String getId();

    /**
     * Brings every component onto one shared set of slot boundaries.
     *
     * @param components the components to align
     * @return one series per component, all sharing the same slots, in the same order
     * @throws PriceCompositionException if the components cannot be aligned or share no time
     */
    List<SlotSeries> align(List<SlotSeries> components) throws PriceCompositionException;

    /**
     * Returns the default alignment: refine to every boundary of any component, holding each value from its own start.
     *
     * @return the alignment
     */
    static SeriesAlignment unionOfBoundaries() {
        return new UnionBoundaryAlignment();
    }

    /**
     * Returns the alignment that resamples every component onto a grid as fine as the finest one.
     *
     * @return the alignment
     */
    static SeriesAlignment finestComponent() {
        return new FinestComponentAlignment();
    }

    /**
     * Returns the alignment that refuses components that are not already aligned.
     *
     * @return the alignment
     */
    static SeriesAlignment strict() {
        return new StrictAlignment();
    }

    /**
     * Returns the alignment a configuration names, or the default.
     *
     * @param id the alignment id; empty or unknown selects the default
     * @return the alignment
     */
    static SeriesAlignment byId(String id) {
        return switch (id) {
            case FinestComponentAlignment.ID -> finestComponent();
            case StrictAlignment.ID -> strict();
            default -> unionOfBoundaries();
        };
    }
}
