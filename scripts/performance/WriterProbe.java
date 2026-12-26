/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import de.richmarkdown.markdown.MarkdownParser;
import de.richmarkdown.markdown.MarkdownWriter;

public final class WriterProbe {
    public static void main(String[] args) {
        int n = Integer.parseInt(args[0]);
        var parser = new MarkdownParser();
        var writer = new MarkdownWriter();
        String source = ("Text **stark** und *kursiv* mit `code` und [Link](https://example.org).\n").repeat(n).strip();
        var doc = parser.parseInto(source);
        String expected = writer.write(doc);
        Probe.require(expected.equals(source));
        Probe.measure("write_" + n, () -> writer.write(doc), result -> Probe.require(expected.equals(result)));
        Probe.measure("parse_" + n, () -> parser.parseInto(source), result ->
                Probe.require(doc.getText().equals(result.getText()) && doc.getDecorations().equals(result.getDecorations())));
    }
}
