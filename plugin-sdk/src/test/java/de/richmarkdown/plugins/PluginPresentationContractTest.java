/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginPresentationContractTest {
    @Test void v2GrantsCannotBeSmuggledIntoV1() {
        for (String right : PluginManifest.V2_PERMISSIONS) {
            assertThrows(IllegalArgumentException.class, () -> new PluginManifest("test.plugin", "1", 1, "test", "example.Tools", Set.of(right)));
            assertDoesNotThrow(() -> new PluginManifest("test.plugin", "2", 2, "test", "example.Tools", Set.of(right)));
        }
    }
    @Test void invalidStylesRangesAndBudgetsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new EditorOverlays.Range(0, 1, 0, "red; -fx-font-size:999", "", EditorOverlays.UnderlineStyle.NONE, false, 1, ""));
        assertThrows(IllegalArgumentException.class, () -> new EditorOverlays.Range(0, 1, 0, "", "", EditorOverlays.UnderlineStyle.NONE, false, Double.NaN, ""));
        var widget = new EditorWidgetContribution.Widget("id", 0, EditorWidgetContribution.Kind.CHECKBOX, "todo", false, true, "");
        assertThrows(IllegalArgumentException.class, () -> new EditorWidgetContribution("doc", 1, List.of(widget, widget)));
        assertThrows(IllegalArgumentException.class, () -> new EditorFoldRanges.Range(2, 1));
    }
}
