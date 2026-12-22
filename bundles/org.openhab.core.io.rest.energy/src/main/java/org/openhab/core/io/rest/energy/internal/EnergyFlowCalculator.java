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
package org.openhab.core.io.rest.energy.internal;

import java.time.Instant;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;

/**
 * Turns the Item states of the participants into watts on the {@link SignConvention} and derives the site totals.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class EnergyFlowCalculator {

    private final Function<String, @Nullable State> stateOf;
    private final Function<EnergyParticipant, ParticipantLabel> labelOf;

    /**
     * @param stateOf returns the state of the named Item, or {@code null} if there is no such Item
     * @param labelOf returns the label of a participant
     */
    EnergyFlowCalculator(Function<String, @Nullable State> stateOf,
            Function<EnergyParticipant, ParticipantLabel> labelOf) {
        this.stateOf = stateOf;
        this.labelOf = labelOf;
    }

    EnergyFlowsDTO compute(Collection<EnergyParticipant> participants, Instant now) {
        EnergyFlowsDTO flows = new EnergyFlowsDTO();
        flows.timestamp = now.toString();

        Map<ProviderRole, Double> totals = new EnumMap<>(ProviderRole.class);
        Map<ProviderRole, Boolean> usable = new EnumMap<>(ProviderRole.class);
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyProvider provider) {
                ParticipantFlowDTO flow = flowOf(provider);
                flows.participants.add(flow);
                ProviderRole role = totalOf(provider.role());
                usable.merge(role, !flow.stale, Boolean::logicalAnd);
                if (flow.watts != null) {
                    totals.merge(role, flow.watts, Double::sum);
                }
            }
        }
        for (EnergyParticipant participant : participants) {
            if (participant instanceof EnergyConsumer consumer) {
                flows.participants.add(flowOf(consumer));
            }
        }

        flows.grid = total(ProviderRole.GRID, totals, usable);
        flows.pv = total(ProviderRole.PV, totals, usable);
        flows.battery = total(ProviderRole.BATTERY, totals, usable);
        flows.production = total(ProviderRole.PRODUCER, totals, usable);
        boolean pvUsable = usable.getOrDefault(ProviderRole.PV, true);
        boolean batteryUsable = usable.getOrDefault(ProviderRole.BATTERY, true);
        boolean productionUsable = usable.getOrDefault(ProviderRole.PRODUCER, true);
        Double grid = flows.grid;
        if (grid != null && pvUsable && batteryUsable && productionUsable) {
            Double pv = flows.pv;
            Double battery = flows.battery;
            Double production = flows.production;
            flows.house = SignConvention.siteLoadWatts((pv == null ? 0 : pv) + (production == null ? 0 : production),
                    battery == null ? 0 : battery, grid);
        }
        return flows;
    }

    /** The role a provider is totalled under: every producer other than PV counts as one. */
    private static ProviderRole totalOf(ProviderRole role) {
        return role.isProduction() && role != ProviderRole.PV ? ProviderRole.PRODUCER : role;
    }

    private static @Nullable Double total(ProviderRole role, Map<ProviderRole, Double> totals,
            Map<ProviderRole, Boolean> usable) {
        return usable.getOrDefault(role, false) ? totals.get(role) : null;
    }

    private ParticipantFlowDTO flowOf(EnergyProvider provider) {
        ParticipantFlowDTO flow = new ParticipantFlowDTO();
        flow.id = provider.id();
        flow.type = EnergyParticipantMapper.PROVIDER;
        flow.role = provider.role().names().get(0);
        flow.itemName = provider.itemName();
        ParticipantLabel label = labelOf.apply(provider);
        flow.label = label.label();
        flow.equipmentName = label.equipmentName();
        String socItemName = provider.socItemName();
        if (socItemName != null) {
            flow.soc = toPercent(stateOf.apply(socItemName));
        }
        Double raw = toWatts(stateOf.apply(provider.itemName()));
        if (raw == null) {
            flow.stale = true;
        } else {
            flow.watts = SignConvention.normalise(raw, provider.invert());
        }
        return flow;
    }

    private ParticipantFlowDTO flowOf(EnergyConsumer consumer) {
        ParticipantFlowDTO flow = new ParticipantFlowDTO();
        flow.id = consumer.id();
        flow.type = EnergyParticipantMapper.CONSUMER;
        ParticipantLabel label = labelOf.apply(consumer);
        flow.label = label.label();
        flow.equipmentName = label.equipmentName();
        String measureItemName = consumer.measureItemName();
        if (measureItemName != null) {
            flow.itemName = measureItemName;
            flow.watts = toWatts(stateOf.apply(measureItemName));
            flow.stale = flow.watts == null;
        }
        return flow;
    }

    /** Returns the state as a percentage, or {@code null} if it is not one between 0 and 100. */
    static @Nullable Double toPercent(@Nullable State state) {
        Double percent = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(Units.PERCENT);
            percent = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            percent = decimal.doubleValue();
        }
        return percent == null || !(percent >= 0 && percent <= 100) ? null : percent;
    }

    /**
     * Returns the state as kilowatt-hours, or {@code null} if it is {@code UNDEF}, {@code NULL}, missing or not an
     * energy. A plain number counts as kilowatt-hours.
     */
    static @Nullable Double toKilowattHours(@Nullable State state) {
        Double kilowattHours = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(Units.KILOWATT_HOUR);
            kilowattHours = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            kilowattHours = decimal.doubleValue();
        }
        return kilowattHours == null || !Double.isFinite(kilowattHours) ? null : kilowattHours;
    }

    /** Returns the state as watts, or {@code null} if it is {@code UNDEF}, {@code NULL}, missing or not a power. */
    static @Nullable Double toWatts(@Nullable State state) {
        Double watts = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(Units.WATT);
            watts = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            watts = decimal.doubleValue();
        }
        return watts == null || !Double.isFinite(watts) ? null : watts;
    }
}
