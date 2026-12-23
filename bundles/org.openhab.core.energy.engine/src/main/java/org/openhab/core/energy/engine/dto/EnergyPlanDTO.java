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
package org.openhab.core.energy.engine.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.openhab.core.energy.engine.EnergyPlanService;

/**
 * What the energy management intends to do over the coming hours, see {@link EnergyPlanService}. Instants are ISO-8601
 * strings, prices are per kWh in {@link #currency}, and a figure that is not known is {@code null}.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
public class EnergyPlanDTO {

    /** When the plan was put together. */
    public String generatedAt = "";

    /** The start of the reported range, which is when the plan was put together. */
    public String from = "";

    /** The end of the reported range. */
    public String to = "";

    /** The currency of every price, {@code null} when there are no prices. */
    public String currency;

    /** The planned site level per slot, with the import price of the slot where it is known. */
    public List<LevelSlot> levels = new ArrayList<>();

    /** The price plan of each steered battery. */
    public List<BatteryPlan> batteries = new ArrayList<>();

    /** The planned starts of the devices that run by a deadline or wait for surplus. */
    public List<PlannedStart> starts = new ArrayList<>();

    /** The solar forecast per slot, as it came and as this site has corrected it. */
    public List<SolarSlot> solar = new ArrayList<>();

    /** The capacity tariff's metering slot and peaks, {@code null} when no capacity tariff is configured. */
    public CapacityStatus capacity;

    /**
     * One slot of the level plan.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class LevelSlot {

        public String start = "";
        public String end = "";

        /** {@code BLOCKED}, {@code NORMAL}, {@code ENCOURAGED} or {@code OVERCAPACITY}. */
        public String level = "";

        /** The mean effective import price over the slot, {@code null} where part of it has no price. */
        public Double price;
    }

    /**
     * The plan of one battery, as the battery algorithm last made it.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class BatteryPlan {

        public String participantId = "";

        /** The label of the participant, filled in by the REST API; empty from the engine. */
        public String participantLabel = "";

        /** When the plan was made, which is the last cycle that planned the battery. */
        public String plannedAt = "";

        /** The state of charge the plan started from, in percent. */
        public Double soc;

        /** The usable capacity it was planned with, in kWh. */
        public Double capacityKWh;

        /** The lowest state of charge it is planned down to, in percent. */
        public Double reserveSoc;

        /** The highest state of charge it is planned up to, in percent. */
        public Double maxSoc;

        /**
         * Why there is no price plan, when there is none: the battery then runs on self-consumption alone. {@code null}
         * when {@link #windows} holds the plan.
         */
        public String note;

        /** The plan as consecutive windows of one mode each, oldest first. */
        public List<BatteryWindow> windows = new ArrayList<>();
    }

    /**
     * A stretch of the battery plan in which it does one thing.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class BatteryWindow {

        /**
         * {@code GRID_CHARGE} charges from the grid, {@code HOLD} keeps the charge for later rather than covering the
         * load now, {@code SELF_CONSUMPTION} stores the solar surplus and covers the load.
         */
        public String mode = "";

        public String start = "";
        public String end = "";

        /** The energy charged from the grid or held back in the window, in kWh; {@code null} on self-consumption. */
        public Double energyKWh;

        /**
         * The energy-weighted import price of the window: what the grid charge is bought at, or what the house pays
         * for the import a hold leaves to the grid. {@code null} on self-consumption.
         */
        public Double pricePaid;

        /**
         * The energy-weighted import price of the later hours the energy is kept for, which it saves the house from
         * paying. {@code null} on self-consumption.
         */
        public Double priceCovered;

        /**
         * The start of the earliest later hour the energy is kept for; {@code null} on self-consumption or when not
         * known.
         */
        public String coveredFrom;

        /** The end of the latest later hour the energy is kept for; {@code null} like {@link #coveredFrom}. */
        public String coveredUntil;

        /** The state of charge the battery is expected at by the end of the window, in percent. */
        public Double targetSoc;
    }

    /**
     * When a device is planned to start.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class PlannedStart {

        public String participantId = "";

        /** The label of the participant, filled in by the REST API; empty from the engine. */
        public String participantLabel = "";

        /**
         * {@code demand-window} for a device that needs its energy by a deadline, {@code batch-window} for a program.
         */
        public String algorithmId = "";

        /** When it is planned to start; the present moment when it runs or is starting now. */
        public String start = "";

        /**
         * Whether {@link #start} is only the latest moment: it starts earlier when the surplus covers it or prices
         * arrive that place it earlier.
         */
        public boolean latest;

        /** The deadline it runs for, {@code null} for a program without one. */
        public String deadline;

        /** Why, in words. */
        public String reason = "";

        /** The stable name of the reason. */
        public String reasonCode = "";

        /** The figures behind the reason, see the decision's {@code reasonParams}. */
        public Map<String, Object> reasonParams;

        /** The slots it is planned to run in, when the planner picked slots; empty otherwise. */
        public List<Span> slots = new ArrayList<>();
    }

    /**
     * A stretch of time.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class Span {

        public String start = "";
        public String end = "";
    }

    /**
     * One slot of the solar forecast.
     *
     * @author Stamate Viorel - Initial contribution
     */
    public static class SolarSlot {

        public String start = "";
        public String end = "";

        /** The forecast production as it came from the forecast plane, in kWh. */
        public Double rawKWh;

        /** The forecast production as this site has learned to correct it, in kWh; the battery plans with this. */
        public Double correctedKWh;

        /** The mean power of {@link #rawKWh} over the slot, in W. */
        public Double rawW;

        /** The mean power of {@link #correctedKWh} over the slot, in W. */
        public Double correctedW;
    }

    /**
     * Where the metering slot in progress is heading against the period's billed demand peak. Powers are import in
     * watts.
     */
    public static class CapacityStatus {
        /** {@code monthly-peak} or {@code top-slots-average}. */
        public String tariff = "";
        /** {@code limit} or {@code observe}. */
        public String action = "";
        /** The billing period, as year and month. */
        public String period;
        public String slotStart;
        public String slotEnd;
        /** The import of the last reading. */
        public Double importW;
        /** Where the slot in progress closes if the import holds. */
        public Double projectionW;
        /** What the period would be billed on if it ended now. */
        public Double billedPeakW;
        /** The largest slot average that does not raise the billed peak. */
        public Double allowanceW;
        /** The slot average above which loads are limited. */
        public Double thresholdW;
        /** The participants limited in the slot in progress. */
        public List<String> limited = new ArrayList<>();
    }
}
