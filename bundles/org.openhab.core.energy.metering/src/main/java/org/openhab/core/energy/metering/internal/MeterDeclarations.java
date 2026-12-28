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
package org.openhab.core.energy.metering.internal;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.metering.internal.MeterDeclaration.Reading;
import org.openhab.core.items.Item;
import org.openhab.core.items.Metadata;
import org.openhab.core.library.items.NumberItem;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.util.UnitUtils;
import org.openhab.core.util.DurationUtils;

/**
 * Reads the meters out of the {@code meter} metadata of the Items. The value names what is metered, the configuration
 * may give a {@code label}, a {@code reading} ({@code counter} or {@code flow}), a {@code unit}, a {@code price} per
 * unit, a {@code priceItem} or, for a flow, a {@code maxAge}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class MeterDeclarations {

    /** The metadata namespace that declares a meter. */
    static final String NAMESPACE = "meter";

    static final String KEY_LABEL = "label";
    static final String KEY_READING = "reading";
    static final String KEY_UNIT = "unit";
    static final String KEY_PRICE = "price";
    static final String KEY_PRICE_ITEM = "priceItem";
    static final String KEY_MAX_AGE = "maxAge";

    private MeterDeclarations() {
    }

    /**
     * The meters that could be read and what is wrong with the others.
     *
     * @param meters the meters, ordered by commodity and label
     * @param warnings one line per declaration that is ignored or read only in part
     *
     * @author Stamate Viorel - Initial contribution
     */
    record Result(List<MeterDeclaration> meters, List<String> warnings) {
    }

    /**
     * Reads every meter declaration.
     *
     * @param metadata all metadata, of any namespace
     * @param items looks an Item up by name
     * @return the meters and the warnings
     */
    static Result read(Collection<Metadata> metadata, Function<String, @Nullable Item> items) {
        List<MeterDeclaration> meters = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (Metadata entry : metadata) {
            if (!NAMESPACE.equals(entry.getUID().getNamespace())) {
                continue;
            }
            MeterDeclaration meter = read(entry, items, warnings);
            if (meter != null) {
                meters.add(meter);
            }
        }
        meters.sort(Comparator.comparing(MeterDeclaration::commodity).thenComparing(MeterDeclaration::label)
                .thenComparing(MeterDeclaration::itemName));
        return new Result(List.copyOf(meters), List.copyOf(warnings));
    }

    private static @Nullable MeterDeclaration read(Metadata entry, Function<String, @Nullable Item> items,
            List<String> warnings) {
        String itemName = entry.getUID().getItemName();
        String commodity = entry.getValue().trim().toLowerCase(Locale.ROOT);
        if (commodity.isEmpty()) {
            warnings.add(itemName + ": the meter metadata has no value; write what is metered, like gas or water");
            return null;
        }
        if (!(items.apply(itemName) instanceof NumberItem item)) {
            warnings.add(itemName + ": a meter has to be a Number Item");
            return null;
        }
        Reading reading = Reading.COUNTER;
        Object configured = entry.getConfiguration().get(KEY_READING);
        if (configured != null) {
            String name = configured.toString().trim().toLowerCase(Locale.ROOT);
            if (Reading.FLOW.id().equals(name)) {
                reading = Reading.FLOW;
            } else if (!Reading.COUNTER.id().equals(name)) {
                warnings.add(itemName + ": reading '" + configured + "' is not known, expected counter or flow");
                return null;
            }
        }
        Unit<?> itemUnit = item.getUnit();
        // what a rate adds up to: litres per minute over time is a volume
        Unit<?> natural = itemUnit == null || reading == Reading.COUNTER ? itemUnit
                : itemUnit.multiply(Units.SECOND).getSystemUnit();
        if (reading == Reading.FLOW && natural == null) {
            warnings.add(itemName + ": a flow meter needs an Item with a unit, like Number:VolumetricFlowRate");
            return null;
        }
        Unit<?> unit = natural;
        Object wanted = entry.getConfiguration().get(KEY_UNIT);
        if (wanted != null) {
            Unit<?> parsed = UnitUtils.parseUnit(wanted.toString().trim());
            if (parsed == null) {
                warnings.add(itemName + ": unit '" + wanted + "' is not known, using " + describe(natural));
            } else if (natural == null) {
                // a plain number, like a pulse counter: the unit says what one count is
                unit = parsed;
            } else if (!natural.isCompatible(parsed)) {
                warnings.add(itemName + ": unit '" + wanted + "' does not fit the Item, using " + describe(natural));
            } else {
                unit = parsed;
            }
        }
        Double price = number(entry.getConfiguration().get(KEY_PRICE));
        Object configuredPrice = entry.getConfiguration().get(KEY_PRICE);
        if (configuredPrice != null && price == null) {
            warnings.add(itemName + ": price '" + configuredPrice
                    + (parse(configuredPrice) != null ? "' must not be negative" : "' is not a number"));
        }
        Object priceItem = entry.getConfiguration().get(KEY_PRICE_ITEM);
        String priceItemName = priceItem == null || priceItem.toString().isBlank() ? null : priceItem.toString().trim();
        if (price != null && priceItemName != null) {
            warnings.add(itemName + ": both price and priceItem are given, using priceItem");
            price = null;
        }
        if (priceItemName != null && items.apply(priceItemName) == null) {
            warnings.add(itemName + ": priceItem '" + priceItemName + "' is not an Item, so there is no cost");
        }
        Object label = entry.getConfiguration().get(KEY_LABEL);
        String itemLabel = item.getLabel();
        String shown = label != null && !label.toString().isBlank() ? label.toString().trim()
                : itemLabel != null && !itemLabel.isBlank() ? itemLabel : itemName;
        return new MeterDeclaration(itemName, shown, commodity, reading, itemUnit, unit, price, priceItemName,
                maxAge(entry, reading, warnings));
    }

    private static @Nullable Duration maxAge(Metadata entry, Reading reading, List<String> warnings) {
        Object configured = entry.getConfiguration().get(KEY_MAX_AGE);
        if (configured == null) {
            return null;
        }
        String itemName = entry.getUID().getItemName();
        if (reading != Reading.FLOW) {
            warnings.add(itemName + ": maxAge is only used by a flow meter, so it is ignored");
            return null;
        }
        Duration maxAge;
        try {
            maxAge = DurationUtils.parse(configured.toString().trim());
        } catch (IllegalArgumentException | ArithmeticException e) {
            warnings.add(itemName + ": maxAge '" + configured + "' is not a duration like '10 m'");
            return null;
        }
        if (maxAge.isZero() || maxAge.isNegative()) {
            warnings.add(itemName + ": maxAge '" + configured + "' must be longer than zero");
            return null;
        }
        return maxAge;
    }

    private static String describe(@Nullable Unit<?> unit) {
        return unit == null ? "no unit" : unit.toString();
    }

    private static @Nullable Double number(@Nullable Object value) {
        Double parsed = parse(value);
        return parsed != null && parsed >= 0 ? parsed : null;
    }

    private static @Nullable Double parse(@Nullable Object value) {
        if (value instanceof Number number) {
            return finite(number.doubleValue());
        }
        if (value == null) {
            return null;
        }
        try {
            return finite(new BigDecimal(value.toString().trim()).doubleValue());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static @Nullable Double finite(@Nullable Double value) {
        return value != null && Double.isFinite(value) ? value : null;
    }
}
