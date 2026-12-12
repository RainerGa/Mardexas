/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;
import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginRenderersV2;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginRenderedDocumentsV2Test {
    @Test void rendersAllParagraphKindsAndLinksInsideNativeTableCells() {
        var run = new PluginRenderersV2.Run("Text", true, true, true, true, false, "https://example.org");
        var blocks = new ArrayList<PluginRenderersV2.Block>();
        for (var kind : PluginRenderersV2.Kind.values()) blocks.add(new PluginRenderersV2.Block(kind, 2, 7, true, "java", "note",
                kind == PluginRenderersV2.Kind.RULE || kind == PluginRenderersV2.Kind.TABLE ? List.of() : List.of(run),
                kind == PluginRenderersV2.Kind.TABLE ? List.of(List.of(List.of(run))) : List.of()));
        var result = PluginRenderedDocumentsV2.create(new PluginRenderersV2.Result(true, blocks), new Document("Source"));
        assertTrue(result.getText().contains("☑")); assertTrue(result.getText().contains("[note]"));
        assertTrue(result.getDecorations().stream().anyMatch(value -> value.getParagraphDecoration().getStartNumber() == 7));
        assertTrue(result.getDecorations().stream().anyMatch(value -> value.getParagraphDecoration().hasTableDecoration() && value.getDecoration() instanceof TextDecoration style && "https://example.org".equals(style.getURL()) && style.isStrikethrough()));
    }
}
