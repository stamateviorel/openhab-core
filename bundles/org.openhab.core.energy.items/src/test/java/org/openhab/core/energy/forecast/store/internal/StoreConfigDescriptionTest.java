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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import javax.xml.parsers.DocumentBuilderFactory;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.forecast.internal.HeatingDemandParameters;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Holds the parameters this package's components read to the ones the shared settings page declares for them.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class StoreConfigDescriptionTest {

    private static final Path PAGES = Path.of("..", "org.openhab.core.energy.engine", "src", "main", "resources",
            "OH-INF", "config");

    @Test
    public void theStoreParametersAreDeclaredExactlyAsTheyAreRead() throws Exception {
        assertThat(declared("energy-forecast.xml", Set.of("storage", "conflicts")),
                is(new TreeSet<>(StoreConfiguration.CONFIG_KEYS)));
    }

    @Test
    public void theHeatingDemandParametersAreDeclaredExactlyAsTheyAreRead() throws Exception {
        Set<String> read = new TreeSet<>(HeatingDemandParameters.CONFIG_KEYS);
        read.add(HeatingDemandPublisher.CONFIG_DEMAND_ITEM);
        assertThat(declared("energy-forecast.xml", Set.of("building", "preheating")), is(read));
    }

    private static Set<String> declared(String file, Set<String> groups) throws Exception {
        Set<String> names = new TreeSet<>();
        try (var stream = Files.newInputStream(PAGES.resolve(file))) {
            NodeList parameters = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stream)
                    .getElementsByTagName("parameter");
            for (int i = 0; i < parameters.getLength(); i++) {
                Element parameter = (Element) parameters.item(i);
                if (groups.contains(parameter.getAttribute("groupName"))) {
                    names.add(parameter.getAttribute("name"));
                }
            }
        }
        return names;
    }
}
