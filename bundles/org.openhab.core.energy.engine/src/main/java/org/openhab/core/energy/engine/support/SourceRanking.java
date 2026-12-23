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
package org.openhab.core.energy.engine.support;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.spi.EnergySeriesSource;

/**
 * Decides which of several sources for the same role answers: the highest {@code service.ranking} wins, ties are
 * broken by the lowest source id so the result does not depend on registration order.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public final class SourceRanking {

    private SourceRanking() {
    }

    /**
     * Returns the comparator that puts the source that should answer first.
     *
     * @param <T> the source type
     * @return highest ranking first, ties broken by lowest source id
     */
    public static <T extends EnergySeriesSource<?>> Comparator<T> byPrecedence() {
        Comparator<T> byRanking = Comparator.comparingInt(EnergySeriesSource::getServiceRanking);
        return byRanking.reversed().thenComparing(EnergySeriesSource::getSourceId);
    }

    /**
     * Returns the candidates in the order they should be tried.
     *
     * @param <T> the source type
     * @param candidates the sources for one role
     * @return a new immutable list, best first
     */
    public static <T extends EnergySeriesSource<?>> List<T> ranked(Collection<T> candidates) {
        List<T> ordered = new ArrayList<>(candidates);
        ordered.sort(byPrecedence());
        return List.copyOf(ordered);
    }

    /**
     * Returns the source that should answer for a role.
     *
     * @param <T> the source type
     * @param candidates the sources for one role
     * @return the winner, or empty when there are no candidates
     */
    public static <T extends EnergySeriesSource<?>> Optional<T> best(Collection<T> candidates) {
        return candidates.stream().min(byPrecedence());
    }

    /**
     * Returns the candidate a site named explicitly. An explicit name is an override, not a ranking.
     *
     * @param <T> the source type
     * @param candidates the sources for one role
     * @param sourceId the source id the site asked for; a blank string names none
     * @return the named source, or empty when none was named or the named one is not registered
     */
    public static <T extends EnergySeriesSource<?>> Optional<T> named(Collection<T> candidates, String sourceId) {
        if (sourceId.isBlank()) {
            return Optional.empty();
        }
        return candidates.stream().filter(source -> sourceId.equals(source.getSourceId())).findFirst();
    }
}
