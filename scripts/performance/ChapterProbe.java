/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import de.richmarkdown.features.editing.ChapterModel;
import de.richmarkdown.markdown.MarkdownParser;
import java.util.ArrayList;
import java.util.List;

/** Chapter navigation and nested word counts for prose and structured documents. */
public final class ChapterProbe {
    public static void main(String[] args) {
        int paragraphs = Integer.parseInt(args[0]);
        var parser = new MarkdownParser();
        String prose = "Sample **bold** *italic* 𐐀字 123 text 😀.\n\n";
        var noHeadings = parser.parseInto(prose.repeat(paragraphs));
        Probe.measure("no_headings", () -> ChapterModel.chapters(noHeadings), actual -> Probe.require(actual.isEmpty()));
        var single = parser.parseInto("# Top\n\n" + prose.repeat(paragraphs));
        Probe.measure("single_heading", () -> ChapterModel.chapters(single), actual -> {
            Probe.require(actual.equals(List.of(new ChapterModel.Chapter(1, "Top", 0, 4,
                    single.getText().length(), 1 + 6 * paragraphs))));
        });
        var markdown = new StringBuilder(prose.repeat(paragraphs / 4));
        var titles = new ArrayList<String>();
        for (int i = 0; i < paragraphs; i++) {
            if (i % 5 == 0) {
                String title = "Chapter" + i;
                titles.add(title);
                markdown.append(i % 20 == 0 ? "# " : "## ").append(title).append("\n\n");
            }
            markdown.append(prose);
        }
        var nested = parser.parseInto(markdown.toString());
        Probe.measure("nested_headings", () -> ChapterModel.chapters(nested), actual -> {
            Probe.require(actual.size() == titles.size());
            String text = nested.getText();
            for (int i = 0; i < actual.size(); i++) {
                var c = actual.get(i);
                Probe.require(c.title().equals(titles.get(i)) && c.level() == (i % 4 == 0 ? 1 : 2));
                int endIndex = i % 4 == 0 ? i + 4 : i + 1;
                int end = endIndex >= actual.size() ? text.length() : actual.get(endIndex).start();
                Probe.require(c.end() == end && text.startsWith(c.title() + "\n", c.start())
                        && c.bodyStart() == c.start() + c.title().length() + 1);
                int sections = Math.min(endIndex, actual.size()) - i;
                int bodyParagraphs = Math.min(paragraphs, endIndex * 5) - 5 * i;
                Probe.require(c.words() == sections + 6 * bodyParagraphs);
            }
        });
    }
}
