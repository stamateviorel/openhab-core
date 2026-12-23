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

/**
 * A configurable grid-price provider: turns a raw price series into an effective one through an ordered pipeline of
 * {@link PriceAdjustment}s.
 *
 * @param id the provider's stable id
 * @param adjustments the pipeline, in the order the bill applies it
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public record GridPriceProvider(String id, List<PriceAdjustment> adjustments) {

    /**
     * Validates the provider and takes an immutable copy of the pipeline.
     *
     * @throws IllegalArgumentException if the id is blank
     */
    public GridPriceProvider {
        if (id.isBlank()) {
            throw new IllegalArgumentException("a grid price provider needs an id");
        }
        adjustments = List.copyOf(adjustments);
    }

    /**
     * Creates a provider from a pipeline.
     *
     * @param id the provider's stable id
     * @param adjustments the pipeline, in order
     * @return the provider
     */
    public static GridPriceProvider of(String id, PriceAdjustment... adjustments) {
        return new GridPriceProvider(id, List.of(adjustments));
    }

    /**
     * Runs the pipeline; an empty pipeline returns the raw series unchanged.
     *
     * @param raw the series as the source published it
     * @return the effective series
     * @throws PriceCompositionException if a step cannot be carried out
     */
    public EnergyPriceSeries apply(EnergyPriceSeries raw) throws PriceCompositionException {
        EnergyPriceSeries effective = raw;
        for (PriceAdjustment adjustment : adjustments) {
            effective = adjustment.apply(effective);
        }
        return effective;
    }

    /**
     * Returns the pipeline written out in order for display.
     *
     * @return the description, for example {@code entsoe: per kWh, VAT 24.0%, +0.0279/kWh}
     */
    public String describe() {
        StringBuilder description = new StringBuilder(id).append(": ");
        for (int step = 0; step < adjustments.size(); step++) {
            description.append(step == 0 ? "" : ", ").append(adjustments.get(step).describe());
        }
        return adjustments.isEmpty() ? description.append("no adjustments").toString() : description.toString();
    }
}
