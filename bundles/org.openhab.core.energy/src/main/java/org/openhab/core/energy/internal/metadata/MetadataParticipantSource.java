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
package org.openhab.core.energy.internal.metadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.DeclarationProblem;
import org.openhab.core.energy.EnergyParticipant;
import org.openhab.core.energy.internal.ParticipantDeclarationStatus;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.DeclarationSnapshot;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Declaration mechanism (a): participants declared by the user in the {@code energy} item-metadata namespace.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
@Component(immediate = true, service = EnergyParticipantSource.class)
public class MetadataParticipantSource implements EnergyParticipantSource, RegistryChangeListener<Metadata> {

    private final Logger logger = LoggerFactory.getLogger(MetadataParticipantSource.class);

    private final MetadataRegistry metadataRegistry;
    private final ParticipantDeclarationStatus configStatus;
    private final SelectedPrograms selectedPrograms = new SelectedPrograms(this::publish);

    /** What each Item declares, in the order of the Item names. Guarded by this. */
    private final Map<String, Declaration> declarations = new TreeMap<>();

    /** Guarded by this. */
    private boolean active;

    private volatile DeclarationSnapshot snapshot = DeclarationSnapshot.EMPTY;

    /** What the declaration on one Item comes to. */
    private sealed interface Declaration {
    }

    /** A declaration that can be read. */
    private record Accepted(ParsedDeclaration parsed) implements Declaration {
    }

    /** A declaration that cannot be read, with the ids it claims. */
    private record Refused(String reason, Set<String> claimedIds) implements Declaration {
    }

    /** Creates the source. */
    @Activate
    public MetadataParticipantSource(final @Reference MetadataRegistry metadataRegistry,
            final @Reference ParticipantDeclarationStatus configStatus) {
        this.metadataRegistry = metadataRegistry;
        this.configStatus = configStatus;
    }

    /**
     * Starts following changes, then reads every declaration that already exists, so one made in between is not
     * missed. Reading a declaration twice is harmless.
     */
    @Activate
    protected void activate() {
        synchronized (this) {
            active = true;
        }
        metadataRegistry.addRegistryChangeListener(this);
        metadataRegistry.stream().map(Metadata::getUID).forEach(this::read);
    }

    /** Stops following changes and withdraws every declaration of this source. */
    @Deactivate
    protected void deactivate() {
        metadataRegistry.removeRegistryChangeListener(this);
        synchronized (this) {
            active = false;
            declarations.clear();
            publish();
        }
    }

    /**
     * Takes what tells which program a program Item names. Without it every device runs as declared, without the
     * values of a program.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setProgramSelector(ProgramSelector selector) {
        selectedPrograms.setSelector(selector);
    }

    protected void unsetProgramSelector(ProgramSelector selector) {
        selectedPrograms.unsetSelector(selector);
    }

    @Override
    public String getSourceId() {
        return EnergyDeclarations.METADATA_SOURCE_ID;
    }

    @Override
    public DeclarationOrigin getOrigin() {
        return DeclarationOrigin.EXPLICIT;
    }

    @Override
    public DeclarationSnapshot getSnapshot() {
        return snapshot;
    }

    @Override
    public void added(Metadata element) {
        read(element.getUID());
    }

    @Override
    public void updated(Metadata oldElement, Metadata element) {
        read(element.getUID());
    }

    @Override
    public void removed(Metadata element) {
        read(element.getUID());
    }

    /**
     * Reads what the registry holds for a key now, whatever the event said: events can arrive late and out of order.
     */
    private void read(MetadataKey key) {
        if (!EnergyMetadataParser.NAMESPACE.equals(key.getNamespace())) {
            return;
        }
        Metadata metadata = metadataRegistry.get(key);
        Declaration declaration = metadata == null ? null : parse(key.getItemName(), metadata);
        String programItem = programItemOf(declaration);
        if (programItem == null) {
            accept(key, metadata, declaration);
        } else {
            selectedPrograms.whileFollowing(programItem, () -> accept(key, metadata, declaration));
        }
    }

    private Declaration parse(String itemName, Metadata metadata) {
        try {
            return new Accepted(EnergyMetadataParser.parse(itemName, metadata.getValue(), metadata.getConfiguration()));
        } catch (EnergyMetadataParseException e) {
            return new Refused(String.valueOf(e.getMessage()), Set.of(claimedId(itemName, metadata)));
        } catch (RuntimeException e) {
            // Anything else the parser throws is a defect, but it refuses this one declaration only.
            logger.debug("Reading the energy declaration on item '{}' failed", itemName, e);
            return new Refused("an unexpected error occurred, the debug log has the details",
                    Set.of(claimedId(itemName, metadata)));
        }
    }

    /** The id a refused declaration claims, or the Item name when even the id cannot be read. */
    private static String claimedId(String itemName, Metadata metadata) {
        try {
            return EnergyMetadataParser.participantId(itemName, metadata.getConfiguration());
        } catch (RuntimeException e) {
            return itemName;
        }
    }

    private static @Nullable String programItemOf(@Nullable Declaration declaration) {
        return declaration instanceof Accepted accepted && !accepted.parsed().programs().isEmpty()
                ? accepted.parsed().programItem()
                : null;
    }

    /**
     * Puts what was read in place, unless the registry holds something else by now, whose event brings that. The
     * registry calls its listeners only after releasing its own lock, so asking it with this lock held is safe.
     */
    private synchronized void accept(MetadataKey key, @Nullable Metadata metadata, @Nullable Declaration declaration) {
        if (!active || !isCurrent(key, metadata)) {
            return;
        }
        String itemName = key.getItemName();
        if (declaration == null) {
            declarations.remove(itemName);
        } else if (declaration instanceof Refused refused
                && declarations.get(itemName) instanceof Accepted(ParsedDeclaration before)) {
            // The id the Item had while it could be read stays claimed for this one edit only, as after a restart.
            Set<String> claimedIds = new HashSet<>(refused.claimedIds());
            claimedIds.add(before.participant().id());
            declarations.put(itemName, new Refused(refused.reason(), claimedIds));
        } else {
            declarations.put(itemName, declaration);
        }
        publish();
    }

    private boolean isCurrent(MetadataKey key, @Nullable Metadata metadata) {
        Metadata current = metadataRegistry.get(key);
        if (current == null || metadata == null) {
            return current == null && metadata == null;
        }
        return current.getValue().equals(metadata.getValue())
                && current.getConfiguration().equals(metadata.getConfiguration());
    }

    /**
     * Makes the snapshot of the declarations. When several Items claim one id, the first by name decides: its readable
     * declaration is the one declared, its unreadable declaration blocks the id.
     */
    private synchronized void publish() {
        Map<String, EnergyParticipant> participants = new TreeMap<>();
        Map<String, String> owners = new TreeMap<>();
        Map<String, String> blocked = new TreeMap<>();
        List<DeclarationProblem> problems = new ArrayList<>();
        declarations.forEach((itemName, declaration) -> {
            if (declaration instanceof Refused refused) {
                refused.claimedIds().stream().filter(id -> !owners.containsKey(id))
                        .forEach(id -> blocked.putIfAbsent(id, itemName));
                problems.add(new DeclarationProblem(itemName, true, refused.reason()));
            } else if (declaration instanceof Accepted(ParsedDeclaration parsed)) {
                String id = parsed.participant().id();
                parsed.warnings().forEach(warning -> problems.add(new DeclarationProblem(itemName, false, warning)));
                String blocker = blocked.get(id);
                if (blocker != null) {
                    problems.add(new DeclarationProblem(itemName, false, "id '" + id + "' is claimed by item '"
                            + blocker
                            + "' too, whose declaration cannot be read and goes first; this declaration is not used"));
                }
                String owner = owners.putIfAbsent(id, itemName);
                if (owner == null) {
                    participants.put(id, parsed.participantFor(selectedPrograms.programOf(programItemOf(declaration))));
                } else {
                    problems.add(new DeclarationProblem(itemName, false, "id '" + id + "' is declared by item '" + owner
                            + "' too, which keeps it; this declaration is not used"));
                }
            }
        });
        List<DeclarationProblem> before = snapshot.problems();
        DeclarationSnapshot current = new DeclarationSnapshot(participants.values(), blocked, problems);
        if (!snapshot.equals(current)) {
            snapshot = current;
        }
        selectedPrograms.useOnly(declarations.values().stream().map(MetadataParticipantSource::programItemOf)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        log(before, problems);
        // Reported with the lock held, so that a later report is not overtaken.
        configStatus.report(problems);
    }

    /** Logs the problems of every Item that has others than before. */
    private void log(List<DeclarationProblem> before, List<DeclarationProblem> now) {
        Map<String, List<DeclarationProblem>> known = before.stream()
                .collect(Collectors.groupingBy(DeclarationProblem::itemName));
        now.stream().collect(Collectors.groupingBy(DeclarationProblem::itemName, TreeMap::new, Collectors.toList()))
                .forEach((itemName, problems) -> {
                    if (!problems.equals(known.get(itemName))) {
                        problems.forEach(problem -> logger.warn("Energy declaration on item '{}'{}: {}", itemName,
                                problem.refused() ? " skipped" : "", problem.message()));
                    }
                });
    }
}
