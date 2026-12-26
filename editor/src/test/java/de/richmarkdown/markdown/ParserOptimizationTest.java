/*
 * Copyright (C) 2026 Rainer Garbotz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.richmarkdown.markdown;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParserOptimizationTest {
    @Test void boundedNestedScansKeepLinkAndFormattingState() {
        var model = new MarkdownParser().parse("**[link](https://example.org)** and [*kursiv*](https://a) <u>under **bold**</u>");
        var inlines = ((ParagraphBlock) model.getBlocks().getFirst()).getInlines();
        assertTrue(inlines.stream().anyMatch(inline -> inline.getText().equals("link") && inline.isBold()
                && "https://example.org".equals(inline.getUrl())));
        assertTrue(inlines.stream().anyMatch(inline -> inline.getText().equals("kursiv") && inline.isItalic()
                && "https://a".equals(inline.getUrl())));
        assertTrue(inlines.stream().anyMatch(inline -> inline.getText().equals("bold") && inline.isBold() && inline.isUnderline()));
    }
    @Test void manyUnclosedLinkMarkersRemainLiteral() {
        String source = "[offen <tag _ ".repeat(20000).strip();
        assertEquals(source, new MarkdownParser().parseInto(source).getText());
    }
    @Test void cancelledParsingStopsWithoutPublishingPartialResults() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(java.util.concurrent.CancellationException.class, () -> new MarkdownParser().parse("body"));
        } finally { Thread.interrupted(); }
    }

    @Test void mergingPreservesNeighborsAndDistinctLinkTargets() {
        var prefix = Inline.builder("a").bold(true).build();
        var link = Inline.builder("d").url("https://a").build();
        var other = Inline.builder("e").url("https://b").build();
        var merged = Inline.mergeAdjacent(java.util.List.of(prefix, Inline.text("b"), Inline.text("c"), link, other));
        assertEquals(4, merged.size());
        assertSame(prefix, merged.getFirst());
        assertEquals("bc", merged.get(1).getText());
        assertSame(link, merged.get(2));
        assertSame(other, merged.getLast());
    }

    @Test void escapingKeepsLiteralSyntaxAcrossMultipleSpecialCharacters() {
        var writer = new MarkdownWriter();
        var parser = new MarkdownParser();
        for (String line : java.util.List.of("1. item", "34) list", "## heading", "a[b] *b* _c_ \\x",
                "literal https://example.org/a_b and http://test", "normal 🌍")) {
            String encoded = writer.write(new com.gluonhq.richtextarea.model.Document(line));
            assertEquals(line, parser.parseInto(encoded).getText());
        }
    }

    @Test void paragraphBoundariesPreserveIndentedAndNumberedMarkers() {
        var parser = new MarkdownParser();
        for (String line : java.util.List.of("# Title", "  - entry", "\t+ entry", "* entry", "01. item",
                "9) item", "  101. entry", "  > quote", "___", "* * *", "   ~~~", "```java")) {
            var only = parser.parse(line).getBlocks().getFirst();
            var following = parser.parse("intro\n" + line).getBlocks();
            assertEquals(2, following.size(), line);
            assertEquals(only.getClass(), following.getLast().getClass(), line);
        }
    }
}
