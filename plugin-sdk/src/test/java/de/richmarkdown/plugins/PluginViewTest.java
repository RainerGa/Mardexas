/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginViewTest {
    @Test void validatesReadonlyRevisionAndDiagnosticUnicodeBoundaries() {
        var snapshot = new DocumentSnapshot("doc", 2, "a😀b", true);
        var view = new PluginView("doc", 2, List.of(new PluginView.Diagnostic(1, 3, PluginView.Severity.WARNING, "Example")),
                List.of(new PluginView.Panel("Title", "<script>plain text</script>\nSecond line")));
        assertDoesNotThrow(() -> view.validateAgainst(snapshot));
        assertThrows(java.util.ConcurrentModificationException.class, () -> view.validateAgainst(new DocumentSnapshot("doc", 3, snapshot.text(), true)));
        var split = new PluginView("doc", 2, List.of(new PluginView.Diagnostic(2, 3, PluginView.Severity.ERROR, "Invalid boundary")), List.of());
        assertThrows(IllegalArgumentException.class, () -> split.validateAgainst(snapshot));
    }

    @Test void boundsElementsAndRejectsControlCharacterSpoofing() {
        assertThrows(IllegalArgumentException.class, () -> new PluginView.Panel("Title\u202e", "text"));
        assertThrows(IllegalArgumentException.class, () -> new PluginView.Diagnostic(0, 1, PluginView.Severity.WARNING, "a\nb"));
        assertThrows(IllegalArgumentException.class, () -> new PluginView("doc", 1, List.of(),
                java.util.Collections.nCopies(5, new PluginView.Panel("Title", "text"))));
        assertThrows(IllegalArgumentException.class, () -> new PluginView.Panel("Title", "a".repeat(16385)));
    }
    @Test void boundsMaximumViewsAndRejectsOutOfDocumentRanges() throws Exception {
        var diagnostic = new PluginView.Diagnostic(0, 1, PluginView.Severity.ERROR, "x" + "\u2028".repeat(253));
        var panel = new PluginView.Panel("x" + "\u2028".repeat(127), "x" + "\u2028".repeat(16383));
        var maximum = new PluginView("doc", 1, java.util.Collections.nCopies(256, diagnostic), java.util.Collections.nCopies(4, panel));
        maximum.validateAgainst(new DocumentSnapshot("doc", 1, "x", true));
        var bytes = new java.io.ByteArrayOutputStream();
        JsonFrames.write(bytes, new com.google.gson.Gson().toJsonTree(maximum));
        assertTrue(bytes.toString(java.nio.charset.StandardCharsets.UTF_8).contains("\\u2028"), "Exercise six-byte JSON escaping");
        assertTrue(bytes.size() > 5 * PluginView.MAX_TEXT_LENGTH, "Worst-case escaping must be present across the full text budget");
        assertTrue(bytes.size() <= JsonFrames.MAX_BYTES + 4, "Maximum escaped literal views must fit one frame");
        assertThrows(IllegalArgumentException.class, () -> new PluginView("doc", 1,
                java.util.Collections.nCopies(257, diagnostic), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginView("doc", 1,
                java.util.Collections.nCopies(256, new PluginView.Diagnostic(0, 1, PluginView.Severity.ERROR, "x" + "\u2028".repeat(254))), maximum.panels()));
        assertThrows(IllegalArgumentException.class, () -> maximum.validateAgainst(new DocumentSnapshot("doc", 1, "", true)));
    }

}
