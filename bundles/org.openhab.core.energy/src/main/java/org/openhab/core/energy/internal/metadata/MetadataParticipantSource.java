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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.internal.DeclarationStatusReporter;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.energy.spi.AbstractEnergyParticipantSource;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.energy.spi.ProgramSelector;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataPredicates;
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
public class MetadataParticipantSource extends AbstractEnergyParticipantSource
        implements RegistryChangeListener<Metadata> {

    private final Logger logger = LoggerFactory.getLogger(MetadataParticipantSource.class);

    private final MetadataRegistry metadataRegistry;
    private final DeclarationStatusReporter configStatus;
    private final ProgramSelector.ProgramListener programListener = this::selectProgram;
    private volatile @Nullable ProgramSelector programSelector;

    /**
     * Maps an item name to the participant id its declaration produced, so that a declaration whose {@code id} key
     * changed, or which was deleted, withdraws the right participant.
     */
    private final Map<String, String> participantIdsByItemName = new ConcurrentHashMap<>();

    /**
     * Every readable declaration by the item carrying it. Two items may claim one id; the first by name declares it
     * and the other takes over when the first lets go, whatever order the changes arrive in.
     */
    private final Map<String, ParsedDeclaration> parsedByItemName = new ConcurrentHashMap<>();

    /** What was last said about each item's declaration, so an unchanged one is not said again. */
    private final Map<String, String> reportedByItemName = new ConcurrentHashMap<>();

    /**
     * Maps an item name to the identities its unreadable declaration is blocking, so that correcting the declaration -
     * or deleting it - lifts exactly those blocks and no others.
     */
    private final Map<String, Set<String>> blockedIdsByItemName = new ConcurrentHashMap<>();

    /** The declarations with named programs, by the item carrying them, so a change of the program Item finds them. */
    private final Map<String, ParsedDeclaration> programmedByItemName = new ConcurrentHashMap<>();

    /** Creates the source. */
    @Activate
    public MetadataParticipantSource(final @Reference MetadataRegistry metadataRegistry,
            final @Reference DeclarationStatusReporter configStatus) {
        super(EnergyDeclarations.METADATA_SOURCE_ID, DeclarationOrigin.EXPLICIT);
        this.metadataRegistry = metadataRegistry;
        this.configStatus = configStatus;
    }

    /**
     * Starts following changes, then reads every declaration that already exists, so one made in between is not
     * missed. Applying a declaration twice is harmless.
     */
    @Activate
    protected void activate() {
        metadataRegistry.addRegistryChangeListener(this);
        metadataRegistry.stream().filter(MetadataPredicates.hasNamespace(EnergyMetadataParser.NAMESPACE))
                .forEach(this::apply);
    }

    /** Stops following changes and withdraws every declaration of this source. */
    @Deactivate
    protected void deactivate() {
        metadataRegistry.removeRegistryChangeListener(this);
        withdrawAll();
        participantIdsByItemName.keySet().forEach(configStatus::declarationWithdrawn);
        participantIdsByItemName.clear();
        blockedIdsByItemName.keySet().forEach(configStatus::declarationWithdrawn);
        blockedIdsByItemName.clear();
        programmedByItemName.clear();
        parsedByItemName.clear();
    }

    /**
     * Takes what tells which program a program Item names. Without it every device runs as declared, without the
     * values of a program.
     */
    @Reference(cardinality = ReferenceCardinality.OPTIONAL, policy = ReferencePolicy.DYNAMIC)
    protected void setProgramSelector(ProgramSelector selector) {
        programSelector = selector;
        selector.addProgramListener(programListener);
        selectPrograms();
    }

    protected void unsetProgramSelector(ProgramSelector selector) {
        selector.removeProgramListener(programListener);
        if (selector.equals(programSelector)) {
            programSelector = null;
            selectPrograms();
        }
    }

    /** Declares every participant whose program Item changed with the values of the program it now names. */
    private synchronized void selectProgram(String programItem, @Nullable String program) {
        programmedByItemName.forEach((itemName, parsed) -> {
            if (programItem.equals(parsed.programItem())
                    && itemName.equals(ownerOf(parsed.participant().id()).orElse(null))) {
                declare(parsed.participantFor(program));
                logger.debug("Item '{}' selects program '{}' of energy participant '{}'", programItem, program,
                        parsed.participant().id());
            }
        });
    }

    private synchronized void selectPrograms() {
        programmedByItemName.values().stream().map(ParsedDeclaration::programItem).distinct().toList()
                .forEach(programItem -> {
                    if (programItem != null) {
                        selectProgram(programItem, programOf(programItem));
                    }
                });
    }

    private @Nullable String programOf(@Nullable String programItem) {
        ProgramSelector selector = programSelector;
        return programItem == null || selector == null ? null : selector.selectedProgram(programItem);
    }

    @Override
    public void added(Metadata element) {
        apply(element);
    }

    @Override
    public void updated(Metadata oldElement, Metadata element) {
        apply(element);
    }

    @Override
    public void removed(Metadata element) {
        if (EnergyMetadataParser.NAMESPACE.equals(element.getUID().getNamespace())) {
            withdrawItem(element.getUID().getItemName());
        }
    }

    private synchronized void apply(Metadata metadata) {
        if (!EnergyMetadataParser.NAMESPACE.equals(metadata.getUID().getNamespace())) {
            return;
        }
        String itemName = metadata.getUID().getItemName();
        ParsedDeclaration parsed;
        try {
            parsed = EnergyMetadataParser.parse(itemName, metadata.getValue(), metadata.getConfiguration());
        } catch (EnergyMetadataParseException e) {
            programmedByItemName.remove(itemName);
            parsedByItemName.remove(itemName);
            blockIdentitiesOf(itemName, metadata).forEach(this::settle);
            String message = String.valueOf(e.getMessage());
            if (!message.equals(reportedByItemName.put(itemName, message))) {
                logger.warn("Energy declaration on item '{}' skipped: {}", itemName, message);
            }
            configStatus.declarationRejected(itemName, e.getMessage() + " - the device stays unmanaged");
            return;
        }
        String participantId = parsed.participant().id();
        String previousId = participantIdsByItemName.put(itemName, participantId);
        parsedByItemName.put(itemName, parsed);
        if (parsed.programItem() != null && !parsed.programs().isEmpty()) {
            programmedByItemName.put(itemName, parsed);
        } else {
            programmedByItemName.remove(itemName);
        }
        if (previousId != null && !previousId.equals(participantId)) {
            settle(previousId);
        }
        // Declare before lifting the block: lifting first would let a lower-ranked statement win in between.
        settle(participantId);
        liftBlocks(itemName);
        logger.debug("Item '{}' declares energy participant '{}'", itemName, participantId);
    }

    /**
     * Declares an id for the item that owns it, or withdraws it when no item claims it any more, and tells each
     * claimant where it stands.
     */
    private void settle(String participantId) {
        Optional<String> owner = ownerOf(participantId);
        if (owner.isEmpty()) {
            withdraw(participantId);
            return;
        }
        ParsedDeclaration owning = parsedByItemName.get(owner.get());
        if (owning != null) {
            declare(owning.participantFor(programOf(owning.programItem())));
        }
        participantIdsByItemName.forEach((itemName, id) -> {
            ParsedDeclaration parsed = parsedByItemName.get(itemName);
            if (id.equals(participantId) && parsed != null) {
                report(itemName, parsed, owner.get());
            }
        });
    }

    /** The first item by name among those whose readable declaration claims the id. */
    private Optional<String> ownerOf(String participantId) {
        return participantIdsByItemName.entrySet().stream().filter(entry -> entry.getValue().equals(participantId))
                .map(Map.Entry::getKey).sorted().findFirst();
    }

    private void report(String itemName, ParsedDeclaration parsed, String owner) {
        List<String> warnings = new ArrayList<>(parsed.warnings());
        if (!owner.equals(itemName)) {
            warnings.add("id '" + parsed.participant().id() + "' is declared by item '" + owner
                    + "' too, which keeps it; this declaration is not used");
        }
        String said = String.join("\n", warnings);
        if (!said.equals(reportedByItemName.put(itemName, said))) {
            warnings.forEach(warning -> logger.warn("Energy declaration on item '{}': {}", itemName, warning));
        }
        configStatus.declarationAccepted(itemName, warnings);
    }

    /** Blocks every identity a refused declaration is about, and returns them. */
    private Set<String> blockIdentitiesOf(String itemName, Metadata metadata) {
        Set<String> identities = new TreeSet<>();
        identities.add(EnergyMetadataParser.participantId(itemName, metadata.getConfiguration()));
        String previousId = participantIdsByItemName.remove(itemName);
        if (previousId != null) {
            identities.add(previousId);
        }
        Set<String> lifted = blockedIdsByItemName.getOrDefault(itemName, Set.of());
        lifted.stream().filter(id -> !identities.contains(id)).forEach(this::unblock);
        blockedIdsByItemName.put(itemName, identities);
        identities.forEach(id -> block(id, itemName));
        return identities;
    }

    /** Lifts every block this item holds, which is what correcting or deleting its declaration means. */
    private void liftBlocks(String itemName) {
        blockedIdsByItemName.getOrDefault(itemName, Set.of()).forEach(this::unblock);
        blockedIdsByItemName.remove(itemName);
    }

    private synchronized void withdrawItem(String itemName) {
        configStatus.declarationWithdrawn(itemName);
        reportedByItemName.remove(itemName);
        programmedByItemName.remove(itemName);
        parsedByItemName.remove(itemName);
        liftBlocks(itemName);
        String participantId = participantIdsByItemName.remove(itemName);
        if (participantId != null) {
            settle(participantId);
        }
    }
}
