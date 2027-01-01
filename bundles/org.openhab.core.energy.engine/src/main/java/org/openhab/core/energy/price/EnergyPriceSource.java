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

import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.spi.EnergySeriesSource;

/**
 * Where a price series comes from. Sources push values in; this bundle never fetches. Implementations are registered
 * as OSGi services and may come and go at runtime.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EnergyPriceSource extends EnergySeriesSource<EnergyPriceSeries> {

    /**
     * Returns what this source publishes.
     *
     * @return the price role
     */
    PriceRole getRole();

    /**
     * Returns whether the prices are a contract's fixed tariff rather than a published series. Such prices place loads
     * in the cheaper hours but do not move the energy level.
     *
     * @return {@code true} for a fixed tariff
     */
    default boolean isFixed() {
        return false;
    }

    /**
     * Returns the prices this source currently has.
     *
     * @return the series, or empty when the source has nothing to offer (not a fault)
     */
    @Override
    Optional<EnergyPriceSeries> getSeries();
}
