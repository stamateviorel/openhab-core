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

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.common.registry.RegistryChangeListener;
import org.openhab.core.energy.internal.DeclarationStatusReporter;
import org.openhab.core.energy.internal.metadata.EnergyMetadataParser.ParsedDeclaration;
import org.openhab.core.energy.spi.AbstractEnergyParticipantSource;
import org.openhab.core.energy.spi.DeclarationOrigin;
import org.openhab.core.energy.spi.EnergyDeclarations;
import org.openhab.core.energy.spi.EnergyParticipantSource;
import org.openhab.core.items.Metadata;
import org.openhab.core.items.MetadataKey;
import org.openhab.core.items.MetadataPredicates;
import org.openhab.core.items.MetadataRegistry;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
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

    /**
     * Maps an item name to the participant id its declaration produced, so that a declaration whose {@code id} key
     * changed, or which was deleted, withdraws the right participant.
     */
    private final Map<String, String> participantIdsByItemName = new ConcurrentHashMap<>();

    /** What was last said about each item's declaration, so an unchanged one is not said again. */
    private final Map<String, String> reportedByItemName = new ConcurrentHashMap<>();

    /**
     * Maps an item name to the identities its unreadable declaration is blocking, so that correcting the declaration -
     * or deleting it - lifts exactly those blocks and no others.
     */
    private final Map<String, Set<String>> blockedIdsByItemName = new ConcurrentHashMap<>();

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
            blockIdentitiesOf(itemName, metadata);
            String message = String.valueOf(e.getMessage());
            if (!message.equals(reportedByItemName.put(itemName, message))) {
                logger.warn("Energy declaration on item '{}' skipped: {}", itemName, message);
            }
            configStatus.declarationRejected(itemName, e.getMessage() + " - the device stays unmanaged");
            return;
        }
        String warnings = String.join("\n", parsed.warnings());
        if (!warnings.equals(reportedByItemName.put(itemName, warnings))) {
            parsed.warnings().forEach(warning -> logger.warn("Energy declaration on item '{}': {}", itemName, warning));
        }
        configStatus.declarationAccepted(itemName, parsed.warnings());

        String participantId = parsed.participant().id();
        participantIdsByItemName.entrySet().stream()
                .filter(entry -> entry.getValue().equals(participantId) && !entry.getKey().equals(itemName)).findFirst()
                .ifPresent(other -> logger.warn(
                        "Energy declaration on item '{}' uses id '{}', which item '{}' declares too; the later one wins",
                        itemName, participantId, other.getKey()));
        String previousId = participantIdsByItemName.put(itemName, participantId);
        if (previousId != null && !previousId.equals(participantId)) {
            withdraw(previousId);
        }
        // Declare before lifting the block: lifting first would let a lower-ranked statement win in between.
        declare(parsed.participant());
        liftBlocks(itemName);
        logger.debug("Item '{}' declares energy participant '{}'", itemName, participantId);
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
        liftBlocks(itemName);
        String participantId = participantIdsByItemName.remove(itemName);
        if (participantId != null) {
            withdraw(participantId);
            // An item that shared the id takes the participant over again.
            participantIdsByItemName.entrySet().stream().filter(entry -> entry.getValue().equals(participantId))
                    .map(Map.Entry::getKey).findFirst().ifPresent(other -> {
                        Metadata metadata = metadataRegistry
                                .get(new MetadataKey(EnergyMetadataParser.NAMESPACE, other));
                        if (metadata != null) {
                            apply(metadata);
                        }
                    });
        }
    }
}
