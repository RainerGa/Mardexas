/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.PieceTable;
import de.richmarkdown.markdown.MarkdownParser;
import java.util.ArrayList;
import java.util.List;
import perf.Probe;

/** Widget positions and overlay ranges in a formatted document with atomic objects. */
public final class PluginRangeProbe {
    public static void main(String[] args) {
        int count = Integer.parseInt(args[0]);
        var parser = new MarkdownParser();
        var document = parser.parseInto("# Benchmark\n\n- [ ] Task\n\n"
                + "Sample **bold** *italic* text.\n".repeat(count));
        var text = document.getText();
        int task = text.indexOf("Task");
        Probe.require(task > 0);
        measure("widget", document, List.of(new PluginDiagnosticRanges.Range(task, task)));
        var last = text.lastIndexOf("Sample");
        measure("tail", document, List.of(new PluginDiagnosticRanges.Range(last, last + 6)));
        var ranges = new ArrayList<PluginDiagnosticRanges.Range>();
        for (int position = text.indexOf("Sample"); position >= 0; position = text.indexOf("Sample", position + 6)) {
            ranges.add(new PluginDiagnosticRanges.Range(position, position + 6));
        }
        measure("overlays", document, ranges);
        var mixed = parser.parseInto("Sample **bold** 😀.\n".repeat(count));
        int emoji = mixed.getText().indexOf("😀");
        Probe.require(emoji >= 0);
        measure("mixed", mixed, List.of(new PluginDiagnosticRanges.Range(emoji, emoji + 2),
                new PluginDiagnosticRanges.Range(0, emoji)));
    }

    private static void measure(String name, Document document, List<PluginDiagnosticRanges.Range> ranges) {
        var table = new PieceTable(document);
        var expected = ranges.stream().map(range -> new PluginDiagnosticRanges.Range(
                table.getInternalPosition(range.start()), table.getInternalPosition(range.end()))).toList();
        Probe.measure(name, () -> PluginDiagnosticRanges.prepare(document, ranges),
                actual -> Probe.require(actual.equals(expected)));
    }
}
