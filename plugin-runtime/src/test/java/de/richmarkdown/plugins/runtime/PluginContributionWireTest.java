/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginSettings;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginContributionWireTest {
    private static PluginContributions contributions() {
        return new PluginContributions(List.of(new PluginContributions.Command("settings", "Settings",
                Set.of(PluginContributions.Location.MENU))), List.of(), new PluginSettings.Schema(List.of(
                        new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER, "2", 1L, 10L, List.of()))));
    }
    @Test void acceptsCurrentAndLegacyDescriptions() throws Exception {
        var current = contributions();
        assertEquals(current, PluginWire.contributions(PluginWire.JSON.toJsonTree(current)));
        var legacy = PluginWire.JSON.toJsonTree(new PluginContributions(List.of())).getAsJsonObject();
        legacy.remove("settings");
        assertTrue(PluginWire.contributions(legacy).settings().fields().isEmpty());
    }
    @Test void rejectsOversizedArraysBeforeInterpretingTheirEntries() {
        for (String name : List.of("commands", "inputRules", "locations", "fields", "choices")) {
            var json = PluginWire.JSON.toJsonTree(contributions()).getAsJsonObject();
            var fields = json.getAsJsonObject("settings").getAsJsonArray("fields");
            var array = switch (name) {
                case "locations" -> json.getAsJsonArray("commands").get(0).getAsJsonObject().getAsJsonArray(name);
                case "fields" -> fields;
                case "choices" -> fields.get(0).getAsJsonObject().getAsJsonArray(name);
                default -> json.getAsJsonArray(name);
            };
            int limit = switch (name) {
                case "locations" -> 5;
                case "fields" -> 64;
                case "inputRules" -> 1000;
                default -> 32;
            };
            while (array.size() <= limit) array.add("excess");
            assertThrows(java.io.IOException.class, () -> PluginWire.contributions(json), name);
        }
    }

    @Test void rejectsCoercedEnumsValuesBoundsAndUnexpectedFields() {
        for (String attack : List.of("location", "type", "default", "bounds", "field", "schema")) {
            var json = PluginWire.JSON.toJsonTree(contributions()).getAsJsonObject();
            var schema = json.getAsJsonObject("settings");
            var field = schema.getAsJsonArray("fields").get(0).getAsJsonObject();
            switch (attack) {
                case "location" -> json.getAsJsonArray("commands").get(0).getAsJsonObject().getAsJsonArray("locations").set(0,
                        new com.google.gson.JsonPrimitive("UNKNOWN"));
                case "type" -> field.addProperty("type", "UNKNOWN");
                case "default" -> field.addProperty("defaultValue", 2);
                case "bounds" -> field.addProperty("minimum", "1");
                case "field" -> field.addProperty("validator", "code");
                case "schema" -> schema.addProperty("pluginId", "foreign.plugin");
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.contributions(json));
        }
    }
}
