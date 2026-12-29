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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.PercentType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;

/**
 * Turns the Item states of the participants into watts, signed grid positive = export, production positive = producing,
 * battery positive = charging and consumer positive = consuming, and adds them up.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
class EnergyFlowCalculator {

    private final Function<String, @Nullable State> stateOf;

    /** The sum of the readings of one kind of provider. It is known only when all of them are. */
    private static class Total {
        private double watts;
        private boolean declared;
        private boolean complete = true;

        void add(@Nullable Double reading) {
            declared = true;
            if (reading == null) {
                complete = false;
            } else {
                watts += reading;
            }
        }

        @Nullable
        Double value() {
            return declared && complete && Double.isFinite(watts) ? watts : null;
        }
    }

    /**
     * @param stateOf returns the state of the named Item, or {@code null} if there is no such Item
     */
    EnergyFlowCalculator(Function<String, @Nullable State> stateOf) {
        this.stateOf = stateOf;
    }

    /**
     * @param refused whether a declaration is refused. It may be a provider that is missing here, so the load of the
     *            house is not known then.
     */
    EnergyFlowsDTO compute(Collection<EnergyParticipant> participants, boolean refused) {
        Total grid = new Total();
        Total pv = new Total();
        Total battery = new Total();
        Total production = new Total();
        List<EnergyParticipantFlowDTO> flows = new ArrayList<>();
        for (EnergyParticipant participant : participants) {
            EnergyParticipantFlowDTO flow = switch (participant) {
                case EnergyProvider provider -> flowOf(provider);
                case EnergyConsumer consumer -> flowOf(consumer);
            };
            flows.add(flow);
            if (participant instanceof EnergyProvider provider) {
                Total total = switch (provider.role()) {
                    case GRID -> grid;
                    case PV -> pv;
                    case BATTERY -> battery;
                    case WIND, GENERATOR, PRODUCER -> production;
                };
                total.add(flow.watts());
            }
        }
        double balance = pv.watts + production.watts - battery.watts - grid.watts;
        boolean known = !refused && grid.value() != null && pv.complete && battery.complete && production.complete
                && Double.isFinite(balance);
        Double house = known ? balance : null;
        return new EnergyFlowsDTO(grid.value(), pv.value(), battery.value(), production.value(), house, flows);
    }

    private EnergyParticipantFlowDTO flowOf(EnergyProvider provider) {
        Double watts = read(provider.itemName(), Units.WATT);
        if (watts != null && provider.invert()) {
            // Not -watts, which makes -0.0 of zero.
            watts = 0 - watts;
        }
        String socItemName = provider.socItemName();
        Double soc = socItemName == null ? null : read(socItemName, Units.PERCENT);
        if (soc != null && (soc < 0 || soc > 100)) {
            soc = null;
        }
        return new EnergyParticipantFlowDTO(provider.id(), EnergyParticipantDTO.PROVIDER,
                EnergyParticipantDTO.nameOf(provider), provider.itemName(), watts, soc, watts == null);
    }

    private EnergyParticipantFlowDTO flowOf(EnergyConsumer consumer) {
        String itemName = consumer.measureItemName();
        Double watts = itemName == null ? null : read(itemName, Units.WATT);
        return new EnergyParticipantFlowDTO(consumer.id(), EnergyParticipantDTO.CONSUMER, null, itemName, watts, null,
                itemName != null && watts == null);
    }

    /**
     * Returns the state of the Item in the given unit, which a plain number is taken to have, or {@code null} if there
     * is no such Item or its state is {@code NULL}, {@code UNDEF} or nothing that has this unit. The level of a dimmer
     * is a percentage and not a plain number.
     */
    private @Nullable Double read(String itemName, Unit<?> unit) {
        State state = stateOf.apply(itemName);
        Double value = null;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> converted = quantity.toUnit(unit);
            value = converted == null ? null : converted.doubleValue();
        } else if (state instanceof DecimalType number
                && (Units.PERCENT.equals(unit) || !(number instanceof PercentType))) {
            value = number.doubleValue();
        }
        // JSON has no infinity, so one such number would make the whole answer fail.
        return value == null || value.isInfinite() ? null : value;
    }
}
