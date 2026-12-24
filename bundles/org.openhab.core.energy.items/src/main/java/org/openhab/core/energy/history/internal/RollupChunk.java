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

    public static final int HOURS = 24;

    public int version;

    public String signature = "";

    public long firstHour;

    public List<String> columns = new ArrayList<>();

    public boolean[] present = new boolean[HOURS];

    public int[] priceKeys = new int[HOURS];

    public Double[][] values = new Double[HOURS][];

    /**
     * What was left out of the figures of each hour, in the words of the history response; kept per hour so that an
     * hour that is integrated again replaces what was said about it.
     */
    public String[][] warnings = new String[HOURS][];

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
