/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginPresentationWireTest {
    @Test void strictSchemaAndConstructorsProtectAllPresentationEndpoints() throws Exception {
        var overlays = new EditorOverlays("doc", 1, "lint", true, List.of(new EditorOverlays.Range(0, 5, 0, "#123456", "", EditorOverlays.UnderlineStyle.DASHED, false, 1, "")));
        var json = PluginWire.JSON.toJsonTree(overlays).getAsJsonObject();
        assertEquals(overlays, PluginPresentationWire.overlays(json));
        json.getAsJsonArray("ranges").get(0).getAsJsonObject().addProperty("css", "host injection");
        assertThrows(java.io.IOException.class, () -> PluginPresentationWire.overlays(json));
        var folds = new EditorFoldRanges("doc", 1, List.of(new EditorFoldRanges.Range(1, 3)));
        assertEquals(folds, PluginPresentationWire.folds(PluginWire.JSON.toJsonTree(folds)));
        var widgets = new EditorWidgetContribution("doc", 1, List.of());
        assertEquals(widgets, PluginPresentationWire.widgets(PluginWire.JSON.toJsonTree(widgets)));
    }
}
