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
package org.openhab.core.energy.objective.internal;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.support.ConfigValues;

/**
 * Immutable snapshot of the objective plane configuration. An unreadable value falls back to its default and is
 * reported; nothing is rejected.
 *
 * @param objectiveId the objective the site selected
 * @param absentDataPlane what happens when that objective's data is not there
 * @param exportCarbonCreditId which export-credit rule the carbon objective applies
 * @param levelInput which series the level bands are cut out of
 * @param preferredCarbonSource the carbon source to prefer, overriding the service ranking, empty for none
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
record ObjectivePlaneConfiguration(String objectiveId, AbsentDataPlanePolicy absentDataPlane,
        String exportCarbonCreditId, String levelInput, String preferredCarbonSource) {

    static final String DEFAULT_OBJECTIVE = CostObjective.ID;

    static final String DEFAULT_EXPORT_CREDIT = NegativeFeedInCarbonCredit.ID;

    /** {@code levelInput} value that cuts the level bands out of the consumption price. */
    static final String LEVEL_INPUT_PRICE = "price";

    /** {@code levelInput} value that cuts the level bands out of the active objective's ranking. */
    static final String LEVEL_INPUT_OBJECTIVE = "objective";

    static final String CONFIG_OBJECTIVE = "objective";
    static final String CONFIG_ABSENT_DATA_PLANE = "absentDataPlane";
    static final String CONFIG_EXPORT_CARBON_CREDIT = "exportCarbonCredit";
    static final String CONFIG_LEVEL_INPUT = "levelInput";
    static final String CONFIG_CARBON_SOURCE = "carbonSource";

    static final Set<String> CONFIG_KEYS = Set.of(CONFIG_OBJECTIVE, CONFIG_ABSENT_DATA_PLANE,
            CONFIG_EXPORT_CARBON_CREDIT, CONFIG_LEVEL_INPUT, CONFIG_CARBON_SOURCE);

    static ObjectivePlaneConfiguration defaults() {
        return fromProperties(Map.of());
    }

    static ObjectivePlaneConfiguration fromProperties(Map<String, Object> properties) {
        return fromProperties(properties, rejected -> {
        });
    }

    /**
     * @param rejected receives one description per value that could not be used
     */
    static ObjectivePlaneConfiguration fromProperties(Map<String, Object> properties, Consumer<String> rejected) {
        return new ObjectivePlaneConfiguration(ConfigValues.text(properties, CONFIG_OBJECTIVE, DEFAULT_OBJECTIVE),
                policy(properties, rejected), exportCredit(properties, rejected), levelInput(properties, rejected),
                ConfigValues.text(properties, CONFIG_CARBON_SOURCE, ""));
    }

    ExportCarbonCredit createExportCarbonCredit() {
        return UnconditionalExportCredit.ID.equals(exportCarbonCreditId) ? new UnconditionalExportCredit()
                : new NegativeFeedInCarbonCredit();
    }

    boolean levelsFollowObjective() {
        return LEVEL_INPUT_OBJECTIVE.equals(levelInput);
    }

    private static AbsentDataPlanePolicy policy(Map<String, Object> properties, Consumer<String> rejected) {
        String configured = ConfigValues.text(properties, CONFIG_ABSENT_DATA_PLANE,
                AbsentDataPlanePolicy.HIDE_UNAVAILABLE.id());
        return AbsentDataPlanePolicy.parse(configured).orElseGet(() -> {
            rejected.accept("'" + CONFIG_ABSENT_DATA_PLANE + "' is none of the known policies but was '" + configured
                    + "'; falling back to '" + AbsentDataPlanePolicy.HIDE_UNAVAILABLE.id() + "'");
            return AbsentDataPlanePolicy.HIDE_UNAVAILABLE;
        });
    }

    private static String exportCredit(Map<String, Object> properties, Consumer<String> rejected) {
        String configured = ConfigValues.text(properties, CONFIG_EXPORT_CARBON_CREDIT, DEFAULT_EXPORT_CREDIT);
        if (NegativeFeedInCarbonCredit.ID.equals(configured) || UnconditionalExportCredit.ID.equals(configured)) {
            return configured;
        }
        rejected.accept("'" + CONFIG_EXPORT_CARBON_CREDIT + "' is none of the shipped rules but was '" + configured
                + "'; falling back to '" + DEFAULT_EXPORT_CREDIT + "'");
        return DEFAULT_EXPORT_CREDIT;
    }

    private static String levelInput(Map<String, Object> properties, Consumer<String> rejected) {
        String configured = ConfigValues.text(properties, CONFIG_LEVEL_INPUT, LEVEL_INPUT_PRICE);
        if (LEVEL_INPUT_PRICE.equals(configured) || LEVEL_INPUT_OBJECTIVE.equals(configured)) {
            return configured;
        }
        rejected.accept(
                "'" + CONFIG_LEVEL_INPUT + "' is neither '" + LEVEL_INPUT_PRICE + "' nor '" + LEVEL_INPUT_OBJECTIVE
                        + "' but was '" + configured + "'; falling back to '" + LEVEL_INPUT_PRICE + "'");
        return LEVEL_INPUT_PRICE;
    }
}
