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

package org.openhab.core.energy.engine.internal;

import static java.util.Objects.requireNonNull;
import static org.hamcrest.CoreMatchers.*;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.common.registry.ProviderChangeListener;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.engine.ActuationSink;
import org.openhab.core.energy.engine.EnergyAlgorithm;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.history.EnergyHistoryService;
import org.openhab.core.energy.level.PlannedLevelPublisher;
import org.openhab.core.energy.level.PlannedLevelSchedule;
import org.openhab.core.energy.level.internal.EnergyPlanCoordinator;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.energy.price.EnergyPriceUnits;
import org.openhab.core.energy.price.PriceDirection;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyParticipantContributor;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemProvider;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataProvider;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.persistence.FilterCriteria;
import org.openhab.core.persistence.HistoricItem;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.test.java.JavaOSGiTest;
import org.openhab.core.types.State;
import org.osgi.framework.Bundle;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.framework.namespace.PackageNamespace;
import org.osgi.framework.wiring.BundleWire;
import org.osgi.framework.wiring.BundleWiring;
import org.osgi.service.cm.Configuration;
import org.osgi.service.cm.ConfigurationAdmin;

/**
 * Runs the energy bundles inside a real OSGi framework.
 * <p>
 * Every unit test exercises one bundle with the next one faked. That leaves the property those tests cannot reach -
 * that the bundles actually meet - resting on the feature file and on reading. This is the process in which they do.
 * <p>
 * <strong>The framework is shared by every test in this class</strong>, so each one tears its own configuration and
 * services down again. Without that they pass or fail depending on the order they run in, which was how this class
 * first behaved.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyOSGiTest extends JavaOSGiTest {

    private static final String ITEMS_BUNDLE = "org.openhab.core.energy.items";
    private static final String AUTOMATION_BUNDLE = "org.openhab.core.energy.automation";
    private static final String METERING_BUNDLE = "org.openhab.core.energy.metering";
    private static final String REST_BUNDLE = "org.openhab.core.io.rest.energy";
    private static final String[] ENERGY_BUNDLES = { "org.openhab.core.energy", "org.openhab.core.energy.engine",
            "org.openhab.core.energy.planning", "org.openhab.core.energy.battery", "org.openhab.core.energy.capacity",
            ITEMS_BUNDLE, AUTOMATION_BUNDLE, METERING_BUNDLE, REST_BUNDLE };

    private static final String PRICE_PID = "org.openhab.core.energy.price";
    private static final String PUBLISH_PROVIDER = "org.openhab.core.energy.publish.internal.EnergyItemProvider";
    private static final String MANAGEMENT_PID = "org.openhab.core.energy";
    private static final String PRICE_ITEM = "SpotPrice";
    private static final String STORE_ID = "itest-store";

    private static final Instant MIDNIGHT = Instant.parse("2026-01-01T00:00:00Z");
    private static final ZoneId HELSINKI = ZoneId.of("Europe/Helsinki");

    private final List<ServiceRegistration<?>> registrations = new ArrayList<>();

    private @NonNullByDefault({}) EnergyPlanCoordinator coordinator;
    private @NonNullByDefault({}) PlannedLevelPublisher levelPlane;
    private @NonNullByDefault({}) ConfigurationAdmin configAdmin;

    @BeforeEach
    public void setUp() throws IOException {
        coordinator = getService(EnergyPlanCoordinator.class);
        levelPlane = getService(PlannedLevelPublisher.class);
        configAdmin = getService(ConfigurationAdmin.class);
        clearConfiguration();
    }

    @AfterEach
    public void tearDown() throws IOException {
        registrations.forEach(ServiceRegistration::unregister);
        registrations.clear();
        clearConfiguration();
        // the next test must start from a coordinator that has nothing to derive from
        waitForAssert(() -> assertThat(coordinator.derive().isEmpty(), is(true)));
        // an empty plan is also what a stale composition without sources gives; the registry has been reset only
        // once it reports that nothing is composed
        EnergyPriceRegistry registry = requireNonNull(getService(EnergyPriceRegistry.class));
        waitForAssert(() -> assertThat(registry.conditions(), hasItem(PricePlaneCondition.COMPOSITION_UNCONFIGURED)));
        ItemRegistry items = requireNonNull(getService(ItemRegistry.class));
        waitForAssert(() -> assertThat(items.get("EnergyEngineStatus"), is(nullValue())));
    }

    /**
     * A bundle that does not resolve cannot be caught by a unit test, because a unit test never asks OSGi to wire it.
     */
    @Test
    public void everyEnergyBundleResolvesAndStarts() {
        for (String symbolicName : ENERGY_BUNDLES) {
            Bundle bundle = requireNonNull(findBundle(symbolicName),
                    "bundle missing from the runtime: " + symbolicName);
            assertThat(symbolicName + " did not reach ACTIVE", bundle.getState(), is(Bundle.ACTIVE));
        }
    }

    /**
     * A module is a bundle of its own that only registers algorithms. Asserted here because it is the one thing a
     * unit test cannot show: that the module resolves against the packages the engine exports and that its
     * components come up on the engine's configuration, which another bundle owns.
     */
    @Test
    public void theModulesAddTheirAlgorithmsToTheEngine() {
        List<String> ids = getServices(EnergyAlgorithm.class, reference -> true).stream().map(EnergyAlgorithm::getId)
                .toList();

        assertThat(ids, hasItems("default-surplus", "controllable-surplus", "mode-level", "batch-window",
                "demand-window", "battery", "capacity-tariff"));
    }

    /**
     * A bundle reaches ACTIVE without any of its components, so each of these three is asked for a service that it
     * registers itself.
     */
    @Test
    public void theAutomationMeteringAndRestBundlesRegisterTheirServices() {
        waitForAssert(() -> assertThat("the script extension of " + AUTOMATION_BUNDLE, servicesOf(AUTOMATION_BUNDLE),
                hasItem("org.openhab.core.automation.module.script.ScriptExtensionProvider")));
        waitForAssert(() -> assertThat("the usage service of " + METERING_BUNDLE, servicesOf(METERING_BUNDLE),
                hasItem("org.openhab.core.energy.metering.MeterUsageService")));
        waitForAssert(() -> assertThat("the REST resource of " + REST_BUNDLE, servicesOf(REST_BUNDLE),
                hasItem("org.openhab.core.io.rest.RESTResource")));
    }

    /**
     * The registry asks every source that is a service while it is one: an add-on's own, the one add-ons and scripts
     * contribute through, and the one that reads the metadata of Items.
     */
    @Test
    public void whatEverySourceDeclaresReachesTheRegistryAndGoesWithIt() {
        EnergyParticipantRegistry participants = requireNonNull(getService(EnergyParticipantRegistry.class));
        EnergyParticipant grid = EnergyProvider.of("itest-grid", "Itest_Grid_Power", ProviderRole.GRID);
        EnergyParticipant solar = EnergyProvider.of("itest-solar", "Itest_Solar_Power", ProviderRole.PV);

        ServiceRegistration<?> source = bundleContext.registerService(EnergyParticipantSource.class,
                sourceOf("itest-source", grid), null);
        assertThat(participants.getParticipant("itest-grid"), is(grid));
        source.unregister();
        assertThat(participants.getParticipant("itest-grid"), is(nullValue()));

        EnergyParticipantContributor contributor = requireNonNull(getService(EnergyParticipantContributor.class));
        contributor.declare("itest", solar);
        assertThat(participants.getParticipant("itest-solar"), is(solar));
        contributor.withdrawAll("itest");
        assertThat(participants.getParticipant("itest-solar"), is(nullValue()));

        MetadataProvider metadata = providerOf(
                new Metadata(new MetadataKey("energy", "Itest_Battery"), "provider", Map.of("role", "battery")));
        ServiceRegistration<?> declared = bundleContext.registerService(MetadataProvider.class, metadata, null);
        waitForAssert(() -> assertThat(participants.getParticipant("Itest_Battery"),
                is(EnergyProvider.of("Itest_Battery", ProviderRole.BATTERY))));
        declared.unregister();
        waitForAssert(() -> assertThat(participants.getParticipants(), is(List.of())));
    }

    /**
     * The engine's own services are reachable through the registry rather than merely constructible.
     */
    @Test
    public void theEngineRegistersItsServices() {
        assertThat(coordinator, is(notNullValue()));
        assertThat(levelPlane, is(notNullValue()));
    }

    /**
     * Without a composition the registry has nothing to build an effective price out of, and the coordinator says so
     * rather than inventing one. Asserted because it is the state a fresh installation is actually in: core ships no
     * composition, so installing a price source is not by itself a working configuration.
     */
    @Test
    public void anInstalledSourceWithoutACompositionDerivesNothingAndSaysSo() {
        register(spotSource(10, 20, 30, 40), EnergyPriceSource.class.getName());

        waitForAssert(() -> assertThat(coordinator.derive().isEmpty(), is(true)));
        assertThat(coordinator.getConditions().toString(), containsString("PRICE_COMPOSITION_FAILED"));
    }

    /**
     * A source registered by one bundle is consumed by a registry in another and comes out the far end as a level
     * plan. The only connection between the source and the coordinator is the OSGi service registry.
     */
    @Test
    public void aPriceSourceRegisteredAsAnOsgiServiceBecomesALevelPlan() throws IOException {
        composePriceFrom("spot");
        register(spotSource(10, 20, 30, 40), EnergyPriceSource.class.getName());

        waitForAssert(() -> {
            Optional<PlannedLevelSchedule> plan = coordinator.derive();
            assertThat("the coordinator never saw the registered source; it reports " + coordinator.getConditions(),
                    plan.isPresent(), is(true));
            assertThat(plan.get().size(), is(4));
        });

        assertThat("the plane did not receive the derived plan", levelPlane.getPlan().size(), is(4));
    }

    /**
     * The whole chain, with no bundle stood in for: an Item's future prices sitting in a persistence service, read by
     * the items bundle's Item-backed source, composed by the registry in the engine bundle, and installed as
     * a level plan on the level plane.
     * <p>
     * The persistence service is a test implementation because core ships no store - rrd4j and InfluxDB live in
     * openhab-addons - but it is a real {@link QueryablePersistenceService} found through the real
     * {@code PersistenceServiceRegistry}, which is the extension point an actual store plugs into.
     */
    @Test
    public void anItemInPersistenceBecomesALevelPlanThroughTheSeriesBundle() throws IOException {
        register(new FuturePriceStore(),
                new String[] { PersistenceService.class.getName(), QueryablePersistenceService.class.getName() });
        configureGridPriceSource();
        composePriceFrom("spot");

        waitForAssert(() -> {
            Optional<PlannedLevelSchedule> plan = coordinator.derive();
            assertThat("the Item never reached the level plane; the coordinator reports " + coordinator.getConditions(),
                    plan.isPresent(), is(true));
            assertThat(plan.get().size(), is(greaterThan(0)));
        });

        assertThat(levelPlane.getPlan().size(), is(greaterThan(0)));
    }

    /**
     * The no-write invariant, asserted against the running framework rather than against the source.
     * <p>
     * The engine is not merely disciplined about not writing to an Item - OSGi has not wired it to the package that
     * builds Item events, so there is no call it could make. The items bundle is wired to exactly that package,
     * which is what makes the contrast meaningful: this is a real boundary, not an absence of code.
     */
    @Test
    public void theEngineIsNotEvenWiredToThePackageThatWritesItems() {
        assertThat("the model bundle is wired to the Item event package", wiredToItemEvents("org.openhab.core.energy"),
                is(false));
        assertThat("the engine is wired to the Item event package", wiredToItemEvents("org.openhab.core.energy.engine"),
                is(false));
        assertThat("the items bundle should be the one that may write and command", wiredToItemEvents(ITEMS_BUNDLE),
                is(true));
    }

    /**
     * The opt-in publishing companion actually contributes its Items to core's registry once the operator enables it.
     * Registering an {@code ItemProvider} is one thing; core picking it up is another, and only a framework can show
     * the second.
     */
    @Test
    public void thePublishingCompanionContributesItsItemsToTheRegistry() throws IOException {
        ItemRegistry items = requireNonNull(getService(ItemRegistry.class));
        assertThat(items, is(notNullValue()));

        update(MANAGEMENT_PID, "publishItems", true);

        waitForAssert(() -> {
            List<String> names = new ArrayList<>();
            items.getAll().forEach(item -> names.add(item.getName()));
            assertThat(names, hasItem("EnergyEngineStatus"));
            assertThat(names, hasItem("EnergyCurrentLevel"));
        });
    }

    /**
     * A fresh install must not add Items to the operator's model: the status Items appear only once enabled.
     */
    @Test
    public void thePublishingCompanionContributesNothingByDefault() {
        ItemRegistry items = requireNonNull(getService(ItemRegistry.class));
        assertThat(items, is(notNullValue()));
        assertThat(requireNonNull(findBundle(ITEMS_BUNDLE)).getState(), is(Bundle.ACTIVE));

        // absence cannot be waited for: wait until the provider is registered, which is when it would have published
        waitForAssert(() -> assertThat(
                getService(ItemProvider.class,
                        reference -> PUBLISH_PROVIDER.equals(reference.getProperty("component.name"))),
                is(notNullValue())));

        assertThat(items.get("EnergyEngineStatus"), is(nullValue()));
        assertThat(items.get("EnergyCurrentLevel"), is(nullValue()));
    }

    /**
     * The items bundle is wired to the persistence registry and the participant registry, so its service is there.
     */
    @Test
    public void theHistoryServiceIsRegistered() {
        waitForAssert(() -> assertThat(getService(EnergyHistoryService.class), is(notNullValue())));
    }

    /**
     * The engine starts observing: a fresh install must not write to a device before the operator says so.
     */
    @Test
    public void theEngineStartsInShadowMode() {
        EnergyEngineStatus status = requireNonNull(getService(EnergyEngineStatus.class));
        assertThat(status.isShadow(), is(true));
        assertThat(status.isStopped(), is(false));
    }

    /**
     * Installing the Item sink does not put it in charge: the engine selects a sink only by the name it is given.
     */
    @Test
    public void theItemSinkIsInstalledAndCarriesItsId() {
        List<String> ids = new ArrayList<>();
        getServices(ActuationSink.class, reference -> true).forEach(sink -> ids.add(sink.getId()));
        assertThat("the Item actuation sink is not registered", ids, hasItem("item"));
    }

    private boolean wiredToItemEvents(String symbolicName) {
        Bundle bundle = requireNonNull(findBundle(symbolicName), "bundle missing from the runtime: " + symbolicName);
        BundleWiring wiring = bundle.adapt(BundleWiring.class);
        for (BundleWire wire : wiring.getRequiredWires(PackageNamespace.PACKAGE_NAMESPACE)) {
            if ("org.openhab.core.items.events"
                    .equals(wire.getCapability().getAttributes().get(PackageNamespace.PACKAGE_NAMESPACE))) {
                return true;
            }
        }
        return false;
    }

    /** Returns the names of the interfaces the bundle has registered services under. */
    private List<String> servicesOf(String symbolicName) {
        Bundle bundle = requireNonNull(findBundle(symbolicName), "bundle missing from the runtime: " + symbolicName);
        List<String> names = new ArrayList<>();
        ServiceReference<?>[] references = bundle.getRegisteredServices();
        if (references != null) {
            for (ServiceReference<?> reference : references) {
                if (reference.getProperty(Constants.OBJECTCLASS) instanceof String[] interfaces) {
                    names.addAll(List.of(interfaces));
                }
            }
        }
        return names;
    }

    private void register(Object service, String interfaceName) {
        registrations.add(registerService(service, interfaceName));
    }

    private void register(Object service, String[] interfaceNames) {
        registrations.add(registerService(service, interfaceNames, new Hashtable<>()));
    }

    private void composePriceFrom(String components) throws IOException {
        update(PRICE_PID, "components", components);
    }

    private void configureGridPriceSource() throws IOException {
        Configuration configuration = configAdmin.getConfiguration(PRICE_PID, null);
        Dictionary<String, Object> properties = current(configuration);
        properties.put("item", PRICE_ITEM);
        properties.put("persistenceService", STORE_ID);
        properties.put("currency", "EUR");
        properties.put("marketZone", "Europe/Helsinki");
        properties.put("horizonHours", 24);
        properties.put("role", "SPOT");
        configuration.update(properties);
    }

    private void update(String pid, String key, Object value) throws IOException {
        Configuration configuration = configAdmin.getConfiguration(pid, null);
        Dictionary<String, Object> properties = current(configuration);
        properties.put(key, value);
        configuration.update(properties);
    }

    private static Dictionary<String, Object> current(Configuration configuration) {
        Dictionary<String, Object> properties = new Hashtable<>();
        Dictionary<String, Object> existing = configuration.getProperties();
        if (existing != null) {
            for (String key : Collections.list(existing.keys())) {
                if (!Constants.SERVICE_PID.equals(key)) {
                    properties.put(key, existing.get(key));
                }
            }
        }
        return properties;
    }

    private void clearConfiguration() throws IOException {
        configAdmin.getConfiguration(PRICE_PID, null).delete();
        configAdmin.getConfiguration(MANAGEMENT_PID, null).delete();
    }

    private EnergyPriceSource spotSource(double... values) {
        EnergyPriceSeries series = EnergyPriceSeries.of(MIDNIGHT, Duration.ofHours(1), EnergyPriceUnits.currency("EUR"),
                EnergyPriceUnits.defaultEnergyUnit(), HELSINKI, PriceDirection.CONSUMPTION, values);
        return new EnergyPriceSource() {
            @Override
            public String getSourceId() {
                return "itest-spot";
            }

            @Override
            public PriceRole getRole() {
                return PriceRole.SPOT;
            }

            @Override
            public Optional<EnergyPriceSeries> getSeries() {
                return Optional.of(series);
            }
        };
    }

    private static EnergyParticipantSource sourceOf(String sourceId, EnergyParticipant participant) {
        DeclarationSnapshot snapshot = new DeclarationSnapshot(List.of(participant), Map.of());
        return new EnergyParticipantSource() {
            @Override
            public String getSourceId() {
                return sourceId;
            }

            @Override
            public DeclarationSnapshot getSnapshot() {
                return snapshot;
            }
        };
    }

    private static MetadataProvider providerOf(Metadata metadata) {
        return new MetadataProvider() {
            @Override
            public Collection<Metadata> getAll() {
                return List.of(metadata);
            }

            @Override
            public void addProviderChangeListener(ProviderChangeListener<Metadata> listener) {
            }

            @Override
            public void removeProviderChangeListener(ProviderChangeListener<Metadata> listener) {
            }
        };
    }

    private @Nullable Bundle findBundle(String symbolicName) {
        for (Bundle bundle : bundleContext.getBundles()) {
            if (symbolicName.equals(bundle.getSymbolicName())) {
                return bundle;
            }
        }
        return null;
    }

    /**
     * Answers a price for each of the next 24 whole hours. Ascending order and at least two entries are what the
     * reader needs to work a slot width out of.
     */
    private static final class FuturePriceStore implements QueryablePersistenceService {

        @Override
        public String getId() {
            return STORE_ID;
        }

        @Override
        public String getLabel(@Nullable Locale locale) {
            return "Integration test store";
        }

        @Override
        public void store(Item item) {
        }

        @Override
        public void store(Item item, @Nullable String alias) {
        }

        @Override
        public Iterable<HistoricItem> query(FilterCriteria filter) {
            if (!PRICE_ITEM.equals(filter.getItemName())) {
                return List.of();
            }
            ZonedDateTime start = ZonedDateTime.now().truncatedTo(ChronoUnit.HOURS).plusHours(1);
            List<HistoricItem> entries = new ArrayList<>();
            for (int hour = 0; hour < 24; hour++) {
                entries.add(new Entry(start.plusHours(hour), new DecimalType(10 + hour)));
            }
            return entries;
        }

        private record Entry(ZonedDateTime timestamp, State state) implements HistoricItem {

            @Override
            public ZonedDateTime getTimestamp() {
                return timestamp;
            }

            @Override
            public State getState() {
                return state;
            }

            @Override
            public String getName() {
                return PRICE_ITEM;
            }
        }
    }
}
