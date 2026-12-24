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
 * Energy prices as future-timestamped series: composition of an effective price from components, the grid-price
 * provider pipeline, and feed-in pricing. Prices are signed and never clamped, and nothing here touches Items,
 * persistence or the network.
 *
 * @author Stamate Viorel - Initial contribution
 */
package org.openhab.core.energy.price;
