/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginSettingsTest {
    private static PluginSettings.Field field(PluginSettings.Type type, String value, Long min, Long max, List<String> choices) {
        return new PluginSettings.Field("value", "Literal <label>", type, value, min, max, choices);
    }

    @Test void canonicalTypesAndBoundsAreEnforcedForDefinitionsAndValues() {
        var bool = field(PluginSettings.Type.BOOLEAN, "true", null, null, List.of());
        for (String invalid : List.of("TRUE", "1", "", "false ")) assertThrows(IllegalArgumentException.class, () -> bool.validate(invalid));
        bool.validate("false");
        var integer = field(PluginSettings.Type.INTEGER, "0", -10L, 10L, List.of());
        for (String invalid : List.of("01", "-0", "1.0", "+1", "11", "-11", "9999999999999999999999")) {
            assertThrows(IllegalArgumentException.class, () -> integer.validate(invalid));
        }
        integer.validate("-10"); integer.validate("10");
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.INTEGER, "0", 1L, 0L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.INTEGER, "0", -1000000001L, 0L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.TEXT, "", 0L, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.BOOLEAN, "yes", null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.TEXT, "", null, null, List.of("unexpected")));
        var choice = field(PluginSettings.Type.CHOICE, "A", null, null, List.of("A", "B"));
        choice.validate("B");
        assertThrows(IllegalArgumentException.class, () -> choice.validate("C"));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.CHOICE, "A", null, null, List.of("A", "A")));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.CHOICE, "A", null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> field(PluginSettings.Type.CHOICE, "C", null, null, List.of("A")));
    }

    @Test void unicodeTextAndPresentationAreBoundedWithoutInterpretingMarkup() {
        var text = field(PluginSettings.Type.TEXT, "ö😀<b>", null, null, List.of());
        text.validate(""); text.validate("x".repeat(1024));
        for (String invalid : List.of("x".repeat(1025), "\uD800", "line\nline", "hide\u202ename")) {
            assertThrows(IllegalArgumentException.class, () -> text.validate(invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Field("../escape", "Label", PluginSettings.Type.TEXT, "", null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Field("key", " ", PluginSettings.Type.TEXT, "", null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Field("key", "x".repeat(129), PluginSettings.Type.TEXT, "", null, null, List.of()));
    }

    @Test void schemaMigrationResolvesDefaultsButReplacementRequiresExactKeys() {
        var field = field(PluginSettings.Type.INTEGER, "2", 1L, 10L, List.of());
        var fields = new ArrayList<>(List.of(field));
        var schema = new PluginSettings.Schema(fields); fields.clear();
        assertEquals(Map.of("value", "2"), schema.resolve(Map.of("old", "retired", "value", "99")));
        assertEquals(Map.of("value", "3"), schema.resolve(Map.of("old", "retired", "value", "3")));
        assertEquals(Map.of("value", "2"), schema.resolve(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> schema.validate(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> schema.validate(Map.of("other", "3")));
        var nullValue = new java.util.HashMap<String, String>(); nullValue.put("value", null);
        assertThrows(IllegalArgumentException.class, () -> schema.validate(nullValue));
        assertEquals(Map.of("value", "2"), schema.resolve(nullValue));
        assertThrows(IllegalArgumentException.class, () -> schema.validate(Map.of("value", "3", "other", "3")));
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Schema(List.of(field, field)));
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Schema(java.util.stream.IntStream.range(0,65)
                .mapToObj(i -> new PluginSettings.Field("k" + i, "Label", PluginSettings.Type.TEXT, "", null, null, List.of())).toList()));
        assertThrows(UnsupportedOperationException.class, () -> schema.fields().clear());
        var snapshot = new PluginSettings.Snapshot(0, Map.of("value", "2"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.values().clear());
        var mutable = new java.util.HashMap<>(Map.of("value", "2"));
        var copiedSnapshot = new PluginSettings.Snapshot(0, mutable);
        var update = new PluginSettings.Update(0, mutable);
        mutable.put("value", "3");
        assertEquals(Map.of("value", "2"), copiedSnapshot.values());
        assertEquals(Map.of("value", "2"), update.values());
        assertThrows(UnsupportedOperationException.class, () -> update.values().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Snapshot(-1, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginSettings.Update(PluginSettings.MAX_REVISION + 1, Map.of()));
        assertTrue(new PluginContributions(List.of()).settings().fields().isEmpty());
        assertTrue(new PluginContributions(List.of(), List.of()).settings().fields().isEmpty());
    }
}
