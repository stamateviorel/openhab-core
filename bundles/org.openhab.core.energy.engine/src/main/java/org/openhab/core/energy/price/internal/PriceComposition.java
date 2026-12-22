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

import java.util.ArrayList;
import java.util.List;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceComponent;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.price.SeriesAlignment;
import org.openhab.core.energy.window.Slot;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Composes the effective price as the sum of price components. The first included component is the base: its
 * currency, energy unit and market zone are the composition's. Differing currency, market zone or direction is refused;
 * a differing energy unit is converted. The sum is signed and not clamped, so negative prices are carried through.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class PriceComposition {

    private PriceComposition() {
    }

    /**
     * Composes the effective price under the default alignment.
     *
     * @param components the components, in the user's order
     * @return the effective price series
     * @throws PriceCompositionException if nothing is included or the components cannot be summed
     */
    public static EnergyPriceSeries compose(List<PriceComponent> components) throws PriceCompositionException {
        return compose(components, SeriesAlignment.unionOfBoundaries());
    }

    /**
     * Composes the effective price from the included components.
     *
     * @param components the components, in the user's order
     * @param alignment how components of differing geometry are brought onto one set of slots
     * @return the effective price series
     * @throws PriceCompositionException if nothing is included or the components cannot be summed
     */
    public static EnergyPriceSeries compose(List<PriceComponent> components, SeriesAlignment alignment)
            throws PriceCompositionException {
        List<PriceComponent> included = new ArrayList<>();
        for (PriceComponent component : components) {
            if (component.included()) {
                included.add(component);
            }
        }
        if (included.isEmpty()) {
            throw new PriceCompositionException(PricePlaneCondition.COMPOSITION_UNCONFIGURED,
                    "no price component is included, so there is no effective price to compose"
                            + (components.isEmpty() ? ""
                                    : " - " + components.size() + " are declared but switched off"));
        }
        EnergyPriceSeries base = included.getFirst().series();
        Unit<Energy> energyUnit = base.energyUnit();
        List<SlotSeries> terms = new ArrayList<>(included.size());
        for (PriceComponent component : included) {
            EnergyPriceSeries series = component.series();
            if (!EnergyPriceUnits.isSameCurrency(base.currency(), series.currency())) {
                throw new PriceCompositionException(PricePlaneCondition.CURRENCY_MISMATCH,
                        "price component '" + component.id() + "' is denominated in " + series.currency().getName()
                                + " but the composition is in " + base.currency().getName()
                                + "; converting between currencies is not part of this plane, so the components have to"
                                + " agree");
            }
            if (!base.marketZone().equals(series.marketZone())) {
                throw new PriceCompositionException(PricePlaneCondition.MARKET_ZONE_MISMATCH,
                        "price component '" + component.id() + "' carries market zone " + series.marketZone()
                                + " but the composition is anchored to " + base.marketZone()
                                + "; a sum of two markets has no delivery day");
            }
            if (base.direction() != series.direction()) {
                throw new PriceCompositionException(PricePlaneCondition.DIRECTION_MISMATCH,
                        "price component '" + component.id() + "' is a " + series.direction()
                                + " price but the composition is a " + base.direction()
                                + " one; the two value opposite kilowatt-hours and carry opposite senses, so summing"
                                + " them would rank the day backwards");
            }
            terms.add(series.toEnergyUnit(energyUnit).values());
        }
        List<SlotSeries> aligned = alignment.align(terms);
        return base.withValues(sum(aligned, base.direction().sense()));
    }

    private static SlotSeries sum(List<SlotSeries> aligned, org.openhab.core.energy.window.SeriesSense sense) {
        SlotSeries reference = aligned.getFirst();
        List<Slot> summed = new ArrayList<>(reference.size());
        for (int slot = 0; slot < reference.size(); slot++) {
            double total = 0;
            for (SlotSeries term : aligned) {
                total += term.valueAt(slot);
            }
            summed.add(new Slot(reference.slotAt(slot).start(), reference.slotAt(slot).end(), total));
        }
        return new SlotSeries(summed, sense);
    }
}
