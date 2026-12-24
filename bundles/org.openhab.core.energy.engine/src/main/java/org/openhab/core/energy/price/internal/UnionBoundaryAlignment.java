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
package org.openhab.core.energy.price.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.SeriesAlignment;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Refines to every boundary any component has, reading each component at the value in force at the start of the
 * refined slot.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class UnionBoundaryAlignment implements SeriesAlignment {

    public static final String ID = "union";

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<SlotSeries> align(List<SlotSeries> components) throws PriceCompositionException {
        Instant[] span = AlignmentSupport.overlap(components);
        TreeSet<Instant> boundaries = new TreeSet<>();
        boundaries.add(span[0]);
        boundaries.add(span[1]);
        for (SlotSeries component : components) {
            for (Slot slot : component.slots()) {
                addIfInside(boundaries, span, slot.start());
                addIfInside(boundaries, span, slot.end());
            }
        }
        return AlignmentSupport.project(components, new ArrayList<>(boundaries));
    }

    private static void addIfInside(TreeSet<Instant> boundaries, Instant[] span, Instant candidate) {
        if (!candidate.isBefore(span[0]) && !candidate.isAfter(span[1])) {
            boundaries.add(candidate);
        }
    }

    @Override
    public String toString() {
        return "UnionBoundaryAlignment";
    }
}
