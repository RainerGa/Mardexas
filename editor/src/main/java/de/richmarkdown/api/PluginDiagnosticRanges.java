/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import com.gluonhq.richtextarea.model.TextUnit;
import com.gluonhq.richtextarea.model.UnitBuffer;
import de.richmarkdown.plugins.PluginView;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/** One off-FX pass maps bounded diagnostic endpoints, expanding partial atomic objects. */
final class PluginDiagnosticRanges {
    private PluginDiagnosticRanges() { }
    record Range(int start, int end) { }

    static List<Range> prepare(Document document, PluginView view) {
        return prepare(document, view.diagnostics().stream().map(d -> new Range(d.start(), d.end())).toList());
    }

    static List<Range> prepare(Document document, List<Range> requested) {
        var points = new TreeMap<Integer, Range>();
        for (var diagnostic : requested) {
            points.put(diagnostic.start(), null); points.put(diagnostic.end(), null);
        }
        if (points.isEmpty()) return List.of();
        int internal = 0;
        for (var run : document.getDecorations()) {
            if (run.getLength() == 0) continue;
            int exported = run.getStart();
            if (run.getDecoration() instanceof ImageDecoration) {
                map(points, exported, exported + run.getLength(), internal, internal + 1, false);
                internal++;
            } else {
                for (var unit : UnitBuffer.convertTextToUnits(document.getText().substring(exported,
                        exported + run.getLength())).getUnitList()) {
                    int end = exported + unit.getText().length();
                    map(points, exported, end, internal, internal + unit.length(), unit instanceof TextUnit);
                    exported = end; internal += unit.length();
                }
            }
        }
        if (document.getText().isEmpty()) points.put(0, new Range(0, 0));
        var ranges = new ArrayList<Range>();
        for (var diagnostic : requested) {
            var start = points.get(diagnostic.start()); var end = points.get(diagnostic.end());
            if (start == null || end == null) throw new IllegalArgumentException("Unmapped diagnostic range");
            ranges.add(new Range(start.start(), diagnostic.start() == diagnostic.end() ? start.start() : end.end()));
        }
        return List.copyOf(ranges);
    }

    private static void map(TreeMap<Integer, Range> points, int from, int to, int internalFrom, int internalTo, boolean text) {
        for (var point : points.subMap(from, true, to, true).entrySet()) {
            int position = point.getKey();
            point.setValue(position == to ? new Range(internalTo, internalTo)
                    : text ? new Range(internalFrom + position - from, internalFrom + position - from)
                    : new Range(internalFrom, position == from ? internalFrom : internalTo));
        }
    }
}
