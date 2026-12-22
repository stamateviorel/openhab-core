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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;

/**
 * The figure of every bucket; a bucket that no span reached has none.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class BucketSeries {

    private final double[] values;
    private final boolean[] known;

    BucketSeries(int size) {
        values = new double[size];
        known = new boolean[size];
    }

    int size() {
        return values.length;
    }

    void add(int index, double value) {
        values[index] += value;
        known[index] = true;
    }

    boolean has(int index) {
        return known[index];
    }

    double raw(int index) {
        return values[index];
    }

    void merge(BucketSeries other) {
        for (int i = 0; i < values.length; i++) {
            if (other.known[i]) {
                add(i, other.values[i]);
            }
        }
    }

    @Nullable
    Double at(int index) {
        return known[index] ? HistoryMath.round(values[index]) : null;
    }

    @Nullable
    Double at(int index, boolean unknown) {
        return unknown ? null : at(index);
    }

    @Nullable
    Double total() {
        double total = 0;
        boolean any = false;
        for (int i = 0; i < values.length; i++) {
            total += values[i];
            any |= known[i];
        }
        return any ? HistoryMath.round(total) : null;
    }
}
