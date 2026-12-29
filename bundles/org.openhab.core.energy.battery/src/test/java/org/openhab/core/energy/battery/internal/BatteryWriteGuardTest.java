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
package org.openhab.core.energy.battery.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.openhab.core.energy.engine.internal.EngineTestFixtures.T0;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.engine.support.BatterySettings;

/**
 * What is worth writing to a battery, and when.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class BatteryWriteGuardTest {

    private final BatterySettings settings = BatterySettings
            .fromProperties(Map.of("batterySetpointStep", "100", "batterySetpointInterval", "30"));
    private final BatteryWriteGuard guard = new BatteryWriteGuard();

    private static BatteryPlanner.Plan plan(double watts) {
        return new BatteryPlanner.Plan(watts, "test", false);
    }

    private static BatteryPlanner.Plan protection(double watts) {
        return new BatteryPlanner.Plan(watts, "test", true);
    }

    private static BatteryPlanner.Plan cappedCharge(double watts) {
        return new BatteryPlanner.Plan(watts, "test", true, false, true, 5000, false);
    }

    private static Instant after(int seconds) {
        return T0.plus(Duration.ofSeconds(seconds));
    }

    @Test
    public void theFirstSetpointIsSent() {
        assertThat(guard.admit("b", plan(1500), T0, settings).isPresent(), is(true));
    }

    @Test
    public void aChangeSmallerThanTheStepIsHeldBack() {
        guard.admit("b", plan(1500), T0, settings);

        assertThat(guard.admit("b", plan(1580), after(60), settings).isPresent(), is(false));
        assertThat(guard.admit("b", plan(1420), after(60), settings).isPresent(), is(false));
        assertThat(guard.admit("b", plan(1600), after(60), settings).isPresent(), is(true));
    }

    @Test
    public void smallChangesAddUpAgainstWhatWasLastSentNotWhatWasLastSeen() {
        guard.admit("b", plan(1000), T0, settings);

        assertThat(guard.admit("b", plan(1060), after(60), settings).isPresent(), is(false));
        assertThat(guard.admit("b", plan(1120), after(120), settings).isPresent(), is(true));
    }

    @Test
    public void aChangeBeforeTheIntervalIsUpIsHeldBack() {
        guard.admit("b", plan(1000), T0, settings);

        assertThat(guard.admit("b", plan(3000), after(29), settings).isPresent(), is(false));
        assertThat(guard.admit("b", plan(3000), after(30), settings).isPresent(), is(true));
    }

    @Test
    public void aProtectionGoesThroughAtOnceButOnlyIfItChangesSomething() {
        guard.admit("b", plan(-2000), T0, settings);

        assertThat(guard.admit("b", protection(0), after(1), settings).isPresent(), is(true));
        assertThat(guard.admit("b", protection(0), after(2), settings).isPresent(), is(false));
    }

    @Test
    public void aCappedChargeComesDownAtOnceAndGoesUpLikeAnyOtherChange() {
        guard.admit("b", plan(3000), T0, settings);

        assertThat(guard.admit("b", cappedCharge(2960), after(1), settings).isPresent(), is(true));
        assertThat(guard.admit("b", cappedCharge(3000), after(2), settings).isPresent(), is(false));
        assertThat(guard.admit("b", cappedCharge(3500), after(3), settings).isPresent(), is(false));
        assertThat(guard.admit("b", cappedCharge(3500), after(31), settings).isPresent(), is(true));
    }

    @Test
    public void aSetpointTheItemNeverShowedIsSentAgainOnceTheIntervalIsUp() {
        guard.admit("b", plan(-2000), T0, settings);

        guard.observe("b", OptionalDouble.of(0), after(29), settings);
        assertThat(guard.admit("b", plan(-2000), after(29), settings).isPresent(), is(false));
        guard.observe("b", OptionalDouble.of(0), after(30), settings);
        assertThat(guard.admit("b", plan(-2000), after(30), settings).isPresent(), is(true));
        // and not in every cycle after that
        guard.observe("b", OptionalDouble.of(0), after(45), settings);
        assertThat(guard.admit("b", plan(-2000), after(45), settings).isPresent(), is(false));
    }

    @Test
    public void onlyAPlanThatHasNotChangedIsARepetition() {
        guard.admit("b", protection(0), T0, settings);

        guard.observe("b", OptionalDouble.of(3000), after(30), settings);
        assertThat(guard.admit("b", protection(0), after(30), settings).orElseThrow().repeated(), is(true));
        guard.observe("b", OptionalDouble.of(3000), after(60), settings);
        assertThat(guard.admit("b", protection(-500), after(60), settings).orElseThrow().repeated(), is(false));
    }

    private boolean sentForFuse(double watts, double running, boolean otherPending, int seconds) {
        return guard.admitForFuse("b", protection(watts), running, otherPending, after(seconds), settings).isPresent();
    }

    @Test
    public void whatTheFuseNeedsIsSentAgainOnlyWhenTheAnswerOfTheDeviceWasReplaced() {
        guard.admit("b", plan(-3000), T0, settings);
        // that one may have lost to an override
        assertThat(sentForFuse(-3000, 0, false, 1), is(true));
        // the device clamps it
        guard.observe("b", OptionalDouble.of(-2500), after(2), settings);
        assertThat(sentForFuse(-3000, -2500, false, 2), is(false));
        guard.observe("b", OptionalDouble.of(-1000), after(3), settings);
        assertThat(sentForFuse(-3000, -1000, false, 3), is(true));
        guard.observe("b", OptionalDouble.of(-2500), after(4), settings);
        assertThat(sentForFuse(-3000, -2500, false, 32), is(false));
        assertThat(sentForFuse(-3000, -2500, false, 33), is(true));
        assertThat("a new plan does not wait", sentForFuse(-3200, -2500, false, 34), is(true));
    }

    @Test
    public void whatTheFuseNeedsIsSentAgainWhenAnotherCommandMayHaveHeldItBack() {
        assertThat(sentForFuse(-3000, 0, true, 0), is(true));
        guard.observe("b", OptionalDouble.of(0), after(1), settings);

        assertThat(sentForFuse(-3000, 0, false, 1), is(true));
    }

    @Test
    public void aPlanTheItemAlreadyShowsIsNotSent() {
        guard.admit("b", plan(-2000), T0, settings);

        guard.observe("b", OptionalDouble.of(0), after(30), settings);

        assertThat(guard.admit("b", plan(0), after(30), settings).isPresent(), is(false));
        assertThat(guard.lastWatts("b"), is(0.0));
    }

    @Test
    public void anItemThatSaysNothingAnyMoreCausesNoRepetition() {
        guard.admit("b", plan(-2000), T0, settings);
        guard.observe("b", OptionalDouble.of(0), after(30), settings);

        guard.observe("b", OptionalDouble.empty(), after(45), settings);

        assertThat(guard.admit("b", plan(-2000), after(45), settings).isPresent(), is(false));
    }

    @Test
    public void anItemThatShowsTheSetpointWithinAStepChangesNothing() {
        guard.admit("b", plan(-2000), T0, settings);

        guard.observe("b", OptionalDouble.of(-1950), after(60), settings);

        assertThat(guard.admit("b", plan(-2000), after(60), settings).isPresent(), is(false));
        assertThat(guard.lastWatts("b"), is(-2000.0));
    }

    @Test
    public void aNeutralTheItemNeverShowedIsNoLongerTakenAsSent() {
        guard.admit("b", plan(-2000), T0, settings);
        guard.sentNeutral("b", after(60));

        guard.observe("b", OptionalDouble.of(-2000), after(70), settings);
        assertThat(guard.isNeutral("b"), is(true));
        guard.observe("b", OptionalDouble.of(-2000), after(90), settings);
        assertThat(guard.isNeutral("b"), is(false));
    }

    @Test
    public void aBatteryNothingWasSentToIsNotGivenAMemoryByItsItem() {
        guard.observe("b", OptionalDouble.of(-2000), T0, settings);

        assertThat(guard.lastWatts("b"), is(nullValue()));
    }

    @Test
    public void everyBatteryIsTimedOnItsOwn() {
        guard.admit("a", plan(1000), T0, settings);

        assertThat(guard.admit("b", plan(1000), after(1), settings).isPresent(), is(true));
    }

    @Test
    public void aClockThatWentBackwardsDoesNotFreezeTheBattery() {
        guard.admit("b", plan(1000), after(600), settings);

        assertThat(guard.admit("b", plan(3000), T0, settings).isPresent(), is(true));
    }

    @Test
    public void forgottenBatteriesAreTimedAfresh() {
        guard.admit("b", plan(1000), T0, settings);
        guard.retain(Set.of());

        assertThat(guard.admit("b", plan(1010), after(1), settings).isPresent(), is(true));
    }

    @Test
    public void neutralIsRememberedAsWhatWasLastSent() {
        guard.sentNeutral("b", T0);

        assertThat(guard.isNeutral("b"), is(true));
        guard.admit("b", plan(500), after(60), settings);
        assertThat(guard.isNeutral("b"), is(false));
    }
}
