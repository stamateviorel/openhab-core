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

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.Demand;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.Decision;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyContext;
import org.openhab.core.energy.engine.ParticipantState;
import org.openhab.core.energy.window.SelectionStrategy;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSeries;
import org.openhab.core.energy.window.WindowRequest;
import org.openhab.core.energy.window.WindowSelection;
import org.openhab.core.i18n.TimeZoneProvider;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

/**
 * Delivers the daily energy of an on/off consumer - a boiler - by its deadline. The window of a demand runs from the
 * previous deadline to the next, so what the consumer drew on spare solar counts towards it; the energy still missing
 * is run in the best slots of the objective ranking before the deadline, and without a ranking in the latest time that
 * still delivers it. While the ranking ends before the deadline the part it does not cover counts as time to run in
 * later, so the boiler only starts in a priced hour when the missing energy no longer fits in that remainder. A
 * consumer in a charge mode other than auto is not planned.
 * <p>
 * What has been delivered is booked from the consumer's measurement, or from its rated power while it is reported on,
 * and is kept in memory: after a restart in the middle of a window the count starts again.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(service = EnergyAlgorithm.class, configurationPid = EnergyEngine.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class DemandWindowAlgorithm implements EnergyAlgorithm, DemandPlanner {

    /** The id of this algorithm, as it appears in decisions and log lines. */
    public static final String ID = "demand-window";

    /** The longest gap between two cycles that is booked as running time. */
    static final Duration MAX_BOOKED_GAP = Duration.ofMinutes(10);

    /** The share of its booked power below which a device that is on is taken as drawing nothing. */
    static final double IDLE_FRACTION = 0.1;

    /**
     * How far above the dearest slot the plan picked a running device's current slot may be and still keep it
     * running, as a share of that slot's value.
     */
    static final double KEEP_RUNNING_MARGIN = 0.05;

    private final Supplier<ZoneId> zone;
    private final SurplusAllocation allocation;
    private volatile SteeringSettings settings;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Map<String, Instant> slotEnds = new ConcurrentHashMap<>();

    private volatile Supplier<Optional<SlotSeries>> ranking = Optional::empty;

    /** Creates the algorithm as OSGi activates it. */
    @Activate
    public DemandWindowAlgorithm(@Reference TimeZoneProvider timeZoneProvider, @Reference SurplusAllocation allocation,
            Map<String, Object> properties) {
        this(SteeringSettings.fromProperties(properties), timeZoneProvider::getTimeZone, allocation);
    }

    DemandWindowAlgorithm(SurplusAllocation allocation, Supplier<ZoneId> zone) {
        this(SteeringSettings.defaults(), zone, allocation);
    }

    DemandWindowAlgorithm(SteeringSettings settings, Supplier<ZoneId> zone, SurplusAllocation allocation) {
        this.settings = settings;
        this.zone = zone;
        this.allocation = allocation;
        allocation.join(ID);
        allocation.joinDemands(this);
    }

    /** Leaves the shared allocation. */
    @Deactivate
    public void deactivate() {
        allocation.leaveDemands(this);
        allocation.leave(ID);
    }

    /** Re-reads the settings. */
    @Modified
    protected void modified(Map<String, Object> properties) {
        settings = SteeringSettings.fromProperties(properties);
    }

    /** Binds the plan coordinator whose objective ranking places the hours. */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPlanCoordinator(EnergyPlanCoordinator coordinator) {
        ranking = coordinator::ranking;
    }

    /** Unbinds the plan coordinator. */
    protected void unsetPlanCoordinator(EnergyPlanCoordinator coordinator) {
        ranking = Optional::empty;
    }

    void setRanking(Supplier<Optional<SlotSeries>> objectiveRanking) {
        ranking = objectiveRanking;
    }

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public List<Decision> evaluate(EnergyContext context) {
        return allocation.allocate(context).stream().filter(decision -> ID.equals(decision.algorithmId())).toList();
    }

    @Override
    public Optional<String> mustRun(EnergyContext context, ParticipantState state, EnergyConsumer consumer,
            SimpleProfile profile) {
        Demand demand = consumer.demand();
        if (demand == null) {
            return Optional.empty();
        }
        Instant now = context.timestamp();
        Instant deadline = demand.deadline().resolve(now.atZone(zone.get()));
        if (!now.isBefore(deadline)) {
            return Optional.empty();
        }
        double ratedWatts = EngineUnits.bookedWatts(profile);
        Account account = accounts.get(consumer.id());
        if (account == null || !account.deadline().equals(deadline)) {
            account = new Account(deadline, 0, now);
        } else {
            account = account.booked(now, drawOf(state, ratedWatts));
        }
        account = account.watched(now, state, ratedWatts, settings.demandSatisfiedAfter());
        accounts.put(consumer.id(), account);

        if (account.satisfied()) {
            // the device has had all it takes today; whether solar surplus still runs it is the surplus walk's call
            return Optional.empty();
        }

        double missingWh = demand.kilowattHours() * 1000 - account.deliveredWh();
        if (missingWh <= 0 || ratedWatts <= 0) {
            return Optional.empty();
        }
        Duration needed = Duration.ofMillis(Math.round(missingWh / ratedWatts * 3_600_000));
        String missing = String.format(java.util.Locale.ROOT, "%.1f kWh", missingWh / 1000);
        if (!now.isBefore(deadline.minus(needed))) {
            return Optional.of("it has to run now to deliver the missing " + missing + " by " + deadline);
        }
        Instant slotEnd = slotEnds.get(consumer.id());
        if (slotEnd != null && state.isReportedOn() && now.isBefore(slotEnd)) {
            // what it delivered shrinks the remainder, which can drop the slot it is running in from the best ones
            // before that slot ends: switching it off for the few minutes left only adds a switching cycle
            return Optional
                    .of("it finishes the slot it was started in, until " + slotEnd + ", for the missing " + missing);
        }
        Optional<SlotSeries> between = ranking.get()
                .flatMap(series -> BatchWindowAlgorithm.between(series, now, deadline));
        if (between.isEmpty()) {
            return Optional.empty();
        }
        SlotSeries series = between.get();
        // prices for the coming day arrive in the afternoon: what the ranking does not cover yet is unknown, not dear
        Instant coveredUntil = series.slots().getLast().end();
        Duration uncovered = coveredUntil.isBefore(deadline) ? Duration.between(coveredUntil, deadline) : Duration.ZERO;
        if (uncovered.compareTo(needed) >= 0) {
            // the whole run still fits in the part nobody has priced: wait, and plan again in the next cycle
            return Optional.empty();
        }
        Duration inCovered = needed.minus(uncovered);
        WindowSelection selection = SelectionStrategy.bestSlots().select(series, WindowRequest.ofDuration(inCovered));
        OptionalInt current = series.indexAt(now);
        if (!selection.isComplete() || current.isEmpty()) {
            return Optional.empty();
        }
        int index = current.getAsInt();
        if (selection.contains(index)) {
            slotEnds.put(consumer.id(), series.slotAt(index).end());
            return Optional.of("now is among the best hours before " + deadline + " for the missing " + missing);
        }
        if (state.isReportedOn() && nearlyAsGood(series, selection, index)) {
            // stopping now only moves this slot's energy to the dearest slot the plan picked, for next to no gain
            slotEnds.put(consumer.id(), series.slotAt(index).end());
            return Optional.of("it keeps running: now is nearly as good as the best hours before " + deadline
                    + " for the missing " + missing);
        }
        return Optional.empty();
    }

    /** Says whether a slot is within the margin of the worst slot a selection picked. */
    static boolean nearlyAsGood(SlotSeries series, WindowSelection selection, int index) {
        boolean lowerIsBetter = series.sense() == SeriesSense.LOWER_IS_BETTER;
        double worst = Double.NaN;
        for (int picked : selection.indices()) {
            double value = series.valueAt(picked);
            if (Double.isNaN(worst) || (lowerIsBetter ? value > worst : value < worst)) {
                worst = value;
            }
        }
        if (Double.isNaN(worst)) {
            return false;
        }
        double margin = Math.abs(worst) * KEEP_RUNNING_MARGIN;
        double value = series.valueAt(index);
        return lowerIsBetter ? value <= worst + margin : value >= worst - margin;
    }

    @Override
    public Optional<String> satisfied(EnergyConsumer consumer) {
        Account account = accounts.get(consumer.id());
        if (account == null || !account.satisfied()) {
            return Optional.empty();
        }
        return Optional.of("it has drawn no power for " + Durations.describe(settings.demandSatisfiedAfter())
                + " since it ran, so its demand until " + account.deadline() + " is met");
    }

    @Override
    public void retain(Set<String> ids) {
        accounts.keySet().retainAll(ids);
        slotEnds.keySet().retainAll(ids);
    }

    private static double drawOf(ParticipantState state, double ratedWatts) {
        if (state.hasMeasurement()) {
            return Math.max(0, state.measuredWatts());
        }
        return state.isReportedOn() ? ratedWatts : 0;
    }

    /**
     * The energy delivered in the window that ends at one deadline, and whether the device has stopped taking any.
     *
     * @param ran whether the device drew power in this window while it was on
     * @param idleSince since when it has been on and drawing nothing, after having run
     * @param satisfied whether it drew nothing for long enough that its demand for this window is taken as met
     *
     * @author Stamate Viorel - Initial contribution
     */
    private record Account(Instant deadline, double deliveredWh, @Nullable Instant lastBooked, boolean ran,
            @Nullable Instant idleSince, boolean satisfied) {

        Account(Instant deadline, double deliveredWh, @Nullable Instant lastBooked) {
            this(deadline, deliveredWh, lastBooked, false, null, false);
        }

        Account booked(Instant now, double watts) {
            Instant last = lastBooked;
            if (last == null) {
                return new Account(deadline, deliveredWh, now, ran, idleSince, satisfied);
            }
            Duration gap = Duration.between(last, now);
            double added = gap.isNegative() || gap.compareTo(MAX_BOOKED_GAP) > 0 ? 0
                    : watts * gap.toMillis() / 3_600_000.0;
            return new Account(deadline, deliveredWh + added, now, ran, idleSince, satisfied);
        }

        /**
         * Looks at what the device draws. One that is on and measured, has drawn power and then draws next to nothing
         * for the given time has cut itself out, as a boiler thermostat does when the tank is hot, and no energy is
         * coming: its demand for the window is met. Without a measurement nothing can be told, so nothing changes.
         */
        Account watched(Instant now, ParticipantState state, double ratedWatts, Duration after) {
            if (satisfied || after.isZero() || ratedWatts <= 0 || !state.hasMeasurement()) {
                return this;
            }
            if (!state.isReportedOn()) {
                return new Account(deadline, deliveredWh, lastBooked, ran, null, false);
            }
            if (state.measuredWatts() >= ratedWatts * IDLE_FRACTION) {
                return new Account(deadline, deliveredWh, lastBooked, true, null, false);
            }
            if (!ran) {
                return this;
            }
            Instant started = idleSince;
            Instant since = started == null ? now : started;
            boolean done = !now.isBefore(since.plus(after));
            return new Account(deadline, deliveredWh, lastBooked, true, since, done);
        }
    }
}
