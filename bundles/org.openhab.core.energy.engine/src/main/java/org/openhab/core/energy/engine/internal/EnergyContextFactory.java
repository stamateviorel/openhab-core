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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.ChargeMode;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.LevelGate;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.ProtectionHistory;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.EngineProhibitions;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes the one snapshot a cycle reasons about. Everything the engine will look at this cycle is
 * read here, once, and frozen into an immutable {@link EnergyContext}.
 *
 * <p>
 * The uncontrolled load is the site load less the measured draw of the steered consumers, and per
 * budgeted phase the grid import on that phase less each measured consumer's draw split evenly over
 * its declared phases. A phase with no reading is assumed to carry the whole uncontrolled load. A
 * grid or phase reading that is missing or older than its age puts the site in its safe state, and
 * so does a site with limits and no grid provider, and a battery reading where the battery discharge
 * counts against the surplus. A PV, battery or other production reading that is
 * missing or older than its age is left out and reported: it counts as zero in the site load, and the
 * surplus rests on the grid reading alone. A consumer meter that is missing or stale only
 * loses that consumer its measurement: its draw then stays in the uncontrolled load, which still
 * comes from the grid reading, so no limit is judged on it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyContextFactory {

    /** The lowest power factor an exporting phase is taken to have, below which its current is not all export. */
    private static final double LOWEST_POWER_FACTOR = 0.8;

    /**
     * What a current may read above the export on top of that, for the loads that shift it and the meter's own error.
     */
    private static final double EXPORT_OFFSET_AMPERES = 2;

    private final Logger logger = LoggerFactory.getLogger(EnergyContextFactory.class);

    private final ItemStateReader reader;
    private final Clock clock;

    /**
     * When each participant without readable state history was first seen, the fallback clock of
     * its protections. Retained to the participants of the current cycle.
     */
    private final Map<String, Instant> firstObserved = new ConcurrentHashMap<>();

    private volatile Map<String, String> lastGaps = Map.of();
    private volatile Set<String> staleItems = Set.of();
    private volatile Set<String> leftOutItems = Set.of();
    /** The highest level the surplus gave since the first of the gated loads that run now has started. */
    private volatile @Nullable EnergyLevel reachedLevel;

    /** Creates the factory. */
    public EnergyContextFactory(ItemStateReader reader, Clock clock) {
        this.reader = reader;
        this.clock = clock;
    }

    /** Reads everything one cycle needs and freezes it, against a level that is already known. */
    public EnergyContext createSnapshot(Collection<EnergyParticipant> participants, EnergyLevel level,
            SnapshotRequest request) {
        return createSnapshot(participants, (moment, surplus) -> level, request);
    }

    /**
     * Returns what the last snapshot found wrong with the readings it took, by participant id; a
     * site-wide condition is filed under {@link DeclarationGaps#SITE}.
     */
    public Map<String, String> readingGaps() {
        return lastGaps;
    }

    /**
     * Reads everything one cycle needs and freezes it, resolving the site level from the very
     * readings it took.
     */
    public EnergyContext createSnapshot(Collection<EnergyParticipant> participants, LevelResolver level,
            SnapshotRequest asked) {
        return createSnapshot(participants, level, asked, true);
    }

    /**
     * Reads a snapshot outside the cycle, which leaves what the cycle reports about its readings as it is: the gaps
     * {@link #readingGaps()} returns and the log lines about readings that are too old or left out.
     */
    public EnergyContext createQuietSnapshot(Collection<EnergyParticipant> participants, EnergyLevel level,
            SnapshotRequest request) {
        return createSnapshot(participants, (moment, surplus) -> level, request, false);
    }

    private EnergyContext createSnapshot(Collection<EnergyParticipant> participants, LevelResolver level,
            SnapshotRequest asked, boolean report) {
        Instant now = clock.instant();
        Map<String, List<String>> limitGaps = new TreeMap<>();
        SnapshotRequest request = withOutsideLimit(asked, limitGaps);
        SiteReadings site = new SiteReadings(now, request);
        limitGaps.forEach((id, texts) -> texts.forEach(text -> gap(site.gaps, id, text)));
        List<ParticipantState> states = new ArrayList<>();
        for (EnergyParticipant participant : participants) {
            Set<Integer> phases = phasesOf(participant);
            boolean pending = request.pendingParticipants().contains(participant.id());
            states.add(switch (participant) {
                case EnergyProvider provider -> readProvider(provider, phases, pending, site);
                case EnergyConsumer consumer -> readConsumer(consumer, phases, pending, site);
            });
        }
        firstObserved.keySet().retainAll(states.stream().map(ParticipantState::id).toList());

        EnergyLevel resolved = resolveLevel(level, site, report);
        EnergyContext.Builder builder = EnergyContext.builder(now, resolved).limits(request.limits())
                .batteryDischarge(request.batteryDischarge());
        states.forEach(builder::participant);
        readReserve(builder, states, site);
        boolean noGridProvider = fileTotals(builder, site);
        filePhaseLoads(builder, site);

        if (report) {
            Map<String, String> joined = new TreeMap<>();
            site.gaps.forEach((id, found) -> joined.put(id, String.join("; ", found)));
            lastGaps = Map.copyOf(joined);
            reportStaleChange(site.staleReadings, now);
            reportLeftOutChange(site.leftOut, now);
        }
        boolean stale = !site.staleReadings.isEmpty() || noGridProvider || (!site.gridKnown && !site.grids.isEmpty());
        return builder.measurementsStale(stale).staleReadings(site.staleReadings).build();
    }

    /**
     * Resolves the level from the surplus of the site. It would fall because of the very load it started, so the
     * surplus without the loads behind a gate holds the level that was reached. It never raises the level further: the
     * grid reading may still be that of before the start, and the draw of the load would count twice.
     */
    private EnergyLevel resolveLevel(LevelResolver level, SiteReadings site, boolean report) {
        EnergyLevel plain = level.resolve(site.now, site.surplus());
        EnergyLevel reached = plain;
        if (site.gatedWatts > 0) {
            // unknown in the first cycle, but a load that runs needed no more than its gate asks for
            EnergyLevel before = Objects.requireNonNullElse(reachedLevel, site.gatedFrom);
            reached = before.atLeast(plain) ? before : plain;
        }
        if (report) {
            reachedLevel = reached;
        }
        OptionalDouble withoutGated = site.surplusWithoutGated();
        if (withoutGated.isEmpty()) {
            return plain;
        }
        EnergyLevel held = level.resolve(site.now, withoutGated);
        if (held.atLeast(reached)) {
            return reached;
        }
        return held.atLeast(plain) ? held : plain;
    }

    /** What one snapshot has read so far, and what it found wrong with the readings. */
    private static final class SiteReadings {
        final Instant now;
        final SnapshotRequest request;
        final Map<String, List<String>> gaps = new TreeMap<>();
        final List<StaleReading> staleReadings = new ArrayList<>();
        final List<StaleReading> leftOut = new ArrayList<>();
        final List<EnergyProvider> grids = new ArrayList<>();
        final Map<Integer, Double> steeredPhaseWatts = new HashMap<>();
        double pvWatts;
        double otherProductionWatts;
        double batteryWatts;
        double gridWatts;
        double steeredWatts;
        double gatedWatts;
        /** The highest level a load in {@link #gatedWatts} waits for. */
        EnergyLevel gatedFrom = EnergyLevel.BLOCKED;
        boolean pvKnown;
        boolean pvLeftOut;
        boolean batteryKnown;
        boolean batteryLeftOut;
        boolean gridKnown;

        SiteReadings(Instant now, SnapshotRequest request) {
            this.now = now;
            this.request = request;
        }

        void provider(EnergyProvider provider, OptionalDouble reading) {
            if (provider.role() == ProviderRole.GRID) {
                grids.add(provider);
            }
            if (reading.isEmpty()) {
                return;
            }
            switch (provider.role()) {
                case GRID -> {
                    gridWatts += reading.getAsDouble();
                    gridKnown = true;
                }
                case PV -> {
                    pvWatts += reading.getAsDouble();
                    pvKnown = true;
                }
                case BATTERY -> {
                    batteryWatts += reading.getAsDouble();
                    batteryKnown = true;
                }
                case WIND, GENERATOR, PRODUCER -> otherProductionWatts += reading.getAsDouble();
            }
        }

        void steered(double draw, Set<Integer> phases) {
            steeredWatts += draw;
            for (Integer phase : phases) {
                steeredPhaseWatts.merge(phase, draw / phases.size(), Double::sum);
            }
        }

        /** Takes the draw of a load the engine runs behind a level gate, see {@link #surplusWithoutGated()}. */
        void gated(ParticipantState state) {
            Optional<LevelGate> gate = state.consumer().flatMap(EnergyConsumer::levelGate)
                    .filter(declared -> declared.minimumLevel() != EnergyLevel.BLOCKED);
            if (gate.isPresent() && state.hasMeasurement() && state.isReportedOn()
                    && !EngineProhibitions.isHandsOff(state)) {
                gatedWatts += Math.max(0, state.measuredWatts());
                EnergyLevel from = gate.get().minimumLevel();
                gatedFrom = from.atLeast(gatedFrom) ? from : gatedFrom;
            }
        }

        /**
         * The same site-wide figure {@link EnergyContext#surplusWatts()} reports. It is worked out here as well
         * because the level is resolved while the snapshot is still being put together.
         */
        OptionalDouble surplus() {
            double battery = batteryKnown ? batteryWatts : 0;
            double counted = battery > 0 || request.batteryDischarge() == BatteryDischarge.SUBTRACT ? battery : 0;
            return gridKnown ? OptionalDouble.of(Math.max(0, gridWatts + counted)) : OptionalDouble.empty();
        }

        /**
         * What the surplus would be without the loads that run behind a level gate, empty when none does or when it
         * cannot be told. What a battery delivers to such a load is no surplus, and only a measured draw counts,
         * since a declared one could keep the level up on its own.
         */
        OptionalDouble surplusWithoutGated() {
            if (!gridKnown || batteryLeftOut || gatedWatts <= 0) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(Math.max(0, gridWatts + (batteryKnown ? batteryWatts : 0) + gatedWatts));
        }

        /** The load nobody steers, zero while the grid reading is unknown. */
        double uncontrolledWatts() {
            return gridKnown
                    ? Math.max(0,
                            SignConvention.siteLoadWatts(pvWatts + otherProductionWatts, batteryWatts, gridWatts)
                                    - steeredWatts)
                    : 0;
        }
    }

    private ParticipantState readProvider(EnergyProvider provider, Set<Integer> phases, boolean pending,
            SiteReadings site) {
        OptionalDouble reading = normalize(readWatts(provider.id(), provider.itemName(), site.gaps), provider.invert());
        boolean grid = provider.role() == ProviderRole.GRID;
        StaleReading stale = staleOf(provider.id(), provider.itemName(), roleOf(provider.role()), null, reading,
                site.now, maxAgeOf(provider, site.request, grid));
        // a discharge counted against the surplus cannot be left out without the surplus growing by it
        boolean required = grid || provider.role() == ProviderRole.BATTERY
                && site.request.batteryDischarge() != BatteryDischarge.IGNORE;
        if (required) {
            addStale(site.staleReadings, stale);
        } else if (stale != null) {
            site.pvLeftOut |= provider.role() == ProviderRole.PV;
            site.batteryLeftOut |= provider.role() == ProviderRole.BATTERY;
            addStale(site.leftOut, stale);
            gap(site.gaps, provider.id(), leftOutGap(stale));
            reading = OptionalDouble.empty();
        }
        site.provider(provider, reading);
        return providerState(provider, reading, phases, pending);
    }

    private ParticipantState readConsumer(EnergyConsumer consumer, Set<Integer> phases, boolean pending,
            SiteReadings site) {
        String measureItem = consumer.measureItemName();
        OptionalDouble measured = OptionalDouble.empty();
        if (measureItem != null) {
            measured = readWatts(consumer.id(), measureItem, site.gaps);
            if (isUnreadable(measureItem, measured)
                    || isStale(measureItem, site.now, maxAgeOf(consumer, site.request, false))) {
                gap(site.gaps, consumer.id(), "its measurement " + measureItem + " has no current reading, "
                        + "so its draw is counted in the uncontrolled load instead");
                measured = OptionalDouble.empty();
            }
        }
        if (measured.isPresent()) {
            site.steered(Math.max(0, measured.getAsDouble()), phases);
        }
        ParticipantState state = consumerState(consumer, measured, phases, pending, site.now, site.gaps);
        site.gated(state);
        return state;
    }

    private void readReserve(EnergyContext.Builder builder, List<ParticipantState> states, SiteReadings site) {
        String reserveItem = site.request.batteryReserveItem();
        if (reserveItem == null) {
            return;
        }
        OptionalDouble reserve = readPercent(reserveItem);
        if (reserve.isPresent()) {
            builder.batteryReservePercent(reserve.getAsDouble());
            return;
        }
        for (ParticipantState state : states) {
            if (state.provider().filter(provider -> provider.role() == ProviderRole.BATTERY).isPresent()) {
                gap(site.gaps, state.id(), "its reserve Item " + reserveItem
                        + " has no usable reading, so the configured reserve applies instead");
            }
        }
    }

    /** Files the site totals; tells whether limits are configured without a grid provider to check them against. */
    private boolean fileTotals(EnergyContext.Builder builder, SiteReadings site) {
        boolean noGridProvider = false;
        if (site.gridKnown) {
            builder.gridWatts(site.gridWatts);
        } else if (!site.grids.isEmpty()) {
            logger.debug("No usable grid reading in this cycle; the engine degrades to a safe state");
        } else if (!site.request.limits().isUnlimited()) {
            noGridProvider = true;
            gap(site.gaps, DeclarationGaps.SITE, "electrical limits are configured but no grid provider is declared, "
                    + "so the site load is unknown and every load increase is refused");
        }
        // part of the PV would pass for all of it
        if (site.pvKnown && !site.pvLeftOut) {
            builder.pvWatts(site.pvWatts);
        }
        if (site.batteryKnown) {
            builder.batteryWatts(site.batteryWatts);
        }
        if (site.gridKnown) {
            builder.uncontrolledWatts(site.uncontrolledWatts());
        }
        return noGridProvider;
    }

    private void filePhaseLoads(EnergyContext.Builder builder, SiteReadings site) {
        double uncontrolled = site.uncontrolledWatts();
        for (Integer phase : site.request.limits().phaseBudgets().keySet()) {
            PhaseReading reading = phaseImport(site.grids, phase, site.now, site.request, site.gaps,
                    site.staleReadings);
            double phaseLoad = reading.watts().isPresent()
                    ? Math.max(0, reading.watts().getAsDouble() - site.steeredPhaseWatts.getOrDefault(phase, 0.0))
                    : uncontrolled;
            builder.uncontrolledPhaseWatts(phase, phaseLoad);
            if (reading.watts().isPresent()) {
                builder.measuredPhase(phase);
            }
        }
    }

    /**
     * Reads the grid import on one phase, positive while importing. Without a reading for the phase
     * the import is unknown and the caller assumes the worst.
     */
    private PhaseReading phaseImport(List<EnergyProvider> grids, int phase, Instant now, SnapshotRequest request,
            Map<String, List<String>> gaps, List<StaleReading> staleReadings) {
        double imported = 0;
        boolean read = false;
        boolean stale = false;
        for (EnergyProvider grid : grids) {
            String item = grid.phaseItemName(phase).orElse(null);
            if (item == null) {
                continue;
            }
            OptionalDouble reading = normalize(readWatts(grid.id(), item, gaps), grid.invert());
            StaleReading found = staleOf(grid.id(), item, StaleReading.Role.GRID_PHASE, phase, reading, now,
                    maxAgeOf(grid, request, true));
            if (found != null) {
                addStale(staleReadings, found);
                stale = true;
                continue;
            }
            imported -= reading.getAsDouble();
            read = true;
        }
        String currentItem = request.phaseCurrentItems().get(phase);
        if (currentItem != null) {
            OptionalDouble amperes = readAmperes(currentItem);
            Duration age = request.phaseCurrentStaleAfter();
            StaleReading found = staleOf(grids.isEmpty() ? DeclarationGaps.SITE : grids.getFirst().id(), currentItem,
                    StaleReading.Role.PHASE_CURRENT, phase, amperes, now,
                    age != null ? (age.isZero() ? null : age) : maxAgeOf(request, true));
            if (found != null) {
                addStale(staleReadings, found);
                stale = true;
            } else {
                double voltage = request.nominalVoltage();
                double drawn = amperes.getAsDouble() * voltage;
                if (!read) {
                    imported = drawn;
                } else if (!isExport(drawn, -imported, voltage)) {
                    // the larger of the two readings: whichever sees more load is the one a limit is judged on
                    imported = Math.max(imported, drawn);
                }
                read = true;
            }
        }
        if (!read && !stale) {
            gap(gaps, grids.isEmpty() ? DeclarationGaps.SITE : grids.getFirst().id(),
                    "a budget is set for phase " + phase
                            + " but no grid reading of that phase is declared, so the whole uncontrolled load is "
                            + "assumed on it");
        }
        return new PhaseReading(read ? OptionalDouble.of(Math.max(0, imported)) : OptionalDouble.empty(), stale);
    }

    /**
     * Tells whether a current is the export the signed reading of the same phase shows. A current has no sign, so it
     * would count that export as load. One that is larger than the export explains is load the signed reading, which
     * may be minutes older, does not show yet.
     */
    private static boolean isExport(double drawnWatts, double exportedWatts, double voltage) {
        return exportedWatts > 0 && drawnWatts <= exportedWatts / LOWEST_POWER_FACTOR + EXPORT_OFFSET_AMPERES * voltage;
    }

    /**
     * Reads a current drawn from the grid. A plain number is read as amperes, and a negative one, an export, counts as
     * no draw.
     */
    private OptionalDouble readAmperes(String itemName) {
        State state = reader.readState(itemName);
        if (state == null) {
            return OptionalDouble.empty();
        }
        OptionalDouble amperes;
        if (state instanceof QuantityType<?> quantity) {
            amperes = EngineUnits.amperes(quantity);
        } else if (state instanceof DecimalType decimal) {
            amperes = OptionalDouble.of(decimal.doubleValue());
        } else {
            amperes = EngineUnits.parse(state.toFullString(), Units.AMPERE);
        }
        return amperes.isPresent() ? OptionalDouble.of(Math.max(0, amperes.getAsDouble())) : amperes;
    }

    private static void gap(Map<String, List<String>> gaps, String id, String text) {
        List<String> found = gaps.get(id);
        if (found == null) {
            found = new ArrayList<>();
            gaps.put(id, found);
        }
        if (!found.contains(text)) {
            found.add(text);
        }
    }

    /**
     * The grid import on one phase, empty when no reading of it is declared or usable.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record PhaseReading(OptionalDouble watts, boolean stale) {
    }

    /**
     * Computes the site energy level from the moment one cycle was taken at and the surplus it
     * measured. The engine computes the level of a cycle; it never reads one back.
     *
     * @author Stamate Viorel - Initial contribution
     */
    @FunctionalInterface
    public interface LevelResolver {

        /** Returns the level in force for this cycle. */
        EnergyLevel resolve(Instant moment, OptionalDouble surplusWatts);
    }

    private ParticipantState providerState(EnergyProvider provider, OptionalDouble reading, Set<Integer> phases,
            boolean pending) {
        ParticipantState state = ParticipantState.of(provider).withPhases(phases).withCommandPending(pending);
        if (reading.isPresent()) {
            state = state.withMeasuredWatts(reading.getAsDouble());
        }
        String controlItem = provider.controlItemName();
        String reported = controlItem == null ? null : readText(controlItem);
        if (reported != null) {
            state = state.withReportedState(reported);
        }
        String socItem = provider.socItemName();
        if (socItem != null) {
            OptionalDouble charge = readPercent(socItem);
            if (charge.isPresent()) {
                state = state.withStateOfCharge(charge.getAsDouble());
            }
        }
        return state;
    }

    /** Reads a state of charge in percent, empty when the Item has no usable reading between 0 and 100. */
    /**
     * Lowers the total budget to what the limit Item carries. An Item without a value sets no limit; a value that is
     * not a power, or is negative, is reported and sets none either.
     */
    private SnapshotRequest withOutsideLimit(SnapshotRequest request, Map<String, List<String>> gaps) {
        String item = request.limitItem();
        if (item == null) {
            return request;
        }
        State state = reader.readState(item);
        if (state == null || state instanceof UnDefType) {
            return request;
        }
        OptionalDouble watts = state instanceof QuantityType<?> quantity ? EngineUnits.watts(quantity)
                : state instanceof DecimalType decimal ? OptionalDouble.of(decimal.doubleValue())
                        : OptionalDouble.empty();
        if (watts.isEmpty() || watts.getAsDouble() < 0) {
            gap(gaps, DeclarationGaps.SITE, "the limit Item " + item + " holds " + state
                    + ", which is not a power of zero or more, so no outside limit applies");
            return request;
        }
        ElectricalLimits limits = request.limits().cappedAt(watts.getAsDouble());
        if (!limits.equals(request.limits())) {
            gap(gaps, DeclarationGaps.SITE, "a limit of " + Math.round(watts.getAsDouble()) + " W set from outside by "
                    + item + " is in force");
        }
        return request.withLimits(limits);
    }

    private OptionalDouble readPercent(String itemName) {
        State state = reader.readState(itemName);
        double value;
        if (state instanceof QuantityType<?> quantity) {
            QuantityType<?> percent = quantity.toUnit(Units.PERCENT);
            value = percent == null ? quantity.doubleValue() : percent.doubleValue();
        } else if (state instanceof DecimalType decimal) {
            value = decimal.doubleValue();
        } else {
            return OptionalDouble.empty();
        }
        return Double.isFinite(value) && value >= 0 && value <= 100 ? OptionalDouble.of(value) : OptionalDouble.empty();
    }

    /** Builds the state of one consumer, including the clock its protections are measured from. */
    private ParticipantState consumerState(EnergyConsumer consumer, OptionalDouble measured, Set<Integer> phases,
            boolean pending, Instant now, Map<String, List<String>> gaps) {
        ParticipantState state = ParticipantState.of(consumer).withPhases(phases).withCommandPending(pending)
                .withReady(isReady(consumer)).withChargeMode(chargeModeOf(consumer, gaps));
        if (measured.isPresent()) {
            state = state.withMeasuredWatts(measured.getAsDouble());
        }
        String reported = readText(consumer.itemName());
        if (reported != null) {
            state = state.withReportedState(reported);
        }
        String readyItem = consumer.readyItemName();
        Instant readyChange = readyItem == null ? null : reader.lastChange(readyItem);
        if (readyChange != null) {
            state = state.withReadyChangedAt(readyChange);
        }
        Instant lastChange = reader.lastChange(consumer.itemName());
        if (lastChange != null) {
            firstObserved.remove(consumer.id());
            return state.withLastChangedAt(lastChange);
        }
        Instant first = firstObserved.putIfAbsent(consumer.id(), now);
        return state.withFirstObservedAt(first == null ? now : first)
                .withProtectionHistory(conditionOf(consumer.itemName()));
    }

    /**
     * Returns how an Item's missing state history is to be understood. It is asked once per cycle
     * and frozen into the snapshot, so the protection algorithm, the electrical floor and the report
     * read the same answer.
     */
    private ProtectionHistory conditionOf(String itemName) {
        return switch (reader.retentionOf(itemName)) {
            case KEPT -> ProtectionHistory.NO_CHANGE_YET;
            case NOT_KEPT -> ProtectionHistory.NOT_KEPT;
            case UNKNOWN -> ProtectionHistory.UNDETERMINED;
        };
    }

    /**
     * Reads the mode in force: what the consumer's mode Item holds, else the declared mode. An Item holding no known
     * mode never leaves a consumer without one, and is reported.
     */
    private ChargeMode chargeModeOf(EnergyConsumer consumer, Map<String, List<String>> gaps) {
        String modeItem = consumer.modeItemName();
        if (modeItem == null) {
            return consumer.chargeMode();
        }
        State state = reader.readState(modeItem);
        String text = state == null ? null : state.toFullString();
        Optional<ChargeMode> mode = text == null ? Optional.empty() : ChargeMode.parse(text);
        if (mode.isPresent()) {
            return mode.get();
        }
        gap(gaps, consumer.id(),
                "its mode Item " + modeItem + " holds " + (text == null ? "no state" : "'" + text + "'")
                        + ", not one of "
                        + Arrays.stream(ChargeMode.values()).map(ChargeMode::key).collect(Collectors.joining(", "))
                        + ", so the declared mode " + consumer.chargeMode().key() + " applies");
        return consumer.chargeMode();
    }

    /** Evaluates the readiness interlock. */
    private boolean isReady(EnergyConsumer consumer) {
        String readyItem = consumer.readyItemName();
        if (readyItem == null) {
            return true;
        }
        State state = reader.readState(readyItem);
        if (state == null) {
            logger.debug("Readiness Item '{}' of consumer '{}' has no usable state; treating it as not ready",
                    readyItem, consumer.id());
            return false;
        }
        return OnOffType.ON.equals(state);
    }

    /**
     * Reads a power. A plain number is read as watts, and reported, since a reading in kilowatts
     * would then be taken a thousand times too small.
     */
    private OptionalDouble readWatts(String participantId, String itemName, Map<String, List<String>> gaps) {
        State state = reader.readState(itemName);
        if (state == null) {
            return OptionalDouble.empty();
        }
        String type = reader.itemType(itemName);
        if (state instanceof DecimalType || "Number".equals(type)) {
            gap(gaps, participantId, itemName + " is a plain Number, so its value is read as watts; make it a "
                    + "Number:Power Item so that a reading in kW is not taken for W");
        }
        if (state instanceof QuantityType<?> quantity) {
            return EngineUnits.watts(quantity);
        }
        if (state instanceof DecimalType decimal) {
            return OptionalDouble.of(decimal.doubleValue());
        }
        return EngineUnits.parse(state.toFullString(), Units.WATT);
    }

    private @Nullable String readText(String itemName) {
        State state = reader.readState(itemName);
        return state == null ? null : state.toFullString();
    }

    /** Normalizes a raw device reading onto the site's one sign convention. */
    private static OptionalDouble normalize(OptionalDouble raw, boolean invert) {
        return raw.isEmpty() ? raw : OptionalDouble.of(SignConvention.normalize(raw.getAsDouble(), invert));
    }

    /** Tells whether a declared reading could not be read at all, whether or not an age applies to it. */
    private boolean isUnreadable(String itemName, OptionalDouble reading) {
        if (reading.isPresent()) {
            return false;
        }
        logger.debug("Declared reading '{}' has no usable state", itemName);
        return true;
    }

    /** Returns the phases this participant draws on, as its own declaration states them. */
    private static Set<Integer> phasesOf(EnergyParticipant participant) {
        return switch (participant) {
            case EnergyConsumer consumer -> consumer.phases();
            case EnergyProvider provider -> provider.phaseItemNames().keySet();
        };
    }

    /**
     * Returns the age at which this participant's reading counts as stale: its own declared maximum
     * where it states one, the engine-wide setting where one is set, and for a safety input the
     * safe default otherwise. A setting of zero turns the check off.
     */
    private static @Nullable Duration maxAgeOf(EnergyParticipant participant, SnapshotRequest request,
            boolean safetyInput) {
        Duration declared = participant.maxReadingAge();
        if (declared != null) {
            return declared;
        }
        return maxAgeOf(request, safetyInput);
    }

    /** Returns the age at which a reading that declares none of its own counts as stale. */
    private static @Nullable Duration maxAgeOf(SnapshotRequest request, boolean safetyInput) {
        Duration configured = request.staleAfter();
        if (configured != null) {
            return configured.isZero() ? null : configured;
        }
        return safetyInput ? EnergyEngineConfiguration.DEFAULT_SAFETY_STALE_AFTER : null;
    }

    private static StaleReading.Role roleOf(ProviderRole role) {
        return switch (role) {
            case GRID -> StaleReading.Role.GRID;
            case PV -> StaleReading.Role.PV;
            case BATTERY -> StaleReading.Role.BATTERY;
            case WIND, GENERATOR, PRODUCER -> StaleReading.Role.PRODUCTION;
        };
    }

    private static void addStale(List<StaleReading> found, @Nullable StaleReading reading) {
        if (reading != null && found.stream()
                .noneMatch(known -> known.itemName().equals(reading.itemName()) && known.role() == reading.role())) {
            found.add(reading);
        }
    }

    /** Returns what is wrong with a reading that is unreadable or too old, or {@code null} when it is fine. */
    private @Nullable StaleReading staleOf(String participantId, String itemName, StaleReading.Role role,
            @Nullable Integer phase, OptionalDouble reading, Instant now, @Nullable Duration allowed) {
        boolean noValue = isUnreadable(itemName, reading);
        if (!noValue && !isStale(itemName, now, allowed)) {
            return null;
        }
        return new StaleReading(itemName, participantId, role, phase, reader.lastUpdate(itemName), allowed, noValue);
    }

    /** Says once, at INFO, which readings hold the site back, and again when they are all current. */
    private void reportStaleChange(List<StaleReading> found, Instant now) {
        Set<String> items = found.stream().map(StaleReading::itemName).collect(Collectors.toCollection(TreeSet::new));
        Set<String> before = staleItems;
        if (items.equals(before)) {
            return;
        }
        staleItems = items;
        if (items.isEmpty()) {
            logger.info("All readings the energy manager depends on are current again");
            return;
        }
        logger.info("The energy manager has readings that are too old or missing and leaves things as they are: {}",
                found.stream().map(reading -> describe(reading, now)).collect(Collectors.joining("; ")));
    }

    /** Says once, at INFO, which readings are left out, and again when they are all current. */
    private void reportLeftOutChange(List<StaleReading> found, Instant now) {
        Set<String> items = found.stream().map(StaleReading::itemName).collect(Collectors.toCollection(TreeSet::new));
        Set<String> before = leftOutItems;
        if (items.equals(before)) {
            return;
        }
        leftOutItems = items;
        if (items.isEmpty()) {
            logger.info("The readings the energy manager left out are current again");
            return;
        }
        logger.info(
                "The energy manager leaves out readings that are too old or missing and goes on with the grid "
                        + "reading: {}",
                found.stream().map(reading -> describe(reading, now)).collect(Collectors.joining("; ")));
    }

    /**
     * The gap filed for a reading that is left out. It names the last update rather than the age, so it holds still.
     */
    private static String leftOutGap(StaleReading reading) {
        Instant last = reading.lastUpdate();
        Duration allowed = reading.allowedAge();
        String found;
        if (reading.noValue()) {
            found = "has no usable value";
        } else if (last == null || allowed == null) {
            found = "has no current value";
        } else {
            found = "was last updated at " + last + ", longer ago than the " + Durations.describe(allowed) + " allowed";
        }
        return "its reading " + reading.itemName() + " " + found
                + ", so it is left out: it counts as zero in the site load and the surplus rests on the grid reading";
    }

    private static String describe(StaleReading reading, Instant now) {
        Instant last = reading.lastUpdate();
        Duration allowed = reading.allowedAge();
        String since = last == null ? "never updated"
                : "not updated for " + Durations.describe(Duration.between(last, now).abs());
        return reading.itemName() + " (" + reading.participantId() + ", "
                + reading.role().name().toLowerCase(Locale.ROOT) + "): "
                + (reading.noValue() ? "no usable value, " : "") + since
                + (allowed == null ? "" : ", allowed " + Durations.describe(allowed));
    }

    private boolean isStale(String itemName, Instant now, @Nullable Duration staleAfter) {
        if (staleAfter == null) {
            return false;
        }
        Instant lastUpdate = reader.lastUpdate(itemName);
        if (lastUpdate == null) {
            return false;
        }
        boolean stale = lastUpdate.plus(staleAfter).isBefore(now);
        if (stale) {
            logger.debug("Item '{}' has not been updated since {}, which is older than the configured {}", itemName,
                    lastUpdate, Durations.describe(staleAfter));
        }
        return stale;
    }

    /**
     * The parameters of a snapshot that do not come from Items. A {@code staleAfter} of zero turns
     * the age check off; {@code null} checks the grid readings alone, at the safe default. A phase with a current Item
     * is judged on the larger of that reading and the grid provider's own reading of the phase, and the Item goes stale
     * after {@code phaseCurrentStaleAfter}, else after the same age as the grid readings.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public record SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants,
            @Nullable Duration staleAfter, BatteryDischarge batteryDischarge, Map<Integer, String> phaseCurrentItems,
            @Nullable Duration phaseCurrentStaleAfter, double nominalVoltage, @Nullable String batteryReserveItem,
            @Nullable String limitItem) {

        /** Creates a request without an Item that carries a limit imposed from outside. */
        public SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants, @Nullable Duration staleAfter,
                BatteryDischarge batteryDischarge, Map<Integer, String> phaseCurrentItems,
                @Nullable Duration phaseCurrentStaleAfter, double nominalVoltage, @Nullable String batteryReserveItem) {
            this(limits, pendingParticipants, staleAfter, batteryDischarge, phaseCurrentItems, phaseCurrentStaleAfter,
                    nominalVoltage, batteryReserveItem, null);
        }

        /** Returns a copy with other limits. */
        SnapshotRequest withLimits(ElectricalLimits other) {
            return new SnapshotRequest(other, pendingParticipants, staleAfter, batteryDischarge, phaseCurrentItems,
                    phaseCurrentStaleAfter, nominalVoltage, batteryReserveItem, limitItem);
        }

        /** Creates a request that leaves a battery discharge out of the surplus. */
        public SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants,
                @Nullable Duration staleAfter) {
            this(limits, pendingParticipants, staleAfter, BatteryDischarge.IGNORE);
        }

        /** Creates a request without per-phase current Items and without a battery reserve Item. */
        public SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants, @Nullable Duration staleAfter,
                BatteryDischarge batteryDischarge) {
            this(limits, pendingParticipants, staleAfter, batteryDischarge, null);
        }

        /** Creates a request without per-phase current Items. */
        public SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants, @Nullable Duration staleAfter,
                BatteryDischarge batteryDischarge, @Nullable String batteryReserveItem) {
            this(limits, pendingParticipants, staleAfter, batteryDischarge, Map.of(), null,
                    EnergyEngineConfiguration.DEFAULT_NOMINAL_VOLTAGE, batteryReserveItem);
        }

        /** Creates a request without a battery reserve Item. */
        public SnapshotRequest(ElectricalLimits limits, Set<String> pendingParticipants, @Nullable Duration staleAfter,
                BatteryDischarge batteryDischarge, Map<Integer, String> phaseCurrentItems,
                @Nullable Duration phaseCurrentStaleAfter, double nominalVoltage) {
            this(limits, pendingParticipants, staleAfter, batteryDischarge, phaseCurrentItems, phaseCurrentStaleAfter,
                    nominalVoltage, null);
        }
    }
}
