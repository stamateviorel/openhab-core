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
package org.openhab.core.energy.forecast.store.internal;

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
 * Asserts the bound on what the forecast store package writes: history and one named Item's time series, never a
 * command or a state update that would move a device, and the framework bundle does not depend on this one.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class WriteBoundTest {

    /** Returns the source with comments blanked out, so the scan judges code rather than prose. */
    private static String codeOf(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$",
                " ");
    }

    private static final Path OWN_PACKAGE = Path.of("src", "main", "java", "org", "openhab", "core", "energy",
            "forecast", "store");
    private static final Path FRAMEWORK = Path.of("..", "org.openhab.core.energy", "src", "main", "java");

    private static List<Path> mainSourcesOf(Path main) throws IOException {
        assertThat("the source tree must be where this test expects it", Files.isDirectory(main), is(true));
        try (Stream<Path> sources = Files.walk(main)) {
            return sources.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    @Test
    public void nothingInThisBundleCommandsAnItemOrChangesItsCurrentState() throws IOException {
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSourcesOf(OWN_PACKAGE)) {
            String code = codeOf(file);
            for (String forbidden : List.of("sendCommand", "postUpdate", "ItemCommandEvent", "ItemStateEvent",
                    "ItemStateUpdatedEvent", "setState(")) {
                if (code.contains(forbidden)) {
                    offenses.add(file.getFileName() + " calls " + forbidden);
                }
            }
        }

        assertThat(offenses, is(empty()));
    }

    @Test
    public void theWritingIsConfinedToTwoClasses() throws IOException {
        List<String> publishing = new ArrayList<>();
        List<String> storing = new ArrayList<>();
        for (Path file : mainSourcesOf(OWN_PACKAGE)) {
            String code = codeOf(file);
            if (code.contains(".post(")) {
                publishing.add(file.getFileName().toString());
            }
            if (code.contains(".store(")) {
                storing.add(file.getFileName().toString());
            }
        }

        assertThat(publishing, contains("HeatingDemandPublisher.java"));
        assertThat(storing, contains("PersistenceLayeredStore.java"));
    }

    @Test
    public void theFrameworkBundleDoesNotKnowThisOneExists() throws IOException {
        List<String> referring = new ArrayList<>();
        for (Path file : mainSourcesOf(FRAMEWORK)) {
            if (codeOf(file).contains("org.openhab.core.energy.forecast.store")) {
                referring.add(file.getFileName().toString());
            }
        }

        assertThat(referring, is(empty()));
    }

    @Test
    public void theFrameworkBundleStillNamesNoPersistenceCall() throws IOException {
        List<String> offenses = new ArrayList<>();
        for (Path file : mainSourcesOf(FRAMEWORK)) {
            String code = codeOf(file).replace("PersistenceServiceConfigurationRegistry", "")
                    .replace("PersistenceServiceConfiguration", "");
            for (String forbidden : List.of(".store(", ".query(", "FilterCriteria", "HistoricItem",
                    "ModifiablePersistenceService")) {
                if (code.contains(forbidden)) {
                    offenses.add(file.getFileName() + " uses " + forbidden);
                }
            }
        }

        assertThat(offenses, is(empty()));
    }
}
