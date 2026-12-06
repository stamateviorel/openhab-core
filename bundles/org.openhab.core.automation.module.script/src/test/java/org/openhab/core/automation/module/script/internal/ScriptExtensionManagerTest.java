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
package org.openhab.core.automation.module.script.internal;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Set;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.module.script.ScriptEngineFactory;
import org.openhab.core.automation.module.script.ScriptExtensionProvider;

/**
 * Tests {@link ScriptExtensionManager}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ScriptExtensionManagerTest {

    @Test
    public void everyProviderLearnsOfANewEngineBeforeItsPresetsAreImported() {
        ScriptExtensionManager manager = new ScriptExtensionManager();
        ScriptExtensionProvider first = mock(ScriptExtensionProvider.class);
        ScriptExtensionProvider second = mock(ScriptExtensionProvider.class);
        when(first.getDefaultPresets()).thenReturn(Set.of());
        when(second.getDefaultPresets()).thenReturn(Set.of());
        manager.addScriptExtensionProvider(first);
        manager.addScriptExtensionProvider(second);
        ScriptEngineFactory factory = mock(ScriptEngineFactory.class);
        ScriptEngine engine = mock(ScriptEngine.class);

        manager.importDefaultPresets(factory, engine, "rule.js");

        verify(first).scriptEngineCreated("rule.js", engine);
        verify(second).scriptEngineCreated("rule.js", engine);
        verify(factory).scopeValues(engine, Map.of());
    }
}
