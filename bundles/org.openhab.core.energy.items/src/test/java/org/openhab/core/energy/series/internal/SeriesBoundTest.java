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
package org.openhab.core.energy.series.internal;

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
 * Asserts this package only reads a persisted future series: it does not command an Item, update an Item's state,
 * mutate the Item registry or store through a persistence service. Sources are scanned comment-stripped. Widen the
 * bound deliberately, with the argument written next to it, if a writer is ever added.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class SeriesBoundTest {

    /** Returns the source with comments blanked out, as this class names the tokens it forbids. */
    private static String codeOf(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$",
                " ");
    }

    private static List<Path> mainSources() throws IOException {
        Path main = Path.of("src", "main", "java", "org", "openhab", "core", "energy", "series");
        assertThat("the source tree must be where this test expects it", Files.isDirectory(main), is(true));
        try (Stream<Path> sources = Files.walk(main)) {
            return sources.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    @Test
    public void thisBundleWritesToNoItemEither() throws IOException {
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSources()) {
            String code = codeOf(file);
            for (String forbidden : List.of("sendCommand", "postUpdate", "ItemEventFactory", "ItemCommandEvent",
                    "ItemStateEvent", "ItemStateUpdatedEvent", "ItemTimeSeriesEvent", "setState(", "EventPublisher",
                    "ItemRegistry")) {
                if (code.contains(forbidden)) {
                    offenses.add(file.getFileName() + " uses " + forbidden);
                }
            }
        }

        assertThat(offenses, is(empty()));
    }

    @Test
    public void persistenceIsQueriedAndNeverStoredTo() throws IOException {
        List<String> querying = new ArrayList<>();
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSources()) {
            String code = codeOf(file);
            if (code.contains(".query(")) {
                querying.add(file.getFileName().toString());
            }
            for (String forbidden : List.of(".store(", "ModifiablePersistenceService", ".remove(")) {
                if (code.contains(forbidden)) {
                    offenses.add(file.getFileName() + " uses " + forbidden);
                }
            }
        }

        assertThat("the reader is the only thing that queries", querying, contains("ItemPriceSeriesReader.java"));
        assertThat(offenses, is(empty()));
    }

    @Test
    public void theEngineDoesNotDependOnTheBundleThisPackageShipsIn() throws IOException {
        for (String bundle : List.of("org.openhab.core.energy", "org.openhab.core.energy.engine")) {
            Path pom = Path.of("..", bundle, "pom.xml");
            assertThat(bundle + " must be where this test expects it", Files.isRegularFile(pom), is(true));
            assertThat(Files.readString(pom, StandardCharsets.UTF_8),
                    not(containsString("org.openhab.core.energy.items")));
        }
        assertThat("and this bundle does depend on the engine",
                Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8),
                containsString("<artifactId>org.openhab.core.energy.engine</artifactId>"));
    }
}
