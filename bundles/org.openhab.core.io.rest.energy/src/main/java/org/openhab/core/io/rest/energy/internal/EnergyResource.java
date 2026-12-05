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

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.auth.Role;
import org.openhab.core.config.core.status.ConfigStatusInfo;
import org.openhab.core.config.core.status.ConfigStatusMessage;
import org.openhab.core.config.core.status.ConfigStatusService;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.engine.EnergyEngineStatus;
import org.openhab.core.energy.events.EnergyDecisionDTO;
import org.openhab.core.energy.forecast.ForecastRegistry;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantRegistry;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.openhab.core.i18n.TimeZoneProvider;
import org.openhab.core.io.rest.JSONResponse;
import org.openhab.core.io.rest.LocaleService;
import org.openhab.core.io.rest.RESTConstants;
import org.openhab.core.io.rest.RESTResource;
import org.openhab.core.items.Item;
import org.openhab.core.items.ItemRegistry;
import org.openhab.core.persistence.PersistenceService;
import org.openhab.core.persistence.PersistenceServiceRegistry;
import org.openhab.core.persistence.QueryablePersistenceService;
import org.openhab.core.types.State;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.osgi.service.jakartars.whiteboard.JakartarsWhiteboardConstants;
import org.osgi.service.jakartars.whiteboard.propertytypes.JSONRequired;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsApplicationSelect;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

/**
 * This class acts as a REST resource for the energy management framework.
 *
 * @author Stamate Viorel - Initial contribution
 */
@Component
@JakartarsResource
@JakartarsName(EnergyResource.PATH_ENERGY)
@JakartarsApplicationSelect("(" + JakartarsWhiteboardConstants.JAKARTA_RS_NAME + "=" + RESTConstants.JAX_RS_NAME + ")")
@JSONRequired
@Path(EnergyResource.PATH_ENERGY)
@RolesAllowed({ Role.USER, Role.ADMIN })
@Tag(name = EnergyResource.PATH_ENERGY)
@NonNullByDefault
public class EnergyResource implements RESTResource {

    /** The URI path to this resource */
    public static final String PATH_ENERGY = "energy";

    private static final String NO_ENGINE = "The energy engine is not available";

    private final EnergyParticipantRegistry registry;
    private final ItemRegistry itemRegistry;
    private final ConfigStatusService configStatusService;
    private final PersistenceServiceRegistry persistenceServiceRegistry;
    private final TimeZoneProvider timeZoneProvider;
    private final LocaleService localeService;
    private final ParticipantLabels labels;
    private final List<EnergyParticipantSource> sources = new CopyOnWriteArrayList<>();

    private volatile @Nullable EnergyEngineStatus engineStatus;
    private volatile @Nullable EnergyPriceRegistry priceRegistry;
    private volatile @Nullable ForecastRegistry forecastRegistry;

    @Activate
    public EnergyResource( //
            final @Reference EnergyParticipantRegistry registry, //
            final @Reference ItemRegistry itemRegistry, //
            final @Reference ConfigStatusService configStatusService, //
            final @Reference PersistenceServiceRegistry persistenceServiceRegistry, //
            final @Reference TimeZoneProvider timeZoneProvider, //
            final @Reference LocaleService localeService) {
        this.registry = registry;
        this.itemRegistry = itemRegistry;
        this.configStatusService = configStatusService;
        this.persistenceServiceRegistry = persistenceServiceRegistry;
        this.timeZoneProvider = timeZoneProvider;
        this.localeService = localeService;
        this.labels = new ParticipantLabels(itemRegistry::get, registry::getParticipants);
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setPriceRegistry(EnergyPriceRegistry priceRegistry) {
        this.priceRegistry = priceRegistry;
    }

    protected void unsetPriceRegistry(EnergyPriceRegistry priceRegistry) {
        this.priceRegistry = null;
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setForecastRegistry(ForecastRegistry forecastRegistry) {
        this.forecastRegistry = forecastRegistry;
    }

    protected void unsetForecastRegistry(ForecastRegistry forecastRegistry) {
        this.forecastRegistry = null;
    }

    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setEngineStatus(EnergyEngineStatus engineStatus) {
        this.engineStatus = engineStatus;
    }

    protected void unsetEngineStatus(EnergyEngineStatus engineStatus) {
        this.engineStatus = null;
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addSource(EnergyParticipantSource source) {
        sources.add(source);
    }

    protected void removeSource(EnergyParticipantSource source) {
        sources.remove(source);
    }

    @GET
    @Path("/participants")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyParticipants", summary = "Get the energy participants of the site.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyParticipantsDTO.class))) })
    public Response getParticipants(
            @HeaderParam(HttpHeaders.ACCEPT_LANGUAGE) @Parameter(description = "language") @Nullable String language) {
        EnergyParticipantsDTO dto = new EnergyParticipantsDTO();
        for (EnergyParticipant participant : registry.getParticipants()) {
            ParticipantDeclaration declaration = registry.getEffectiveDeclaration(participant.id());
            if (declaration != null) {
                dto.participants.add(EnergyParticipantMapper.map(declaration, labels.of(participant)));
            }
        }
        dto.blocked = blockedParticipants(localeService.getLocale(language));
        return Response.ok(dto).build();
    }

    @GET
    @Path("/status")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyStatus", summary = "Get the state of the energy engine.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyStatusDTO.class))),
            @ApiResponse(responseCode = "503", description = "The energy engine is not available") })
    public Response getStatus() {
        EnergyEngineStatus status = engineStatus;
        if (status == null) {
            return JSONResponse.createErrorResponse(Status.SERVICE_UNAVAILABLE, NO_ENGINE);
        }
        EnergyStatusDTO dto = new EnergyStatusDTO();
        dto.shadow = status.isShadow();
        dto.stopped = status.isStopped();
        dto.actuating = status.isActuating();
        dto.actuationNote = status.getActuationNote();
        dto.lastCycle = status.getLastCycle();
        for (EnergyDecisionDTO decision : status.getLastDecisions()) {
            EnergyParticipant participant = registry.getParticipant(decision.participantId);
            String label = participant == null ? decision.participantId : labels.of(participant).label();
            dto.lastDecisions.add(new DecisionDTO(decision, label));
        }
        status.getAlgorithms().forEach(algorithm -> {
            AlgorithmDTO algorithmDto = new AlgorithmDTO();
            algorithmDto.id = algorithm.id();
            algorithmDto.priority = algorithm.priority();
            dto.algorithms.add(algorithmDto);
        });
        return Response.ok(dto).build();
    }

    @GET
    @Path("/flows")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyFlows", summary = "Get the present power of every participant and the site totals, in watts.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyFlowsDTO.class))) })
    public Response getFlows() {
        EnergyFlowCalculator calculator = new EnergyFlowCalculator(this::stateOf, labels::of);
        return Response.ok(calculator.compute(registry.getParticipants(), Instant.now())).build();
    }

    @GET
    @Path("/history")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "getEnergyHistory", summary = "Get the energy of the site per hour, day or month, in kWh.", responses = {
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = EnergyHistoryDTO.class))),
            @ApiResponse(responseCode = "400", description = "A parameter is missing or invalid, or the range is too long"),
            @ApiResponse(responseCode = "503", description = "There is no queryable persistence service") })
    public Response getHistory(
            @QueryParam("from") @Parameter(description = "start of the range, ISO-8601 with an offset") @Nullable String from,
            @QueryParam("to") @Parameter(description = "end of the range, ISO-8601 with an offset") @Nullable String to,
            @QueryParam("interval") @Parameter(description = "hour, day or month; by default hour up to 2 days, day up to 62 days, else month") @Nullable String interval,
            @QueryParam("serviceId") @Parameter(description = "the persistence service to read, by default the default one") @Nullable String serviceId) {
        Instant start = parseInstant(from);
        Instant end = parseInstant(to);
        if (start == null || end == null) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST,
                    "'from' and 'to' are required and must be ISO-8601 date-times with an offset");
        }
        if (!end.isAfter(start)) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "'to' must be after 'from'");
        }
        HistoryInterval bucketWidth;
        if (interval == null || interval.isBlank()) {
            bucketWidth = HistoryInterval.defaultFor(Duration.between(start, end));
        } else {
            bucketWidth = HistoryInterval.parse(interval).orElse(null);
            if (bucketWidth == null) {
                return JSONResponse.createErrorResponse(Status.BAD_REQUEST, "'interval' must be hour, day or month");
            }
        }
        PersistenceService service = serviceId == null || serviceId.isBlank() ? persistenceServiceRegistry.getDefault()
                : persistenceServiceRegistry.get(serviceId);
        if (!(service instanceof QueryablePersistenceService queryable)) {
            return JSONResponse.createErrorResponse(Status.SERVICE_UNAVAILABLE,
                    serviceId == null || serviceId.isBlank() ? "There is no queryable default persistence service"
                            : "The persistence service '" + serviceId + "' is not available or not queryable");
        }
        ZoneId zone = timeZoneProvider.getTimeZone();
        EnergyHistoryCalculator calculator = new EnergyHistoryCalculator(zone,
                new PersistencePowerHistory(queryable, zone), labels::of, priceRegistry, forecastRegistry);
        EnergyHistoryDTO dto;
        try {
            dto = calculator.compute(registry.getParticipants(), start, end, bucketWidth, Instant.now());
            dto.from = EnergyHistoryCalculator.iso(start.atZone(zone));
            dto.to = EnergyHistoryCalculator.iso(end.atZone(zone));
        } catch (IllegalArgumentException | DateTimeException e) {
            return JSONResponse.createErrorResponse(Status.BAD_REQUEST, String.valueOf(e.getMessage()));
        }
        dto.serviceId = service.getId();
        return Response.ok(dto).build();
    }

    private static @Nullable Instant parseInstant(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return ZonedDateTime.parse(text.trim()).toInstant();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    @POST
    @Path("/evaluate")
    @RolesAllowed({ Role.ADMIN })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "evaluateEnergy", summary = "Trigger an energy evaluation cycle.", security = {
            @SecurityRequirement(name = "oauth2", scopes = { "admin" }) }, responses = {
                    @ApiResponse(responseCode = "202", description = "A cycle was submitted, or queued behind the debounce window"),
                    @ApiResponse(responseCode = "409", description = "The engine is stopped"),
                    @ApiResponse(responseCode = "503", description = "The energy engine is not available") })
    public Response evaluate() {
        EnergyEngineStatus status = engineStatus;
        if (status == null) {
            return JSONResponse.createErrorResponse(Status.SERVICE_UNAVAILABLE, NO_ENGINE);
        }
        if (status.isStopped()) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "The energy engine is stopped");
        }
        if (!status.triggerEvaluation()) {
            return JSONResponse.createErrorResponse(Status.CONFLICT, "The energy engine did not accept the request");
        }
        return Response.accepted().build();
    }

    private @Nullable State stateOf(String itemName) {
        Item item = itemRegistry.get(itemName);
        return item == null ? null : item.getState();
    }

    private List<BlockedParticipantDTO> blockedParticipants(Locale locale) {
        Map<String, BlockedParticipantDTO> blocked = new TreeMap<>();
        for (EnergyParticipantSource source : sources) {
            Map<String, String> items = new TreeMap<>(source.getBlockedItems());
            for (Map.Entry<String, String> blockedId : items.entrySet()) {
                String id = blockedId.getKey();
                if (registry.getEffectiveDeclaration(id) == null) {
                    BlockedParticipantDTO dto = blocked.computeIfAbsent(id, key -> {
                        BlockedParticipantDTO created = new BlockedParticipantDTO();
                        created.id = key;
                        return created;
                    });
                    dto.sourceIds.add(source.getSourceId());
                    if (dto.itemName == null || EnergyDeclarations.METADATA_SOURCE_ID.equals(source.getSourceId())) {
                        dto.itemName = blockedId.getValue();
                    }
                }
            }
        }
        if (!blocked.isEmpty()) {
            Map<String, String> reasons = declarationErrors(locale);
            blocked.values().forEach(dto -> {
                String itemName = dto.itemName;
                dto.reason = itemName == null ? null : reasons.get(itemName);
            });
        }
        return new ArrayList<>(blocked.values());
    }

    /** Returns the message of the declaration problem reported against each Item, keyed by the Item name. */
    private Map<String, String> declarationErrors(Locale locale) {
        Map<String, String> errors = new TreeMap<>();
        ConfigStatusInfo info = configStatusService.getConfigStatus(EnergyDeclarations.STATUS_ENTITY_ID, locale);
        if (info != null) {
            Collection<ConfigStatusMessage> messages = info.getConfigStatusMessages(ConfigStatusMessage.Type.ERROR);
            for (ConfigStatusMessage message : messages) {
                String text = message.message;
                if (text != null) {
                    errors.putIfAbsent(message.parameterName, text);
                }
            }
        }
        return errors;
    }
}
