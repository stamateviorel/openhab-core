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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.ThreadPoolManager;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyLevel;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyAlgorithmRegistry;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.engine.spi.ParticipantSnapshotSource;
import org.openhab.core.energy.engine.support.BatterySettings;
import org.openhab.core.energy.engine.support.CapacitySettings;
import org.openhab.core.energy.engine.support.Durations;
import org.openhab.core.energy.engine.support.DynamicReference;
import org.openhab.core.energy.engine.support.EngineUnits;
import org.openhab.core.energy.engine.support.NeutralOnStop;
import org.openhab.core.energy.engine.support.PowerEstimator;
import org.openhab.core.energy.engine.support.SteeringSettings;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.energy.events.dto.SolarForecastDTO;
import org.openhab.core.energy.forecast.internal.SolarForecastCorrector;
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
        EnergyEngineStatus.class }, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
                + "=" + EnergyConstants.CONFIGURATION_PID)
@ConfigurableService(category = "energy", label = "Energy Management", description_uri = EnergyConstants.CONFIG_URI)
public class EnergyEngine implements EnergyAlgorithmRegistry, EnergyEngineStatus {

    /** The name of the shared scheduler pool the engine drives itself with. */
    public static final String THREAD_POOL_NAME = "energy";

    private final Logger logger = LoggerFactory.getLogger(EnergyEngine.class);

    private final CycleTimer timer;

    private final Clock clock;
    private final ItemStateReader itemReader;
    private final EnergyContextFactory contextFactory;
    private final ReentrantLock cycleLock = new ReentrantLock();
    private final AlgorithmSet algorithmSet = new AlgorithmSet();
    private final ActuationRouter actuation;
    private final Object configurationLock = new Object();
    private final RepeatedLineFilter decisionLines = new RepeatedLineFilter();
    private final RepeatedLineFilter failedDispatches = new RepeatedLineFilter();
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
            new EngineAcknowledgementTracker(EnergyEngineConfiguration.DEFAULT_ACK_WINDOW, false), new SetpointCheck());
    private volatile Instant lastCycleAt = Instant.EPOCH;
    private volatile @Nullable Remembered remembered;
    private volatile boolean nonEnforcementReported;

    private final AtomicBoolean batteriesNeutralized = new AtomicBoolean();

    private volatile SteeringSettings steering = SteeringSettings.defaults();
    private volatile BatterySettings batteries = BatterySettings.defaults();
    private volatile @Nullable Boolean shadowOverride;
    private volatile @Nullable Boolean stoppedOverride;
    private volatile boolean configuredShadow;
    private volatile boolean configuredStopped;

    private volatile @Nullable EnergyConfigStatus configStatus;
    private volatile Map<String, String> settingConditions = Map.of();
    private volatile @Nullable ParticipantSnapshotSource participantSnapshotSource;
    private volatile @Nullable CurrentLevelFunction currentLevelFunction;
    private volatile @Nullable SolarForecastCorrector solarForecastCorrector;
    private volatile boolean active = true;
    private volatile Duration stopWait = Duration.ofSeconds(5);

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
     * Not a public constructor: the component runtime tries every public constructor with as many
     * arguments as the activating one.
     */
    public static EnergyEngine create(ScheduledExecutorService scheduler, Clock clock, ItemStateReader reader,
            Map<String, Object> properties) {
        return new EnergyEngine(scheduler, clock, reader, properties);
    }

    /** Creates the engine with everything injected; see {@link #create}. */
    EnergyEngine(ScheduledExecutorService scheduler, Clock clock, ItemStateReader reader,
            Map<String, Object> properties) {
        this.timer = new CycleTimer(scheduler, clock, this::runCycleSafely);
        this.clock = clock;
        this.itemReader = reader;
        contextFactory = new EnergyContextFactory(reader, clock);
        actuation = new ActuationRouter(clock);
        steering = SteeringSettings.fromProperties(properties);
        batteries = BatterySettings.fromProperties(properties);
        // nothing is bound yet: a stop the engine starts with sends its neutral in the first cycle
        applyConfiguration(read(properties), false);
    }

    /** Starts the cycle once the component is fully constructed. */
    @Activate
    public void activate() {
        active = true;
        timer.every(configuration.cycleInterval());
        logger.info("Energy management started in {} mode, evaluating every {}",
                configuration.shadow() ? "shadow" : "live", Durations.describe(configuration.cycleInterval()));
    }

    /** Re-reads the configuration and reschedules. */
    @Modified
    public void modified(Map<String, Object> properties) {
        steering = SteeringSettings.fromProperties(properties);
        batteries = BatterySettings.fromProperties(properties);
        applyConfiguration(read(properties), true);
        timer.every(configuration.cycleInterval());
    }

    /**
     * Reads the configuration and reports whatever it had to reject, with this component's own
     * logger. The capacity settings are read only to report them: a module acts on them, and it
     * cannot reach the configuration status.
     */
    private EnergyEngineConfiguration read(Map<String, Object> properties) {
        Map<String, String> conditions = new TreeMap<>();
        CapacitySettings.fromProperties(properties, conditions::put);
        conditions.forEach(
                (setting, problem) -> logger.warn("The '{}' setting is not used as written: {}", setting, problem));
        settingConditions = Map.copyOf(conditions);
        reportSettingConditions();
        return EnergyEngineConfiguration.fromProperties(properties, rejected -> logger.warn("{}", rejected));
    }

    private void reportSettingConditions() {
        EnergyConfigStatus status = configStatus;
        if (status != null) {
            status.settingConditions(settingConditions);
        }
    }

    /**
     * Stops the cycle when OSGi deactivates the component, then sends the batteries to neutral once a running cycle has
     * finished. A cycle that has not finished within a few seconds is not waited for any longer: the neutral is sent
     * anyway, and a setpoint that cycle still sends may follow it.
     */
    @Deactivate
    public void deactivate() {
        active = false;
        timer.stop();
        boolean locked = false;
        try {
            locked = cycleLock.tryLock(stopWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            logger.warn("Energy engine stopping: the running cycle has not finished within {}, so the batteries are "
                    + "sent to neutral without waiting for it", Durations.describe(stopWait));
        }
        try {
            neutralizeBatteries("deactivated");
        } finally {
            if (locked) {
                cycleLock.unlock();
            }
        }
        logger.debug("Energy engine deactivated");
    }

    /** Sets how long deactivation waits for a running cycle. */
    void setStopWait(Duration wait) {
        stopWait = wait;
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
            batteriesNeutralized.set(false);

            EnergyContext snapshot = contextFactory.createSnapshot(participants(), this::currentLevel,
                    new EnergyContextFactory.SnapshotRequest(config.limits(), tracker.pendingParticipants(),
                            config.staleAfter(), config.batteryDischarge(), config.phaseCurrentItems(),
                            config.phaseCurrentStaleAfter(), config.nominalVoltage(), batteries.reserveItem(),
                            config.limitItem()));
            tracker.observe(snapshot);
            EnergyContext context = refreshPending(snapshot, tracker)
                    .withShadowedParticipants(activeGate.shadowedAlone());
            lastCycleAt = context.timestamp();
            Map<String, String> gaps = new DeclarationGaps(contextFactory.readingGaps(), itemReader, batteries,
                    configuration.nominalVoltage(), actuation.installedIds(),
                    participant -> actuation.deliveryGap(config.actuationSinkId(), participant)).of(context);
            reportDeclarationGaps(gaps, DeclarationGaps.notes(context));
            SolarForecastDTO solarForecast = observeSolar(context);

            List<DecisionOutcome> outcomes = new ArrayList<>();
            EvaluationPass.Result evaluated = evaluationPass.run(context, algorithms(), active.setpoints(),
                    decision -> !activeGate.shadowsOnlyItsAlgorithm(decision, PhaseOverloadAlgorithm.ID));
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

            for (ElectricalLimitFloor.Admission admission : active.safeState().apply(context, floored.admitted(),
                    decision -> activeGate.shadowsOnlyItsAlgorithm(decision, SafeStatePass.ID))) {
                outcomes.add(dispatch(admission, context, activeGate, active));
            }
            if (activeGate.isShadow()) {
                algorithmSet.ofType(ForgetsOnStop.class).forEach(ForgetsOnStop::nothingWasSent);
            }
            CycleOutcome outcome = new CycleOutcome(context, outcomes, activeGate.isShadow(), activeGate.isStopped());
            count(outcome);
            decisionLines.retainOnly(context.participants().keySet());
            failedDispatches.retainOnly(context.participants().keySet());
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
        algorithmSet.ofType(ForgetsOnStop.class).forEach(ForgetsOnStop::engineStopped);
        neutralizeBatteries("master stop");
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
    public LastCycle getLastCycle() {
        Remembered last = remembered;
        return last == null ? LastCycle.NONE : new LastCycle(last.summary(), last.decisions());
    }

    @Override
    public List<AlgorithmInfo> getAlgorithms() {
        return algorithmSet.infos();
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
        timer.trigger(config.triggerDebounce(), lastCycleAt);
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
            if (shadow) {
                cycleLock.lock();
                try {
                    sendToNeutral("shadow mode", algorithmSet.ofType(NeutralOnStop.class),
                            throughSelected(gate::allowsWriteIgnoringStop, configuration.actuationSinkId()));
                } finally {
                    gate.setShadow(true);
                    configuration = configuration.withShadow(true);
                    cycleLock.unlock();
                }
            } else {
                gate.setShadow(false);
                configuration = configuration.withShadow(false);
                algorithmSet.ofType(ForgetsOnStop.class).forEach(ForgetsOnStop::engineStopped);
            }
        }
        logger.info("Energy engine shadow mode {}", shadow ? "engaged" : "released");
        actuation.report(gate, configuration.actuationSinkId());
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
        }
        logger.info("Energy engine master stop {}", stopped ? "engaged" : "released");
        if (stopped) {
            stopEngaged();
        } else {
            batteriesNeutralized.set(false);
        }
        actuation.report(gate, configuration.actuationSinkId());
    }

    /**
     * Does what engaging the master stop asks for beyond closing the gate: forgets the outstanding commands and sends
     * the batteries to neutral. A running cycle is waited for up to the stop wait, so that nothing it still sends
     * comes after the neutral. A stop that is released during that wait asks for nothing any more.
     */
    private void stopEngaged() {
        boolean locked = false;
        try {
            locked = cycleLock.tryLock(stopWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            logger.warn("Energy engine master stop: the running cycle has not finished within {}, so the batteries are "
                    + "sent to neutral without waiting for it", Durations.describe(stopWait));
        }
        try {
            if (!gate.isStopped()) {
                return;
            }
            pipeline.acknowledgements().reset();
            algorithmSet.ofType(ForgetsOnStop.class).forEach(ForgetsOnStop::engineStopped);
            neutralizeBatteries("master stop");
        } finally {
            if (locked) {
                cycleLock.unlock();
            }
        }
    }

    /**
     * Sends the batteries the engine steers back to neutral, once per stop. A stopped engine writes nothing else, but
     * a battery left on the setpoint of the last cycle keeps following a load that nobody is watching any more.
     */
    private void neutralizeBatteries(String why) {
        if (gate.isShadow() || !batteriesNeutralized.compareAndSet(false, true)) {
            return;
        }
        sendToNeutral(why, algorithmSet.ofType(NeutralOnStop.class),
                throughSelected(gate::allowsWriteIgnoringStop, configuration.actuationSinkId()));
    }

    /**
     * Picks the sink a neutral decision goes through: the one the participant's commands go through now, if the
     * decision passes the given test.
     */
    private NeutralRoute throughSelected(Predicate<Decision> written, String sinkId) {
        return (decision, participant) -> written.test(decision) ? actuation.select(sinkId, participant) : null;
    }

    /** Picks the sink a neutral decision goes through, or none to leave the device alone. */
    @FunctionalInterface
    private interface NeutralRoute {
        @Nullable
        ActuationSink sinkFor(Decision decision, @Nullable EnergyParticipant participant);
    }

    /**
     * Sends the devices some algorithms steer to rest. A neutral that reached a command target is an outstanding
     * command like any other.
     *
     * @param why what is shown in the log as the cause
     * @param neutralizers the algorithms whose devices are sent to rest
     * @param route the command target each neutral decision goes through, none for a device the engine was not
     *            writing to
     */
    private void sendToNeutral(String why, List<NeutralOnStop> neutralizers, NeutralRoute route) {
        if (neutralizers.isEmpty()) {
            return;
        }
        try {
            EnergyEngineConfiguration config = configuration;
            EnergyContext context = contextFactory.createQuietSnapshot(participants(), EnergyLevel.NORMAL,
                    new EnergyContextFactory.SnapshotRequest(config.limits(), Set.of(), config.staleAfter()));
            for (NeutralOnStop battery : neutralizers) {
                for (Decision decision : battery.neutralDecisions(context)) {
                    ActuationSink sink = route.sinkFor(decision, context.participant(decision.participantId())
                            .map(ParticipantState::participant).orElse(null));
                    if (sink == null) {
                        continue;
                    }
                    try {
                        sink.dispatch(decision, context);
                    } catch (RuntimeException e) {
                        logger.warn("Energy engine {}: could not send {} to neutral: {}", why, decision.participantId(),
                                e.getMessage());
                        continue;
                    }
                    if (LoggingActuationSink.ID.equals(sink.getId())) {
                        logger.info("Energy engine {}: {} not sent to neutral, no command target took it, so it was "
                                + "only logged", why, decision.participantId());
                    } else {
                        logger.info("Energy engine {}: sent {} to neutral", why, decision.participantId());
                        pipeline.acknowledgements().recordDispatch(decision, context.timestamp());
                        tellNeutralSent(battery, decision.participantId(), context);
                    }
                }
            }
        } catch (RuntimeException e) {
            logger.warn("Could not send the batteries back to neutral: {}", e.getMessage());
            logger.debug("Sending the batteries back to neutral failed", e);
        }
    }

    private void tellNeutralSent(NeutralOnStop battery, String participantId, EnergyContext context) {
        try {
            battery.neutralSent(participantId, context.timestamp());
        } catch (RuntimeException e) {
            logger.debug("Energy algorithm '{}' could not take note of the neutral sent to {}", battery.getId(),
                    participantId, e);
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
        algorithmSet.register(id, priority, algorithm);
    }

    @Override
    public boolean unregisterAlgorithm(String id) {
        return algorithmSet.unregister(id);
    }

    @Override
    public List<OverrideInfo> getOverrides() {
        return algorithmSet.overrides();
    }

    /** Returns the algorithms of the next cycle, in the order they will be evaluated in. */
    @Override
    public List<EnergyAlgorithm> algorithms() {
        return algorithmSet.ordered();
    }

    /** Returns the configuration in force. */
    public EnergyEngineConfiguration getConfiguration() {
        return configuration;
    }

    /** Binds an algorithm contributed as an OSGi service by an add-on. */
    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addAlgorithm(EnergyAlgorithm algorithm) {
        algorithmSet.contribute(algorithm);
    }

    /**
     * Unbinds a contributed algorithm. One that steers batteries first sends them to neutral, unless the engine has
     * already been deactivated or a newer algorithm with its id has replaced it and steers them on.
     */
    public void removeAlgorithm(EnergyAlgorithm algorithm) {
        if (!(algorithm instanceof NeutralOnStop battery)) {
            algorithmSet.withdraw(algorithm);
            return;
        }
        boolean locked = lockCycleForUnbind("algorithm '" + algorithm.getId() + "'");
        try {
            if (active && !gate.isShadow() && algorithmSet.holds(algorithm)) {
                sendToNeutral("lost algorithm '" + algorithm.getId() + "'", List.of(battery),
                        throughSelected(gate::allowsWriteIgnoringStop, configuration.actuationSinkId()));
            }
        } finally {
            algorithmSet.withdraw(algorithm);
            if (locked) {
                cycleLock.unlock();
            }
        }
    }

    /**
     * Takes the cycle lock for an unbind, which a bundle stop and the openHAB shutdown wait for. A running cycle is
     * waited for up to the stop wait, and not at all once the engine is deactivated, since deactivation has already
     * waited for it.
     *
     * @return whether the lock was taken
     */
    private boolean lockCycleForUnbind(String what) {
        boolean locked = false;
        try {
            locked = cycleLock.tryLock(active ? stopWait.toMillis() : 0, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            logger.warn("Energy engine: the running cycle has not finished, so {} is unbound without waiting for it",
                    what);
        }
        return locked;
    }

    /** Binds the configuration status surface the engine reports declaration gaps to. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setConfigStatus(EnergyConfigStatus status) {
        configStatus = status;
        reportSettingConditions();
    }

    /** Unbinds it; the engine then reports its gaps to the log alone. */
    public void unsetConfigStatus(EnergyConfigStatus status) {
        if (Objects.equals(configStatus, status)) {
            configStatus = null;
        }
    }

    /** Binds the event bus the engine reports its decisions on. */
    @Reference
    public void setEventPublisher(EventPublisher eventPublisher) {
        eventPublisherRef.set(eventPublisher);
        events.setPublisher(eventPublisher);
    }

    public void unsetEventPublisher(EventPublisher eventPublisher) {
        if (eventPublisherRef.unset(eventPublisher)) {
            events.setPublisher(null);
        }
    }

    /** Binds the source of participants. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setParticipantSnapshotSource(ParticipantSnapshotSource source) {
        participantSnapshotSource = source;
    }

    /** Unbinds the source of participants; the engine then evaluates an empty site. */
    public void unsetParticipantSnapshotSource(ParticipantSnapshotSource source) {
        if (Objects.equals(participantSnapshotSource, source)) {
            participantSnapshotSource = null;
        }
    }

    /** Binds the level plane - the function this engine calls to compute the level of a cycle. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setCurrentLevelFunction(CurrentLevelFunction function) {
        currentLevelFunction = function;
    }

    /**
     * Unbinds the level plane; the engine then computes {@link EnergyLevel#NORMAL} for every cycle.
     */
    public void unsetCurrentLevelFunction(CurrentLevelFunction function) {
        if (Objects.equals(currentLevelFunction, function)) {
            currentLevelFunction = null;
        }
    }

    /** Binds the solar forecast correction, which the engine shows what the panels produce once per cycle. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    public void setSolarForecastCorrector(SolarForecastCorrector corrector) {
        solarForecastCorrector = corrector;
    }

    /** Unbinds the solar forecast correction. */
    public void unsetSolarForecastCorrector(SolarForecastCorrector corrector) {
        if (Objects.equals(solarForecastCorrector, corrector)) {
            solarForecastCorrector = null;
        }
    }

    /**
     * Shows the solar forecast correction the solar production of a cycle, before any algorithm plans with the
     * forecast. A PV reading that is left out counts as no reading.
     */
    private @Nullable SolarForecastDTO observeSolar(EnergyContext context) {
        SolarForecastCorrector corrector = solarForecastCorrector;
        if (corrector == null) {
            return null;
        }
        QuantityType<?> pv = context.pvPower();
        OptionalDouble watts = pv == null ? OptionalDouble.empty() : EngineUnits.watts(pv);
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
    public void addActuationSink(ActuationSink sink) {
        actuation.add(sink);
        String selected = configuration.actuationSinkId();
        if (selected.isBlank() && !LoggingActuationSink.ID.equals(sink.getId())) {
            logger.debug(
                    "Actuation sink '{}' is available but not selected; set the 'actuationSink' parameter to use it",
                    sink.getId());
        }
        rebuildDerivedComponents();
    }

    /**
     * Unbinds a contributed actuation sink; the engine falls back to logging. The batteries whose commands went through
     * it are first sent to neutral through it, while it can still take them.
     */
    public void removeActuationSink(ActuationSink sink) {
        synchronized (configurationLock) {
            boolean locked = lockCycleForUnbind("command target '" + sink.getId() + "'");
            try {
                if (active && !gate.isShadow() && actuation.holds(sink)) {
                    String sinkId = configuration.actuationSinkId();
                    sendToNeutral("lost command target '" + sink.getId() + "'",
                            algorithmSet.ofType(NeutralOnStop.class),
                            (decision, participant) -> gate.allowsWriteIgnoringStop(decision)
                                    && actuation.route(sinkId, participant) == sink ? sink : null); // NOPMD
                }
            } finally {
                actuation.remove(sink);
                if (locked) {
                    try {
                        // the configuration is unchanged, so a pipeline left in place by a hung cycle is no worse
                        rebuildDerivedComponents(configuration, configuration.actuationSinkId());
                    } finally {
                        cycleLock.unlock();
                    }
                }
            }
        }
        logConfiguration();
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
        String subject = decision.participantId() + "\n" + decision.algorithmId();
        try {
            actuation.select(configuration.actuationSinkId(),
                    context.participant(decision.participantId()).map(ParticipantState::participant).orElse(null))
                    .dispatch(decision, context);
        } catch (RuntimeException e) {
            if (failedDispatches.isNew(subject,
                    decisionIdentity(decision, DecisionStatus.REJECTED) + " " + e.getMessage())) {
                logger.warn("Actuation of {} failed: {}", decision.describe(), e.getMessage());
            } else {
                logger.debug("Actuation of {} failed again: {}", decision.describe(), e.getMessage());
            }
            logger.debug("The actuation sink threw", e);
            return new DecisionOutcome(decision, admission.original(), DecisionStatus.REJECTED,
                    "actuation failed: " + e.getMessage());
        }
        failedDispatches.forget(subject);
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
        return context.withParticipants(updated);
    }

    /**
     * Installs a configuration, preserving anything an operator engaged at runtime.
     *
     * @param config the configuration as read
     * @param running whether the engine is in use, so that a master stop this configuration engages takes effect at
     *            once and not in the next cycle
     */
    private void applyConfiguration(EnergyEngineConfiguration config, boolean running) {
        boolean wasStopped;
        boolean isStopped;
        synchronized (configurationLock) {
            wasStopped = gate.isStopped();
            String sinkBefore = configuration.actuationSinkId();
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
            isStopped = effective.stopped();
            rebuildDerivedComponents(effective, sinkBefore);
        }
        if (running && isStopped && !wasStopped) {
            stopEngaged();
        } else if (wasStopped && !isStopped) {
            batteriesNeutralized.set(false);
        }
        logConfiguration();
    }

    /**
     * Rebuilds everything derived from the configuration and the currently bound services, leaving
     * the configured-versus-runtime reconciliation alone.
     */
    private void rebuildDerivedComponents() {
        synchronized (configurationLock) {
            rebuildDerivedComponents(configuration, configuration.actuationSinkId());
        }
        logConfiguration();
    }

    /**
     * Rebuilds the derived components from an already-resolved effective configuration.
     *
     * @param effective the configuration to build from
     * @param sinkBefore the command target of the configuration it replaces
     */
    private void rebuildDerivedComponents(EnergyEngineConfiguration effective, String sinkBefore) {
        SteeringSettings steps = steering;
        PowerEstimator estimator = new PowerEstimator(effective.nominalVoltage());
        configureGate(effective, sinkBefore);
        AcknowledgementTracker tracker = createTracker(effective);
        // a running cycle still records what it sends on the tracker it started with: wait for it, so that
        // nothing it records is missing from what the new tracker takes over
        cycleLock.lock();
        try {
            tracker.adopt(pipeline.acknowledgements());
            pipeline = new CyclePipeline(new ElectricalLimitFloor(estimator, steps.currentStep(), steps.powerStep()),
                    new EngineEnforcedParticipantGuard(estimator), new SafeStatePass(estimator), tracker,
                    new SetpointCheck(estimator, steps.currentStep(), steps.powerStep()));
        } finally {
            cycleLock.unlock();
        }
    }

    /**
     * Installs the gate of a configuration. A battery the engine was writing to and will no longer write to, or will
     * write to through another command target, is first sent to neutral through the gate and command target it was
     * written through, with no cycle in between.
     */
    private void configureGate(EnergyEngineConfiguration effective, String sinkBefore) {
        ActuationGate next = new ActuationGate(effective.shadow(), effective.stopped(), effective.shadowedAlgorithms(),
                effective.shadowedParticipants());
        String sinkAfter = effective.actuationSinkId();
        if (gate.isShadow() && !effective.shadow() || !sinkAfter.equals(sinkBefore)) {
            // what was noted while nothing was sent, or sent through another target, describes no device
            algorithmSet.ofType(ForgetsOnStop.class).forEach(ForgetsOnStop::engineStopped);
        }
        if (!gate.holdsBackMore(next) && sinkAfter.equals(sinkBefore)) {
            gate.configure(effective.shadow(), effective.stopped(), effective.shadowedAlgorithms(),
                    effective.shadowedParticipants());
            return;
        }
        cycleLock.lock();
        try {
            sendToNeutral(sinkAfter.equals(sinkBefore) ? "watch-only change" : "command target change",
                    algorithmSet.ofType(NeutralOnStop.class), (decision, participant) -> {
                        if (!gate.allowsWriteIgnoringStop(decision)) {
                            return null;
                        }
                        ActuationSink before = actuation.select(sinkBefore, participant);
                        if (!next.allowsWriteIgnoringStop(decision)) {
                            return before;
                        }
                        // a neutral through a target that only logs reaches no device
                        return actuation.route(sinkAfter, participant) != before // NOPMD
                                && !LoggingActuationSink.ID.equals(before.getId()) ? before : null;
                    });
        } finally {
            gate.configure(effective.shadow(), effective.stopped(), effective.shadowedAlgorithms(),
                    effective.shadowedParticipants());
            cycleLock.unlock();
        }
    }

    /** What a cycle runs its decisions through, built together from one configuration. */
    private record CyclePipeline(ElectricalLimitFloor limitFloor, EngineEnforcedParticipantGuard participantGuard,
            SafeStatePass safeState, AcknowledgementTracker acknowledgements, SetpointCheck setpoints) {
    }

    private void logConfiguration() {
        logger.debug(
                "Energy engine configured: cycle every {}, shadow {}, master stop {}, acknowledgement handling '{}', "
                        + "actuation sink '{}'",
                configuration.cycleInterval(), configuration.shadow() ? "on" : "off",
                configuration.stopped() ? "engaged" : "released", pipeline.acknowledgements().getId(),
                configuration.actuationSinkId().isBlank() ? LoggingActuationSink.ID : configuration.actuationSinkId());
        actuation.report(gate, configuration.actuationSinkId());
    }

    @Override
    public boolean isActuating() {
        return getActuationNote().isEmpty();
    }

    @Override
    public String getActuationNote() {
        return actuation.note(gate, configuration.actuationSinkId());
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
            if (!active) {
                // deactivated between the check above and the lock: the batteries may already be at neutral
                return;
            }
            runCycleNow();
            actuation.report(gate, configuration.actuationSinkId());
        } catch (RuntimeException e) {
            logger.warn("Energy cycle failed: {}", e.getMessage());
            logger.debug("The energy cycle threw", e);
        } finally {
            cycleLock.unlock();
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
}
