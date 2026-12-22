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
import java.util.Map;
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
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SignConvention;
import org.openhab.core.energy.engine.BatteryDischarge;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.ProtectionHistory;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.energy.engine.internal.common.Durations;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.OnOffType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.types.State;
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
 * so does a site with limits and no grid provider. A consumer meter that is missing or stale only
 * loses that consumer its measurement: its draw then stays in the uncontrolled load, which still
 * comes from the grid reading, so no limit is judged on it.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyContextFactory {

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
     * site-wide condition is filed under {@link ElectricalLimitFloor#ID}.
     */
    public Map<String, String> readingGaps() {
        return lastGaps;
    }

    /**
     * Reads everything one cycle needs and freezes it, resolving the site level from the very
     * readings it took.
     */
    public EnergyContext createSnapshot(Collection<EnergyParticipant> participants, LevelResolver level,
            SnapshotRequest request) {
        Instant now = clock.instant();
        List<ParticipantState> states = new ArrayList<>();
        Map<String, List<String>> gaps = new TreeMap<>();
        Set<Integer> budgeted = request.limits().phaseBudgets().keySet();

        double pvWatts = 0;
        double batteryWatts = 0;
        double gridWatts = 0;
        boolean gridKnown = false;
        boolean pvKnown = false;
        boolean batteryKnown = false;
        boolean noGridProvider = false;
        List<StaleReading> staleReadings = new ArrayList<>();
        double steeredWatts = 0;
        Map<Integer, Double> steeredPhaseWatts = new HashMap<>();
        List<EnergyProvider> grids = new ArrayList<>();

        for (EnergyParticipant participant : participants) {
            Set<Integer> phases = phasesOf(participant);
            boolean pending = request.pendingParticipants().contains(participant.id());
            switch (participant) {
                case EnergyProvider provider -> {
                    OptionalDouble reading = normalise(readWatts(provider.id(), provider.itemName(), gaps),
                            provider.invert());
                    addStale(staleReadings, staleOf(provider.id(), provider.itemName(), roleOf(provider.role()), null,
                            reading, now, maxAgeOf(provider, request, provider.role() == ProviderRole.GRID)));
                    if (provider.role() == ProviderRole.GRID) {
                        grids.add(provider);
                    }
                    if (reading.isPresent()) {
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
                        }
                    }
                    states.add(providerState(provider, reading, phases, pending));
                }
                case EnergyConsumer consumer -> {
                    String measureItem = consumer.measureItemName();
                    OptionalDouble measured = OptionalDouble.empty();
                    if (measureItem != null) {
                        measured = readWatts(consumer.id(), measureItem, gaps);
                        if (isUnreadable(measureItem, measured)
                                || isStale(measureItem, now, maxAgeOf(consumer, request, false))) {
                            gap(gaps, consumer.id(), "its measurement " + measureItem + " has no current reading, "
                                    + "so its draw is counted in the uncontrolled load instead");
                            measured = OptionalDouble.empty();
                        }
                    }
                    if (measured.isPresent()) {
                        double draw = Math.max(0, measured.getAsDouble());
                        steeredWatts += draw;
                        for (Integer phase : phases) {
                            steeredPhaseWatts.merge(phase, draw / phases.size(), Double::sum);
                        }
                    }
                    states.add(consumerState(consumer, measured, phases, pending, now, gaps));
                }
            }
        }

        firstObserved.keySet().retainAll(states.stream().map(ParticipantState::id).toList());

        // This is the same site-wide figure EnergyContext.surplusWatts() reports; it has to be
        // computed here as well because the level is resolved while the snapshot is still being
        // assembled.
        double battery = batteryKnown ? batteryWatts : 0;
        double counted = battery > 0 || request.batteryDischarge() == BatteryDischarge.SUBTRACT ? battery : 0;
        OptionalDouble surplus = gridKnown ? OptionalDouble.of(Math.max(0, gridWatts + counted))
                : OptionalDouble.empty();
        EnergyContext.Builder builder = EnergyContext.builder(now, level.resolve(now, surplus)).limits(request.limits())
                .batteryDischarge(request.batteryDischarge());
        states.forEach(builder::participant);
        String reserveItem = request.batteryReserveItem();
        if (reserveItem != null) {
            OptionalDouble reserve = readPercent(reserveItem);
            if (reserve.isPresent()) {
                builder.batteryReservePercent(reserve.getAsDouble());
            } else {
                for (ParticipantState state : states) {
                    if (state.provider().filter(provider -> provider.role() == ProviderRole.BATTERY).isPresent()) {
                        gap(gaps, state.id(), "its reserve Item " + reserveItem
                                + " has no usable reading, so the configured reserve applies instead");
                    }
                }
            }
        }

        if (gridKnown) {
            builder.gridWatts(gridWatts);
        } else if (!grids.isEmpty()) {
            logger.debug("No usable grid reading in this cycle; the engine degrades to a safe state");
        } else if (!request.limits().isUnlimited()) {
            noGridProvider = true;
            gap(gaps, ElectricalLimitFloor.ID, "electrical limits are configured but no grid provider is declared, "
                    + "so the site load is unknown and every load increase is refused");
        }
        if (pvKnown) {
            builder.pvWatts(pvWatts);
        }
        if (batteryKnown) {
            builder.batteryWatts(batteryWatts);
        }
        double uncontrolled = 0;
        if (gridKnown) {
            double siteLoad = SignConvention.siteLoadWatts(pvWatts, batteryWatts, gridWatts);
            uncontrolled = Math.max(0, siteLoad - steeredWatts);
            builder.uncontrolledWatts(uncontrolled);
        }
        for (Integer phase : budgeted) {
            PhaseReading reading = phaseImport(grids, phase, now, request, gaps, staleReadings);
            double phaseLoad = reading.watts().isPresent()
                    ? Math.max(0, reading.watts().getAsDouble() - steeredPhaseWatts.getOrDefault(phase, 0.0))
                    : uncontrolled;
            builder.uncontrolledPhaseWatts(phase, phaseLoad);
            if (reading.watts().isPresent()) {
                builder.measuredPhase(phase);
            }
        }
        Map<String, String> joined = new TreeMap<>();
        gaps.forEach((id, found) -> joined.put(id, String.join("; ", found)));
        lastGaps = Map.copyOf(joined);
        reportStaleChange(staleReadings, now);
        boolean stale = !staleReadings.isEmpty() || noGridProvider || (!gridKnown && !grids.isEmpty());
        return builder.measurementsStale(stale).staleReadings(staleReadings).build();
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
            OptionalDouble reading = normalise(readWatts(grid.id(), item, gaps), grid.invert());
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
            StaleReading found = staleOf(grids.isEmpty() ? ElectricalLimitFloor.ID : grids.getFirst().id(), currentItem,
                    StaleReading.Role.PHASE_CURRENT, phase, amperes, now,
                    age != null ? (age.isZero() ? null : age) : maxAgeOf(request, true));
            if (found != null) {
                addStale(staleReadings, found);
                stale = true;
            } else {
                // the larger of the two readings: whichever sees more load is the one a limit is judged on
                imported = read ? Math.max(imported, amperes.getAsDouble() * request.nominalVoltage())
                        : amperes.getAsDouble() * request.nominalVoltage();
                read = true;
            }
        }
        if (!read && !stale) {
            gap(gaps, grids.isEmpty() ? ElectricalLimitFloor.ID : grids.getFirst().id(),
                    "a budget is set for phase " + phase
                            + " but no grid reading of that phase is declared, so the whole uncontrolled load is "
                            + "assumed on it");
        }
        return new PhaseReading(read ? OptionalDouble.of(Math.max(0, imported)) : OptionalDouble.empty(), stale);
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

    /** Normalises a raw device reading onto the site's one sign convention. */
    private static OptionalDouble normalise(OptionalDouble raw, boolean invert) {
        return raw.isEmpty() ? raw : OptionalDouble.of(SignConvention.normalise(raw.getAsDouble(), invert));
    }

    /**
     * Tells whether a declared reading could not be read at all, which always trips the safe state
     * - whether or not the site declared a staleness age.
     */
    private boolean isUnreadable(String itemName, OptionalDouble reading) {
        if (reading.isPresent()) {
            return false;
        }
        logger.debug("Declared reading '{}' has no usable state; the engine degrades to a safe state", itemName);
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

    private static String describe(StaleReading reading, Instant now) {
        Instant last = reading.lastUpdate();
        Duration allowed = reading.allowedAge();
        String since = last == null ? "never updated"
                : "not updated for " + Durations.describe(Duration.between(last, now).abs());
        return reading.itemName() + " (" + reading.participantId() + ", " + reading.role().name().toLowerCase() + "): "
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
            @Nullable Duration phaseCurrentStaleAfter, double nominalVoltage, @Nullable String batteryReserveItem) {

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
