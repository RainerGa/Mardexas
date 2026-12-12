/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.DocumentCommand;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginCommandWireTest {
    @Test void roundTripsEveryTypedAction() throws Exception {
        for (var kind : DocumentCommand.Kind.values()) {
            var command = new DocumentCommand("doc", 4, kind, 0, kind == DocumentCommand.Kind.SELECT_RANGE ? 5 : 0);
            assertEquals(command, PluginWire.documentCommand(PluginWire.JSON.toJsonTree(command)));
        }
    }
    @Test void deniesCoercionsUnknownCommandsAndExecutablePayloads() {
        for (String attack : List.of("identity", "revision", "fraction", "negative", "kind", "missing", "extra", "range")) {
            var value = PluginWire.JSON.toJsonTree(new DocumentCommand("doc", 4, DocumentCommand.Kind.UNDO, 0, 0)).getAsJsonObject();
            switch (attack) {
                case "identity" -> value.addProperty("documentId", true);
                case "revision" -> value.addProperty("revision", "4");
                case "fraction" -> value.addProperty("start", 0.5);
                case "negative" -> value.addProperty("end", -1);
                case "kind" -> value.addProperty("kind", "menu.quit");
                case "missing" -> value.remove("start");
                case "extra" -> value.addProperty("script", "java.lang.Runtime");
                case "range" -> value.addProperty("end", 1);
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.documentCommand(value), attack);
        }
    }
}
