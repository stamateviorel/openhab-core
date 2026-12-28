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
package org.openhab.core.io.rest.energy.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openhab.core.config.core.status.ConfigStatusInfo;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusService;
import org.openhab.core.energy.ControlAction;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.ProviderRole;
import org.openhab.core.energy.SimpleProfile;
import org.openhab.core.energy.engine.AlgorithmInfo;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.engine.EnergyEngineStatus.LastCycle;
import org.openhab.core.energy.engine.EnergyPlanService;
import org.openhab.core.energy.engine.OverrideInfo;
import org.openhab.core.energy.engine.dto.EnergyPlanDTO;
import org.openhab.core.energy.events.dto.EnergyCycleDTO;
import org.openhab.core.energy.events.dto.EnergyDecisionDTO;
import org.openhab.core.energy.events.dto.SolarForecastDTO;
import org.openhab.core.energy.events.dto.StaleReadingDTO;
import org.openhab.core.energy.history.dto.EnergyHistoryDTO;
import org.openhab.core.energy.history.internal.EnergyHistoryServiceImpl;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.items.GroupItem;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.openhab.core.types.UnDefType;

import com.google.gson.Gson;

import jakarta.ws.rs.core.Response;

/**
 * Test class for {@link EnergyResource}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class EnergyResourceTest {

    private final EnergyParticipantRegistry registry = mock(EnergyParticipantRegistry.class);
    private final ItemRegistry itemRegistry = mock(ItemRegistry.class);
    private final ConfigStatusService configStatusService = mock(ConfigStatusService.class);
    private final EnergyEngineStatus engine = mock(EnergyEngineStatus.class);
    private final PersistenceServiceRegistry persistence = mock(PersistenceServiceRegistry.class);
    private final TimeZoneProvider timeZoneProvider = mock(TimeZoneProvider.class);

    private final LocaleService localeService = mock(LocaleService.class);

    private EnergyResource resource = resource();

    @BeforeEach
    public void setUp() {
        when(engine.getLastCycle()).thenReturn(LastCycle.NONE);
        when(timeZoneProvider.getTimeZone()).thenReturn(ZoneId.of("Europe/Brussels"));
        when(localeService.getLocale(any())).thenReturn(Locale.ENGLISH);
        when(localeService.getLocale("nl")).thenReturn(Locale.forLanguageTag("nl"));
        resource = resource();
    }

    private EnergyResource resource() {
        EnergyResource created = withoutHistory();
        created.setHistoryService(EnergyHistoryServiceImpl.withoutRollups(registry, persistence, timeZoneProvider));
        return created;
    }

    private EnergyResource withoutHistory() {
        return new EnergyResource(registry, itemRegistry, configStatusService, localeService);
    }

    private void declare(EnergyParticipant participant, DeclarationOrigin origin, String sourceId) {
        when(registry.getEffectiveDeclaration(participant.id()))
                .thenReturn(new ParticipantDeclaration(sourceId, participant, origin));
    }

    private void item(String name, State state) {
        item(name, state, null);
    }

    private void item(String name, State state, @Nullable String label) {
        Item item = mock(Item.class);
        when(item.getState()).thenReturn(state);
        when(item.getLabel()).thenReturn(label);
        when(itemRegistry.get(name)).thenReturn(item);
    }

    @Test
    public void participantsAndFlowsAreNamedByTheirEquipment() {
        GroupItem charger = new GroupItem("EV_Charger");
        charger.setLabel("EV charger");
        charger.addTag("Equipment");
        when(itemRegistry.get("EV_Charger")).thenReturn(charger);
        Item current = mock(Item.class);
        when(current.getLabel()).thenReturn("EV charge current");
        when(current.getGroupNames()).thenReturn(List.of("EV_Charger"));
        when(itemRegistry.get("Ev_Current")).thenReturn(current);
        EnergyConsumer car = EnergyConsumer.of("ev", "Ev_Current", SimpleProfile.plain(), 5);
        when(registry.getParticipants()).thenReturn(List.of(car));
        declare(car, DeclarationOrigin.EXPLICIT, EnergyDeclarations.METADATA_SOURCE_ID);

        EnergyParticipantDTO participant = ((EnergyParticipantsDTO) resource.getParticipants(null)
                .getEntity()).participants.get(0);
        ParticipantFlowDTO flow = ((EnergyFlowsDTO) resource.getFlows().getEntity()).participants.get(0);

        assertThat(participant.label, is("EV charger"));
        assertThat(participant.equipmentName, is("EV_Charger"));
        assertThat(flow.label, is("EV charger"));
        assertThat(flow.equipmentName, is("EV_Charger"));
    }

    @Test
    public void participantsCarryTheirDeclaration() {
        EnergyProvider grid = EnergyProvider.of("grid", "Grid_Power", ProviderRole.GRID);
        EnergyConsumer car = EnergyConsumer
                .of("car", "Car_Switch", SimpleProfile.plain(), EnergyConsumer.DEFAULT_PRIORITY)
                .withMeasurement("Car_Power").withHandsOff().withPhases(Set.of(2, 1));
        when(registry.getParticipants()).thenReturn(List.of(grid, car));
        declare(grid, DeclarationOrigin.EXPLICIT, EnergyDeclarations.METADATA_SOURCE_ID);
        declare(car, DeclarationOrigin.CONTRIBUTED, "script");
        item("Car_Switch", UnDefType.NULL, "Car one");
        item("Grid_Power", UnDefType.NULL, " ");

        Response response = resource.getParticipants(null);

        assertThat(response.getStatus(), is(200));
        EnergyParticipantsDTO dto = (EnergyParticipantsDTO) response.getEntity();
        assertThat(dto.participants, hasSize(2));
        EnergyParticipantDTO gridDto = dto.participants.get(0);
        assertThat(gridDto.type, is("provider"));
        assertThat(gridDto.role, is("grid"));
        assertThat(gridDto.itemName, is("Grid_Power"));
        assertThat(gridDto.label, is("Grid_Power"));
        assertThat(gridDto.origin, is("EXPLICIT"));
        assertThat(gridDto.sourceId, is("metadata"));
        EnergyParticipantDTO carDto = dto.participants.get(1);
        assertThat(carDto.type, is("consumer"));
        assertThat(carDto.profileType, is("simple"));
        assertThat(carDto.label, is("Car one"));
        assertThat(carDto.handsOff, is(true));
        assertThat(carDto.controlItemName, is("Car_Switch"));
        assertThat(carDto.measureItemName, is("Car_Power"));
        assertThat(carDto.phases, is(List.of(1, 2)));
        assertThat(dto.blocked, is(empty()));
    }

    @Test
    public void aBlockedParticipantCarriesTheItemTheSourceNames() {
        when(registry.getParticipants()).thenReturn(List.of());
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn("script");
        when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(), Map.of("clash", "Clash_Item")));
        resource.addSource(source);

        EnergyParticipantsDTO dto = (EnergyParticipantsDTO) resource.getParticipants(null).getEntity();

        assertThat(dto.blocked, hasSize(1));
        assertThat(dto.blocked.get(0).itemName, is("Clash_Item"));
    }

    /**
     * A declaration with an explicit {@code id} blocks that id, not its Item's name: the item name and the reason must
     * come from the source, which knows which Item carries the broken declaration.
     */
    @Test
    public void aBlockedExplicitIdShowsItsItemAndTheReasonReportedAgainstThatItem() {
        when(registry.getParticipants()).thenReturn(List.of());
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn("metadata");
        when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(), Map.of("boiler", "Boiler_Switch")));
        resource.addSource(source);
        ConfigStatusMessage message = Objects.requireNonNull(new Gson().fromJson(
                "{\"parameterName\":\"Boiler_Switch\",\"type\":\"ERROR\",\"message\":\"profile is missing\"}",
                ConfigStatusMessage.class));
        when(configStatusService.getConfigStatus(eq(EnergyDeclarations.STATUS_ENTITY_ID), any()))
                .thenReturn(new ConfigStatusInfo(List.of(message)));

        EnergyParticipantsDTO dto = (EnergyParticipantsDTO) resource.getParticipants(null).getEntity();

        assertThat(dto.blocked.get(0).id, is("boiler"));
        assertThat(dto.blocked.get(0).itemName, is("Boiler_Switch"));
        assertThat(dto.blocked.get(0).reason, is("profile is missing"));
    }

    @Test
    public void theReasonIsReportedInTheLanguageOfTheRequest() {
        when(registry.getParticipants()).thenReturn(List.of());
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn("metadata");
        when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(), Map.of("boiler", "Boiler_Switch")));
        resource.addSource(source);

        resource.getParticipants("nl");

        verify(configStatusService).getConfigStatus(EnergyDeclarations.STATUS_ENTITY_ID, Locale.forLanguageTag("nl"));
    }

    @Test
    public void blockedParticipantsCarryTheReportedReason() {
        when(registry.getParticipants()).thenReturn(List.of());
        EnergyParticipantSource source = mock(EnergyParticipantSource.class);
        when(source.getSourceId()).thenReturn("metadata");
        when(source.getSnapshot()).thenReturn(new DeclarationSnapshot(List.of(),
                Map.of("Broken_Item", "Broken_Item", "Resolved_Item", "Resolved_Item")));
        EnergyProvider resolved = EnergyProvider.of("Resolved_Item", ProviderRole.PV);
        declare(resolved, DeclarationOrigin.EXPLICIT, "other");
        resource.addSource(source);
        ConfigStatusMessage message = Objects.requireNonNull(new Gson().fromJson(
                "{\"parameterName\":\"Broken_Item\",\"type\":\"ERROR\",\"message\":\"role is missing\"}",
                ConfigStatusMessage.class));
        when(configStatusService.getConfigStatus(eq(EnergyDeclarations.STATUS_ENTITY_ID), any()))
                .thenReturn(new ConfigStatusInfo(List.of(message)));

        EnergyParticipantsDTO dto = (EnergyParticipantsDTO) resource.getParticipants(null).getEntity();

        assertThat(dto.blocked, hasSize(1));
        assertThat(dto.blocked.get(0).id, is("Broken_Item"));
        assertThat(dto.blocked.get(0).sourceIds, is(List.of("metadata")));
        assertThat(dto.blocked.get(0).itemName, is("Broken_Item"));
        assertThat(dto.blocked.get(0).reason, is("role is missing"));
    }

    @Test
    public void statusIsUnavailableWithoutTheEngine() {
        Response response = resource.getStatus();

        assertThat(response.getStatus(), is(503));
    }

    @Test
    public void statusReportsTheEngine() {
        EnergyCycleDTO cycle = new EnergyCycleDTO();
        cycle.level = "NORMAL";
        EnergyDecisionDTO decision = new EnergyDecisionDTO();
        decision.participantId = "car";
        EnergyDecisionDTO orphan = new EnergyDecisionDTO();
        orphan.participantId = "gone";
        orphan.status = "APPLIED";
        EnergyConsumer car = EnergyConsumer.of("car", "Car_Switch", SimpleProfile.plain(),
                EnergyConsumer.DEFAULT_PRIORITY);
        when(registry.getParticipant("car")).thenReturn(car);
        item("Car_Switch", UnDefType.NULL, "Car one");
        when(engine.isShadow()).thenReturn(true);
        when(engine.getActuationNote()).thenReturn("shadow mode is on, so decisions are only logged");
        when(engine.getLastCycle()).thenReturn(new LastCycle(cycle, List.of(decision, orphan)));
        when(engine.getAlgorithms()).thenReturn(List.of(new AlgorithmInfo("surplus", 100)));
        when(engine.getOverrides()).thenReturn(List.of(new OverrideInfo("car", ControlAction.amperes(16),
                Instant.parse("2026-07-01T12:00:00Z"), "early departure")));
        resource.setEngineStatus(engine);

        Response response = resource.getStatus();

        assertThat(response.getStatus(), is(200));
        EnergyStatusDTO dto = (EnergyStatusDTO) response.getEntity();
        assertThat(dto.shadow, is(true));
        assertThat(dto.stopped, is(false));
        assertThat(dto.actuating, is(false));
        assertThat(dto.actuationNote, containsString("shadow mode"));
        assertThat(dto.lastCycle, is(sameInstance(cycle)));
        assertThat(dto.lastDecisions, hasSize(2));
        assertThat(dto.lastDecisions.get(0).participantLabel, is("Car one"));
        assertThat(dto.lastDecisions.get(1).participantLabel, is("gone"));
        assertThat(dto.lastDecisions.get(1).status, is("APPLIED"));
        assertThat(dto.algorithms.get(0).id, is("surplus"));
        assertThat(dto.algorithms.get(0).priority, is(100));
        assertThat(dto.overrides, hasSize(1));
        assertThat(dto.overrides.get(0).participantId, is("car"));
        assertThat(dto.overrides.get(0).action, is("current=16 A"));
        assertThat(dto.overrides.get(0).expiresAt, is("2026-07-01T12:00:00Z"));
        assertThat(dto.overrides.get(0).reason, is("early departure"));
    }

    @Test
    public void aResolutionIsTakenForTheIntervalAndTheIntervalWins() {
        queryableDefault();
        String from = "2026-12-04T00:00:00Z";
        String to = "2026-12-04T12:00:00Z";

        EnergyHistoryDTO byResolution = (EnergyHistoryDTO) resource.getHistory(from, to, null, "day", null).getEntity();
        EnergyHistoryDTO byBoth = (EnergyHistoryDTO) resource.getHistory(from, to, "hour", "day", null).getEntity();

        assertThat(byResolution.interval, is("day"));
        assertThat(byResolution.buckets, hasSize(1));
        assertThat(byBoth.interval, is("hour"));
        assertThat(resource.getHistory(from, to, null, "week", null).getStatus(), is(400));
    }

    @Test
    public void theStatusNamesTheStaleReadingsWithTheirLabels() {
        EnergyCycleDTO cycle = new EnergyCycleDTO();
        cycle.measurementsStale = true;
        StaleReadingDTO stale = new StaleReadingDTO();
        stale.item = "Car_Switch";
        stale.participantId = "car";
        stale.role = "BATTERY";
        stale.allowedAgeSeconds = 3600L;
        cycle.staleReadings.add(stale);
        EnergyConsumer car = EnergyConsumer.of("car", "Car_Switch", SimpleProfile.plain(),
                EnergyConsumer.DEFAULT_PRIORITY);
        when(registry.getParticipant("car")).thenReturn(car);
        item("Car_Switch", UnDefType.NULL, "Car one");
        when(engine.getLastCycle()).thenReturn(new LastCycle(cycle, List.of()));
        resource.setEngineStatus(engine);

        EnergyStatusDTO dto = (EnergyStatusDTO) resource.getStatus().getEntity();

        assertThat(dto.lastCycle.staleReadings, hasSize(1));
        assertThat(dto.lastCycle.staleReadings.getFirst().label, is("Car one"));
        assertThat(dto.lastCycle.staleReadings.getFirst().item, is("Car_Switch"));
        assertThat(dto.lastCycle.staleReadings.getFirst().allowedAgeSeconds, is(3600L));
        assertThat("the engine's own summary is left as it was", stale.label, is(""));
    }

    @Test
    public void theSolarForecastCorrectionSurvivesTheLabeling() {
        EnergyCycleDTO cycle = new EnergyCycleDTO();
        StaleReadingDTO stale = new StaleReadingDTO();
        stale.item = "PV_Power";
        stale.participantId = "pv";
        cycle.staleReadings.add(stale);
        cycle.solarForecast = new SolarForecastDTO();
        cycle.solarForecast.factor = 0.15;
        cycle.solarForecast.todayForecastKwh = 41;
        when(engine.getLastCycle()).thenReturn(new LastCycle(cycle, List.of()));
        resource.setEngineStatus(engine);

        EnergyStatusDTO dto = (EnergyStatusDTO) resource.getStatus().getEntity();

        assertThat(dto.lastCycle.solarForecast.factor, is(0.15));
        assertThat(dto.lastCycle.solarForecast.todayForecastKwh, is(41.0));
    }

    @Test
    public void statusBeforeTheFirstCycleHasNoCycle() {
        when(engine.getAlgorithms()).thenReturn(List.of());
        resource.setEngineStatus(engine);

        EnergyStatusDTO dto = (EnergyStatusDTO) resource.getStatus().getEntity();

        assertThat(dto.lastCycle, is(nullValue()));
        assertThat(dto.lastDecisions, is(empty()));
    }

    @Test
    public void statusIsUnavailableAgainOnceTheEngineLeaves() {
        resource.setEngineStatus(engine);
        resource.unsetEngineStatus(engine);

        assertThat(resource.getStatus().getStatus(), is(503));
    }

    @Test
    public void flowsReadTheItemStates() {
        EnergyProvider grid = new EnergyProvider("grid", "Grid_Power", ProviderRole.GRID, null, null, null, null,
                EnergyProvider.DEFAULT_PRIORITY, true, Map.of(), null, null, null, null, null, null);
        EnergyProvider pv = EnergyProvider.of("pv", "Pv_Power", ProviderRole.PV);
        when(registry.getParticipants()).thenReturn(List.of(grid, pv));
        item("Grid_Power", QuantityType.valueOf("2 kW"));
        item("Pv_Power", UnDefType.UNDEF);

        Response response = resource.getFlows();

        assertThat(response.getStatus(), is(200));
        EnergyFlowsDTO dto = (EnergyFlowsDTO) response.getEntity();
        assertThat(dto.grid, is(-2000.0));
        assertThat(dto.pv, is(nullValue()));
        assertThat(dto.house, is(nullValue()));
        assertThat(dto.participants.get(1).stale, is(true));
        assertThat(dto.participants.get(0).label, is("Grid_Power"));
    }

    @Test
    public void flowsCarryTheItemLabelAndTheStateOfCharge() {
        EnergyProvider battery = EnergyProvider.controllable("bat", "Bat_Power", ProviderRole.BATTERY, "Bat_Ctl", -5000,
                5000, "Bat_Soc");
        when(registry.getParticipants()).thenReturn(List.of(battery));
        item("Bat_Power", QuantityType.valueOf("0 W"), "Home battery");
        item("Bat_Soc", new DecimalType(42));

        EnergyFlowsDTO dto = (EnergyFlowsDTO) resource.getFlows().getEntity();

        assertThat(dto.participants.get(0).label, is("Home battery"));
        assertThat(dto.participants.get(0).soc, is(42.0));
    }

    @Test
    public void flowsTreatAMissingItemAsStale() {
        when(registry.getParticipants()).thenReturn(List.of(EnergyProvider.of("grid", "Gone", ProviderRole.GRID)));

        EnergyFlowsDTO dto = (EnergyFlowsDTO) resource.getFlows().getEntity();

        assertThat(dto.participants.get(0).stale, is(true));
        assertThat(dto.grid, is(nullValue()));
    }

    @Test
    public void evaluateIsAcceptedWhenTheEngineSubmitsACycle() {
        when(engine.triggerEvaluation()).thenReturn(true);
        resource.setEngineStatus(engine);

        assertThat(resource.evaluate().getStatus(), is(202));
    }

    @Test
    public void evaluateConflictsWithAStoppedEngine() {
        when(engine.isStopped()).thenReturn(true);
        resource.setEngineStatus(engine);

        assertThat(resource.evaluate().getStatus(), is(409));
        verify(engine, never()).triggerEvaluation();
    }

    @Test
    public void evaluateConflictsWhenTheEngineRefuses() {
        resource.setEngineStatus(engine);

        assertThat(resource.evaluate().getStatus(), is(409));
    }

    @Test
    public void evaluateIsUnavailableWithoutTheEngine() {
        assertThat(resource.evaluate().getStatus(), is(503));
    }

    private Response history(@Nullable String from, @Nullable String to, @Nullable String interval) {
        return resource.getHistory(from, to, interval, null);
    }

    private void queryableDefault() {
        QueryablePersistenceService service = mock(QueryablePersistenceService.class);
        when(service.getId()).thenReturn("inmemory");
        when(service.query(any())).thenReturn(List.of());
        when(persistence.getDefault()).thenReturn(service);
        when(registry.getParticipants()).thenReturn(List.of());
    }

    @Test
    public void historyIsUnavailableWhileTheHistoryServiceIsAbsent() {
        EnergyResource bare = withoutHistory();
        assertThat(bare.getHistory("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", null, null).getStatus(), is(503));
        // the other endpoints do not depend on it
        assertThat(bare.evaluate().getStatus(), is(503));
        assertThat(bare.getParticipants(null).getStatus(), is(200));

        queryableDefault();
        EnergyHistoryServiceImpl service = EnergyHistoryServiceImpl.withoutRollups(registry, persistence,
                timeZoneProvider);
        bare.setHistoryService(service);
        assertThat(bare.getHistory("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", null, null).getStatus(), is(200));

        bare.unsetHistoryService(service);
        assertThat(bare.getHistory("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", null, null).getStatus(), is(503));
    }

    @Test
    public void historyNeedsBothEndsOfTheRange() {
        queryableDefault();

        assertThat(history(null, "2026-12-04T10:00:00Z", null).getStatus(), is(400));
        assertThat(history("2026-12-04T10:00:00Z", null, null).getStatus(), is(400));
        assertThat(history("yesterday", "2026-12-04T10:00:00Z", null).getStatus(), is(400));
        assertThat(history("2026-12-04T10:00:00", "2026-12-04T11:00:00Z", null).getStatus(), is(400));
    }

    @Test
    public void historyRefusesAnEmptyOrReversedRange() {
        queryableDefault();

        assertThat(history("2026-12-04T10:00:00Z", "2026-12-04T10:00:00Z", null).getStatus(), is(400));
        assertThat(history("2026-12-04T11:00:00Z", "2026-12-04T10:00:00Z", null).getStatus(), is(400));
    }

    @Test
    public void historyRefusesAnUnknownInterval() {
        queryableDefault();

        assertThat(history("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", "week").getStatus(), is(400));
    }

    @Test
    public void historyRefusesARangeOverFourHundredDays() {
        queryableDefault();

        assertThat(history("2025-01-01T00:00:00Z", "2026-02-06T00:00:00Z", "day").getStatus(), is(400));
        assertThat(history("2025-01-01T00:00:00Z", "2026-01-31T00:00:00Z", "day").getStatus(), is(200));
    }

    @Test
    public void historyIsUnavailableWithoutAQueryablePersistenceService() {
        assertThat(history("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", null).getStatus(), is(503));

        when(persistence.get("rrd")).thenReturn(mock(org.openhab.core.persistence.PersistenceService.class));
        assertThat(resource.getHistory("2026-12-04T10:00:00Z", "2026-12-04T11:00:00Z", null, "rrd").getStatus(),
                is(503));
    }

    @Test
    public void historyChoosesTheIntervalFromTheSpanAndNamesTheService() {
        queryableDefault();

        Response response = history("2026-12-04T10:00:00+01:00", "2026-12-06T10:00:00+01:00", null);

        assertThat(response.getStatus(), is(200));
        EnergyHistoryDTO dto = (EnergyHistoryDTO) response.getEntity();
        assertThat(dto.interval, is("hour"));
        assertThat(dto.serviceId, is("inmemory"));
        assertThat(dto.unit, is("kWh"));
        assertThat(dto.from, is("2026-12-04T10:00:00+01:00"));
        assertThat(dto.buckets, hasSize(48));
        assertThat(
                ((EnergyHistoryDTO) history("2026-12-04T10:00:00Z", "2026-12-07T10:00:00Z", null).getEntity()).interval,
                is("day"));
        assertThat(
                ((EnergyHistoryDTO) history("2026-10-04T10:00:00Z", "2026-12-07T10:00:00Z", null).getEntity()).interval,
                is("month"));
    }

    @Test
    public void historyNamesItsConsumersByTheirEquipment() {
        queryableDefault();
        GroupItem charger = new GroupItem("EV_Charger");
        charger.setLabel("EV charger");
        charger.addTag("Equipment");
        when(itemRegistry.get("EV_Charger")).thenReturn(charger);
        Item current = mock(Item.class);
        when(current.getLabel()).thenReturn("EV charge current");
        when(current.getGroupNames()).thenReturn(List.of("EV_Charger"));
        when(itemRegistry.get("Ev_Current")).thenReturn(current);
        when(registry.getParticipants()).thenReturn(
                List.of(EnergyConsumer.of("ev", "Ev_Current", SimpleProfile.plain(), 5).withMeasurement("Ev_Power")));

        EnergyHistoryDTO dto = (EnergyHistoryDTO) history("2026-12-04T10:00:00Z", "2026-12-04T12:00:00Z", null)
                .getEntity();

        assertThat(dto.consumers, hasSize(1));
        assertThat(dto.consumers.get(0).label, is("EV charger"));
        assertThat(dto.consumers.get(0).equipmentName, is("EV_Charger"));
    }

    @Test
    public void historyAnswers400WhenTheRangeCannotBeWalkedInTheCalendar() {
        queryableDefault();

        Response response = resource.getHistory("+999999999-12-30T00:00:00Z", "+999999999-12-31T12:00:00Z", "day",
                null);

        assertThat(response.getStatus(), is(400));
    }

    @Test
    public void statusCarriesTheStructuredReasonOfADecision() {
        EnergyDecisionDTO decision = new EnergyDecisionDTO();
        decision.participantId = "car";
        decision.reason = "5000 W of surplus is available to it";
        decision.reasonCode = "SURPLUS_SETPOINT";
        decision.reasonParams = Map.of("surplusW", 5000.0, "targetA", 7.0);
        when(engine.getLastCycle()).thenReturn(new LastCycle(null, List.of(decision)));
        resource.setEngineStatus(engine);

        DecisionDTO dto = ((EnergyStatusDTO) resource.getStatus().getEntity()).lastDecisions.get(0);

        assertThat(dto.reason, is("5000 W of surplus is available to it"));
        assertThat(dto.reasonCode, is("SURPLUS_SETPOINT"));
        assertThat(dto.reasonParams, hasEntry("targetA", (Object) 7.0));
        String json = new Gson().toJson(dto);
        assertThat(json, containsString("\"reasonCode\":\"SURPLUS_SETPOINT\""));
        assertThat(json, containsString("\"surplusW\":5000.0"));
    }

    @Test
    public void planIsUnavailableWithoutThePlanService() {
        assertThat(resource.getPlan(null).getStatus(), is(503));
    }

    @Test
    public void planRefusesAnHourCountOutsideItsRange() {
        resource.setPlanService(horizon -> new EnergyPlanDTO());

        assertThat(resource.getPlan("0").getStatus(), is(400));
        assertThat(resource.getPlan("73").getStatus(), is(400));
        assertThat(resource.getPlan("soon").getStatus(), is(400));
    }

    @Test
    public void planReportsTheHorizonAskedForAndNamesTheParticipants() {
        List<Duration> asked = new java.util.ArrayList<>();
        EnergyPlanService service = horizon -> {
            asked.add(horizon);
            EnergyPlanDTO plan = new EnergyPlanDTO();
            EnergyPlanDTO.PlannedStart start = new EnergyPlanDTO.PlannedStart();
            start.participantId = "car";
            plan.starts.add(start);
            EnergyPlanDTO.BatteryPlan battery = new EnergyPlanDTO.BatteryPlan();
            battery.participantId = "gone";
            plan.batteries.add(battery);
            return plan;
        };
        EnergyConsumer car = EnergyConsumer.of("car", "Car_Switch", SimpleProfile.plain(),
                EnergyConsumer.DEFAULT_PRIORITY);
        when(registry.getParticipant("car")).thenReturn(car);
        item("Car_Switch", UnDefType.NULL, "Car one");
        resource.setPlanService(service);

        Response response = resource.getPlan(null);
        resource.getPlan("12");

        assertThat(response.getStatus(), is(200));
        EnergyPlanDTO plan = (EnergyPlanDTO) response.getEntity();
        assertThat(plan.starts.get(0).participantLabel, is("Car one"));
        assertThat(plan.batteries.get(0).participantLabel, is("gone"));
        assertThat(asked, contains(Duration.ofHours(36), Duration.ofHours(12)));
    }
}
