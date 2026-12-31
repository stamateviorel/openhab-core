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
package org.openhab.core.internal.types;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.measure.Unit;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.types.StateDescription;
import org.openhab.core.types.StateDescriptionFragment;
import org.openhab.core.types.StateOption;
import org.openhab.core.types.util.UnitUtils;

/**
 * Data holder for StateDescriptionFragment creation.
 *
 * @author Henning Treu - Initial contribution
 */
@NonNullByDefault
public class StateDescriptionFragmentImpl implements StateDescriptionFragment {
    // %[argument_index$][flags][width][.precision]conversion, see java.util.Formatter
    private static final Pattern NUMBER_FORMAT_PATTERN = Pattern
            .compile("%(?:\\d+\\$|<)?[-#+ 0,(]*\\d*(?:\\.(?<precision>\\d+))?(?<conversion>[df])");

    private static class StateDescriptionImpl extends StateDescription {
        StateDescriptionImpl(@Nullable BigDecimal minimum, @Nullable BigDecimal maximum, @Nullable BigDecimal step,
                @Nullable String pattern, boolean readOnly, @Nullable List<StateOption> options) {
            super(minimum, maximum, step, pattern, readOnly, options);
        }
    }

    private @Nullable BigDecimal minimum;
    private @Nullable BigDecimal maximum;
    private @Nullable BigDecimal step;
    private @Nullable String pattern;
    private @Nullable Boolean readOnly;
    private @Nullable List<StateOption> options;

    /**
     * Create an empty {@link StateDescriptionFragmentImpl}.
     */
    public StateDescriptionFragmentImpl() {
        //
    }

    /**
     * Create a {@link StateDescriptionFragmentImpl} and initialize from the given values.
     *
     * @param minimum minimum value of the state
     * @param maximum maximum value of the state
     * @param step step size
     * @param pattern pattern to render the state
     * @param readOnly if the state can be changed by the system
     * @param options predefined list of options
     * @deprecated use {@link org.openhab.core.types.StateDescriptionFragmentBuilder} instead.
     */
    @Deprecated
    public StateDescriptionFragmentImpl(@Nullable BigDecimal minimum, @Nullable BigDecimal maximum,
            @Nullable BigDecimal step, @Nullable String pattern, @Nullable Boolean readOnly,
            @Nullable List<StateOption> options) {
        this.minimum = minimum;
        this.maximum = maximum;
        this.step = step;
        this.pattern = pattern;
        this.readOnly = readOnly;
        this.options = options == null || options.isEmpty() ? List.of() : Collections.unmodifiableList(options);
    }

    /**
     * Create a {@link StateDescriptionFragmentImpl} and initialize from the given {@link StateDescription}.
     * Note: State options will only be set if not empty.
     *
     * @param legacy the {@link StateDescription} to initialize from.
     * @deprecated use {@link org.openhab.core.types.StateDescriptionFragmentBuilder} instead.
     */
    @Deprecated
    public StateDescriptionFragmentImpl(StateDescription legacy) {
        this.minimum = legacy.getMinimum();
        this.maximum = legacy.getMaximum();
        this.step = legacy.getStep();
        this.pattern = legacy.getPattern();
        this.readOnly = Boolean.valueOf(legacy.isReadOnly());
        if (!legacy.getOptions().isEmpty()) {
            this.options = legacy.getOptions();
        }
    }

    /**
     * Copy constructor.
     *
     * @param source the source to copy from.
     */
    public StateDescriptionFragmentImpl(StateDescriptionFragmentImpl source) {
        this.minimum = source.getMinimum();
        this.maximum = source.getMaximum();
        this.step = source.getStep();
        this.pattern = source.getPattern();
        this.readOnly = source.isReadOnly();
        this.options = source.getOptions();
    }

    @Override
    public @Nullable BigDecimal getMinimum() {
        return minimum;
    }

    public void setMinimum(BigDecimal minimum) {
        this.minimum = minimum;
    }

    @Override
    public @Nullable BigDecimal getMaximum() {
        return maximum;
    }

    public void setMaximum(BigDecimal maximum) {
        this.maximum = maximum;
    }

    @Override
    public @Nullable BigDecimal getStep() {
        return step;
    }

    public void setStep(BigDecimal step) {
        this.step = step;
    }

    @Override
    public @Nullable String getPattern() {
        return pattern;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }

    @Override
    public @Nullable Boolean isReadOnly() {
        return readOnly;
    }

    public void setReadOnly(Boolean readOnly) {
        this.readOnly = readOnly;
    }

    @Override
    public @Nullable List<StateOption> getOptions() {
        return options;
    }

    public void setOptions(List<StateOption> options) {
        this.options = options;
    }

    @Override
    public @Nullable StateDescription toStateDescription() {
        if (minimum == null && maximum == null && step == null && readOnly == null && pattern == null
                && options == null) {
            return null;
        }
        final Boolean ro = readOnly;
        return new StateDescriptionImpl(minimum, maximum, step, pattern, ro != null && ro.booleanValue(), options);
    }

    /**
     * Merge the given {@link StateDescriptionFragment}. Set all unset ({@code null}) fields of this instance to the
     * values from the given {@link StateDescriptionFragment}.
     *
     * @param fragment a {@link StateDescriptionFragment} this instance should merge in.
     * @return this instance with the fields merged.
     */
    public StateDescriptionFragment merge(StateDescriptionFragment fragment) {
        // The bounds of the fragment are given in the unit of its own pattern. If this instance already has a pattern
        // with
        // another unit, e.g. °F set by the user while the channel uses °C, convert them, so that they fit to the
        // pattern.
        Unit<?> targetUnit = UnitUtils.parseUnit(pattern);
        Unit<?> sourceUnit = UnitUtils.parseUnit(fragment.getPattern());
        if (targetUnit != null && sourceUnit != null && !targetUnit.equals(sourceUnit)) {
            // Dimensionless units are also compatible with their own inverse, so this has to be checked first.
            if (targetUnit.isCompatible(sourceUnit)) {
                mergeConvertedBounds(fragment, sourceUnit, targetUnit);
            } else if (targetUnit.inverse().isCompatible(sourceUnit)) {
                mergeInvertedBounds(fragment, sourceUnit, targetUnit);
            } else {
                mergeBounds(fragment);
            }
        } else {
            mergeBounds(fragment);
        }
        if (pattern == null) {
            pattern = fragment.getPattern();
        }
        if (readOnly == null) {
            readOnly = fragment.isReadOnly();
        }
        List<StateOption> localOptions = options;
        if (localOptions == null || localOptions.isEmpty()) {
            options = fragment.getOptions();
        }
        return this;
    }

    private void mergeBounds(StateDescriptionFragment fragment) {
        if (minimum == null) {
            minimum = fragment.getMinimum();
        }
        if (maximum == null) {
            maximum = fragment.getMaximum();
        }
        if (step == null) {
            step = fragment.getStep();
        }
    }

    private void mergeConvertedBounds(StateDescriptionFragment fragment, Unit<?> sourceUnit, Unit<?> targetUnit) {
        if (minimum == null) {
            minimum = convert(fragment.getMinimum(), sourceUnit, targetUnit, false);
        }
        if (maximum == null) {
            maximum = convert(fragment.getMaximum(), sourceUnit, targetUnit, false);
        }
        if (step == null) {
            step = convert(fragment.getStep(), sourceUnit, targetUnit, true);
        }
    }

    /**
     * Merge bounds between units like K and mired. Minimum and maximum are swapped by the inversion. The step is left
     * out, because it is not constant in the inverted unit.
     */
    private void mergeInvertedBounds(StateDescriptionFragment fragment, Unit<?> sourceUnit, Unit<?> targetUnit) {
        Integer scale = getDisplayedScale(pattern);
        if (minimum == null) {
            minimum = round(invert(fragment.getMaximum(), sourceUnit, targetUnit), scale, RoundingMode.FLOOR);
        }
        if (maximum == null) {
            maximum = round(invert(fragment.getMinimum(), sourceUnit, targetUnit), scale, RoundingMode.CEILING);
        }
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private static @Nullable BigDecimal convert(@Nullable BigDecimal value, Unit<?> sourceUnit, Unit<?> targetUnit,
            boolean relative) {
        if (value == null) {
            return null;
        }
        QuantityType source = new QuantityType(value, sourceUnit);
        QuantityType<?> converted = relative ? source.toUnitRelative(targetUnit) : source.toUnit(targetUnit);
        return converted == null ? null : normalize(converted.toBigDecimal());
    }

    private static @Nullable BigDecimal invert(@Nullable BigDecimal value, Unit<?> sourceUnit, Unit<?> targetUnit) {
        if (value == null || value.signum() == 0) {
            // zero has no inverse, so there is no bound
            return null;
        }
        QuantityType<?> inverted = new QuantityType<>(value, sourceUnit).toInvertibleUnit(targetUnit);
        return inverted == null ? null : normalize(inverted.toBigDecimal());
    }

    /**
     * Remove trailing zeros of the fraction, but do not turn 100 into 1E+2.
     */
    private static BigDecimal normalize(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static @Nullable BigDecimal round(@Nullable BigDecimal value, @Nullable Integer scale, RoundingMode mode) {
        return value == null || scale == null || value.scale() <= scale ? value : value.setScale(scale, mode);
    }

    /**
     * Get the number of decimals that are displayed with the given pattern, {@code null} if it is not known.
     */
    private static @Nullable Integer getDisplayedScale(@Nullable String pattern) {
        if (pattern == null) {
            return null;
        }
        Matcher matcher = NUMBER_FORMAT_PATTERN.matcher(pattern);
        if (!matcher.find()) {
            return null;
        }
        String precision = matcher.group("precision");
        if (precision != null) {
            return Integer.valueOf(precision);
        }
        return "d".equals(matcher.group("conversion")) ? 0 : null;
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + Objects.hashCode(minimum);
        result = prime * result + Objects.hashCode(maximum);
        result = prime * result + Objects.hashCode(step);
        result = prime * result + Objects.hashCode(pattern);
        result = prime * result + (readOnly ? 1231 : 1237);
        result = prime * result + Objects.hashCode(options);
        return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        StateDescriptionFragmentImpl other = (StateDescriptionFragmentImpl) obj;
        return Objects.equals(minimum, other.minimum) && Objects.equals(maximum, other.maximum)
                && Objects.equals(step, other.step) && Objects.equals(pattern, other.pattern)
                && Objects.equals(readOnly, other.readOnly) && Objects.equals(options, other.options);
    }

    @Override
    public String toString() {
        return "StateDescription [minimum=" + minimum + ", maximum=" + maximum + ", step=" + step + ", pattern="
                + pattern + ", readOnly=" + readOnly + ", channelStateOptions=" + options + "]";
    }
}
