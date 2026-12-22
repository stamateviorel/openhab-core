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
package org.openhab.core.energy.metering.internal;

import java.util.Collection;
import java.util.Set;

import javax.measure.Quantity;
import javax.measure.Unit;
import javax.measure.quantity.Volume;
import javax.measure.spi.SystemOfUnits;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.i18n.UnitProvider;
import org.openhab.core.library.dimension.VolumetricFlowRate;
import org.openhab.core.library.unit.SIUnits;
import org.openhab.core.library.unit.Units;

/**
 * The units the Items of the tests have: cubic metres for a volume, litres per minute for a flow.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class TestUnits implements UnitProvider {

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Quantity<T>> Unit<T> getUnit(Class<T> dimension) throws IllegalArgumentException {
        if (Volume.class.equals(dimension)) {
            return (Unit<T>) SIUnits.CUBIC_METRE;
        }
        if (VolumetricFlowRate.class.equals(dimension)) {
            return (Unit<T>) Units.LITRE_PER_MINUTE;
        }
        throw new IllegalArgumentException("no unit for " + dimension);
    }

    @Override
    public SystemOfUnits getMeasurementSystem() {
        return SIUnits.getInstance();
    }

    @Override
    public Collection<Class<? extends Quantity<?>>> getAllDimensions() {
        return Set.of(Volume.class, VolumetricFlowRate.class);
    }
}
