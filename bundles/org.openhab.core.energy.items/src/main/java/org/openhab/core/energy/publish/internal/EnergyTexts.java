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
package org.openhab.core.energy.publish.internal;

import java.text.MessageFormat;
import java.util.Locale;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.i18n.LocaleProvider;
import org.openhab.core.i18n.TranslationProvider;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * The texts the published Items show, in the language of the site, with the English text as the fallback.
 *
 * @author Stamate Viorel - Initial contribution
 */
@NonNullByDefault
final class EnergyTexts {

    private static final String PREFIX = "energy.publish.";

    private final @Nullable TranslationProvider translations;
    private final @Nullable LocaleProvider locales;
    private final @Nullable Bundle bundle;

    EnergyTexts(@Nullable TranslationProvider translations, @Nullable LocaleProvider locales) {
        this.translations = translations;
        this.locales = locales;
        this.bundle = FrameworkUtil.getBundle(EnergyTexts.class);
    }

    /** Texts that are not translated, which is what a test or a site without a translation provider gets. */
    static EnergyTexts english() {
        return new EnergyTexts(null, null);
    }

    /**
     * Returns a text.
     *
     * @param key the key below {@code energy.publish.}
     * @param english the English text, a {@link MessageFormat} pattern
     * @param arguments what the pattern takes
     */
    String get(String key, String english, Object... arguments) {
        TranslationProvider provider = translations;
        LocaleProvider localeProvider = locales;
        Bundle own = bundle;
        if (provider != null && localeProvider != null && own != null) {
            Locale locale = localeProvider.getLocale();
            String text = provider.getText(own, PREFIX + key, english, locale, arguments);
            if (text != null) {
                return text;
            }
        }
        return arguments.length == 0 ? english : MessageFormat.format(english, arguments);
    }
}
