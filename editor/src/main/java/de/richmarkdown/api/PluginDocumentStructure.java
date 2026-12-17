/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.markdown.MarkdownStyles;
import de.richmarkdown.plugins.DocumentParagraphFormatting;
import de.richmarkdown.plugins.DocumentStructure;
import java.util.ArrayList;
import javafx.scene.text.FontWeight;

/** Bounded structure extraction from an immutable host snapshot, performed off FX. */
final class PluginDocumentStructure {
    private PluginDocumentStructure() { }

    static DocumentStructure read(Document source, DocumentStructure.Query query, boolean readOnly) {
        var paragraphs = new ArrayList<DocumentStructure.Paragraph>();
        String text = source.getText();
        int position = query.start();
        boolean more;
        do {
            int newline = text.indexOf('\n', position);
            int end = newline < 0 ? text.length() : newline + 1;
            var run = decorationAt(source, position);
            var paragraph = run.getParagraphDecoration();
            if (paragraph == null) paragraph = ParagraphDecoration.builder().presets().build();
            int heading = 0;
            if (run.getDecoration() instanceof TextDecoration style && style.getFontWeight() == FontWeight.BOLD) {
                heading = Math.max(0, MarkdownStyles.headingLevel(style.getFontSize()));
            }
            var table = paragraph.getTableDecoration();
            paragraphs.add(new DocumentStructure.Paragraph(position, end, heading,
                    DocumentParagraphFormatting.Alignment.valueOf(paragraph.getAlignment().name()),
                    switch (paragraph.getGraphicType()) {
                        case BULLETED_LIST -> DocumentParagraphFormatting.ListStyle.BULLETED;
                        case NUMBERED_LIST -> DocumentParagraphFormatting.ListStyle.NUMBERED;
                        default -> DocumentParagraphFormatting.ListStyle.NONE;
                    }, paragraph.getIndentationLevel(), paragraph.getStartNumber(), paragraph.isPageBreakBefore(),
                    paragraph.isPageBreakAfter(), paragraph.hasTableDecoration() ? table.getRows() : 0,
                    paragraph.hasTableDecoration() ? table.getColumns() : 0,
                    run.getDecoration() instanceof TextDecoration style
                            && MarkdownStyles.isCodeBlockBackground(style.getBackground())));
            position = end;
            more = newline >= 0;
        } while (more && paragraphs.size() < query.limit());
        return new DocumentStructure(query.documentId(), query.revision(), text.length(), query.start(), position,
                more, readOnly, paragraphs);
    }

    static DecorationModel decorationAt(Document source, int position) {
        var runs = source.getDecorations();
        int low = 0, high = runs.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            var run = runs.get(middle);
            if (run.getStart() + run.getLength() < position
                    || run.getStart() + run.getLength() == position && run.getLength() > 0) low = middle + 1;
            else high = middle;
        }
        if (low < runs.size()) {
            var run = runs.get(low);
            if (run.getStart() <= position) return run;
        }
        return DecorationModel.createDefaultDecorationModel(0);
    }
}
