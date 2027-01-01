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
import java.util.Optional;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * Holds one source per price role and the effective price they compose into. Where several sources publish a role,
 * the configured one is used, otherwise the highest {@code service.ranking}. A missing price is reported as a
 * {@link PricePlaneCondition}, never invented.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyPriceRegistry {

    /**
     * Returns the source in force for a role.
     *
     * @param role the role
     * @return the selected source, or empty when nothing publishes the role
     */
    Optional<EnergyPriceSource> sourceFor(PriceRole role);

    /**
     * Returns the series in force for a role.
     *
     * @param role the role
     * @return the series, or empty when nothing publishes the role or the source has nothing
     */
    Optional<EnergyPriceSeries> seriesFor(PriceRole role);

    /**
     * Returns the configured components in the site's order.
     *
     * @return the components, empty when no composition is configured
     */
    List<PriceComponent> components();

    /**
     * Returns the effective consumption price: the configured components, summed.
     *
     * @return the effective series
     * @throws PriceCompositionException if the composition is unconfigured, unsupplied or cannot be summed
     */
    EnergyPriceSeries effectiveConsumptionPrice() throws PriceCompositionException;

    /**
     * Returns whether every source the effective consumption price is made of is a fixed tariff.
     *
     * @return {@code true} if no part of the price is a published series
     */
    default boolean isConsumptionPriceFixed() {
        return false;
    }

    /**
     * Returns the feed-in price.
     *
     * @return the feed-in series, or empty when nothing publishes one
     */
    Optional<EnergyPriceSeries> feedInPrice();

    /**
     * Returns what the price plane currently cannot do.
     *
     * @return the conditions in force, empty when the plane is answering from data
     */
    Set<PricePlaneCondition> conditions();
}
