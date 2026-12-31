/*
 * Copyright (C) 2026 Rainer Garbotz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.richmarkdown.i18n;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.List;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class I18nTest {

    @Test
    void germanIsTheFallbackLanguageAndEnglishCanBeSelected() {
        assertEquals(Locale.GERMAN, I18n.localeForLanguage(null));
        assertEquals(Locale.GERMAN, I18n.localeForLanguage("unsupported"));
        assertEquals(Locale.ENGLISH, I18n.localeForLanguage("en"));
        assertEquals(Locale.FRENCH, I18n.localeForLanguage("fr"));
    }

    @Test
    void germanAndEnglishBundlesHaveMatchingKeysAndTranslatedMenuLabels() {
        String bundleName = "de.richmarkdown.i18n.messages";
        ResourceBundle german = ResourceBundle.getBundle(bundleName, Locale.GERMAN);
        ResourceBundle english = ResourceBundle.getBundle(bundleName, Locale.ENGLISH);

        assertEquals(german.keySet(), english.keySet());
        assertEquals("Datei", german.getString("menu.file"));
        assertEquals("File", english.getString("menu.file"));
        assertNotEquals(german.getString("help.text"), english.getString("help.text"));
    }

    @Test
    void allSupportedLanguagesHaveCompleteTranslatedBundles() {
        String bundleName = "de.richmarkdown.i18n.messages";
        Set<String> expectedKeys = ResourceBundle.getBundle(bundleName, Locale.GERMAN).keySet();

        assertEquals(Set.of("de", "en", "fr", "es", "pt-BR", "ja",
                "zh-CN", "it", "ko", "nl"), Set.copyOf(I18n.supportedLanguages()));
        for (String language : I18n.supportedLanguages()) {
            Locale locale = I18n.localeForLanguage(language);
            ResourceBundle bundle = ResourceBundle.getBundle(bundleName, locale);
            assertEquals(expectedKeys, bundle.keySet(), "Incomplete bundle: " + language);
            assertFalse(bundle.getString("menu.help").isBlank(),
                    "Missing menu label: " + language);
        }
        assertEquals("pt-BR", I18n.localeForLanguage("pt-BR").toLanguageTag());
        assertEquals("zh-CN", I18n.localeForLanguage("zh-CN").toLanguageTag());
    }

    @Test
    void operatingSystemLocalesResolveToSupportedLanguagesOrRequestAChoice() {
        assertEquals(Optional.of("de"), I18n.languageForSystemLocale(Locale.GERMAN));
        assertEquals(Optional.of("fr"), I18n.languageForSystemLocale(
                Locale.forLanguageTag("fr-CA")));
        assertEquals(Optional.of("pt-BR"), I18n.languageForSystemLocale(
                Locale.forLanguageTag("pt-PT")));
        assertEquals(Optional.of("zh-CN"), I18n.languageForSystemLocale(
                Locale.forLanguageTag("zh-SG")));
        assertEquals(Optional.empty(), I18n.languageForSystemLocale(
                Locale.forLanguageTag("zh-TW")));
        assertEquals(Optional.empty(), I18n.languageForSystemLocale(
                Locale.forLanguageTag("ru-RU")));
    }

    @Test
    void startupPersistsSystemLanguageAndRespectsAnExplicitChoice(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        var previous = I18n.currentLanguageCode();
        var settings = new de.richmarkdown.settings.ApplicationSettings(directory);
        I18n.setSettingsStore(settings);
        try {
            assertTrue(I18n.initializeForStartup(null));
            assertTrue(I18n.isInitialLanguageSelectionRequired());
            assertTrue(I18n.isEnglish());
            I18n.selectInitialLanguage("fr");
            assertFalse(I18n.isInitialLanguageSelectionRequired());
            assertFalse(I18n.initializeForStartup(Locale.GERMAN));
            assertEquals(Locale.FRENCH, I18n.locale());
            I18n.setSettingsStore(new de.richmarkdown.settings.ApplicationSettings(directory.resolve("other")));
            assertFalse(I18n.initializeForStartup(Locale.GERMAN));
            assertFalse(I18n.initializeForStartup(Locale.ENGLISH));
            assertEquals(Locale.GERMAN, I18n.locale());
            assertThrows(IllegalArgumentException.class, () -> I18n.text("missing.test.key"));
        } finally {
            I18n.setCurrentLanguage(previous);
            I18n.resetSettingsStore();
        }
    }

    @Test
    void legacyLanguageIsMigratedOnceAndInvalidValuesAreDiscarded(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        var legacy = java.util.prefs.Preferences.userRoot().node("de/kilocode/richmarkdown/i18n");
        var previous = I18n.currentLanguageCode();
        var original = legacy.get("language", null);
        var settings = new de.richmarkdown.settings.ApplicationSettings(directory);
        I18n.setSettingsStore(settings);
        try {
            legacy.put("language", "invalid");
            assertTrue(I18n.initializeForStartup(null));
            assertNull(legacy.get("language", null));
            legacy.put("language", "de");
            assertFalse(I18n.initializeForStartup(Locale.ENGLISH));
            assertNull(legacy.get("language", null));
            assertEquals("de", I18n.currentLanguageCode());
        } finally {
            if (original == null) legacy.remove("language");
            else legacy.put("language", original);
            I18n.setCurrentLanguage(previous);
            I18n.resetSettingsStore();
        }
    }

    @Test
    void invalidViewPreferencesAreRejectedOnReadAndWrite(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        var settings = new de.richmarkdown.settings.ApplicationSettings(directory);
        I18n.setSettingsStore(settings);
        try {
            I18n.saveViewPreferences(125, "CONTINUOUS");
            assertEquals(125, I18n.zoomPercent());
            assertEquals("CONTINUOUS", I18n.lineWrapModeName());
            for (var value : List.of("NaN", "Infinity", "invalid")) {
                settings.save("zoomPercent", value);
                assertThrows(IllegalStateException.class, I18n::zoomPercent);
            }
            assertThrows(IllegalArgumentException.class, () -> I18n.setZoomPercent(Double.NaN));
            assertThrows(IllegalArgumentException.class, () -> I18n.saveViewPreferences(Double.NEGATIVE_INFINITY, "AUTOMATIC"));
            assertThrows(IllegalArgumentException.class, () -> I18n.setLineWrapModeName(null));
            settings.save("lineWrapMode", "invalid");
            assertThrows(IllegalStateException.class, I18n::lineWrapModeName);
            settings.save("autosave.interval", "9999");
            assertEquals(300_000, I18n.autoSaveIntervalMillis());
            settings.save("autosave.interval", "10000");
            assertEquals(10_000, I18n.autoSaveIntervalMillis());
        } finally {
            I18n.resetSettingsStore();
        }
    }
}
