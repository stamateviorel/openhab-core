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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.engine.DecisionKind;

/**
 * Marks the algorithms whose {@link DecisionKind} the engine trusts because it wrote them. The claim
 * of any other algorithm to a rung above the level gate is checked against the participant's own
 * declaration and demoted when it does not hold.
 *
 * @author Stamate Viorel - Initial contribution
 * @since 5.4.0
 */
@NonNullByDefault
public interface EngineOwnedAlgorithm {
}
