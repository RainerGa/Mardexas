/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.markdown.MarkdownStyles;
import de.richmarkdown.plugins.DocumentParagraphFormatting;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

/** One linear pass over host decoration runs. No plugin text, nodes, resources or callbacks are evaluated. */
final class PluginParagraphEdits {
    private PluginParagraphEdits() { }

    static Document apply(Document original, DocumentParagraphFormatting formatting) {
        EditorPluginSession.validateAtomicBoundaries(original, formatting.boundaryEdit());
        var result = new ArrayList<DecorationModel>();
        List<DocumentParagraphFormatting.Span> spans = formatting.spans();
        int index = 0;
        for (var run : original.getDecorations()) {
            int position = run.getStart(), end = position + run.getLength();
            while (position < end) {
                while (index < spans.size() && spans.get(index).end() <= position) index++;
                var span = index < spans.size() ? spans.get(index) : null;
                boolean selected = span != null && span.start() <= position;
                int limit = span == null ? end : Math.min(end, selected ? span.end() : span.start());
                result.add(selected ? changed(run, position, limit - position, span.style())
                        : new DecorationModel(position, limit - position, run.getDecoration(), run.getParagraphDecoration()));
                position = limit;
            }
            if (run.getLength() == 0) result.add(run);
        }
        var last = spans.getLast();
        if (last.start() == last.end()) {
            int position = last.start();
            var base = original.getDecorations().isEmpty() ? DecorationModel.createDefaultDecorationModel(0) : original.getDecorations().getLast();
            if (!result.isEmpty() && result.getLast().getStart() == position && result.getLast().getLength() == 0) result.removeLast();
            result.add(changed(base, position, 0, last.style()));
        }
        return new Document(original.getText(), List.copyOf(result), original.getCaretPosition(),
                original.getPageFormat(), original.getHeadersFooters(), original.getAttributes());
    }

    private static DecorationModel changed(DecorationModel run, int start, int length, DocumentParagraphFormatting.Style style) {
        var paragraph = run.getParagraphDecoration();
        if (paragraph != null && paragraph.hasTableDecoration()) {
            throw new IllegalArgumentException("Table paragraphs require table operations");
        }
        var builder = ParagraphDecoration.builder().presets();
        if (paragraph != null) builder.fromDecoration(paragraph);
        if (style.alignment() != null) builder.alignment(TextAlignment.valueOf(style.alignment().name()));
        if (style.listStyle() != null) {
            builder.graphicType(switch (style.listStyle()) {
                case NONE -> ParagraphDecoration.GraphicType.NONE;
                case BULLETED -> ParagraphDecoration.GraphicType.BULLETED_LIST;
                case NUMBERED -> ParagraphDecoration.GraphicType.NUMBERED_LIST;
            });
            if (style.listStyle() == DocumentParagraphFormatting.ListStyle.NONE && style.indentation() == null) builder.indentationLevel(0);
        }
        if (style.indentation() != null) builder.indentationLevel(style.indentation());
        if (style.startNumber() != null) builder.startNumber(style.startNumber());
        if (style.spacing() != null) builder.spacing(style.spacing());
        if (style.insets() != null) {
            var insets = style.insets(); builder.insets(insets.top(), insets.right(), insets.bottom(), insets.left());
        }
        if (style.pageBreakBefore() != null) builder.pageBreakBefore(style.pageBreakBefore());
        if (style.pageBreakAfter() != null) builder.pageBreakAfter(style.pageBreakAfter());
        var text = run.getDecoration();
        if (style.headingLevel() != null && text instanceof TextDecoration decoration) {
            int level = style.headingLevel();
            text = TextDecoration.builder().fromDecoration(decoration)
                    .fontSize(level == 0 ? MarkdownStyles.DEFAULT_FONT_SIZE : MarkdownStyles.headingSize(level))
                    .fontWeight(level == 0 ? FontWeight.NORMAL : FontWeight.BOLD).build();
        }
        return new DecorationModel(start, length, text, builder.build());
    }
}
