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
package org.openhab.core.energy.capacity.internal;

import static org.openhab.core.energy.engine.internal.EngineTestFixtures.*;

import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntToDoubleFunction;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CapacitySettings;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;

/**
 * A site in a closed loop with {@link CapacityTariffAlgorithm}: what the algorithm decides changes what the grid meter
 * reads next. Every load wants to run all the time, at its full power. As in the engine, a declared minimum time
 * outranks a limit. A decision takes effect at once, and the meter shows it in the next cycle or later.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class SimulatedSite {

    static final int SLOT_MINUTES = 15;

    /** The demand billed at the least unless a test says otherwise, so the peak every slot has to stay at or under. */
    static final double PEAK = 2500;

    /** What the loads are held under: the peak less the default margin. */
    static final double LINE = PEAK - CapacitySettings.DEFAULT_SHED_MARGIN_W;

    private final CapacityTariffAlgorithm algorithm;
    private final int shortestCycle;
    private final int longestCycle;
    private final Random random = new Random(1);
    private int cycleSeconds;
    private final int meterLag;
    private final List<Load> loads = new ArrayList<>();
    /** What the site has drawn since each cycle. */
    private final TreeMap<Integer, Double> meter = new TreeMap<>();
    private int second;
    private double slotWattSeconds;
    private double unavoidableWattSeconds;
    private double lastHouse;

    /** The highest slot average so far, which the month is billed for in any case. */
    private double billed;

    /** The slot averages since the last call of {@link #run}. */
    final List<Double> slots = new ArrayList<>();
    /** The slots since then that set a new peak although limits could have kept them under the billed one. */
    final List<Double> avoidablePeaks = new ArrayList<>();
    /** The most loads that were limited at once since the last call of {@link #run}. */
    int limited;

    SimulatedSite() {
        this(60, 60, 0);
    }

    /**
     * @param shortestCycle how many seconds pass between two cycles of the engine at the least, a divisor of 60
     * @param longestCycle how many seconds pass at the most
     * @param meterLag how many seconds the grid meter is behind the loads
     */
    SimulatedSite(int shortestCycle, int longestCycle, int meterLag) {
        this(PEAK, shortestCycle, longestCycle, meterLag);
    }

    SimulatedSite(double peak, int shortestCycle, int longestCycle, int meterLag) {
        billed = peak;
        this.shortestCycle = shortestCycle;
        this.longestCycle = longestCycle;
        this.meterLag = meterLag;
        algorithm = new CapacityTariffAlgorithm(
                CapacitySettings
                        .fromProperties(Map.of("capacityTariff", "monthly-peak", "capacityMinimumDemand", peak)),
                SteeringSettings.defaults(), BatterySettings.defaults());
        algorithm.setZone(ZoneOffset.UTC);
    }

    /** Adds a switched load that is on. */
    SimulatedSite with(String id, int priority, double watts, int minOnMinutes, int minOffMinutes) {
        SimpleProfile profile = new SimpleProfile(null, new QuantityType<>(watts, Units.WATT),
                Duration.ofMinutes(minOnMinutes), null, Duration.ofMinutes(minOffMinutes), null, LevelGate.always());
        loads.add(new Load(EnergyConsumer.of(id, id + "_Switch", profile, priority), watts, minOnMinutes * 60,
                minOffMinutes * 60));
        return this;
    }

    SimulatedSite with(String id, int priority, double watts) {
        return with(id, priority, watts, 0, 0);
    }

    /** Adds a single-phase charger that is charging at its maximum. */
    SimulatedSite withCharger(String id, int priority, double minAmperes, double maxAmperes) {
        return withCharger(id, priority, minAmperes, maxAmperes, Set.of(1));
    }

    SimulatedSite withCharger(String id, int priority, double minAmperes, double maxAmperes, Set<Integer> phases) {
        loads.add(new Load(wallbox(id, priority, minAmperes, maxAmperes).withPhases(phases),
                maxAmperes * 230 * phases.size(), 0, 0));
        return this;
    }

    /** Runs the site on for some minutes and counts afresh. A house that exports draws less than nothing. */
    SimulatedSite run(int minutes, IntToDoubleFunction houseWatts) {
        slots.clear();
        avoidablePeaks.clear();
        limited = 0;
        loads.forEach(Load::countAfresh);
        for (int end = second + minutes * 60; second < end; second += cycleSeconds) {
            int slotEnd = (second / (SLOT_MINUTES * 60) + 1) * SLOT_MINUTES * 60;
            cycleSeconds = Math.min(slotEnd - second,
                    shortestCycle * (1 + random.nextInt(longestCycle / shortestCycle)));
            cycle(houseWatts.applyAsDouble(second / 60));
        }
        return this;
    }

    SimulatedSite run(int minutes, double houseWatts) {
        return run(minutes, minute -> houseWatts);
    }

    private void cycle(double house) {
        double now = house + loads.stream().mapToDouble(load -> load.drawn).sum();
        Map.Entry<Integer, Double> earlier = meter.floorEntry(second - meterLag);
        EnergyContext.Builder builder = EnergyContext.builder(T0.plusSeconds(second), EnergyLevel.NORMAL)
                .gridWatts(-(meterLag == 0 || earlier == null ? now : earlier.getValue()));
        loads.forEach(load -> builder.participant(load.state()));
        Map<String, Decision> limits = new HashMap<>();
        algorithm.evaluate(builder.build()).forEach(decision -> limits.put(decision.participantId(), decision));
        limited = Math.max(limited, limits.size());

        if (house > lastHouse) {
            // nobody could know that when the slot began, so what was drawn until now could not be avoided either
            unavoidableWattSeconds = slotWattSeconds;
        }
        lastHouse = house;
        double unsteered = house;
        double drawn = house;
        for (Load load : loads) {
            load.apply(limits.get(load.consumer.id()));
            drawn += load.drawn;
            unsteered += load.held() ? load.drawn : 0;
        }
        meter.put(second, drawn);
        slotWattSeconds += Math.max(0, drawn) * cycleSeconds;
        unavoidableWattSeconds += Math.max(0, unsteered) * cycleSeconds;
        if ((second + cycleSeconds) % (SLOT_MINUTES * 60) == 0) {
            double average = slotWattSeconds / (SLOT_MINUTES * 60);
            slots.add(average);
            if (average > billed + 0.5 && unavoidableWattSeconds / (SLOT_MINUTES * 60) <= billed + 0.5) {
                avoidablePeaks.add(average);
            }
            billed = Math.max(billed, average);
            slotWattSeconds = 0;
            unavoidableWattSeconds = 0;
        }
    }

    double highestSlot() {
        return slots.stream().mapToDouble(Double::doubleValue).max().orElse(0);
    }

    Load load(String id) {
        return loads.stream().filter(load -> load.consumer.id().equals(id)).findFirst().orElseThrow();
    }

    List<Load> loads() {
        return loads;
    }

    /** A load and what became of it. */
    final class Load {

        final EnergyConsumer consumer;
        final double watts;
        final int minOnSeconds;
        final int minOffSeconds;
        double drawn;
        int changedAt = -24 * 3600;
        @Nullable
        String reason;

        private int counted;
        private double wattSeconds;
        private int onSeconds;
        /** The starts of each slot. */
        final Map<Integer, Integer> starts = new HashMap<>();
        /** The cycles in which a minimum time forbade what was decided. */
        int refused;

        Load(EnergyConsumer consumer, double watts, int minOnSeconds, int minOffSeconds) {
            this.consumer = consumer;
            this.watts = watts;
            this.minOnSeconds = minOnSeconds;
            this.minOffSeconds = minOffSeconds;
            drawn = watts;
        }

        private void countAfresh() {
            counted = 0;
            wattSeconds = 0;
            onSeconds = 0;
            starts.clear();
            refused = 0;
        }

        private ParticipantState state() {
            ParticipantState state = ParticipantState.of(consumer).withLastChangedAt(T0.plusSeconds(changedAt));
            return consumer.profile() instanceof SimpleProfile ? state.withReportedState(drawn > 0 ? "ON" : "OFF")
                    : state.withReportedState(drawn / wattsPerAmpere() + " A").withPhases(consumer.phases())
                            .withMeasuredWatts(drawn);
        }

        private double wattsPerAmpere() {
            return 230 * consumer.phases().size();
        }

        /** Tells whether its minimum on time keeps it running. */
        private boolean held() {
            return drawn > 0 && second - changedAt < minOnSeconds;
        }

        private void apply(@Nullable Decision limit) {
            reason = limit == null ? null : limit.reason();
            double wanted = limit == null ? watts
                    : limit.action() instanceof ControlAction.SetCurrent current
                            ? current.current().doubleValue() * wattsPerAmpere()
                            : 0;
            boolean switched = wanted > 0 != drawn > 0;
            if (!switched || second - changedAt >= (drawn > 0 ? minOnSeconds : minOffSeconds)) {
                if (switched) {
                    changedAt = second;
                    if (wanted > 0) {
                        starts.merge(second / 60 / SLOT_MINUTES, 1, Integer::sum);
                    }
                }
                drawn = wanted;
            } else {
                refused++;
            }
            counted += cycleSeconds;
            wattSeconds += drawn * cycleSeconds;
            onSeconds += drawn > 0 ? cycleSeconds : 0;
        }

        /** The part of the time it was on. */
        double onShare() {
            return counted == 0 ? 0 : (double) onSeconds / counted;
        }

        double averageWatts() {
            return counted == 0 ? 0 : wattSeconds / counted;
        }

        int totalStarts() {
            return starts.values().stream().mapToInt(Integer::intValue).sum();
        }

        /** The most starts in one metering slot. */
        int startsInASlot() {
            return starts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        }
    }
}
