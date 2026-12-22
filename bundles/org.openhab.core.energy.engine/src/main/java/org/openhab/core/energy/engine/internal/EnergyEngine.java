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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import javax.measure.quantity.Power;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.ControllableProfile;
import org.openhab.core.energy.ElectricalLimits;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyAlgorithmRegistry;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.EnergyOverrides;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.StaleReading;
import org.openhab.core.energy.engine.spi.ParticipantSnapshotSource;
import org.openhab.core.energy.events.EnergyCycleDTO;
import org.openhab.core.energy.events.EnergyDecisionDTO;
import org.openhab.core.energy.events.SolarForecastDTO;
import org.openhab.core.energy.level.CurrentLevelFunction;
import org.openhab.core.events.EventPublisher;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.persistence.registry.PersistenceServiceConfigurationRegistry;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The one central engine: on every cycle it takes a single snapshot, evaluates every algorithm
 * against it, resolves the conflicts, enforces the electrical-limit floor, and only then lets
 * anything reach the actuation sink - past the master stop, the shadow gate and the acknowledgement
 * window.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = { EnergyAlgorithmRegistry.class,
        EnergyEngineStatus.class }, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
                + "=org.openhab.core.energy")
@ConfigurableService(category = "energy", label = "Energy Management", description_uri = EnergyEngine.CONFIG_URI)
public class EnergyEngine implements EnergyAlgorithmRegistry, EnergyEngineStatus {

    /** The configuration PID under which the engine reads its parameters. */
    public static final String CONFIGURATION_PID = "org.openhab.core.energy";

    /** The URI of the configuration description that renders the engine's parameters in the UI. */
    public static final String CONFIG_URI = "system:energy";

    /** The name of the shared scheduler pool the engine drives itself with. */
    public static final String THREAD_POOL_NAME = "energy";

    private final Logger logger = LoggerFactory.getLogger(EnergyEngine.class);

    private final ScheduledExecutorService scheduler;
    private static final String MISSING_SINK_PREFIX = "the command target '";
    private static final Duration SINK_GRACE = Duration.ofMinutes(1);

    private final Clock clock;
    private final ItemStateReader itemReader;
    private final EnergyContextFactory contextFactory;
    private final ReentrantLock cycleLock = new ReentrantLock();
    private final List<EnergyAlgorithm> contributedAlgorithms = new CopyOnWriteArrayList<>();
    private final Map<String, EnergyAlgorithm> registeredAlgorithms = new ConcurrentHashMap<>();
    private final ActuationSink loggingSink = new LoggingActuationSink();
    private final Map<String, ActuationSink> actuationSinks = new ConcurrentHashMap<>();
    private final Object configurationLock = new Object();
    private final RepeatedLineFilter decisionLines = new RepeatedLineFilter();
    private final CycleEventReporter events = new CycleEventReporter();
    private final DynamicReference<EventPublisher> eventPublisherRef = new DynamicReference<>();

    private final EvaluationPass evaluationPass = new EvaluationPass();
    private final AtomicLong rejectedDecisions = new AtomicLong();

    private volatile EnergyEngineConfiguration configuration = EnergyEngineConfiguration.defaults();
    private final ActuationGate gate = new ActuationGate(true, false, Set.of(), Set.of());
    /** Replaced only while {@link #cycleLock} is held, so a cycle runs on one pipeline from start to end. */
    private volatile CyclePipeline pipeline = new CyclePipeline(
            new ElectricalLimitFloor(new PowerEstimator(EnergyEngineConfiguration.DEFAULT_NOMINAL_VOLTAGE)),
            new EngineEnforcedParticipantGuard(), new SafeStatePass(),
            new EngineAcknowledgementTracker(EnergyEngineConfiguration.DEFAULT_ACK_WINDOW, false));
    private volatile Instant lastCycleAt = Instant.EPOCH;
    private volatile @Nullable Remembered remembered;
    private volatile boolean nonEnforcementReported;

    /** When a triggered cycle was last submitted. */
    private final AtomicReference<Instant> lastTriggerAt = new AtomicReference<>(Instant.EPOCH);

    private final AtomicReference<@Nullable String> actuationNoteReported = new AtomicReference<>();
    private volatile @Nullable Instant sinkMissingSince;
    private final AtomicBoolean deferredTriggerPending = new AtomicBoolean();
    private final AtomicBoolean batteriesNeutralised = new AtomicBoolean();

    private volatile SteeringSettings steering = SteeringSettings.defaults();
    private volatile BatterySettings batteries = BatterySettings.defaults();
    private volatile @Nullable Boolean shadowOverride;
    private volatile @Nullable Boolean stoppedOverride;
    private volatile boolean configuredShadow;
    private volatile boolean configuredStopped;

    private volatile @Nullable EnergyConfigStatus configStatus;
    private volatile @Nullable ParticipantSnapshotSource participantSnapshotSource;
    private volatile @Nullable CurrentLevelFunction currentLevelFunction;
    private volatile @Nullable SolarForecastCorrector solarForecastCorrector;
    private volatile @Nullable ScheduledFuture<?> cycleHandle;
    private final Set<Future<?>> queuedCycles = ConcurrentHashMap.newKeySet();
    private volatile boolean active = true;

    /** Creates the engine as OSGi activates it. */
    @Activate
    public EnergyEngine(@Reference ItemRegistry itemRegistry,
            @Reference PersistenceServiceConfigurationRegistry persistenceConfigurations,
            Map<String, Object> properties) {
        this(ThreadPoolManager.getScheduledPool(THREAD_POOL_NAME), Clock.systemUTC(),
                new RegistryItemStateReader(itemRegistry, persistenceConfigurations), properties);
    }

    /**
     * Creates the engine with everything injected, which is how a test drives it: a scheduler that
     * never fires, a fixed clock and a map-backed Item reader make a cycle a pure function call.
     */
    public EnergyEngine(ScheduledExecutorService scheduler, Clock clock, ItemStateReader reader,
            Map<String, Object> properties) {
        this.scheduler = scheduler;
        this.clock = clock;
        this.itemReader = reader;
        contextFactory = new EnergyContextFactory(reader, clock);
        steering = SteeringSettings.fromProperties(properties);
        batteries = BatterySettings.fromProperties(properties);
        applyConfiguration(read(properties));
    }

    /** Starts the cycle once the component is fully constructed. */
    @Activate
    protected void activate() {
        active = true;
        schedule();
        logger.info("Energy management started in {} mode, evaluating every {}",
                configuration.shadow() ? "shadow" : "live", Durations.describe(configuration.cycleInterval()));
    }

    /** Re-reads the configuration and reschedules. */
    @Modified
    public void modified(Map<String, Object> properties) {
        steering = SteeringSettings.fromProperties(properties);
        batteries = BatterySettings.fromProperties(properties);
        applyConfiguration(read(properties));
        schedule();
    }

    /**
     * Reads the configuration and reports whatever it had to reject, with this component's own
     * logger.
     */
    private EnergyEngineConfiguration read(Map<String, Object> properties) {
        return EnergyEngineConfiguration.fromProperties(properties, rejected -> logger.warn("{}", rejected));
    }

    /** Stops the cycle when OSGi deactivates the component. */
    @Deactivate
    public void deactivate() {
        active = false;
        neutraliseBatteries("deactivated");
        cancel();
        queuedCycles.forEach(queued -> queued.cancel(false));
        queuedCycles.clear();
        deferredTriggerPending.set(false);
        logger.debug("Energy engine deactivated");
    }

    /** Runs one cycle now, on the calling thread, under every guardrail. */
    public CycleOutcome runCycleNow() {
        cycleLock.lock();
        try {
            EnergyEngineConfiguration config = configuration;
            CyclePipeline active = pipeline;
            AcknowledgementTracker tracker = active.acknowledgements();
            ActuationGate activeGate = gate;

            if (activeGate.isStopped()) {
                return haltedCycle();
            }
            nonEnforcementReported = false;
            batteriesNeutralised.set(false);

            EnergyContext snapshot = contextFactory.createSnapshot(participants(), this::currentLevel,
                    new EnergyContextFactory.SnapshotRequest(config.limits(), tracker.pendingParticipants(),
                            config.staleAfter(), config.batteryDischarge(), config.phaseCurrentItems(),
                            config.phaseCurrentStaleAfter(), config.nominalVoltage(), batteries.reserveItem()));
            tracker.observe(snapshot);
            EnergyContext context = refreshPending(snapshot, tracker);
            lastCycleAt = context.timestamp();
            Map<String, String> gaps = declarationGaps(context);
            reportDeclarationGaps(gaps, declarationNotes(context));
            SolarForecastDTO solarForecast = observeSolar(context);

            List<DecisionOutcome> outcomes = new ArrayList<>();
            EvaluationPass.Result evaluated = evaluationPass.run(context, algorithms());
            outcomes.addAll(evaluated.discarded());
            EngineEnforcedParticipantGuard guard = active.participantGuard();
            // what is withheld, shadowed or suppressed is decided before anything is booked, so a
            // decision that will not be sent neither claims nor frees headroom
            List<Decision> sendable = new ArrayList<>();
            for (Decision winner : evaluated.winners()) {
                Optional<String> veto = guard.veto(winner, context);
                if (veto.isPresent()) {
                    logger.debug("Withholding {}: {}", winner.describe(), veto.get());
                    outcomes.add(DecisionOutcome.of(winner, DecisionStatus.WITHHELD, veto.get()));
                } else {
                    sendable.add(winner);
                }
            }
            ElectricalLimitFloor.Result floored = active.limitFloor().apply(context, sendable, (decision,
                    replaced) -> mayWrite(activeGate, decision, replaced) && !tracker.isSuppressed(decision, context));
            outcomes.addAll(floored.rejected());

            for (ElectricalLimitFloor.Admission admission : active.safeState().apply(context, floored.admitted())) {
                outcomes.add(dispatch(admission, context, activeGate, active));
            }
            CycleOutcome outcome = new CycleOutcome(context, outcomes, activeGate.isShadow(), activeGate.isStopped());
            count(outcome);
            decisionLines.retainOnly(context.participants().keySet());
            events.retainParticipants(context.participants().keySet());
            logCycle(outcome);
            events.report(outcome, gaps);
            remember(outcome, gaps, solarForecast);
            return outcome;
        } finally {
            cycleLock.unlock();
        }
    }

    /** Returns the cycle a stopped engine runs, which is no cycle at all. */
    private CycleOutcome haltedCycle() {
        if (!nonEnforcementReported) {
            nonEnforcementReported = true;
            logger.warn("The energy engine master stop is engaged: no evaluation runs, no contributed algorithm is "
                    + "invoked, and the device protections the engine would enforce are not enforced while it lasts");
        } else {
            logger.trace("Skipping an energy cycle: the master stop is engaged");
        }
        neutraliseBatteries("master stop");
        CycleOutcome halted = new CycleOutcome(EnergyContext.builder(clock.instant(), EnergyLevel.NORMAL).build(),
                List.of(), gate.isShadow(), true);
        events.report(halted, Map.of());
        SolarForecastCorrector corrector = solarForecastCorrector;
        remember(halted, Map.of(), corrector == null ? null : corrector.summary());
        return halted;
    }

    private void remember(CycleOutcome outcome, Map<String, String> gaps, @Nullable SolarForecastDTO solarForecast) {
        EnergyCycleDTO summary = CycleEventReporter.cycleOf(outcome, gaps);
        summary.solarForecast = solarForecast;
        remembered = new Remembered(outcome, summary, outcome.outcomes().stream()
                .map(decisionOutcome -> CycleEventReporter.decisionOf(decisionOutcome, outcome)).toList());
    }

    /** The last cycle with its summaries, replaced as one so they always belong together. */
    private record Remembered(CycleOutcome outcome, EnergyCycleDTO summary, List<EnergyDecisionDTO> decisions) {
    }

    @Override
    public @Nullable EnergyCycleDTO getLastCycle() {
        Remembered last = remembered;
        return last == null ? null : last.summary();
    }

    @Override
    public List<EnergyDecisionDTO> getLastDecisions() {
        Remembered last = remembered;
        return last == null ? List.of() : last.decisions();
    }

    @Override
    public List<AlgorithmInfo> getAlgorithms() {
        return algorithms().stream().map(algorithm -> new AlgorithmInfo(algorithm.getId(), algorithm.getPriority()))
                .toList();
    }

    /**
     * Counts the decisions a cycle rejected, so that an algorithm addressing a device nobody
     * declared is a number an operator can see rather than a debug line nobody reads.
     */
    private void count(CycleOutcome outcome) {
        long rejected = outcome.outcomes().stream().filter(each -> each.status() == DecisionStatus.REJECTED).count();
        if (rejected > 0) {
            rejectedDecisions.addAndGet(rejected);
        }
    }

    /** Returns what the last completed cycle decided. */
    public @Nullable CycleOutcome lastCycle() {
        Remembered last = remembered;
        return last == null ? null : last.outcome();
    }

    /**
     * Returns how many decisions this engine has rejected since it started - decisions naming a
     * participant no cycle knew about, and decisions an actuation sink refused.
     */
    public long rejectedDecisionCount() {
        return rejectedDecisions.get();
    }

    /** Asks for a cycle outside the fixed tick, as the REST evaluate endpoint does. */
    @Override
    public boolean triggerEvaluation() {
        EnergyEngineConfiguration config = configuration;
        if (gate.isStopped()) {
            logger.trace("Refusing an evaluation trigger: the master stop is engaged");
            return false;
        }
        Instant now = clock.instant();
        Instant submitted = lastTriggerAt.get();
        Instant reference = submitted.isAfter(lastCycleAt) ? submitted : lastCycleAt;
        Instant earliest = reference.plus(config.triggerDebounce());
        if (now.isBefore(earliest)) {
            if (deferredTriggerPending.compareAndSet(false, true)) {
                long delay = Math.max(1, Duration.between(now, earliest).toMillis());
                logger.trace("Queueing an evaluation trigger for the end of the debounce window");
                track(scheduler.schedule(() -> {
                    deferredTriggerPending.set(false);
                    runCycleSafely();
                }, delay, TimeUnit.MILLISECONDS));
            }
            return true;
        }
        if (!lastTriggerAt.compareAndSet(submitted, now)) {
            logger.trace("Debouncing an evaluation trigger: another one was submitted at the same moment");
            return true;
        }
        track(scheduler.submit(this::runCycleSafely));
        return true;
    }

    /** Tells whether decisions are currently only logged. */
    @Override
    public boolean isShadow() {
        return gate.isShadow();
    }

    /** Turns global shadow mode on or off. */
    public void setShadow(boolean shadow) {
        synchronized (configurationLock) {
            shadowOverride = shadow;
            if (gate.isShadow() == shadow) {
                return;
            }
            gate.setShadow(shadow);
            configuration = configuration.withShadow(shadow);
        }
        logger.info("Energy engine shadow mode {}", shadow ? "engaged" : "released");
        reportActuation();
    }

    /** Tells whether the master stop is engaged. */
    @Override
    public boolean isStopped() {
        return gate.isStopped();
    }

    /** Engages or releases the master stop. */
    public void setStopped(boolean stopped) {
        synchronized (configurationLock) {
            stoppedOverride = stopped;
            if (gate.isStopped() == stopped) {
                return;
            }
            gate.setStopped(stopped);
            configuration = configuration.withStopped(stopped);
            if (stopped) {
                pipeline.acknowledgements().reset();
            }
        }
        logger.info("Energy engine master stop {}", stopped ? "engaged" : "released");
        if (stopped) {
            neutraliseBatteries("master stop");
        } else {
            batteriesNeutralised.set(false);
        }
        reportActuation();
    }

    /**
     * Sends the batteries the engine steers back to neutral, once per stop. A stopped engine writes nothing else, but
     * a battery left on the setpoint of the last cycle keeps following a load that nobody is watching any more.
     */
    private void neutraliseBatteries(String why) {
        if (gate.isShadow() || !batteriesNeutralised.compareAndSet(false, true)) {
            return;
        }
        List<BatteryAlgorithm> steering = algorithms().stream()
                .map(algorithm -> algorithm instanceof NamedAlgorithm named ? named.delegate() : algorithm)
                .filter(BatteryAlgorithm.class::isInstance).map(BatteryAlgorithm.class::cast).toList();
        if (steering.isEmpty()) {
            return;
        }
        try {
            EnergyEngineConfiguration config = configuration;
            EnergyContext context = contextFactory.createSnapshot(participants(), EnergyLevel.NORMAL,
                    new EnergyContextFactory.SnapshotRequest(config.limits(), Set.of(), config.staleAfter()));
            for (BatteryAlgorithm battery : steering) {
                for (Decision decision : battery.neutralDecisions(context)) {
                    if (!gate.allowsWriteIgnoringStop(decision)) {
                        continue;
                    }
                    selectedSink(context.participant(decision.participantId()).map(ParticipantState::participant)
                            .orElse(null)).dispatch(decision, context);
                    logger.info("Energy engine {}: sent {} to neutral", why, decision.participantId());
                }
            }
        } catch (RuntimeException e) {
            logger.warn("Could not send the batteries back to neutral: {}", e.getMessage());
            logger.debug("Sending the batteries back to neutral failed", e);
        }
    }

    /**
     * Registers an algorithm that carries its own identity - the path an add-on's OSGi service and
     * a script class both take.
     */
    @Override
    public void registerAlgorithm(EnergyAlgorithm algorithm) {
        registerAlgorithm(algorithm.getId(), algorithm.getPriority(), algorithm);
    }

    /**
     * Registers an algorithm under an explicit identity - the path a script lambda takes, since a
     * lambda has no meaningful class name to derive an id from.
     */
    @Override
    public void registerAlgorithm(String id, int priority, EnergyAlgorithm algorithm) {
        registeredAlgorithms.put(id, new NamedAlgorithm(id, priority, algorithm));
        logger.debug("Registered energy algorithm '{}' with priority {}", id, priority);
    }

    @Override
    public boolean unregisterAlgorithm(String id) {
        boolean removed = registeredAlgorithms.remove(id) != null;
        if (removed) {
            logger.debug("Unregistered energy algorithm '{}'", id);
        }
        return removed;
    }

    @Override
    public List<OverrideInfo> getOverrides() {
        for (EnergyAlgorithm algorithm : contributedAlgorithms) {
            if (algorithm instanceof EnergyOverrides overrides) {
                return overrides.overrides();
            }
        }
        return List.of();
    }

    /** Returns the algorithms of the next cycle, in the order they will be evaluated in. */
    @Override
    public List<EnergyAlgorithm> algorithms() {
        List<EnergyAlgorithm> all = new ArrayList<>(contributedAlgorithms);
        all.addAll(registeredAlgorithms.values());
        return EvaluationPass.ordered(all);
    }

    /** Returns the configuration in force. */
    public EnergyEngineConfiguration getConfiguration() {
        return configuration;
    }

    /** Binds an algorithm contributed as an OSGi service by an add-on. */
    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addAlgorithm(EnergyAlgorithm algorithm) {
        contributedAlgorithms.add(algorithm);
        logger.debug("Energy algorithm '{}' contributed", algorithm.getId());
    }

    /** Unbinds a contributed algorithm. */
    protected void removeAlgorithm(EnergyAlgorithm algorithm) {
        contributedAlgorithms.remove(algorithm);
        logger.debug("Energy algorithm '{}' withdrawn", algorithm.getId());
    }

    /** Binds the configuration status surface the engine reports declaration gaps to. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setConfigStatus(EnergyConfigStatus status) {
        configStatus = status;
    }

    /** Unbinds it; the engine then reports its gaps to the log alone. */
    protected void unsetConfigStatus(EnergyConfigStatus status) {
        if (Objects.equals(configStatus, status)) {
            configStatus = null;
        }
    }

    /** Binds the event bus the engine reports its decisions on. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setEventPublisher(EventPublisher eventPublisher) {
        eventPublisherRef.set(eventPublisher);
        events.setPublisher(eventPublisher);
    }

    protected void unsetEventPublisher(EventPublisher eventPublisher) {
        if (eventPublisherRef.unset(eventPublisher)) {
            events.setPublisher(null);
        }
    }

    /** Binds the source of participants. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setParticipantSnapshotSource(ParticipantSnapshotSource source) {
        participantSnapshotSource = source;
    }

    /** Unbinds the source of participants; the engine then evaluates an empty site. */
    protected void unsetParticipantSnapshotSource(ParticipantSnapshotSource source) {
        if (Objects.equals(participantSnapshotSource, source)) {
            participantSnapshotSource = null;
        }
    }

    /** Binds the level plane - the function this engine calls to compute the level of a cycle. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setCurrentLevelFunction(CurrentLevelFunction function) {
        currentLevelFunction = function;
    }

    /**
     * Unbinds the level plane; the engine then computes {@link EnergyLevel#NORMAL} for every cycle.
     */
    protected void unsetCurrentLevelFunction(CurrentLevelFunction function) {
        if (Objects.equals(currentLevelFunction, function)) {
            currentLevelFunction = null;
        }
    }

    /** Binds the solar forecast correction, which the engine shows what the panels produce once per cycle. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setSolarForecastCorrector(SolarForecastCorrector corrector) {
        solarForecastCorrector = corrector;
    }

    /** Unbinds the solar forecast correction. */
    protected void unsetSolarForecastCorrector(SolarForecastCorrector corrector) {
        if (Objects.equals(solarForecastCorrector, corrector)) {
            solarForecastCorrector = null;
        }
    }

    /**
     * Shows the solar forecast correction the solar production of a cycle, before any algorithm plans with the
     * forecast. A PV reading that is stale counts as no reading.
     */
    private @Nullable SolarForecastDTO observeSolar(EnergyContext context) {
        SolarForecastCorrector corrector = solarForecastCorrector;
        if (corrector == null) {
            return null;
        }
        QuantityType<?> pv = context.pvPower();
        OptionalDouble watts = pv == null
                || context.staleReadings().stream().anyMatch(reading -> reading.role() == StaleReading.Role.PV)
                        ? OptionalDouble.empty()
                        : EngineUnits.watts(pv);
        try {
            return corrector.observe(context.timestamp(), watts.isPresent() ? watts.getAsDouble() : null);
        } catch (RuntimeException e) {
            // a forecast source is arbitrary code; it must not be able to stop the cycle
            logger.warn("Correcting the solar forecast failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /** Binds a contributed actuation sink. */
    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addActuationSink(ActuationSink sink) {
        actuationSinks.put(sink.getId(), sink);
        String selected = configuration.actuationSinkId();
        if (selected.isBlank() && !LoggingActuationSink.ID.equals(sink.getId())) {
            logger.debug(
                    "Actuation sink '{}' is available but not selected; set the 'actuationSink' parameter to use it",
                    sink.getId());
        }
        rebuildDerivedComponents();
    }

    /** Unbinds a contributed actuation sink; the engine falls back to logging. */
    protected void removeActuationSink(ActuationSink sink) {
        actuationSinks.remove(sink.getId(), sink);
        rebuildDerivedComponents();
    }

    /**
     * Takes one admitted decision to its fate: withheld by an engine-owned prohibition, then held
     * back by shadow mode or the master stop, then suppressed while an earlier command is
     * unacknowledged, and otherwise dispatched through the selected sink and recorded.
     */
    private DecisionOutcome dispatch(ElectricalLimitFloor.Admission admission, EnergyContext context,
            ActuationGate activeGate, CyclePipeline active) {
        AcknowledgementTracker tracker = active.acknowledgements();
        Decision decision = admission.decision();
        Optional<String> veto = active.participantGuard().veto(decision, context);
        if (veto.isPresent()) {
            logger.debug("Withholding {}: {}", decision.describe(), veto.get());
            return new DecisionOutcome(decision, admission.original(), DecisionStatus.WITHHELD, veto.get());
        }
        if (!mayWrite(activeGate, decision, admission.original())) {
            if (activeGate.isStopped()) {
                if (isWorthReporting(decision, DecisionStatus.STOPPED)) {
                    logger.info("Master stop engaged: would have applied {}", decision.describe());
                } else {
                    logger.debug("Master stop engaged: would have applied {}", decision.describe());
                }
                return new DecisionOutcome(decision, admission.original(), DecisionStatus.STOPPED,
                        "the master stop was engaged while this cycle was in flight");
            }
            if (isWorthReporting(decision, DecisionStatus.SHADOWED)) {
                logger.info("Shadow mode: would have applied {}", decision.describe());
            } else {
                logger.debug("Shadow mode: would have applied {}", decision.describe());
            }
            return new DecisionOutcome(decision, admission.original(), DecisionStatus.SHADOWED, admission.detail());
        }
        if (tracker.isSuppressed(decision, context)) {
            logger.debug("Not re-sending {}: the previous command has not been acknowledged yet", decision.describe());
            return new DecisionOutcome(decision, admission.original(), DecisionStatus.SUPPRESSED,
                    "the previous command has not been acknowledged yet");
        }
        try {
            selectedSink(context.participant(decision.participantId()).map(ParticipantState::participant).orElse(null))
                    .dispatch(decision, context);
        } catch (RuntimeException e) {
            logger.warn("Actuation of {} failed: {}", decision.describe(), e.getMessage());
            logger.debug("The actuation sink threw", e);
            return new DecisionOutcome(decision, admission.original(), DecisionStatus.REJECTED,
                    "actuation failed: " + e.getMessage());
        }
        tracker.recordDispatch(decision, context.timestamp());
        return new DecisionOutcome(decision, admission.original(), DecisionStatus.APPLIED, admission.detail());
    }

    /**
     * Tells whether the gate lets a decision through. One the floor made in place of another is
     * shadowed whenever the one it replaces is.
     */
    private static boolean mayWrite(ActuationGate gate, Decision decision, @Nullable Decision replaced) {
        return gate.allowsWrite(decision) && (replaced == null || gate.allowsWrite(replaced));
    }

    /** Tells whether a decision that was reached but not applied is worth an {@code info} line. */
    private boolean isWorthReporting(Decision decision, DecisionStatus status) {
        // one subject per participant and algorithm: two algorithms reaching different conclusions
        // about one device in the same cycle would otherwise replace each other's line and both
        // look new on every cycle
        return decisionLines.isNew(decision.participantId() + "\n" + decision.algorithmId(),
                decisionIdentity(decision, status));
    }

    /**
     * Names a decision without its reason, which may carry a growing elapsed time and would make
     * every cycle's line look new.
     */
    static String decisionIdentity(Decision decision, DecisionStatus status) {
        return status + " " + decision.participantId() + " " + decision.action().describe() + " "
                + decision.algorithmId() + " " + decision.kind();
    }

    private Collection<EnergyParticipant> participants() {
        ParticipantSnapshotSource source = participantSnapshotSource;
        if (source == null) {
            return List.of();
        }
        try {
            return source.getParticipants();
        } catch (RuntimeException e) {
            logger.warn("The participant source failed; this cycle sees no participants: {}", e.getMessage());
            logger.debug("The participant source threw", e);
            return List.of();
        }
    }

    /**
     * Publishes the gaps this cycle's declarations carry to the pull surface, so they are
     * machine-readable rather than a log line.
     */
    private void reportDeclarationGaps(Map<String, String> gaps, Map<String, String> notes) {
        EnergyConfigStatus status = configStatus;
        if (status != null) {
            status.participantGaps(gaps);
            status.participantNotes(notes);
        }
    }

    /** Derives the gaps this cycle's declarations carry. */
    private Map<String, String> declarationGaps(EnergyContext context) {
        Map<String, String> gaps = new TreeMap<>();
        Map<String, String> readings = contextFactory.readingGaps();
        String site = readings.get(ElectricalLimitFloor.ID);
        if (site != null) {
            gaps.put(ElectricalLimitFloor.ID, site);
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
                }
                if (degradedProtection(state, consumer) && state.protectionHistory().isFixable()) {
                    found.add(protectionHistoryReport(state));
                }
                ControlUnitCheck.mismatch(consumer, itemReader.itemType(consumer.itemName())).ifPresent(found::add);
            });
            String sink = state.participant().sinkId();
            if (sink != null && !sink.isBlank() && !actuationSinks.containsKey(sink)) {
                found.add("it names the actuation sink '" + sink + "', which is not installed, so nothing is "
                        + "dispatched for it");
            }
            if (!found.isEmpty()) {
                gaps.put(state.id(), String.join("; ", found));
            }
        }
        return gaps;
    }

    /** How far above its rated power a simple device's on-threshold may be before it is reported. */
    static final double ON_THRESHOLD_RATIO = 1.5;

    private Optional<String> batteryCapacityGap(EnergyProvider provider) {
        BatterySettings settings = batteries;
        if (provider.role() != ProviderRole.BATTERY || !provider.isControllable() || !settings.priceAware()
                || settings.capacityKwh() != null) {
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

    private Optional<String> maximumAboveFuseGap(ParticipantState state, EnergyConsumer consumer,
            ElectricalLimits limits) {
        if (!(consumer.profile() instanceof ControllableProfile controllable)) {
            return Optional.empty();
        }
        if (controllable.isCurrentBased()) {
            OptionalDouble maxAmperes = EngineUnits.amperes(controllable.max());
            double volts = configuration.nominalVoltage();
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
    private Map<String, String> declarationNotes(EnergyContext context) {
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

    /**
     * Computes the level of this cycle, from this cycle's own moment and this cycle's own surplus.
     */
    private EnergyLevel currentLevel(Instant moment, OptionalDouble surplusWatts) {
        CurrentLevelFunction function = currentLevelFunction;
        if (function == null) {
            return EnergyLevel.NORMAL;
        }
        try {
            return function.levelAt(moment, surplusWatts);
        } catch (RuntimeException e) {
            logger.warn("The level plane failed; this cycle assumes {}: {}", EnergyLevel.NORMAL, e.getMessage());
            logger.debug("The level plane threw", e);
            return EnergyLevel.NORMAL;
        }
    }

    /**
     * Rewrites the outstanding commands after the acknowledgement tracker has reconciled them.
     */
    private EnergyContext refreshPending(EnergyContext context, AcknowledgementTracker tracker) {
        Set<String> pending = tracker.pendingParticipants();
        Map<String, ParticipantState> updated = new TreeMap<>();
        boolean changed = false;
        for (Map.Entry<String, ParticipantState> entry : context.participants().entrySet()) {
            ParticipantState state = entry.getValue();
            boolean isPending = pending.contains(entry.getKey());
            ControlAction command = isPending ? tracker.outstanding(entry.getKey()) : null;
            if (command != null && !command.equals(state.pendingCommand())) {
                state = state.withPendingCommand(command);
                changed = true;
            } else if (state.commandPending() != isPending) {
                state = state.withCommandPending(isPending);
                changed = true;
            }
            updated.put(entry.getKey(), state);
        }
        if (!changed) {
            return context;
        }
        return new EnergyContext(context.timestamp(), context.level(), context.gridPower(), context.pvPower(),
                context.batteryPower(), context.uncontrolledLoad(), context.uncontrolledPhaseLoad(), updated,
                context.limits(), context.measurementsStale(), context.batteryDischarge(), context.measuredPhases(),
                context.batteryReservePercent(), context.staleReadings());
    }

    /** Installs a configuration, preserving anything an operator engaged at runtime. */
    private void applyConfiguration(EnergyEngineConfiguration config) {
        synchronized (configurationLock) {
            if (config.shadow() != configuredShadow) {
                shadowOverride = null;
            }
            if (config.stopped() != configuredStopped) {
                stoppedOverride = null;
            }
            configuredShadow = config.shadow();
            configuredStopped = config.stopped();
            Boolean shadow = shadowOverride;
            Boolean stopped = stoppedOverride;
            EnergyEngineConfiguration effective = config;
            if (shadow != null) {
                effective = effective.withShadow(shadow);
            }
            if (stopped != null) {
                effective = effective.withStopped(stopped);
            }
            configuration = effective;
            rebuildDerivedComponents(effective);
        }
        logConfiguration();
    }

    /**
     * Rebuilds everything derived from the configuration and the currently bound services, leaving
     * the configured-versus-runtime reconciliation alone.
     */
    private void rebuildDerivedComponents() {
        synchronized (configurationLock) {
            rebuildDerivedComponents(configuration);
        }
        logConfiguration();
    }

    /** Rebuilds the derived components from an already-resolved effective configuration. */
    private void rebuildDerivedComponents(EnergyEngineConfiguration effective) {
        SteeringSettings steps = steering;
        PowerEstimator estimator = new PowerEstimator(effective.nominalVoltage());
        gate.configure(effective.shadow(), effective.stopped(), effective.shadowedAlgorithms(),
                effective.shadowedParticipants());
        AcknowledgementTracker tracker = createTracker(effective);
        // a running cycle still records what it sends on the tracker it started with: wait for it, so that
        // nothing it records is missing from what the new tracker takes over
        cycleLock.lock();
        try {
            tracker.adopt(pipeline.acknowledgements());
            pipeline = new CyclePipeline(new ElectricalLimitFloor(estimator, steps.currentStep(), steps.powerStep()),
                    new EngineEnforcedParticipantGuard(estimator), new SafeStatePass(estimator), tracker);
        } finally {
            cycleLock.unlock();
        }
    }

    /** What a cycle runs its decisions through, built together from one configuration. */
    private record CyclePipeline(ElectricalLimitFloor limitFloor, EngineEnforcedParticipantGuard participantGuard,
            SafeStatePass safeState, AcknowledgementTracker acknowledgements) {
    }

    private void logConfiguration() {
        logger.debug(
                "Energy engine configured: cycle every {}, shadow {}, master stop {}, acknowledgement handling '{}', "
                        + "actuation sink '{}'",
                configuration.cycleInterval(), configuration.shadow() ? "on" : "off",
                configuration.stopped() ? "engaged" : "released", pipeline.acknowledgements().getId(),
                configuration.actuationSinkId().isBlank() ? LoggingActuationSink.ID : configuration.actuationSinkId());
        reportActuation();
    }

    /** Tells why the engine is not switching devices, or an empty text when it is. */
    private String actuationNote() {
        if (gate.isStopped()) {
            return "the master stop is engaged";
        }
        if (gate.isShadow()) {
            return "shadow mode is on, so decisions are only logged";
        }
        String selected = configuration.actuationSinkId();
        if (selected.isBlank() || LoggingActuationSink.ID.equals(selected)) {
            return "no command target is set, so decisions are only logged; set actuationSink to item to switch devices";
        }
        if (!actuationSinks.containsKey(selected)) {
            return MISSING_SINK_PREFIX + selected + "' is not installed, so decisions are only logged";
        }
        return "";
    }

    private void reportActuation() {
        String note = actuationNote();
        // the command target binds a moment after the engine and goes a moment before it; only a lasting absence
        // is news
        if (note.startsWith(MISSING_SINK_PREFIX)) {
            Instant now = clock.instant();
            Instant since = sinkMissingSince;
            if (since == null) {
                sinkMissingSince = now;
                since = now;
            }
            if (now.isBefore(since.plus(SINK_GRACE))) {
                logger.debug("Energy engine is not switching devices for now: {}", note);
                return;
            }
        } else {
            sinkMissingSince = null;
        }
        if (!Objects.equals(actuationNoteReported.getAndSet(note), note)) {
            if (note.isEmpty()) {
                logger.info("Energy engine is switching devices through the '{}' command target",
                        configuration.actuationSinkId());
            } else {
                logger.info("Energy engine is not switching devices: {}", note);
            }
        }
    }

    @Override
    public boolean isActuating() {
        return actuationNote().isEmpty();
    }

    @Override
    public String getActuationNote() {
        return actuationNote();
    }

    /**
     * Returns the sink one decision is dispatched through: the one the participant names, otherwise
     * the one an operator named site-wide, otherwise the engine's own logging sink.
     */
    private ActuationSink selectedSink(@Nullable EnergyParticipant participant) {
        String declared = participant == null ? null : participant.sinkId();
        if (participant != null && declared != null && !declared.isBlank()) {
            ActuationSink sink = actuationSinks.get(declared);
            if (sink != null) {
                return sink;
            }
            logger.warn("Participant '{}' names actuation sink '{}', which is not available; logging instead of "
                    + "dispatching", participant.id(), declared);
            return loggingSink;
        }
        String selected = configuration.actuationSinkId();
        if (selected.isBlank()) {
            return loggingSink;
        }
        ActuationSink sink = actuationSinks.get(selected);
        if (sink != null) {
            return sink;
        }
        logger.warn("Configured actuation sink '{}' is not available; logging instead of dispatching", selected);
        return loggingSink;
    }

    private AcknowledgementTracker createTracker(EnergyEngineConfiguration config) {
        if (AdapterAcknowledgementTracker.ID.equals(config.ackHandlingId())) {
            return new AdapterAcknowledgementTracker();
        }
        if (!EngineAcknowledgementTracker.ID.equals(config.ackHandlingId())) {
            logger.warn("Unknown acknowledgement handling '{}'; falling back to '{}'", config.ackHandlingId(),
                    EngineAcknowledgementTracker.ID);
        }
        return new EngineAcknowledgementTracker(config.ackWindow(), config.ackSuppressChangedCommands());
    }

    /** Remembers a queued cycle so that deactivation can cancel it. */
    private void track(@Nullable Future<?> queued) {
        if (queued != null) {
            queuedCycles.removeIf(Future::isDone);
            queuedCycles.add(queued);
        }
    }

    /** Runs a cycle on a pool thread, and only if no other cycle is running. */
    private void runCycleSafely() {
        if (!active) {
            return;
        }
        if (!cycleLock.tryLock()) {
            logger.debug("Skipping an energy cycle: the previous one is still running");
            return;
        }
        try {
            runCycleNow();
            reportActuation();
        } catch (RuntimeException e) {
            logger.warn("Energy cycle failed: {}", e.getMessage());
            logger.debug("The energy cycle threw", e);
        } finally {
            cycleLock.unlock();
        }
    }

    private void schedule() {
        synchronized (configurationLock) {
            cancel();
            Duration interval = configuration.cycleInterval();
            cycleHandle = scheduler.scheduleWithFixedDelay(this::runCycleSafely, interval.toMillis(),
                    interval.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void cancel() {
        synchronized (configurationLock) {
            ScheduledFuture<?> handle = cycleHandle;
            if (handle != null) {
                handle.cancel(false);
                cycleHandle = null;
            }
        }
    }

    private void logCycle(CycleOutcome outcome) {
        if (!logger.isDebugEnabled()) {
            return;
        }
        Map<DecisionStatus, Integer> counts = new TreeMap<>();
        for (DecisionOutcome decisionOutcome : outcome.outcomes()) {
            counts.merge(decisionOutcome.status(), 1, Integer::sum);
        }
        logger.debug("Energy cycle at {} ({} participants, level {}{}): {}", outcome.context().timestamp(),
                outcome.context().participants().size(), outcome.context().level(),
                outcome.context().measurementsStale() ? ", measurements stale" : "",
                counts.isEmpty() ? "nothing to decide" : counts);
        for (DecisionOutcome decisionOutcome : outcome.outcomes()) {
            logger.debug("  {}", decisionOutcome.describe());
        }
    }

    /**
     * An algorithm registered under an explicit identity, which is how a bare lambda from a script
     * gets an id and a priority without the script having to implement three methods.
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record NamedAlgorithm(String id, int priority, EnergyAlgorithm delegate) implements EnergyAlgorithm {

        @Override
        public List<Decision> evaluate(EnergyContext context) {
            return delegate.evaluate(context);
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public int getPriority() {
            return priority;
        }
    }
}
