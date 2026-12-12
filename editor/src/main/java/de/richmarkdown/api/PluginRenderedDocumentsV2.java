/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;
import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginRenderersV2;
import java.util.*;
import javafx.scene.text.*;

/** Host-owned conversion of complete v2 blocks; literal links never trigger automatic resource loading. */
final class PluginRenderedDocumentsV2 {
    private PluginRenderedDocumentsV2() { }
    static Document create(PluginRenderersV2.Result result, Document source) {
        if (!result.handled()) throw new IllegalArgumentException("Renderer declined");
        var text = new StringBuilder(); var decorations = new ArrayList<DecorationModel>();
        boolean first = true;
        for (var block : result.blocks()) {
            if (!first) append(text, decorations, "\n", TextDecoration.builder().presets().build(), ParagraphDecoration.builder().presets().build());
            first = false;
            var p = ParagraphDecoration.builder().presets().indentationLevel(block.level()).startNumber(block.start());
            if (block.kind() == PluginRenderersV2.Kind.BULLET || block.kind() == PluginRenderersV2.Kind.CHECKBOX) p.graphicType(ParagraphDecoration.GraphicType.BULLETED_LIST);
            if (block.kind() == PluginRenderersV2.Kind.NUMBERED) p.graphicType(ParagraphDecoration.GraphicType.NUMBERED_LIST);
            if (block.kind() == PluginRenderersV2.Kind.QUOTE) p.insets(4, 4, 4, 24);
            if (block.kind() == PluginRenderersV2.Kind.TABLE) {
                int rows = block.rows().size(), columns = block.rows().getFirst().size();
                p.tableDecoration(new TableDecoration(rows, columns));
                for (int r = 0; r < rows; r++) {
                    for (int c = 0; c < columns; c++) {
                        if (r != 0 || c != 0) append(text, decorations, "\u200b", TextDecoration.builder().presets().build(), p.build());
                        for (var run : block.rows().get(r).get(c)) append(text, decorations, run.text(), style(run, block), p.build());
                    }
                }
                append(text, decorations, "\n", TextDecoration.builder().presets().build(), p.build());
                continue;
            }
            String prefix = switch (block.kind()) {
                case CHECKBOX -> block.checked() ? "☑ " : "☐ ";
                case RULE -> "────────────────";
                case FOOTNOTE -> "[" + block.footnoteId() + "] ";
                default -> "";
            };
            append(text, decorations, prefix, TextDecoration.builder().presets().build(), p.build());
            for (var run : block.runs()) append(text, decorations, run.text(), style(run, block), p.build());
        }
        if (decorations.isEmpty()) decorations.add(DecorationModel.createDefaultDecorationModel(0));
        return new Document(text.toString(), decorations, 0, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }
    private static TextDecoration style(PluginRenderersV2.Run run, PluginRenderersV2.Block block) {
        var style = TextDecoration.builder().presets().strikethrough(run.strikethrough()).underline(run.underline()).url(run.link().isEmpty() ? null : run.link())
                .fontWeight(run.bold() || block.kind() == PluginRenderersV2.Kind.HEADING ? FontWeight.BOLD : FontWeight.NORMAL)
                .fontPosture(run.italic() ? FontPosture.ITALIC : FontPosture.REGULAR);
        if (block.kind() == PluginRenderersV2.Kind.HEADING) style.fontSize(de.richmarkdown.markdown.MarkdownStyles.headingSize(block.level()));
        if (run.code() || block.kind() == PluginRenderersV2.Kind.CODE) style.fontFamily("Monospaced").codeLanguage(block.language());
        return style.build();
    }
    private static void append(StringBuilder text, List<DecorationModel> runs, String value, TextDecoration style, ParagraphDecoration paragraph) {
        if (value.isEmpty()) return;
        runs.add(new DecorationModel(text.length(), value.length(), style, paragraph)); text.append(value);
    }
}
