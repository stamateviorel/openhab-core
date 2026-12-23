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
package org.openhab.core.energy.window.selection;

import java.time.Duration;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.window.SeriesSense;
import org.openhab.core.energy.window.SlotSelection;
import org.openhab.core.energy.window.SlotSeries;

/**
 * Picks the slots a load should run in, either the best slots wherever they are or one uninterrupted window.
 * A request that cannot be met yields the best partial {@link WindowSelection}, never an empty answer. Windows start
 * on slot boundaries, and no assumption is made about slot width. All methods take an {@code excluded} selection of
 * slots that are not available.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface SelectionStrategy {

    /**
     * Picks the slots answering one window request, ranking candidates under the load's own shape. The
     * non-consecutive strategies ignore the weights.
     *
     * @param series the series to pick from
     * @param request what the load needs - a running time, or a number of slots
     * @param excluded slots that are not available
     * @param weights the load's shape over its own running time, {@link CostWeights#flat()} for a rectangular load
     * @return the chosen slots, together with the request and how much of it they cover; the best partial answer when
     *         the request cannot be met in full
     */
    WindowSelection select(SlotSeries series, WindowRequest request, SlotSelection excluded, CostWeights weights);

    /**
     * Picks the slots answering one window request, for a load with no declared shape.
     *
     * @param series the series to pick from
     * @param request what the load needs - a running time, or a number of slots
     * @param excluded slots that are not available
     * @return the chosen slots, together with the request and how much of it they cover
     */
    default WindowSelection select(SlotSeries series, WindowRequest request, SlotSelection excluded) {
        return select(series, request, excluded, CostWeights.flat());
    }

    /**
     * Picks the slots answering one window request under the load's own shape, with nothing excluded.
     *
     * @param series the series to pick from
     * @param request what the load needs
     * @param weights the load's shape over its own running time
     * @return the chosen slots, together with the request and how much of it they cover
     */
    default WindowSelection select(SlotSeries series, WindowRequest request, CostWeights weights) {
        return select(series, request, SlotSelection.empty(), weights);
    }

    /**
     * Picks the slots answering one window request, with nothing excluded.
     *
     * @param series the series to pick from
     * @param request what the load needs
     * @return the chosen slots, together with the request and how much of it they cover
     */
    default WindowSelection select(SlotSeries series, WindowRequest request) {
        return select(series, request, SlotSelection.empty());
    }

    /**
     * Picks the given number of slots.
     *
     * @param series the series to pick from
     * @param slotCount how many slots the load needs
     * @param excluded slots that are not available
     * @return the chosen slots, or as many of them as the series offers
     * @throws IllegalArgumentException if {@code slotCount} is negative
     */
    default SlotSelection select(SlotSeries series, int slotCount, SlotSelection excluded) {
        return select(series, WindowRequest.ofSlots(slotCount), excluded).slots();
    }

    /**
     * Picks enough slots to cover the given running time. The last slot may be used only partially.
     *
     * @param series the series to pick from
     * @param runningTime how long the load needs to run
     * @param excluded slots that are not available
     * @return the chosen slots, or the best partial cover the series offers
     * @throws IllegalArgumentException if {@code runningTime} is negative
     */
    default SlotSelection selectForDuration(SlotSeries series, Duration runningTime, SlotSelection excluded) {
        return select(series, WindowRequest.ofDuration(runningTime), excluded).slots();
    }

    /**
     * Picks the given number of slots with nothing excluded.
     *
     * @param series the series to pick from
     * @param slotCount how many slots the load needs
     * @return the chosen slots
     */
    default SlotSelection select(SlotSeries series, int slotCount) {
        return select(series, slotCount, SlotSelection.empty());
    }

    /**
     * Picks enough slots to cover the given running time with nothing excluded.
     *
     * @param series the series to pick from
     * @param runningTime how long the load needs to run
     * @return the chosen slots
     */
    default SlotSelection selectForDuration(SlotSeries series, Duration runningTime) {
        return selectForDuration(series, runningTime, SlotSelection.empty());
    }

    /**
     * Returns the non-consecutive strategy taking the best available slots according to the series'
     * {@link SeriesSense}. Ties go to the earlier slot.
     *
     * @return the strategy
     */
    static SelectionStrategy bestSlots() {
        return new RankedSlotsSelection(false);
    }

    /**
     * Returns the non-consecutive strategy taking the worst available slots. Ties go to the earlier slot.
     *
     * @return the strategy
     */
    static SelectionStrategy worstSlots() {
        return new RankedSlotsSelection(true);
    }

    /**
     * Returns the consecutive-window strategy for the best uninterrupted run of slots. A window is gap-free and free
     * of excluded slots; when none covers the request, the longest gap-free run that fits is returned.
     *
     * @return the strategy
     */
    static SelectionStrategy bestConsecutiveWindow() {
        return new ConsecutiveWindowSelection(false);
    }

    /**
     * Returns the consecutive-window strategy for the worst uninterrupted run, the window to keep a load out of.
     *
     * @return the strategy
     */
    static SelectionStrategy worstConsecutiveWindow() {
        return new ConsecutiveWindowSelection(true);
    }

    /**
     * Returns {@link #bestSlots()} under its price-plane name.
     *
     * @return the strategy
     */
    static SelectionStrategy cheapestSlots() {
        return bestSlots();
    }

    /**
     * Returns {@link #bestConsecutiveWindow()} under its price-plane name.
     *
     * @return the strategy
     */
    static SelectionStrategy consecutiveWindow() {
        return bestConsecutiveWindow();
    }
}
