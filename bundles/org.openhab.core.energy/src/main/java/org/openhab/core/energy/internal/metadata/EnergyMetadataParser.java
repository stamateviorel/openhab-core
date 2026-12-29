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
package org.openhab.core.energy.internal.metadata;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.PowerProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * Turns one {@code energy} item-metadata entry into an {@link EnergyParticipant}.
 * <p>
 * The metadata value is {@code provider} or {@code consumer}, in any case.
 * <p>
 * Keys are case-sensitive. A key that is not in the table, or that belongs to another profile than the declared one, is
 * ignored with a warning. A value that cannot be read refuses the whole declaration.
 *
 * <table>
 * <caption>Keys of an {@code energy} declaration</caption>
 * <tr>
 * <th>Key</th>
 * <th>Applies to</th>
 * <th>Value</th>
 * <th>Default</th>
 * <th>Rules</th>
 * </tr>
 * <tr>
 * <td>{@code id}</td>
 * <td>provider, consumer</td>
 * <td>text</td>
 * <td>the Item name</td>
 * <td>The stable participant id. When several Items claim one id, the first by name that can be read has it.</td>
 * </tr>
 * <tr>
 * <td>{@code role}</td>
 * <td>provider</td>
 * <td>{@code grid}, {@code pv} ({@code solar}), {@code battery} ({@code storage}), {@code wind},
 * {@code generator} ({@code genset}, {@code chp}), {@code producer} ({@code other})</td>
 * <td>required</td>
 * <td>Any case.</td>
 * </tr>
 * <tr>
 * <td>{@code soc}</td>
 * <td>provider</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item holding the state of charge.</td>
 * </tr>
 * <tr>
 * <td>{@code invert}</td>
 * <td>provider</td>
 * <td>{@code true} or {@code false}, in any case</td>
 * <td>{@code false}</td>
 * <td>The device counts the other way round to grid positive = export, production positive = producing, battery
 * positive = charging, as a battery that reports charging as negative.</td>
 * </tr>
 * <tr>
 * <td>{@code profile}</td>
 * <td>consumer</td>
 * <td>{@code simple}, {@code controllable}</td>
 * <td>required</td>
 * <td>Any case. {@code simple}: the Item switches the device on and off. {@code controllable}: the Item takes a
 * setpoint.</td>
 * </tr>
 * <tr>
 * <td>{@code measure}</td>
 * <td>consumer</td>
 * <td>Item name</td>
 * <td>none</td>
 * <td>The Item holding the power the device draws, positive = consuming.</td>
 * </tr>
 * <tr>
 * <td>{@code min}, {@code max}</td>
 * <td>controllable consumer</td>
 * <td>power or current, as in {@code 1.4 kW} or {@code 6 A}</td>
 * <td>required</td>
 * <td>The lowest and the highest setpoint. Both powers or both currents, {@code min} not negative and not above
 * {@code max}. A bare number is watts. The decimal separator is a dot, a comma is refused.</td>
 * </tr>
 * </table>
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class EnergyMetadataParser {

    /** The item-metadata namespace this parser reads. */
    public static final String NAMESPACE = "energy";

    /** The metadata value declaring a provider. */
    public static final String VALUE_PROVIDER = "provider";

    /** The metadata value declaring a consumer. */
    public static final String VALUE_CONSUMER = "consumer";

    private static final String KEY_ID = "id";
    private static final String KEY_ROLE = "role";
    private static final String KEY_SOC = "soc";
    private static final String KEY_INVERT = "invert";
    private static final String KEY_PROFILE = "profile";
    private static final String KEY_MEASURE = "measure";
    private static final String KEY_MIN = "min";
    private static final String KEY_MAX = "max";

    private static final Set<String> PROVIDER_KEYS = Set.of(KEY_ID, KEY_ROLE, KEY_SOC, KEY_INVERT);
    private static final Set<String> SIMPLE_KEYS = Set.of(KEY_ID, KEY_PROFILE, KEY_MEASURE);
    private static final Set<String> CONTROLLABLE_KEYS = Set.of(KEY_ID, KEY_PROFILE, KEY_MEASURE, KEY_MIN, KEY_MAX);

    /** A plain decimal number, then an optional unit. QuantityType alone would read "2,4 kW" as 24 kW. */
    private static final Pattern QUANTITY = Pattern
            .compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?\\s*([^\\s,].*)?");

    private EnergyMetadataParser() {
    }

    /**
     * Parses one metadata entry.
     *
     * @param warnings receives what deserves the user's attention but does not refuse the declaration, also when
     *            something else refuses it: a misspelled key explains a missing one
     */
    public static EnergyParticipant parse(String itemName, String value, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case VALUE_PROVIDER -> parseProvider(itemName, configuration, warnings);
            case VALUE_CONSUMER -> parseConsumer(itemName, configuration, warnings);
            default -> throw new EnergyMetadataParseException(
                    "the value must be '" + VALUE_PROVIDER + "' or '" + VALUE_CONSUMER + "', not '" + value + "'");
        };
    }

    private static EnergyProvider parseProvider(String itemName, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        reportUnknownKeys(configuration, PROVIDER_KEYS, warnings);
        return new EnergyProvider(id(itemName, configuration), itemName, role(configuration),
                text(configuration, KEY_SOC), flag(configuration, KEY_INVERT));
    }

    private static EnergyConsumer parseConsumer(String itemName, Map<String, Object> configuration,
            List<String> warnings) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_PROFILE);
        PowerProfile.Kind kind = declared == null ? null : PowerProfile.Kind.parse(declared).orElse(null);
        // While the profile is not known, a key of any profile may be right.
        reportUnknownKeys(configuration, kind == PowerProfile.Kind.SIMPLE ? SIMPLE_KEYS : CONTROLLABLE_KEYS, warnings);
        if (declared == null) {
            throw new EnergyMetadataParseException("consumer needs a " + KEY_PROFILE + ": " + knownProfiles());
        }
        if (kind == null) {
            throw new EnergyMetadataParseException(
                    "unknown " + KEY_PROFILE + " '" + declared + "', use " + knownProfiles());
        }
        PowerProfile profile = switch (kind) {
            case SIMPLE -> new SimpleProfile();
            case CONTROLLABLE -> controllableProfile(configuration);
        };
        return new EnergyConsumer(id(itemName, configuration), itemName, profile, text(configuration, KEY_MEASURE));
    }

    private static ControllableProfile controllableProfile(Map<String, Object> configuration)
            throws EnergyMetadataParseException {
        QuantityType<?> min = quantity(configuration, KEY_MIN);
        QuantityType<?> max = quantity(configuration, KEY_MAX);
        if (min == null || max == null) {
            throw new EnergyMetadataParseException("controllable consumer needs " + KEY_MIN + " and " + KEY_MAX);
        }
        try {
            return new ControllableProfile(min, max);
        } catch (IllegalArgumentException e) {
            throw new EnergyMetadataParseException(String.valueOf(e.getMessage()));
        }
    }

    private static String id(String itemName, Map<String, Object> configuration) {
        String declared = text(configuration, KEY_ID);
        return declared != null ? declared : itemName;
    }

    private static ProviderRole role(Map<String, Object> configuration) throws EnergyMetadataParseException {
        String declared = text(configuration, KEY_ROLE);
        if (declared == null) {
            throw new EnergyMetadataParseException("provider needs a " + KEY_ROLE + ": " + knownRoles());
        }
        Optional<ProviderRole> role = ProviderRole.parse(declared);
        if (role.isEmpty()) {
            throw new EnergyMetadataParseException("unknown " + KEY_ROLE + " '" + declared + "', use " + knownRoles());
        }
        return role.get();
    }

    private static String knownProfiles() {
        return oneOf(Arrays.stream(PowerProfile.Kind.values()).map(PowerProfile.Kind::names));
    }

    private static String knownRoles() {
        return oneOf(Arrays.stream(ProviderRole.values()).map(ProviderRole::names));
    }

    /** Returns the first name of each choice as "a, b or c", for a message that tells a user what to write. */
    private static String oneOf(Stream<List<String>> choices) {
        List<String> names = choices.map(List::getFirst).toList();
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }

    private static void reportUnknownKeys(Map<String, Object> configuration, Set<String> known, List<String> warnings) {
        for (String key : configuration.keySet()) {
            if (!known.contains(key)) {
                warnings.add("unknown key '" + key + "' is ignored");
            }
        }
    }

    private static @Nullable String text(Map<String, Object> configuration, String key) {
        Object raw = configuration.get(key);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Reads a flag; only {@code true} and {@code false} (any case) are accepted, so a typo is not read as false. */
    private static boolean flag(Map<String, Object> configuration, String key) throws EnergyMetadataParseException {
        String text = text(configuration, key);
        if (text == null || "false".equalsIgnoreCase(text)) {
            return false;
        }
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        throw new EnergyMetadataParseException(key + " must be true or false, not '" + text + "'");
    }

    /** Reads a number with a unit. A bare number is watts. */
    private static @Nullable QuantityType<?> quantity(Map<String, Object> configuration, String key)
            throws EnergyMetadataParseException {
        String text = text(configuration, key);
        if (text == null) {
            return null;
        }
        Matcher matcher = QUANTITY.matcher(text);
        if (matcher.matches()) {
            try {
                return matcher.group(1) == null ? new QuantityType<>(new BigDecimal(text), Units.WATT)
                        : new QuantityType<>(text);
            } catch (IllegalArgumentException e) {
                // Not a known unit, or a number of absurd length: refused below.
            }
        }
        throw new EnergyMetadataParseException(
                key + " must be a power like '1.4 kW' or a current like '6 A', not '" + text + "'");
    }
}
