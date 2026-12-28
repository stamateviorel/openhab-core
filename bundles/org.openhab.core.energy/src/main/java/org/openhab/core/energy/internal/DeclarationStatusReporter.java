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
package org.openhab.core.energy.internal;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.energy.DeclarationProblem;

/**
 * Where a declaration source reports what is wrong with the declarations on Items.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public interface DeclarationStatusReporter {

    /** Takes every problem there is now, in place of those reported before. */
    void report(List<DeclarationProblem> problems);

    /** Returns the reason of every declaration that is refused right now, by Item name. */
    Map<String, String> getRejections();
}
