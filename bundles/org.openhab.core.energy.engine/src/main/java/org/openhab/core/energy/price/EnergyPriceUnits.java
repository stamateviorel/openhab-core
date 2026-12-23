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
import java.util.OptionalDouble;

import javax.measure.Unit;
import javax.measure.quantity.Energy;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.library.dimension.Currency;
import org.openhab.core.library.dimension.EnergyPrice;
import org.openhab.core.library.unit.CurrencyUnit;
import org.openhab.core.library.unit.CurrencyUnits;
import org.openhab.core.library.unit.Units;

/**
 * Builds and converts price units. Prices are carried in a currency per unit of energy; cents are not expressible as
 * a {@link CurrencyUnit}. Conversion acts on the energy denominator only, because core's currency conversion needs an
 * exchange service and fails without one.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class EnergyPriceUnits {

    private EnergyPriceUnits() {
    }

    /**
     * Returns the currency unit for a three-letter code, preferring one the running system already registers. A created
     * unit is not registered globally.
     *
     * @param code the three-letter currency code, for example {@code EUR}
     * @return the currency unit
     * @throws IllegalArgumentException if the code is not exactly three characters
     */
    public static Unit<Currency> currency(String code) {
        for (Unit<?> known : CurrencyUnits.getInstance().getUnits()) {
            if (known instanceof CurrencyUnit && code.equals(known.getName())) {
                return asCurrency(known);
            }
        }
        return CurrencyUnits.createCurrency(code, code);
    }

    /**
     * Returns the price unit for a currency and a unit of energy, for example {@code EUR/kWh}.
     *
     * @param currency the currency
     * @param energyUnit the unit of energy the price is per
     * @return the price unit
     */
    public static Unit<EnergyPrice> priceUnit(Unit<Currency> currency, Unit<Energy> energyUnit) {
        return asPrice(currency.divide(energyUnit));
    }

    /**
     * Returns the factor a price per {@code from} is multiplied by to become a price per {@code to}.
     *
     * @param from the unit of energy the price is currently per
     * @param to the unit of energy the price should be per
     * @return the multiplier
     */
    public static double energyDenominatorFactor(Unit<Energy> from, Unit<Energy> to) {
        return to.getConverterTo(from).convert(1d);
    }

    /**
     * Returns the factor that takes a value in {@code stateUnit} to {@code currency} per {@code energyUnit}. Units are
     * matched by equality, not by rendering, so two currencies are never confused.
     *
     * @param stateUnit the unit the published state carries
     * @param currency the currency the series is to be denominated in
     * @param energyUnit the unit of energy the series is to be per
     * @return the multiplier, or empty when {@code stateUnit} is not that currency per a known unit of energy
     */
    public static OptionalDouble denominatorFactorFrom(Unit<?> stateUnit, Unit<Currency> currency,
            Unit<Energy> energyUnit) {
        for (Unit<Energy> candidate : List.of(Units.WATT_HOUR, Units.KILOWATT_HOUR, Units.MEGAWATT_HOUR)) {
            if (priceUnit(currency, candidate).equals(stateUnit)) {
                return OptionalDouble.of(energyDenominatorFactor(candidate, energyUnit));
            }
        }
        return OptionalDouble.empty();
    }

    /**
     * Tells whether two currencies are the same one, compared by name.
     *
     * @param first the first currency
     * @param second the second currency
     * @return {@code true} if both name the same currency
     */
    public static boolean isSameCurrency(Unit<Currency> first, Unit<Currency> second) {
        return first.getName().equals(second.getName());
    }

    /**
     * Returns the unit prices are denominated in unless told otherwise.
     *
     * @return {@link Units#KILOWATT_HOUR}
     */
    public static Unit<Energy> defaultEnergyUnit() {
        return Units.KILOWATT_HOUR;
    }

    @SuppressWarnings("unchecked")
    private static Unit<Currency> asCurrency(Unit<?> unit) {
        return (Unit<Currency>) unit;
    }

    @SuppressWarnings("unchecked")
    private static Unit<EnergyPrice> asPrice(Unit<?> unit) {
        return (Unit<EnergyPrice>) unit;
    }
}
