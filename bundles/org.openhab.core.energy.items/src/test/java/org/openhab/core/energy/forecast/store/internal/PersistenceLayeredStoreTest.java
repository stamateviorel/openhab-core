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
package org.openhab.core.energy.forecast.store.internal;

import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.forecast.ForecastPlaneCondition;
import org.openhab.core.energy.forecast.ForecastRole;
import org.openhab.core.energy.forecast.ForecastSeries;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.ModifiablePersistenceService;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;

/**
 * _Layered prediction series_ end to end: a baseline pre-filled, a forecast refining the days it covers, a cap written
 * onto today, and the collision the requirement leaves open - all against a persistence service that behaves the way
 * the interface says one does.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PersistenceLayeredStoreTest {

    private static final String ITEM = "PV_Forecast";
    private static final String CAP_ITEM = "PV_Forecast_Cap";
    private static final Instant NOW = StoreFixtures.DAY_START.plus(Duration.ofHours(6));

    private final StoreFixtures.InMemoryPersistence persistence = new StoreFixtures.InMemoryPersistence();
    private final ItemRegistry items = StoreFixtures.itemRegistry(ITEM, CAP_ITEM);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private PersistenceLayeredStore store(Map<String, Object> configuration) {
        return new PersistenceLayeredStore(items, new StoreFixtures.FakeServiceRegistry(persistence), clock,
                configuration);
    }

    /**
     * _PV baseline refined by forecast_: the baseline covers the whole day, the forecast covers three hours of it, and
     * the hours it does not cover keep the baseline.
     */
    @Test
    public void aForecastOverwritesTheHoursItCoversAndTheRestKeepsTheBaseline() {
        PersistenceLayeredStore store = store(Map.of());
        store.apply(ITEM, SeriesLayer.BASELINE, StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 0, 0, 0,
                0, 0, 0, 0, 0, 500, 1500, 2000, 2200, 2200, 2000, 1500, 500, 0, 0, 0, 0, 0, 0, 0, 0));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 11, 4000, 4200, 4100));

        assertThat(report.written(), is(3));
        assertThat("nothing was appended: the same timestamps were replaced", persistence.size(ITEM), is(24));
        assertThat(watts(hour(11)), is(4000.0));
        assertThat(watts(hour(12)), is(4200.0));
        assertThat("an hour the forecast did not cover still carries the baseline", watts(hour(9)), is(1500.0));
        assertThat(watts(hour(20)), is(0.0));
    }

    /**
     * _Hard generation cap written into today_: under the literal-words policy the cap is written straight onto the
     * affected entries, which is what makes it visible to everything that reads the prediction. Asked for explicitly,
     * because keeping caps apart is the shipped default.
     */
    @Test
    public void aCapIsWrittenOntoTheAffectedEntriesOfToday() {
        PersistenceLayeredStore store = store(Map.of("writePolicy", "fresh-overwrites-old"));
        store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 11, 4000, 4200, 4100));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500, 2500));

        assertThat(report.written(), is(2));
        assertThat(watts(hour(11)), is(4000.0));
        assertThat(watts(hour(12)), is(2500.0));
        assertThat(watts(hour(13)), is(2500.0));
    }

    /**
     * <strong>The collision, end to end.</strong> Under the requirement's own literal words the newest write wins and
     * the report says a cap was overwritten. This is no longer what an unconfigured site gets - keeping caps apart is
     * the default - so the policy is named here rather than inherited.
     */
    @Test
    public void aRefreshAfterACapErasesItAndTheReportSaysSo() {
        PersistenceLayeredStore store = store(Map.of("writePolicy", "fresh-overwrites-old"));
        store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 4200));

        assertThat(watts(hour(12)), is(4200.0));
        assertThat(report.collisions(), contains(hour(12)));
        assertThat(report.conditions(), hasItem(ForecastPlaneCondition.CAP_OVERWRITTEN_BY_REFRESH));
    }

    /**
     * The same site with the re-applying policy keeps the cap, because the cap is written again on top of the refresh.
     */
    @Test
    public void theReapplyingPolicyKeepsTheCapThroughARefresh() {
        PersistenceLayeredStore store = store(Map.of("writePolicy", "reapply-caps"));
        store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500));

        store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 4200));

        assertThat(watts(hour(12)), is(2500.0));
    }

    /**
     * The layer-order policy refuses the refresh where the cap outranks it, and the stored value never changes.
     */
    @Test
    public void theLayerOrderPolicyRefusesTheRefreshWhereTheCapOutranksIt() {
        PersistenceLayeredStore store = store(
                Map.of("writePolicy", "writer-precedence", "layerPrecedence", List.of("forecast=10", "cap=20")));
        store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 4200));

        assertThat(report.written(), is(0));
        assertThat(report.refused(), is(1));
        assertThat(watts(hour(12)), is(2500.0));
    }

    /**
     * The read-time policy keeps the cap out of the prediction entirely and applies it when the series is read, which
     * is the one option that needs nothing to be remembered about who wrote what.
     */
    @Test
    public void theReadTimePolicyKeepsTheCapInItsOwnSeriesAndAppliesItOnRead() {
        PersistenceLayeredStore store = store(
                Map.of("writePolicy", "cap-at-read-time", "capSeries", List.of(ITEM + "=" + CAP_ITEM)));
        store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 11, 4000, 4200, 4100, 3000));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500, 2500));

        assertThat(report.written(), is(0));
        assertThat(report.constrained(), is(2));
        assertThat("the prediction still holds what was predicted", watts(hour(12)), is(4200.0));

        ForecastSeries effective = store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START,
                StoreFixtures.DAY_START.plus(Duration.ofDays(1))).orElseThrow();

        assertThat("and a reader sees the capped value", effective.valueAt(hour(12)).getAsDouble(), is(2500.0));
        assertThat(effective.valueAt(hour(11)).getAsDouble(), is(4000.0));
        assertThat("an hour the cap does not cover is untouched", effective.valueAt(hour(14)).getAsDouble(),
                is(3000.0));
    }

    /**
     * A site that configures nothing keeps caps apart, so a refresh cannot erase one. Pinned
     * because it is a shipped default, and because it carries a consequence worth seeing - a site that writes caps
     * without naming a series to keep them in is now told so, by the test below.
     */
    @Test
    public void aSiteThatConfiguresNothingKeepsCapsApart() {
        PersistenceLayeredStore store = store(Map.of("capSeries", List.of(ITEM + "=" + CAP_ITEM)));
        store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 4200));

        assertThat(report.conditions(), not(hasItem(ForecastPlaneCondition.CAP_OVERWRITTEN_BY_REFRESH)));
    }

    /**
     * A site that chose to keep caps apart and named nowhere to keep them is told, rather than having its cap dropped
     * quietly.
     */
    @Test
    public void keepingCapsApartWithNoConstraintSeriesIsReported() {
        PersistenceLayeredStore store = store(Map.of("writePolicy", "cap-at-read-time"));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.CAP,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 12, 2500));

        assertThat(report.storedAnything(), is(false));
        assertThat(report.conditions(), hasItem(ForecastPlaneCondition.CAP_SERIES_UNCONFIGURED));
    }

    /**
     * <strong>The feasibility dependency, enforced.</strong> A layered series needs a persistence service that can
     * change what it stored; a site pointed at one that cannot is refused and told, rather than given a series that
     * silently only ever appends.
     */
    @Test
    public void aPersistenceServiceThatCannotModifyIsRefused() {
        PersistenceLayeredStore store = new PersistenceLayeredStore(items,
                new StoreFixtures.FakeServiceRegistry(new StoreFixtures.AppendOnlyPersistence()), clock, Map.of());

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1000, 2000));

        assertThat(report.storedAnything(), is(false));
        assertThat(report.conditions(), contains(ForecastPlaneCondition.PERSISTENCE_NOT_MODIFIABLE));
        assertThat(store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START, NOW),
                is(java.util.Optional.empty()));
    }

    /**
     * Reading only needs a service that answers queries: one that cannot modify still gives its series back, and a
     * write to it is refused as before.
     */
    @Test
    public void aSeriesIsReadFromAServiceThatCanOnlyBeQueried() {
        Item item = new org.openhab.core.library.items.NumberItem(ITEM);
        for (int h = 10; h < 13; h++) {
            persistence.store(item, hour(h).atZone(ZoneOffset.UTC), new QuantityType<>(h * 100, Units.WATT));
        }
        QueryablePersistenceService queryOnly = mock(QueryablePersistenceService.class);
        when(queryOnly.getId()).thenReturn("queryonly");
        when(queryOnly.query(any(FilterCriteria.class)))
                .thenAnswer(invocation -> persistence.query(invocation.getArgument(0)));
        PersistenceLayeredStore store = new PersistenceLayeredStore(items,
                new StoreFixtures.FakeServiceRegistry(queryOnly), clock, Map.of());

        ForecastSeries read = store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START,
                StoreFixtures.DAY_START.plus(Duration.ofDays(1))).orElseThrow();

        assertThat(read.size(), is(3));
        assertThat(read.valueAt(hour(11)).getAsDouble(), is(1100.0));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1000, 2000));

        assertThat(report.storedAnything(), is(false));
        assertThat(report.conditions(), contains(ForecastPlaneCondition.PERSISTENCE_NOT_MODIFIABLE));
    }

    /**
     * At startup the configured service can register after the first write; that is reported as not running, not as
     * a service that cannot modify.
     */
    @Test
    public void aPersistenceServiceNotRunningYetIsNotCalledUnmodifiable() {
        PersistenceLayeredStore store = new PersistenceLayeredStore(items, new StoreFixtures.FakeServiceRegistry(null),
                clock, Map.of("persistenceService", "influxdb"));

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1000, 2000));

        assertThat(report.storedAnything(), is(false));
        assertThat(report.conditions(), contains(ForecastPlaneCondition.PERSISTENCE_UNAVAILABLE));
    }

    /**
     * A prediction series pointed at an Item that does not exist writes nothing and says which condition it is, since
     * an unresolved name and a broken service are different problems with different fixes.
     */
    @Test
    public void anItemThatDoesNotExistIsReportedRatherThanCreated() {
        PersistenceLayeredStore store = store(Map.of());

        LayeredWriteReport report = store.apply("Not_An_Item", SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1000, 2000));

        assertThat(report.storedAnything(), is(false));
        assertThat(report.conditions(), contains(ForecastPlaneCondition.ITEM_UNRESOLVED));
        assertThat(persistence.size("Not_An_Item"), is(0));
    }

    /**
     * Reading gives back slots rather than points: each stored value applies until the next one, which is the same
     * left-hold rule every calculation in the framework uses.
     */
    @Test
    public void aStoredSeriesIsReadBackAsSlotsThatHoldUntilTheNextEntry() {
        PersistenceLayeredStore store = store(Map.of());
        store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 10, 1000, 2000, 3000));

        ForecastSeries read = store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START,
                StoreFixtures.DAY_START.plus(Duration.ofDays(1))).orElseThrow();

        assertThat(read.size(), is(3));
        assertThat(read.slotAt(0).duration(), is(Duration.ofHours(1)));
        assertThat(read.unit(), is(Units.WATT));
        assertThat(read.role(), is(ForecastRole.SOLAR_PRODUCTION));
        assertThat("the last entry's width is not stored anywhere, so it takes the one before it",
                read.slotAt(2).duration(), is(Duration.ofHours(1)));
        assertThat(read.valueAt(hour(11)).getAsDouble(), is(2000.0));
    }

    /**
     * _Forecast source fails_, in storage: nothing at all arrives, and everything that was there is still there.
     */
    @Test
    public void aBaselineOutlivesAForecastThatNeverComes() {
        PersistenceLayeredStore store = store(Map.of());
        store.apply(ITEM, SeriesLayer.BASELINE, StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 0, 0, 0,
                0, 0, 0, 0, 0, 500, 1500, 2000, 2200, 2200, 2000, 1500, 500, 0, 0, 0, 0, 0, 0, 0, 0));

        ForecastSeries read = store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START,
                StoreFixtures.DAY_START.plus(Duration.ofDays(1))).orElseThrow();

        assertThat(read.size(), is(24));
        assertThat(read.valueAt(hour(12)).getAsDouble(), is(2200.0));
    }

    @Test
    public void aForecastABindingPersistsItselfIsAsOldAsTheItemsLastUpdate() {
        org.openhab.core.library.items.NumberItem item = new org.openhab.core.library.items.NumberItem(ITEM);
        item.setState(new org.openhab.core.library.types.DecimalType(0));
        org.mockito.Mockito.when(items.get(ITEM)).thenReturn(item);
        for (int h = 8; h < 12; h++) {
            persistence.store(item, hour(h).atZone(ZoneOffset.UTC),
                    new org.openhab.core.library.types.DecimalType(1000));
        }
        PersistenceLayeredStore store = store(Map.of());

        ForecastSeries read = store.read(ITEM, ForecastRole.SOLAR_PRODUCTION, StoreFixtures.DAY_START,
                StoreFixtures.DAY_START.plus(Duration.ofDays(1))).orElseThrow();

        assertThat(read.generatedAt(), is(java.util.Objects.requireNonNull(item.getLastStateUpdate()).toInstant()));
    }

    private static Instant hour(int hour) {
        return StoreFixtures.DAY_START.plus(Duration.ofHours(hour));
    }

    private double watts(Instant timestamp) {
        org.openhab.core.types.State state = persistence.valueAt(ITEM, timestamp);
        assertThat("nothing is stored at " + timestamp, state, is(notNullValue()));
        return ((QuantityType<?>) Objects.requireNonNull(state)).doubleValue();
    }

    @Test
    public void theLedgerForgetsEntriesOlderThanItsRetention() {
        Instant[] now = { StoreFixtures.DAY_START };
        Clock moving = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.@org.eclipse.jdt.annotation.Nullable ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now[0];
            }
        };
        PersistenceLayeredStore store = new PersistenceLayeredStore(items,
                new StoreFixtures.FakeServiceRegistry(persistence), moving, Map.of());
        store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1, 2, 3, 4));
        assertThat(store.rememberedCount(ITEM), is(4));

        now[0] = now[0].plus(PersistenceLayeredStore.LEDGER_RETENTION).plus(Duration.ofDays(2));
        store.apply(ITEM, SeriesLayer.FORECAST,
                StoreFixtures.hourlyFrom(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 16 * 24, 9));

        assertThat("the four entries of two weeks ago were forgotten", store.rememberedCount(ITEM), is(1));
    }

    @Test
    public void aFailingPersistenceServiceDoesNotThrowOutOfTheWrite() {
        ModifiablePersistenceService failing = mock(ModifiablePersistenceService.class);
        when(failing.getId()).thenReturn("failing");
        doThrow(new IllegalStateException("disk full")).when(failing).store(any(Item.class), any(ZonedDateTime.class),
                any(State.class));
        PersistenceLayeredStore store = new PersistenceLayeredStore(items,
                new StoreFixtures.FakeServiceRegistry(failing), clock, Map.of());

        LayeredWriteReport report = store.apply(ITEM, SeriesLayer.BASELINE,
                StoreFixtures.hourly(ForecastRole.SOLAR_PRODUCTION, Units.WATT, 1, 2, 3));

        assertThat(report.written(), is(0));
        assertThat(store.rememberedCount(ITEM), is(0));
    }

    /** A past day is read back from storage with the value in force at its start, an odd-minute point and all. */
    @Test
    public void aPastRangeIsReadBackFromStorage() {
        PersistenceLayeredStore store = store(Map.of("series", java.util.List.of("solar-production=" + ITEM)));
        Instant midnight = Instant.parse("2026-12-10T23:00:00Z");
        double[] watts = { 0, 0, 0, 0, 0, 0, 0, 0, 0, 79, 1264, 2471, 6768, 8226, 4169, 1483, 865, 157, 0, 0, 0, 0, 0,
                0 };
        org.openhab.core.items.Item item = new org.openhab.core.library.items.NumberItem(ITEM);
        for (int i = 0; i < watts.length; i++) {
            persistence.store(item,
                    java.time.ZonedDateTime.ofInstant(midnight.plus(Duration.ofHours(i)), ZoneOffset.UTC),
                    new QuantityType<>(watts[i], Units.WATT));
        }
        persistence.store(item,
                java.time.ZonedDateTime.ofInstant(Instant.parse("2026-12-11T16:05:00.747Z"), ZoneOffset.UTC),
                new QuantityType<>(157, Units.WATT));

        java.util.Optional<ForecastSeries> read = store.readConfigured(ForecastRole.SOLAR_PRODUCTION, midnight,
                midnight.plus(Duration.ofDays(1)));

        assertThat(read.isPresent(), is(true));
        assertThat(read.get().size(), is(25));
    }
}
