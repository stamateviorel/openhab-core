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

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Guards that the contracts bundle can read metadata but cannot resolve any type that writes to an Item.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ReadOnlyItemAccessTest {

    /** No compiled class may reference item events, the ItemRegistry or an EventPublisher. */
    @Test
    public void theCompiledBundleCannotResolveAnyItemWritingType() throws IOException {
        List<String> offences = new ArrayList<>();
        List<String> readingMetadata = new ArrayList<>();
        Path classes = Path.of("target", "classes");
        assertThat(Files.isDirectory(classes), is(true));
        try (Stream<Path> compiled = Files.walk(classes)) {
            for (Path file : compiled.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                // ISO-8859-1 maps bytes one-to-one onto chars, so an ASCII needle matches the constant pool
                String constantPool = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                for (String forbidden : List.of("org/openhab/core/items/events", "org/openhab/core/items/ItemRegistry",
                        "org/openhab/core/events/EventPublisher")) {
                    if (constantPool.contains(forbidden)) {
                        offences.add(file.getFileName() + " references " + forbidden);
                    }
                }
                if (constantPool.contains("org/openhab/core/items/MetadataRegistry")) {
                    readingMetadata.add(file.getFileName().toString());
                }
            }
        }

        assertThat(offences, is(empty()));
        assertThat("the scan must see a reference at all, or it proves nothing", readingMetadata, is(not(empty())));
    }
}
