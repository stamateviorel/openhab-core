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
package org.openhab.core.energy.price.internal;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.engine.support.SourceRanking;
import org.openhab.core.energy.price.EnergyPriceRegistry;
import org.openhab.core.energy.price.EnergyPriceSeries;
import org.openhab.core.energy.price.EnergyPriceSource;
import org.openhab.core.energy.price.PriceComponent;
import org.openhab.core.energy.price.PriceCompositionException;
import org.openhab.core.energy.price.PricePlaneCondition;
import org.openhab.core.energy.price.PriceRole;
import org.openhab.core.energy.price.SeriesAlignment;
import org.osgi.framework.Constants;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Modified;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves one {@link EnergyPriceSource} per {@link PriceRole} and composes the effective consumption price from the
 * configured roles. A preferred source wins for its role, otherwise the highest {@code service.ranking}, with ties
 * broken on the source id. With no components configured, a {@link PriceRole#CONSUMPTION} source is used as is;
 * otherwise nothing is composed and {@link PricePlaneCondition#COMPOSITION_UNCONFIGURED} is reported.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyPriceRegistry.class, configurationPid = EnergyConstants.PRICE_CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=" + EnergyConstants.PRICE_CONFIGURATION_PID)
@ConfigurableService(category = "energy", label = "Energy Prices", description_uri = EnergyConstants.PRICE_CONFIG_URI)
public class EnergyPriceRegistryImpl implements EnergyPriceRegistry {

    public static final String CONFIG_COMPONENTS = "components";

    public static final String CONFIG_PREFERRED_SOURCES = "preferredSources";

    public static final String CONFIG_ALIGNMENT = "alignment";

    public static final Set<String> CONFIG_KEYS = Set.of(CONFIG_COMPONENTS, CONFIG_PREFERRED_SOURCES, CONFIG_ALIGNMENT);

    private final Logger logger = LoggerFactory.getLogger(EnergyPriceRegistryImpl.class);
    private final List<EnergyPriceSource> sources = new CopyOnWriteArrayList<>();

    private volatile String lastHint = "";
    private volatile List<PriceRole> composition = List.of();
    private volatile Map<PriceRole, String> preferred = Map.of();
    private volatile SeriesAlignment alignment = SeriesAlignment.unionOfBoundaries();

    @Activate
    public EnergyPriceRegistryImpl(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    @Modified
    public void modified(Map<String, Object> properties) {
        applyConfiguration(properties);
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    public void addSource(EnergyPriceSource source) {
        sources.add(source);
        logger.debug("Price source '{}' publishing {} joined at ranking {}", source.getSourceId(), source.getRole(),
                source.getServiceRanking());
        warnAboutUncomposedSources();
    }

    public void removeSource(EnergyPriceSource source) {
        sources.remove(source);
        logger.debug("Price source '{}' publishing {} left", source.getSourceId(), source.getRole());
    }

    @Override
    public Optional<EnergyPriceSource> sourceFor(PriceRole role) {
        @Nullable
        String wanted = preferred.get(role);
        List<EnergyPriceSource> candidates = new ArrayList<>();
        for (EnergyPriceSource source : sources) {
            if (source.getRole() == role && (wanted == null || wanted.equals(source.getSourceId()))) {
                candidates.add(source);
            }
        }
        return SourceRanking.best(candidates);
    }

    @Override
    public Optional<EnergyPriceSeries> seriesFor(PriceRole role) {
        return sourceFor(role).flatMap(EnergyPriceSource::getSeries);
    }

    @Override
    public List<PriceComponent> components() {
        List<PriceComponent> resolved = new ArrayList<>(composition.size());
        for (PriceRole role : composition) {
            seriesFor(role).ifPresent(
                    series -> resolved.add(PriceComponent.of(role.name().toLowerCase(Locale.ROOT), role, series)));
        }
        return List.copyOf(resolved);
    }

    @Override
    public EnergyPriceSeries effectiveConsumptionPrice() throws PriceCompositionException {
        if (composition.isEmpty()) {
            if (sourceFor(PriceRole.CONSUMPTION).isPresent()) {
                return seriesFor(PriceRole.CONSUMPTION)
                        .orElseThrow(() -> new PriceCompositionException(PricePlaneCondition.NO_SOURCE,
                                "the source of the complete import price has no prices yet"));
            }
            throw new PriceCompositionException(PricePlaneCondition.COMPOSITION_UNCONFIGURED,
                    "the effective consumption price is not configured: name the components it is made of in '"
                            + CONFIG_COMPONENTS + "', for example spot,gridTariff,taxesAndFees, or give a source the "
                            + "complete import price" + componentHint());
        }
        List<PriceComponent> resolved = components();
        if (resolved.size() < composition.size()) {
            List<PriceRole> missing = new ArrayList<>(composition);
            resolved.forEach(component -> missing.remove(component.role()));
            throw new PriceCompositionException(PricePlaneCondition.NO_SOURCE, "no source is publishing prices for "
                    + missing + ", so the effective consumption price cannot be " + "composed");
        }
        return PriceComposition.compose(resolved, alignment);
    }

    @Override
    public boolean isConsumptionPriceFixed() {
        List<PriceRole> parts = composition.isEmpty() ? List.of(PriceRole.CONSUMPTION) : composition;
        return parts.stream().allMatch(role -> sourceFor(role).filter(EnergyPriceSource::isFixed).isPresent());
    }

    @Override
    public Optional<EnergyPriceSeries> feedInPrice() {
        return seriesFor(PriceRole.FEED_IN);
    }

    @Override
    public Set<PricePlaneCondition> conditions() {
        Set<PricePlaneCondition> conditions = EnumSet.noneOf(PricePlaneCondition.class);
        if (composition.isEmpty() && sourceFor(PriceRole.CONSUMPTION).isEmpty()) {
            conditions.add(PricePlaneCondition.COMPOSITION_UNCONFIGURED);
        } else {
            try {
                effectiveConsumptionPrice();
            } catch (PriceCompositionException e) {
                conditions.add(e.getCondition());
            } catch (RuntimeException e) {
                // a contributed source is arbitrary code; reporting must not throw
                logger.warn("A price source failed while the price plane was reporting its conditions", e);
                conditions.add(PricePlaneCondition.NO_SOURCE);
            }
        }
        return conditions;
    }

    private void applyConfiguration(Map<String, Object> properties) {
        List<PriceRole> roles = new ArrayList<>();
        for (String entry : split(properties.get(CONFIG_COMPONENTS))) {
            role(entry).ifPresentOrElse(role -> {
                if (role == PriceRole.FEED_IN) {
                    logger.warn(
                            "Ignoring price component '{}': the feed-in price is modeled separately and is read "
                                    + "through the feed-in accessor rather than summed into the consumption price",
                            entry);
                } else {
                    roles.add(role);
                }
            }, () -> logger.warn("Ignoring unknown price component '{}'; the known ones are {}", entry, knownRoles()));
        }
        Map<PriceRole, String> selections = new LinkedHashMap<>();
        for (String entry : split(properties.get(CONFIG_PREFERRED_SOURCES))) {
            int separator = entry.indexOf(':');
            if (separator <= 0 || separator == entry.length() - 1) {
                logger.warn("Ignoring preferred price source '{}': it has to read role:sourceId, for example spot:{}",
                        entry, "entsoe");
                continue;
            }
            String roleName = entry.substring(0, separator);
            String sourceId = entry.substring(separator + 1);
            role(roleName).ifPresentOrElse(role -> selections.put(role, sourceId),
                    () -> logger.warn("Ignoring preferred price source for unknown role '{}'; the known ones are {}",
                            roleName, knownRoles()));
        }
        @Nullable
        Object configuredAlignment = properties.get(CONFIG_ALIGNMENT);
        composition = List.copyOf(roles);
        preferred = Map.copyOf(selections);
        alignment = SeriesAlignment.byId(configuredAlignment == null ? "" : configuredAlignment.toString());
        if (composition.isEmpty()) {
            // usual: one source already gives the complete price; a source that cannot is warned about below
            logger.debug("The energy price plane composes nothing yet - name the components of your effective "
                    + "consumption price in '{}'; there is no shipped default", CONFIG_COMPONENTS);
            warnAboutUncomposedSources();
        } else {
            lastHint = "";
            logger.debug("Effective consumption price composed from {} aligned by '{}', preferring {}", composition,
                    alignment.getId(), preferred);
        }
    }

    private String componentHint() {
        List<String> parts = new ArrayList<>();
        for (EnergyPriceSource source : sources) {
            PriceRole role = source.getRole();
            if (role != PriceRole.CONSUMPTION && role != PriceRole.FEED_IN) {
                parts.add("'" + source.getSourceId() + "' publishes only " + role.name().toLowerCase(Locale.ROOT));
            }
        }
        if (parts.isEmpty()) {
            return "";
        }
        return "; " + String.join(", ", parts) + ", which is a part of the price and not what you pay: set '"
                + CONFIG_COMPONENTS + "' to compose it, or set the price role of that source to consumption if it is "
                + "already the complete price";
    }

    private void warnAboutUncomposedSources() {
        if (!composition.isEmpty()) {
            return;
        }
        String hint = componentHint();
        if (!hint.isEmpty() && !hint.equals(lastHint)) {
            lastHint = hint;
            logger.warn("The energy price plane has no consumption price{}", hint);
        }
    }

    private static List<String> split(@Nullable Object value) {
        List<String> entries = new ArrayList<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object entry : iterable) {
                add(entries, String.valueOf(entry));
            }
        } else if (value != null) {
            for (String entry : value.toString().split(",")) {
                add(entries, entry);
            }
        }
        return entries;
    }

    private static void add(List<String> entries, String entry) {
        String trimmed = entry.trim();
        if (!trimmed.isEmpty()) {
            entries.add(trimmed);
        }
    }

    private static Optional<PriceRole> role(String name) {
        String normalized = name.replace("_", "").toLowerCase(Locale.ROOT);
        for (PriceRole role : PriceRole.values()) {
            if (role.name().replace("_", "").toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }

    private static List<String> knownRoles() {
        List<String> names = new ArrayList<>();
        for (PriceRole role : PriceRole.values()) {
            names.add(role.name().toLowerCase(Locale.ROOT));
        }
        return names;
    }
}
