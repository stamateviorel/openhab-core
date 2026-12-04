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
package org.openhab.core.energy.internal;

import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.AbstractRegistry;
import org.openhab.core.common.registry.Provider;
import org.openhab.core.config.core.ConfigurableService;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.spi.EnergyParticipantRegistry;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
import org.osgi.framework.Constants;
import org.osgi.service.component.ComponentContext;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.ConfigurationPolicy;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Modified;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Aggregates every {@link EnergyParticipantSource} into one view of the site's participants.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantRegistry.class, configurationPid = EnergyParticipantRegistryImpl.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL, property = Constants.SERVICE_PID
        + "=org.openhab.core.energy.declaration")
@ConfigurableService(category = "system", label = "Energy Management Declarations", description_uri = EnergyParticipantRegistryImpl.CONFIG_URI)
public class EnergyParticipantRegistryImpl extends
        AbstractRegistry<ParticipantDeclaration, String, EnergyParticipantSource> implements EnergyParticipantRegistry {

    /** The configuration pid carrying the declaration-plane settings. */
    public static final String CONFIGURATION_PID = "org.openhab.core.energy.declaration";

    /** The URI of the configuration description that renders the declaration parameters in the UI. */
    public static final String CONFIG_URI = "system:energy-declaration";

    /** The configuration key listing the source ids to use. */
    public static final String CONFIG_SOURCES = "sources";

    private final Logger logger = LoggerFactory.getLogger(EnergyParticipantRegistryImpl.class);

    /**
     * The fixed precedence chain: the more authoritative origin first, then the higher {@code service.ranking}, then
     * the source id so that the order is total and stateless.
     */
    private static final Comparator<ParticipantDeclaration> BY_AUTHORITY = Comparator
            .comparingInt((ParticipantDeclaration declaration) -> declaration.origin().rank()).reversed()
            .thenComparing(Comparator.comparingInt(ParticipantDeclaration::serviceRanking).reversed())
            .thenComparing(ParticipantDeclaration::sourceId);

    /**
     * The sources themselves, kept because a block is a statement a source makes without a declaration to carry it, and
     * {@link AbstractRegistry} hands a registry only the elements.
     */
    private final Set<EnergyParticipantSource> sources = ConcurrentHashMap.newKeySet();

    private volatile List<String> enabledSources = List.of();

    /** Creates the registry. */
    @Activate
    public EnergyParticipantRegistryImpl(Map<String, @Nullable Object> configuration) {
        super(EnergyParticipantSource.class);
        applyConfiguration(configuration);
    }

    /** Starts tracking {@link EnergyParticipantSource} providers once OSGi has activated the component. */
    @Activate
    protected void activate(ComponentContext componentContext) {
        super.activate(componentContext.getBundleContext());
    }

    @Override
    @Deactivate
    protected void deactivate() {
        super.deactivate();
    }

    /** Applies a changed configuration; the next read of the registry uses it. */
    @Modified
    protected void modified(Map<String, @Nullable Object> configuration) {
        applyConfiguration(configuration);
    }

    @Override
    public Collection<EnergyParticipant> getParticipants() {
        return resolve().values().stream().map(ParticipantDeclaration::participant).toList();
    }

    @Override
    public @Nullable EnergyParticipant getParticipant(String participantId) {
        ParticipantDeclaration declaration = getEffectiveDeclaration(participantId);
        return declaration == null ? null : declaration.participant();
    }

    @Override
    public Collection<EnergyProvider> getProviders() {
        return getParticipants().stream().filter(EnergyProvider.class::isInstance).map(EnergyProvider.class::cast)
                .toList();
    }

    @Override
    public List<EnergyConsumer> getConsumers() {
        return getParticipants().stream().filter(EnergyConsumer.class::isInstance).map(EnergyConsumer.class::cast)
                .sorted(EnergyConsumer.PRIORITY_ORDER).toList();
    }

    @Override
    public @Nullable ParticipantDeclaration getEffectiveDeclaration(String participantId) {
        return resolve().get(participantId);
    }

    @Override
    public List<ParticipantDeclaration> getDeclarations(String participantId) {
        return getAll().stream().filter(declaration -> declaration.participantId().equals(participantId))
                .sorted(BY_AUTHORITY).toList();
    }

    @Override
    protected void addProvider(Provider<ParticipantDeclaration> provider) {
        if (provider instanceof EnergyParticipantSource source) {
            sources.add(source);
        }
        super.addProvider(provider);
    }

    @Override
    protected void removeProvider(Provider<ParticipantDeclaration> provider) {
        if (provider instanceof EnergyParticipantSource source) {
            sources.remove(source);
        }
        super.removeProvider(provider);
    }

    /** Resolves the declarations into at most one per participant id. */
    private Map<String, ParticipantDeclaration> resolve() {
        Map<String, ParticipantDeclaration> effective = new LinkedHashMap<>();
        for (ParticipantDeclaration declaration : getAll()) {
            if (!isEnabled(declaration.sourceId())) {
                continue;
            }
            ParticipantDeclaration incumbent = effective.get(declaration.participantId());
            if (incumbent == null) {
                effective.put(declaration.participantId(), declaration);
            } else if (BY_AUTHORITY.compare(declaration, incumbent) < 0) {
                effective.put(declaration.participantId(), declaration);
                logger.debug("Participant '{}' is taken from source '{}', shadowing source '{}'",
                        declaration.participantId(), declaration.sourceId(), incumbent.sourceId());
            } else {
                logger.debug("Participant '{}' stays with source '{}', shadowing source '{}'",
                        declaration.participantId(), incumbent.sourceId(), declaration.sourceId());
            }
        }
        applyBlocks(effective);
        return effective;
    }

    /**
     * Removes every identity a source has a declaration for and cannot read, unless the statement that survived
     * precedence is strictly more authoritative than the block.
     */
    private void applyBlocks(Map<String, ParticipantDeclaration> effective) {
        for (EnergyParticipantSource source : sources) {
            if (!isEnabled(source.getSourceId())) {
                continue;
            }
            for (String participantId : source.getBlockedParticipants()) {
                ParticipantDeclaration incumbent = effective.get(participantId);
                if (incumbent == null || outranks(incumbent, source)) {
                    continue;
                }
                effective.remove(participantId);
                logger.debug(
                        "Participant '{}' is blocked: source '{}' has a declaration for it that it cannot read, and "
                                + "no lower-ranked statement takes its place",
                        participantId, source.getSourceId());
            }
        }
    }

    /**
     * Tells whether a declaration is strictly more authoritative than a source, and therefore survives that source's
     * block.
     */
    private static boolean outranks(ParticipantDeclaration declaration, EnergyParticipantSource source) {
        int byOrigin = Integer.compare(declaration.origin().rank(), source.getOrigin().rank());
        return byOrigin != 0 ? byOrigin > 0 : declaration.serviceRanking() > source.getServiceRanking();
    }

    private boolean isEnabled(String sourceId) {
        return enabledSources.isEmpty() || enabledSources.contains(sourceId);
    }

    private void applyConfiguration(Map<String, @Nullable Object> configuration) {
        enabledSources = ConfigLists.toList(configuration.get(CONFIG_SOURCES));
        logger.debug("Energy declaration sources: {}", enabledSources.isEmpty() ? "all" : enabledSources);
    }
}
