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
/**
 * Pure functions that turn a price series into a planned {@link org.openhab.core.energy.EnergyLevel} schedule, and a
 * planned schedule plus live surplus into the current level. Time is always an argument; nothing here reads a clock.
 */
package org.openhab.core.energy.level;
