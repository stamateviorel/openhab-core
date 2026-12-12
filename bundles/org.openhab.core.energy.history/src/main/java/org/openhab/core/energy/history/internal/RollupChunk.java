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
package org.openhab.core.energy.history.internal;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.annotation.NonNullByDefault;

/**
 * The rolled-up figures of the 24 hours of one UTC day, as they are kept in the storage. Hours are counted from the
 * epoch, so a row means the same whatever the time zone of the site is.
 * <p>
 * A value that is {@code null} was unknown for that hour. An hour without a row has not been rolled up yet.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class RollupChunk {

    /** The hours in a chunk. */
    public static final int HOURS = 24;

    /** The layout of the data and of the figures in it; a chunk of another version is not used. */
    public int version;

    /** What the figures were made from: the declarations of the participants. */
    public String signature = "";

    /** The first hour of the chunk, in hours since the epoch. */
    public long firstHour;

    /** The name of each figure of a row. */
    public List<String> columns = new ArrayList<>();

    /** Whether the hour has a row. */
    public boolean[] present = new boolean[HOURS];

    /** What the prices were in each hour when it was rolled up; the cost of the hour is stale when they differ. */
    public int[] priceKeys = new int[HOURS];

    /** The figures of each hour, in the order of the columns. */
    public Double[][] values = new Double[HOURS][];

    /**
     * What was left out of the figures of each hour, in the words of the history response; kept per hour so that an
     * hour that is integrated again replaces what was said about it.
     */
    public String[][] warnings = new String[HOURS][];

    /** Returns a copy that can be changed while the original is read. */
    RollupChunk copy() {
        RollupChunk copy = new RollupChunk();
        copy.version = version;
        copy.signature = signature;
        copy.firstHour = firstHour;
        copy.columns = new ArrayList<>(columns);
        copy.present = present.clone();
        copy.priceKeys = priceKeys.clone();
        copy.values = new Double[HOURS][];
        for (int i = 0; i < HOURS; i++) {
            copy.values[i] = values[i] == null ? null : values[i].clone();
        }
        copy.warnings = new String[HOURS][];
        for (int i = 0; i < HOURS; i++) {
            copy.warnings[i] = warnings[i] == null ? null : warnings[i].clone();
        }
        return copy;
    }

    /** Returns whether any hour has a figure. */
    boolean hasFigures() {
        for (int i = 0; i < HOURS; i++) {
            Double[] row = values[i];
            if (present[i] && row != null) {
                for (Double value : row) {
                    if (value != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
