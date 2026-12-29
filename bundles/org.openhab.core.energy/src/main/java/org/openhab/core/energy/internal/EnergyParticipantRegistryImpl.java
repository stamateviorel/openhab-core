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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.energy.BlockedParticipant;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.EnergyConsumer;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.EnergyParticipantRegistry;
import org.openhab.core.energy.EnergyProvider;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ParticipantDeclaration;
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
 * Merges what every {@link EnergyParticipantSource} states into one view of the site's participants.
 * <p>
 * It holds no lock: every call asks the sources for their snapshots, and the last result is used again when they
 * handed out what it was made of.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantRegistry.class, configurationPid = EnergyConstants.CONFIGURATION_PID, configurationPolicy = ConfigurationPolicy.OPTIONAL)
public class EnergyParticipantRegistryImpl implements EnergyParticipantRegistry {

    /** The configuration key listing the source ids to use. */
    public static final String CONFIG_SOURCES = "declarationSources";

    private final Logger logger = LoggerFactory.getLogger(EnergyParticipantRegistryImpl.class);

    /**
     * The fixed precedence chain: the more authoritative origin first, then the higher ranking the source states
     * ({@link EnergyParticipantSource#getServiceRanking()}), then the source id so that the order is total and
     * stateless. The OSGi {@code service.ranking} property is not read.
     */
    private static final Comparator<ParticipantDeclaration> BY_AUTHORITY = Comparator
            .comparingInt((ParticipantDeclaration declaration) -> declaration.origin().rank()).reversed()
            .thenComparing(Comparator.comparingInt(ParticipantDeclaration::serviceRanking).reversed())
            .thenComparing(ParticipantDeclaration::sourceId);

    private final List<AskedSource> sources = new CopyOnWriteArrayList<>();

    private volatile List<String> enabledSources = List.of();

    private volatile Resolution resolution = new Resolution(List.of(), List.of(), Map.of());

    /** What one enabled source answered, with what decides how much its answer counts. */
    private record Answer(String sourceId, DeclarationOrigin origin, int serviceRanking, DeclarationSnapshot snapshot) {
    }

    /** The answers of the sources, every declaration in them, and the effective ones by participant id in id order. */
    private record Resolution(List<Answer> answers, List<ParticipantDeclaration> declarations,
            Map<String, ParticipantDeclaration> effective) {
    }

    /** Creates the registry. */
    @Activate
    public EnergyParticipantRegistryImpl(Map<String, @Nullable Object> configuration) {
        applyConfiguration(configuration);
    }

    /** Applies a changed configuration, which the next call uses. */
    @Modified
    protected void modified(Map<String, @Nullable Object> configuration) {
        applyConfiguration(configuration);
    }

    @Reference(cardinality = ReferenceCardinality.MULTIPLE, policy = ReferencePolicy.DYNAMIC)
    protected void addSource(EnergyParticipantSource source) {
        AskedSource asked = new AskedSource(source);
        String sourceId = asked.sourceId();
        if (sourceId.isEmpty() || sourceId.indexOf(':') >= 0) {
            logger.warn("Energy participant source id '{}' is blank or holds a colon, {} is ignored", sourceId,
                    source.getClass().getName());
            return;
        }
        synchronized (sources) {
            if (sources.stream().anyMatch(known -> known.sourceId().equals(sourceId))) {
                logger.warn(
                        "Energy participant source id '{}' is in use already, {} is ignored until it registers again",
                        sourceId, source.getClass().getName());
                return;
            }
            sources.add(asked);
        }
    }

    protected void removeSource(EnergyParticipantSource source) {
        sources.removeIf(known -> known.isAsking(source));
    }

    @Override
    public Collection<EnergyParticipant> getParticipants() {
        return resolve().effective().values().stream().map(ParticipantDeclaration::participant).toList();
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
    public Collection<ParticipantDeclaration> getAll() {
        return resolve().declarations();
    }

    @Override
    public @Nullable ParticipantDeclaration getEffectiveDeclaration(String participantId) {
        return resolve().effective().get(participantId);
    }

    @Override
    public List<ParticipantDeclaration> getDeclarations(String participantId) {
        return getAll().stream().filter(declaration -> declaration.participantId().equals(participantId))
                .sorted(BY_AUTHORITY).toList();
    }

    @Override
    public List<BlockedParticipant> getBlockedParticipants() {
        List<String> enabled = enabledSources;
        List<Answer> answers = sources.stream().map(AskedSource::ask).toList();
        Map<String, ParticipantDeclaration> effective = resolve(
                answers.stream().filter(answer -> isEnabled(answer.sourceId(), enabled)).toList()).effective();
        Map<String, BlockedParticipant> blocked = new TreeMap<>();
        for (Answer answer : answers) {
            answer.snapshot().blocked().forEach((id, itemName) -> {
                if (!effective.containsKey(id)) {
                    blocked.merge(id, new BlockedParticipant(id, itemName, List.of(answer.sourceId())),
                            EnergyParticipantRegistryImpl::combine);
                }
            });
        }
        return List.copyOf(blocked.values());
    }

    private static BlockedParticipant combine(BlockedParticipant known, BlockedParticipant other) {
        List<String> sourceIds = new ArrayList<>(known.sourceIds());
        sourceIds.addAll(other.sourceIds());
        boolean metadata = other.sourceIds().contains(EnergyDeclarations.METADATA_SOURCE_ID);
        return new BlockedParticipant(known.id(), metadata ? other.itemName() : known.itemName(), sourceIds);
    }

    @Override
    public List<DeclarationProblem> getProblems() {
        return sources.stream().flatMap(source -> source.ask().snapshot().problems().stream())
                .sorted(Comparator.comparing(DeclarationProblem::itemName)).toList();
    }

    /** Asks the enabled sources and resolves their answers. */
    private Resolution resolve() {
        List<String> enabled = enabledSources;
        return resolve(sources.stream().filter(source -> isEnabled(source.sourceId(), enabled)).map(AskedSource::ask)
                .toList());
    }

    private static boolean isEnabled(String sourceId, List<String> enabled) {
        return enabled.isEmpty() || enabled.contains(sourceId);
    }

    /** Resolves the answers of the enabled sources, unless they are the ones resolved last. */
    private Resolution resolve(List<Answer> answers) {
        Resolution current = resolution;
        if (!current.answers().equals(answers)) {
            current = newResolution(answers);
            resolution = current;
        }
        return current;
    }

    private Resolution newResolution(List<Answer> answers) {
        List<ParticipantDeclaration> declarations = answers.stream()
                .flatMap(answer -> answer.snapshot().participants().stream()
                        .map(participant -> new ParticipantDeclaration(answer.sourceId(), participant, answer.origin(),
                                answer.serviceRanking())))
                .sorted(Comparator.comparing(ParticipantDeclaration::getUID)).toList();
        Map<String, ParticipantDeclaration> effective = new TreeMap<>();
        for (ParticipantDeclaration declaration : declarations) {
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
        answers.forEach(answer -> applyBlocks(effective, answer));
        return new Resolution(answers, declarations, Collections.unmodifiableMap(effective));
    }

    /**
     * Removes every participant a source has a declaration for and cannot read, unless the declaration that survived
     * precedence is strictly more authoritative than the block.
     */
    private void applyBlocks(Map<String, ParticipantDeclaration> effective, Answer answer) {
        for (String participantId : answer.snapshot().blocked().keySet()) {
            ParticipantDeclaration incumbent = effective.get(participantId);
            if (incumbent == null || outranks(incumbent, answer)) {
                continue;
            }
            effective.remove(participantId);
            logger.debug("Participant '{}' is blocked: source '{}' has a declaration for it that it cannot read, and "
                    + "no lower-ranked statement takes its place", participantId, answer.sourceId());
        }
    }

    /**
     * Tells whether a declaration is strictly more authoritative than a source, and therefore survives that source's
     * block.
     */
    private static boolean outranks(ParticipantDeclaration declaration, Answer blocking) {
        int byOrigin = Integer.compare(declaration.origin().rank(), blocking.origin().rank());
        return byOrigin != 0 ? byOrigin > 0 : declaration.serviceRanking() > blocking.serviceRanking();
    }

    private void applyConfiguration(Map<String, @Nullable Object> configuration) {
        enabledSources = ConfigLists.toList(configuration.get(CONFIG_SOURCES));
        logger.debug("Energy declaration sources: {}", enabledSources.isEmpty() ? "all" : enabledSources);
    }

    /** One source and what it answered last, which stands in while it fails to answer. */
    private final class AskedSource {

        private final EnergyParticipantSource source;
        private final String sourceId;
        private volatile Answer last;
        private volatile boolean failing;

        AskedSource(EnergyParticipantSource source) {
            this.source = source;
            this.sourceId = source.getSourceId().trim();
            this.last = new Answer(sourceId, source.getOrigin(), source.getServiceRanking(), DeclarationSnapshot.EMPTY);
        }

        String sourceId() {
            return sourceId;
        }

        boolean isAsking(EnergyParticipantSource other) {
            return source.equals(other);
        }

        Answer ask() {
            Answer previous = last;
            try {
                DeclarationSnapshot snapshot = Objects.requireNonNull(source.getSnapshot(), "no snapshot");
                failing = false;
                if (!previous.snapshot().equals(snapshot)) {
                    previous = new Answer(sourceId, previous.origin(), previous.serviceRanking(), snapshot);
                    last = previous;
                }
            } catch (RuntimeException e) {
                if (!failing) {
                    failing = true;
                    logger.warn("Energy participant source '{}' failed, what it said before stays: {}", sourceId,
                            e.getMessage(), e);
                }
            }
            return previous;
        }
    }
}
