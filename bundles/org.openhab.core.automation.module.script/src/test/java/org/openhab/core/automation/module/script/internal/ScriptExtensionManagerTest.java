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

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import javax.script.ScriptEngine;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;
import org.openhab.core.automation.module.script.ScriptExtensionProvider;

/**
 * Tests {@link ScriptExtensionManager}.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public class ScriptExtensionManagerTest {

    @Test
    public void everyProviderLearnsOfANewEngine() {
        ScriptExtensionManager manager = new ScriptExtensionManager();
        ScriptExtensionProvider first = mock(ScriptExtensionProvider.class);
        ScriptExtensionProvider second = mock(ScriptExtensionProvider.class);
        manager.addScriptExtensionProvider(first);
        manager.addScriptExtensionProvider(second);
        ScriptEngine engine = mock(ScriptEngine.class);

        manager.scriptEngineCreated(engine, "rule.js");

        verify(first).scriptEngineCreated("rule.js", engine);
        verify(second).scriptEngineCreated("rule.js", engine);
    }

    @Test
    public void aFailingProviderDoesNotKeepTheOthersFromLearningOfTheEngine() {
        ScriptExtensionManager manager = new ScriptExtensionManager();
        ScriptExtensionProvider failing = mock(ScriptExtensionProvider.class);
        ScriptExtensionProvider other = mock(ScriptExtensionProvider.class);
        ScriptEngine engine = mock(ScriptEngine.class);
        doThrow(new IllegalStateException("broken")).when(failing).scriptEngineCreated("rule.js", engine);
        manager.addScriptExtensionProvider(failing);
        manager.addScriptExtensionProvider(other);

        manager.scriptEngineCreated(engine, "rule.js");

        verify(failing).scriptEngineCreated("rule.js", engine);
        verify(other).scriptEngineCreated("rule.js", engine);
    }
}
