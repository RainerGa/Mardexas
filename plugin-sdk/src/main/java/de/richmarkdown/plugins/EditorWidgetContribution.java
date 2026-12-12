/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Host-rendered paragraph controls; no plugin node or decoration enters the document. */
public record EditorWidgetContribution(String documentId, long revision, List<Widget> widgets) {
    public enum Kind { CHECKBOX, DISCLOSURE, BADGE, BUTTON }
    public record Widget(String id, int position, Kind kind, String label, boolean selected, boolean enabled, String tooltip) {
        public Widget {
            id = V2Checks.id(id); Objects.requireNonNull(kind);
            label = V2Checks.text(label, 128); tooltip = V2Checks.text(tooltip, 1024);
            if (position < 0) throw new IllegalArgumentException("Invalid widget position");
        }
    }
    public EditorWidgetContribution {
        documentId = V2Checks.id(documentId);
        if (revision < 0) throw new IllegalArgumentException("Invalid revision");
        widgets = List.copyOf(widgets);
        if (widgets.size() > 256 || widgets.stream().map(Widget::id).distinct().count() != widgets.size())
            throw new IllegalArgumentException("Invalid widget budget or duplicate id");
    }
}
