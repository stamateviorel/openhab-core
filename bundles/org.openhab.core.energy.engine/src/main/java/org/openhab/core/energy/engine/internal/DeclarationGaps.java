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
package org.openhab.core.energy.engine.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.BatchProfile;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ModeControllableProfile;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.library.types.QuantityType;

/**
 * Finds what the declarations of one cycle leave open or get wrong: a missing figure the engine had to assume, or two
 * figures that contradict each other. Each gap is a sentence for the site, keyed by the participant it is about.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class DeclarationGaps {

    /** The key a gap of the site as a whole is filed under; the same word the limit floor signs its decisions with. */
    static final String SITE = ElectricalLimitFloor.ID;

    /** How far above its rated power a simple device's on-threshold may be before it is reported. */
    static final double ON_THRESHOLD_RATIO = 1.5;

    private final Map<String, String> readings;
    private final ItemStateReader items;
    private final BatterySettings batteries;
    private final double nominalVoltage;
    private final Set<String> installedSinks;
    private final Function<EnergyParticipant, Optional<String>> deliveryGaps;

    /**
     * @param readings the readings this cycle could not take, by participant id
     * @param items where the type of a control Item is looked up
     * @param batteries the battery settings in force
     * @param nominalVoltage the voltage a current is converted to power with
     * @param installedSinks the ids of the actuation sinks that are installed
     * @param deliveryGaps what keeps the sink of a participant from seeing whether its commands arrive
     */
    DeclarationGaps(Map<String, String> readings, ItemStateReader items, BatterySettings batteries,
            double nominalVoltage, Set<String> installedSinks,
            Function<EnergyParticipant, Optional<String>> deliveryGaps) {
        this.readings = readings;
        this.items = items;
        this.batteries = batteries;
        this.nominalVoltage = nominalVoltage;
        this.installedSinks = installedSinks;
        this.deliveryGaps = deliveryGaps;
    }

    /** Derives the gaps this cycle's declarations carry. */
    Map<String, String> of(EnergyContext context) {
        Map<String, String> gaps = new TreeMap<>();
        String site = readings.get(SITE);
        if (site != null) {
            gaps.put(SITE, site);
        }
        boolean phaseBudgets = !context.limits().phaseBudgets().isEmpty();
        for (ParticipantState state : context.participants().values()) {
            List<String> found = new ArrayList<>();
            String reading = readings.get(state.id());
            if (reading != null) {
                found.add(reading);
            }
            // a device the engine only watches is never steered, so how its draw spreads over the phases decides
            // nothing
            boolean handsOff = EngineProhibitions.isHandsOff(state);
            if (!handsOff && state.phases().isEmpty() && PowerEstimator.isCurrentSteered(state)) {
                found.add("it is steered by a current and declares no phases, so it is taken to draw on three: "
                        + "declare its phases so that its current converts to the right power");
            } else if (!handsOff && state.phases().isEmpty() && phaseBudgets && state.consumer().isPresent()) {
                found.add("phase budgets are set and it declares no phases, so its draw is booked on every phase");
            }
            state.provider().ifPresent(provider -> batteryCapacityGap(provider).ifPresent(found::add));
            state.consumer().ifPresent(consumer -> {
                if (consumer.ratingIsInferred()) {
                    found.add("it declares no rated power, so its on-threshold is booked as its rating");
                }
                onThresholdGap(consumer).ifPresent(found::add);
                if (!handsOff) {
                    maximumAboveFuseGap(state, consumer, context.limits()).ifPresent(found::add);
                    singleRunGap(consumer).ifPresent(found::add);
                    if (!context.limits().isUnlimited()) {
                        unknownDrawGap(consumer).ifPresent(found::add);
                    }
                }
                if (degradedProtection(state, consumer) && state.protectionHistory().isFixable()) {
                    found.add(protectionHistoryReport(state));
                }
                ControlUnitCheck.mismatch(consumer, items.itemType(consumer.itemName())).ifPresent(found::add);
            });
            String sink = state.participant().sinkId();
            if (sink != null && !sink.isBlank() && !installedSinks.contains(sink)) {
                found.add("it names the actuation sink '" + sink + "', which is not installed, so nothing is "
                        + "dispatched for it");
            }
            if (!handsOff) {
                deliveryGaps.apply(state.participant()).ifPresent(found::add);
            }
            if (!found.isEmpty()) {
                gaps.put(state.id(), String.join("; ", found));
            }
        }
        return gaps;
    }

    private Optional<String> batteryCapacityGap(EnergyProvider provider) {
        if (provider.role() != ProviderRole.BATTERY || !provider.isControllable() || !batteries.priceAware()
                || batteries.capacityKwh() != null) {
            return Optional.empty();
        }
        return Optional.of("the battery strategy is price-aware but no battery capacity is set, so the battery is "
                + "never charged from the grid: set " + BatterySettings.CONFIG_CAPACITY
                + " (Battery Capacity, in kWh) in the energy settings");
    }

    private static Optional<String> onThresholdGap(EnergyConsumer consumer) {
        if (!(consumer.profile() instanceof SimpleProfile simple)) {
            return Optional.empty();
        }
        QuantityType<Power> threshold = simple.onThreshold();
        QuantityType<Power> rated = simple.ratedPower();
        if (threshold == null || rated == null) {
            return Optional.empty();
        }
        OptionalDouble thresholdWatts = EngineUnits.watts(threshold);
        OptionalDouble ratedWatts = EngineUnits.watts(rated);
        if (thresholdWatts.isEmpty() || ratedWatts.isEmpty() || ratedWatts.getAsDouble() <= 0
                || thresholdWatts.getAsDouble() <= ON_THRESHOLD_RATIO * ratedWatts.getAsDouble()) {
            return Optional.empty();
        }
        return Optional.of("its onThreshold of " + Math.round(thresholdWatts.getAsDouble())
                + " W is more than one and a half times its ratedPower of " + Math.round(ratedWatts.getAsDouble())
                + " W, so it is hardly ever seen as running: set onThreshold below the power it really draws, or "
                + "correct ratedPower");
    }

    /** A program that gives no sign that it was loaded again, and whose user cannot give one either. */
    private static Optional<String> singleRunGap(EnergyConsumer consumer) {
        if (!(consumer.profile() instanceof BatchProfile) || consumer.hasReadinessInterlock()
                || consumer.demand() != null || consumer.modeItemName() != null) {
            return Optional.empty();
        }
        return Optional.of("nothing tells when it is loaded again, so it is started once and not again: declare a "
                + "ready Item, a deadline, or a mode Item to switch off and on for the next run");
    }

    /** What a declared limit cannot be checked against, because the draw it would add is not declared. */
    private static Optional<String> unknownDrawGap(EnergyConsumer consumer) {
        return switch (consumer.profile()) {
            case SimpleProfile simple when simple.powerFigure().isEmpty() ->
                Optional.of("a limit is set and it declares no power, so it is only switched on to protect the device: "
                        + "declare ratedPower");
            case ModeControllableProfile modes -> {
                List<String> undeclared = modes.modes().stream().skip(1).filter(mode -> modes.drawOf(mode).isEmpty())
                        .toList();
                yield undeclared.isEmpty() ? Optional.empty()
                        : Optional.of("a limit is set and it declares no draw for " + String.join(", ", undeclared)
                                + ", so it is not raised to such a mode, except to the one right above its lowest: "
                                + "declare modeDraws");
            }
            default -> Optional.empty();
        };
    }

    private Optional<String> maximumAboveFuseGap(ParticipantState state, EnergyConsumer consumer,
            ElectricalLimits limits) {
        if (!(consumer.profile() instanceof ControllableProfile controllable)) {
            return Optional.empty();
        }
        if (controllable.isCurrentBased()) {
            OptionalDouble maxAmperes = EngineUnits.amperes(controllable.max());
            double volts = nominalVoltage;
            OptionalDouble fuseAmperes = (state.phases().isEmpty() ? Set.of(1, 2, 3) : state.phases()).stream()
                    .map(limits::phaseBudgetWatts).filter(OptionalDouble::isPresent)
                    .mapToDouble(OptionalDouble::getAsDouble).min();
            if (maxAmperes.isEmpty() || fuseAmperes.isEmpty()
                    || maxAmperes.getAsDouble() <= fuseAmperes.getAsDouble() / volts + EngineUnits.EXACT_EPSILON) {
                return Optional.empty();
            }
            long allowed = (long) Math.floor(fuseAmperes.getAsDouble() / volts + EngineUnits.EXACT_EPSILON);
            return Optional.of("its max of " + format(maxAmperes.getAsDouble()) + " A is above the " + allowed
                    + " A per phase the main fuse allows, so it never gets more than that: lower max to " + allowed
                    + " A, or check Main Fuse per Phase (phaseCurrentLimit) and Power Budget per Phase "
                    + "(phaseBudgets)");
        }
        OptionalDouble maxWatts = EngineUnits.watts(controllable.max());
        OptionalDouble budget = limits.totalBudgetWatts();
        if (maxWatts.isEmpty() || budget.isEmpty()
                || maxWatts.getAsDouble() <= budget.getAsDouble() + EngineUnits.EXACT_EPSILON) {
            return Optional.empty();
        }
        return Optional.of("its max of " + Math.round(maxWatts.getAsDouble()) + " W is above the site power budget of "
                + Math.round(budget.getAsDouble()) + " W, so it never gets more than that: lower max, or check Site "
                + "Power Budget (budget) and Main Fuse per Phase (phaseCurrentLimit)");
    }

    private static String format(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    /**
     * Derives the conditions this cycle saw that a site is meant to know about but cannot and need
     * not fix.
     */
    static Map<String, String> notes(EnergyContext context) {
        Map<String, String> notes = new TreeMap<>();
        for (ParticipantState state : context.participants().values()) {
            state.consumer().ifPresent(consumer -> {
                if (degradedProtection(state, consumer) && !state.protectionHistory().isFixable()) {
                    notes.put(state.id(), protectionHistoryReport(state));
                }
            });
        }
        return notes;
    }

    /** Tells whether this participant's declared protections are running on the fallback clock. */
    private static boolean degradedProtection(ParticipantState state, EnergyConsumer consumer) {
        return state.protectionHistoryUnknown() && consumer.declaresProtections();
    }

    private static String protectionHistoryReport(ParticipantState state) {
        return switch (state.protectionHistory()) {
            case NOT_KEPT -> "its state history is not being kept, so its protections are measured from the first "
                    + "cycle that observed it and start over on every restart; persist that Item with "
                    + "restoreOnStartup to close this";
            case NO_CHANGE_YET -> "its state history is kept and holds no state change yet, so its protections are "
                    + "measured from the first cycle that observed it until the device next changes state; there is "
                    + "nothing to fix";
            default -> "its state history cannot be read and the engine cannot see whether any persistence service "
                    + "keeps it, so its protections are measured from the first cycle that observed it";
        };
    }
}
