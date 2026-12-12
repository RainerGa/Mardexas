/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginView;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDiagnosticRangesTest {
    private static PluginView view(List<PluginView.Diagnostic> diagnostics) { return new PluginView("doc", 1, diagnostics, List.of()); }
    private static PluginView.Diagnostic diagnostic(int start, int end) {
        return new PluginView.Diagnostic(start, end, PluginView.Severity.WARNING, "Example");
    }
    @Test void mapsUnsortedOverlappingRangesAndExpandsPartialEmojiBlocksAndImages() {
        String text = "a👨‍👩‍👧‍👦b\n\ufeff@Name\ufefffile:/image.png\n";
        int block = text.indexOf('\ufeff'), image = text.indexOf("file:"), imageEnd = text.lastIndexOf('\n');
        var style = TextDecoration.builder().presets().build();
        var paragraph = ParagraphDecoration.builder().presets().build();
        var source = new Document(text, List.of(new DecorationModel(0, image, style, paragraph),
                new DecorationModel(image, imageEnd - image, new ImageDecoration("file:/image.png"), paragraph),
                new DecorationModel(imageEnd, 1, style, paragraph)), 0);
        var ranges = PluginDiagnosticRanges.prepare(source, view(List.of(
                diagnostic(image + 2, image + 4), diagnostic(3, 6), diagnostic(block + 2, block + 4),
                diagnostic(3, 3), diagnostic(0, text.length()), diagnostic(text.length(), text.length()))));
        assertEquals(List.of(new PluginDiagnosticRanges.Range(5, 6), new PluginDiagnosticRanges.Range(1, 2),
                new PluginDiagnosticRanges.Range(4, 5), new PluginDiagnosticRanges.Range(1, 1),
                new PluginDiagnosticRanges.Range(0, 7), new PluginDiagnosticRanges.Range(7, 7)), ranges);
    }
    @Test void mapsDecorationBoundariesEmptyDocumentsAndMaximumDiagnosticCount() {
        var style = TextDecoration.builder().presets().build();
        var paragraph = ParagraphDecoration.builder().presets().build();
        var document = new Document("a😀b\n", List.of(new DecorationModel(0, 3, style, paragraph),
                new DecorationModel(3, 2, style, paragraph), new DecorationModel(5, 0, style, paragraph)), 0);
        assertEquals(List.of(new PluginDiagnosticRanges.Range(1, 2), new PluginDiagnosticRanges.Range(2, 4)),
                PluginDiagnosticRanges.prepare(document, view(List.of(diagnostic(1, 3), diagnostic(3, 5)))));
        var maximum = java.util.Collections.nCopies(256, diagnostic(0, 0));
        assertEquals(java.util.Collections.nCopies(256, new PluginDiagnosticRanges.Range(0, 0)),
                PluginDiagnosticRanges.prepare(new Document(""), view(maximum)));
        assertTrue(PluginDiagnosticRanges.prepare(document, view(List.of())).isEmpty());
    }
}
