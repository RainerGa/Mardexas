/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.BlockUnit;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import com.gluonhq.richtextarea.model.UnitBuffer;
import de.richmarkdown.plugins.DocumentObjects;
import java.util.ArrayList;

/** Extracts bounded data-only metadata off FX, without resolving or returning image sources. */
final class PluginDocumentObjects {
    private PluginDocumentObjects() { }

    static DocumentObjects read(Document source, DocumentObjects.Query query, boolean readOnly) {
        var entries = new ArrayList<DocumentObjects.Entry>();
        for (var run : source.getDecorations()) {
            int position = run.getStart(), end = position + run.getLength();
            if (end <= query.start() || run.getLength() == 0) continue;
            if (run.getDecoration() instanceof ImageDecoration image) {
                if (position >= query.start()) {
                    if (entries.size() == query.limit()) return page(source, query, readOnly, entries, true);
                    entries.add(entry(position, end, DocumentObjects.Kind.IMAGE, Math.max(-1, image.getWidth()),
                            Math.max(-1, image.getHeight()), "", image.getLink()));
                }
            } else if (run.getDecoration() instanceof TextDecoration text) {
                for (var unit : UnitBuffer.convertTextToUnits(source.getText().substring(position, end)).getUnitList()) {
                    int unitEnd = position + unit.getText().length();
                    if (position >= query.start() && (unit instanceof BlockUnit || text.getURL() != null && !text.getURL().isEmpty())) {
                        if (entries.size() == query.limit()) return page(source, query, readOnly, entries, true);
                        boolean block = unit instanceof BlockUnit;
                        entries.add(entry(position, unitEnd, block ? DocumentObjects.Kind.BLOCK : DocumentObjects.Kind.LINK,
                                -1, -1, block ? ((BlockUnit) unit).getBlock().getContent() : "", text.getURL()));
                    }
                    position = unitEnd;
                }
            }
        }
        return page(source, query, readOnly, entries, false);
    }

    private static DocumentObjects page(Document source, DocumentObjects.Query query, boolean readOnly,
            ArrayList<DocumentObjects.Entry> entries, boolean more) {
        return new DocumentObjects(query.documentId(), query.revision(), source.getText().length(), query.start(),
                more ? entries.getLast().end() : source.getText().length(), more, readOnly, entries);
    }

    private static DocumentObjects.Entry entry(int start, int end, DocumentObjects.Kind kind, int width, int height,
            String value, String link) {
        if (link == null) link = "";
        String valuePreview = preview(value), linkPreview = preview(link);
        return new DocumentObjects.Entry(start, end, kind, width, height, valuePreview,
                valuePreview.length() < value.length(), linkPreview, linkPreview.length() < link.length());
    }

    private static String preview(String value) {
        int end = Math.min(value.length(), DocumentObjects.MAX_PREVIEW_LENGTH);
        if (end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end);
    }
}
