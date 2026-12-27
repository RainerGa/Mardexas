/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.io.IOException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginV2WireTest {
    @Test void strictPrimitiveTypesUnknownFieldsAndNullableStyles() throws Exception {
        var node = UiNode.leaf("name", UiNode.Kind.TEXT_FIELD, "Name", ""); var encoded = PluginWire.JSON.toJsonTree(node);
        assertEquals(node, PluginV2Wire.read(encoded, UiNode.class));
        encoded.getAsJsonObject().addProperty("enabled", "true"); assertThrows(IOException.class, () -> PluginV2Wire.read(encoded, UiNode.class));
        var action = new EditorHooks.Action("", null, new DocumentFormatting.Style(null, 14.0, null, "#ff0000", null, null), null);
        assertEquals(action, PluginV2Wire.read(PluginWire.JSON.toJsonTree(action), EditorHooks.Action.class));
        var event = new DocumentEventV2("doc", 1, DocumentEventV2.Kind.CHANGED, List.of(new DocumentEventV2.TextDelta(3, 0, 2)), 5, 5, 5);
        assertEquals(event, PluginV2Wire.read(PluginWire.JSON.toJsonTree(event), DocumentEventV2.class));
        var invalid = PluginWire.JSON.toJsonTree(event); invalid.getAsJsonObject().addProperty("unknown", 1);
        assertThrows(IOException.class, () -> PluginV2Wire.read(invalid, DocumentEventV2.class));
    }
    @Test void actionCardsAndActivationDiagnosticsRoundTrip() throws Exception {
        var card = new UiNode("action", UiNode.Kind.ACTION_CARD, "Title", "Description",
                true, true, false, 0, 100, List.of("menu.writingAssist"), List.of(), List.of(), List.of());
        var grid = new UiNode("grid", UiNode.Kind.CARD_GRID, "", "", true, true, false, 0, 100,
                List.of(), List.of(), List.of(), List.of(card, UiNode.leaf("heading", UiNode.Kind.HEADING, "Title", "Description")));
        assertEquals(grid, PluginV2Wire.read(PluginWire.JSON.toJsonTree(grid), UiNode.class));
        var error = PluginWire.activationFailure(12, new IllegalStateException("Initialization failed",
                new IOException("Missing configuration")));
        PluginWire.fields(error, "id", "failed", "diagnostic");
        assertTrue(error.get("diagnostic").getAsString().contains("Missing configuration"));
        var oversized = PluginWire.activationFailure(13, new IOException("x".repeat(PluginWire.MAX_ACTIVATION_DIAGNOSTIC)));
        assertTrue(oversized.get("diagnostic").getAsString().endsWith("[Diagnostic truncated]"));
        assertTrue(oversized.get("diagnostic").getAsString().length() <= PluginWire.MAX_ACTIVATION_DIAGNOSTIC);
        assertFalse(PluginWire.activationMethod("execute"));
    }

    @Test void workspaceAutomationIncludesNativePayloadAndInspectionResult() throws Exception {
        var target = new WorkspaceAutomation.Reference("doc", 1);
        var list = new WorkspaceAutomation.Request("doc", WorkspaceAutomation.Operation.LIST, null, 0, 0,
                List.of(), List.of(), "");
        assertEquals(list, PluginV2Wire.read(PluginWire.JSON.toJsonTree(list), WorkspaceAutomation.Request.class));
        var payload = new com.google.gson.JsonObject();
        payload.addProperty("position", 0);
        payload.addProperty("direction", 1);
        var edit = new WorkspaceNative.Edit(WorkspaceNative.Kind.CHAPTER_MOVE, payload, 0, 12);
        var change = new WorkspaceAutomation.Change(target, List.of(), List.of(), null, null, edit);
        var apply = new WorkspaceAutomation.Request("doc", WorkspaceAutomation.Operation.APPLY, null, 0, 0,
                List.of(target), List.of(change), "");
        assertEquals(apply, PluginV2Wire.read(PluginWire.JSON.toJsonTree(apply), WorkspaceAutomation.Request.class));
        var result = new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(), List.of(), payload);
        assertEquals(result, PluginWire.JSON.fromJson(PluginWire.JSON.toJsonTree(result), WorkspaceAutomation.Result.class));
        var empty = new WorkspaceAutomation.Result(List.of(), null, null, "");
        assertEquals(empty, PluginWire.JSON.fromJson(PluginWire.JSON.toJsonTree(empty), WorkspaceAutomation.Result.class));
    }
}
