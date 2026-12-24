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
package org.openhab.core.energy.engine.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.energy.EnergyConstants;
import org.openhab.core.energy.level.internal.EnergyPlanCoordinator;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Holds {@code OH-INF/config/energy-plan.xml} and the coordinator that reads it to each other.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class PlanConfigDescriptionTest {

    private static final Path CONFIG_XML = Path.of("src", "main", "resources", "OH-INF", "config", "energy.xml");

    @Test
    public void thePlanParametersAreDeclaredExactlyAsTheyAreRead() throws Exception {
        assertThat(declaredParameters().keySet(), is(new TreeSet<>(EnergyPlanCoordinator.CONFIG_KEYS)));
    }

    @Test
    public void theRefreshIntervalDeclaresTheDefaultTheCoordinatorUses() throws Exception {
        Element interval = Objects
                .requireNonNull(declaredParameters().get(EnergyPlanCoordinator.CONFIG_REFRESH_INTERVAL));

        NodeList declared = interval.getElementsByTagNameNS("*", "default");
        assertThat(declared.getLength(), is(1));
        assertThat(Long.parseLong(declared.item(0).getTextContent().trim()),
                is(EnergyPlanCoordinator.DEFAULT_REFRESH_INTERVAL.toSeconds()));
        assertThat(interval.getAttribute("min"), is("0"));
        assertThat(text(interval, "description"),
                containsString("0 works it out again only when the configuration changes"));
    }

    @Test
    public void theSurplusForecastShipsNoDefaultBecauseUnsetMeansAutomatic() throws Exception {
        Element surplus = Objects
                .requireNonNull(declaredParameters().get(EnergyPlanCoordinator.CONFIG_SURPLUS_FORECAST));

        assertThat(surplus.getElementsByTagNameNS("*", "default").getLength(), is(0));
        assertThat(text(surplus, "description"), allOf(containsString("Leave unset for automatic"),
                containsString("would only repeat the solar production forecast")));
    }

    @Test
    public void everyUserVisibleStringHasATranslationKey() throws Exception {
        Map<String, String> translations = translations();

        String prefix = EnergyConstants.CONFIG_URI.replace(":", ".config.");
        declaredParameters().forEach((name, parameter) -> {
            assertThat(translations, hasEntry(prefix + "." + name + ".label", text(parameter, "label")));
            assertThat(translations, hasEntry(prefix + "." + name + ".description", text(parameter, "description")));
        });
    }

    @Test
    public void everyConfigStatusMessageKeyHasATranslation() throws Exception {
        Map<String, String> translations = translations();
        List<String> declared = new ArrayList<>();
        for (Field field : EnergyConfigStatus.class.getDeclaredFields()) {
            if (Modifier.isPublic(field.getModifiers()) && Modifier.isStatic(field.getModifiers())
                    && field.getName().startsWith("KEY_")) {
                declared.add(String.valueOf(field.get(null)));
            }
        }

        assertThat("the reflection has to find the constants, or this test passes vacuously", declared,
                hasSize(greaterThanOrEqualTo(6)));
        for (String key : declared) {
            assertThat("no translation for the '" + key + "' status message",
                    translations.keySet().stream()
                            .anyMatch(candidate -> candidate.equals("config-status.error." + key)
                                    || candidate.equals("config-status.warning." + key)
                                    || candidate.equals("config-status.information." + key)),
                    is(true));
        }
    }

    private static Map<String, String> translations() throws Exception {
        Path bundle = Path.of("src", "main", "resources", "OH-INF", "i18n", "energy.properties");
        assertThat("the default translations must be shipped", Files.isReadable(bundle), is(true));
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(bundle, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        Map<String, String> translations = new TreeMap<>();
        properties.forEach((key, value) -> translations.put(String.valueOf(key), String.valueOf(value)));
        return translations;
    }

    private static String text(Element parameter, String tag) {
        NodeList children = parameter.getElementsByTagNameNS("*", tag);
        assertThat("parameter '" + parameter.getAttribute("name") + "' has no <" + tag + ">", children.getLength(),
                is(1));
        return children.item(0).getTextContent().replaceAll("\\s+", " ").trim();
    }

    private static Map<String, Element> declaredParameters() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

        assertThat("the configuration description must be where this test expects it", Files.isReadable(CONFIG_XML),
                is(true));
        Document document;
        try (var stream = Files.newInputStream(CONFIG_XML)) {
            document = factory.newDocumentBuilder().parse(stream);
        }

        Map<String, Element> parameters = new TreeMap<>();
        NodeList descriptions = document.getElementsByTagNameNS("*", "config-description");
        for (int i = 0; i < descriptions.getLength(); i++) {
            Element description = (Element) descriptions.item(i);
            if (!EnergyConstants.CONFIG_URI.equals(description.getAttribute("uri"))) {
                continue;
            }
            NodeList children = description.getChildNodes();
            for (int j = 0; j < children.getLength(); j++) {
                Node child = children.item(j);
                if (child instanceof Element element && "parameter".equals(element.getLocalName())
                        && "planning".equals(element.getAttribute("groupName"))) {
                    parameters.put(element.getAttribute("name"), element);
                }
            }
        }
        assertThat("no parameters declared for " + EnergyConstants.CONFIG_URI, parameters.keySet(), is(not(empty())));
        return parameters;
    }
}
