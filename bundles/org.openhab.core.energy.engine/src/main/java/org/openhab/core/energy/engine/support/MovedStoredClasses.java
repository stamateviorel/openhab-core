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
package org.openhab.core.energy.engine.support;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.storage.Storage;
import org.openhab.core.storage.StorageService;

/**
 * Reads what was stored by a class while it still lived in the engine's internal package. A stored value carries the
 * name of its class, so after the class moved the value could no longer be loaded and the state learned so far would
 * be lost.
 * <p>
 * For installations that ran a build from before the split into modules. It is not part of what is contributed:
 * there is no older data anywhere else.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
public final class MovedStoredClasses {

    private static final String FORMER_PACKAGE = "org.openhab.core.energy.engine.internal.";

    private MovedStoredClasses() {
    }

    /**
     * Opens a storage that also loads the values stored under the former names of the given classes.
     *
     * @param service the storage service
     * @param name the name of the storage
     * @param owner a class of the bundle the values belong to
     * @param moved the classes that were in the engine's internal package when values were stored
     * @return the storage
     */
    public static Storage<Object> open(StorageService service, String name, Class<?> owner, Class<?>... moved) {
        Map<String, Class<?>> byFormerName = new HashMap<>();
        for (Class<?> type : moved) {
            // the binary name without its package, which keeps the Outer$Inner of a nested class
            byFormerName.put(FORMER_PACKAGE + type.getName().substring(type.getPackageName().length() + 1), type);
        }
        ClassLoader loader = new ClassLoader(owner.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String className, boolean resolve) throws ClassNotFoundException {
                Class<?> now = byFormerName.get(className);
                return now != null ? now : super.loadClass(className, resolve);
            }
        };
        return service.getStorage(name, loader);
    }

    /**
     * Stores the value of a key again, which writes it under the name its class has today.
     *
     * @param storage the storage
     * @param key the key
     */
    public static void rewrite(Storage<Object> storage, String key) {
        Object value = storage.get(key);
        if (value != null) {
            storage.put(key, value);
        }
    }

    /**
     * Stores every value again. Only for a storage in which every value belongs to the bundle that opened it.
     *
     * @param storage the storage
     */
    public static void rewriteAll(Storage<Object> storage) {
        for (String key : storage.getKeys()) {
            rewrite(storage, key);
        }
    }
}
