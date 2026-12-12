/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Revision-bound, transient visual layer in exported UTF-16 coordinates. Empty ranges clear the layer. */
public record EditorOverlays(String documentId, long revision, String layerId,
        boolean autoShiftOnLocalEdit, List<Range> ranges) {
    public enum UnderlineStyle { NONE, SOLID, WAVE, DASHED }
    public record Range(int start, int end, int priority, String foreground, String background,
            UnderlineStyle underlineStyle, boolean strikethrough, double opacity, String tooltip) {
        public Range {
            if (start < 0 || end <= start || priority < -1024 || priority > 1024
                    || !Double.isFinite(opacity) || opacity < 0 || opacity > 1) throw new IllegalArgumentException("Invalid overlay range");
            Objects.requireNonNull(underlineStyle);
            foreground = color(foreground); background = color(background);
            tooltip = V2Checks.text(tooltip, 1024);
        }
        private static String color(String value) {
            Objects.requireNonNull(value);
            if (!value.isEmpty() && !value.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")) throw new IllegalArgumentException("Invalid overlay color");
            return value;
        }
    }
    public EditorOverlays {
        documentId = V2Checks.id(documentId); layerId = V2Checks.id(layerId);
        if (revision < 0) throw new IllegalArgumentException("Invalid revision");
        ranges = List.copyOf(ranges);
        if (ranges.size() > 1024) throw new IllegalArgumentException("Overlay budget exceeded");
    }
}
