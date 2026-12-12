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
}
