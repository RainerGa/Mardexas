/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginRenderers;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;

/** Fixed trusted renderer: no URLs, stylesheets, HTML, resource loading or plugin nodes. */
final class PluginRenderedDocuments {
    private PluginRenderedDocuments() { }

    static Document create(de.richmarkdown.plugins.PluginDocument.Result result, Document source) {
        if (!result.handled()) throw new IllegalArgumentException("Renderer declined");
        var text = new StringBuilder();
        var runs = new ArrayList<DecorationModel>();
        for (var block : result.document().blocks()) {
            if (!text.isEmpty() || !runs.isEmpty()) {
                runs.add(new DecorationModel(text.length(), 1, TextDecoration.builder().presets().build(), ParagraphDecoration.builder().presets().build()));
                text.append('\n');
            }
            Document part;
            if (block.paragraph() != null) part = create(new PluginRenderers.Result(true, List.of(block.paragraph())), source);
            else if (block.image() != null) part = PluginContentEdits.image(new Document(""),
                    new de.richmarkdown.plugins.DocumentImageEdit("rich", 0, 0, 0, block.image()));
            else part = PluginTableEdits.table(block.table());
            for (var run : part.getDecorations()) runs.add(new DecorationModel(text.length() + run.getStart(), run.getLength(),
                    run.getDecoration(), run.getParagraphDecoration()));
            text.append(part.getText());
        }
        if (runs.isEmpty()) runs.add(DecorationModel.createDefaultDecorationModel(0));
        return new Document(text.toString(), List.copyOf(runs), 0, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }

    static Document create(PluginRenderers.Result result, Document source) {
        if (!result.handled()) throw new IllegalArgumentException("Renderer declined");
        var text = new StringBuilder();
        var decorations = new ArrayList<DecorationModel>();
        for (int i = 0; i < result.blocks().size(); i++) {
            var block = result.blocks().get(i);
            var paragraph = ParagraphDecoration.builder().presets().build();
            for (var run : block.runs()) {
                if (run.text().isEmpty()) continue;
                var style = TextDecoration.builder().presets()
                        .fontWeight(run.bold() || block.heading() > 0 ? FontWeight.BOLD : FontWeight.NORMAL)
                        .fontPosture(run.italic() ? FontPosture.ITALIC : FontPosture.REGULAR)
                        .underline(run.underline()).fontFamily(run.code() ? "Monospaced" : "System")
                        .fontSize(block.heading() == 0 ? 14 : de.richmarkdown.markdown.MarkdownStyles.headingSize(block.heading())).build();
                decorations.add(new DecorationModel(text.length(), run.text().length(), style, paragraph));
                text.append(run.text());
            }
            if (i + 1 < result.blocks().size()) {
                decorations.add(new DecorationModel(text.length(), 1, TextDecoration.builder().presets().build(), paragraph));
                text.append('\n');
            }
        }
        if (decorations.isEmpty()) decorations.add(new DecorationModel(0, 0, TextDecoration.builder().presets().build(), ParagraphDecoration.builder().presets().build()));
        return new Document(text.toString(), List.copyOf(decorations), 0, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }
}
