/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** A bounded rectangular table with literal cells and optional typed character formatting and links. */
public record DocumentTable(List<List<Cell>> rows) {
    /** Maximum rows or columns in a plugin table. */
    public static final int MAX_DIMENSION = 64;
    /** Aggregate cell text bound, in UTF-16 code units. */
    public static final int MAX_TEXT_LENGTH = 32768;
    /** Combined style/link spans across all cells; independent of the text-size limit. */
    public static final int MAX_SPANS = 512;
    /** Aggregate style-label and link-target characters across a table. */
    public static final int MAX_METADATA_LENGTH = 32768;
    /** Immutable copy and validation before a host constructs table decorations. */
    public DocumentTable {
        Objects.requireNonNull(rows);
        if (rows.isEmpty() || rows.size() > MAX_DIMENSION) throw new IllegalArgumentException("Invalid table height");
        int width = Objects.requireNonNull(rows.getFirst()).size();
        if (width < 1 || width > MAX_DIMENSION) throw new IllegalArgumentException("Invalid table width");
        int total = 0, spans = 0, metadata = 0;
        var copy = new java.util.ArrayList<List<Cell>>(rows.size());
        for (var row : rows) {
            if (row.size() != width) throw new IllegalArgumentException("Nonrectangular table");
            var cells = List.copyOf(row);
            for (var cell : cells) {
                total += cell.text().length();
                spans += cell.formatting().size() + cell.links().size();
                for (var span : cell.links()) metadata += span.target().length();
                for (var span : cell.formatting()) if (span.style() != null) {
                    var style = span.style();
                    for (String value : new String[]{style.fontFamily(), style.foreground(), style.background(), style.codeLanguage()}) {
                        if (value != null) metadata += value.length();
                    }
                }
            }
            if (spans > MAX_SPANS || metadata > MAX_METADATA_LENGTH) throw new IllegalArgumentException("Table metadata exceeds limit");
            if (total > MAX_TEXT_LENGTH) throw new IllegalArgumentException("Table text exceeds limit");
            copy.add(cells);
        }
        rows = List.copyOf(copy);
    }
    /** Cell alignment; no CSS, markup or executable content. */
    public enum Alignment { LEFT, CENTER, RIGHT, JUSTIFY }
    /** Literal cell content; editor control markers and line separators are not accepted. */
    public record Cell(String text, Alignment alignment, List<DocumentFormatting.Span> formatting, List<DocumentLinks.Span> links) {
        /** Preserves the original plain-text constructor. */
        public Cell(String text, Alignment alignment) { this(text, alignment, List.of(), List.of()); }
        /** Maximum cell text length in UTF-16 code units. */
        public static final int MAX_TEXT_LENGTH = 4096;
        /** Checks the literal text before any editor parser sees it. */
        public Cell {
            Objects.requireNonNull(text); Objects.requireNonNull(alignment);
            if (text.length() > MAX_TEXT_LENGTH) throw new IllegalArgumentException("Cell exceeds limit");
            TextEdit.requireUnicode(text);
            formatting = List.copyOf(formatting); links = List.copyOf(links);
            if (formatting.size() + links.size() > MAX_SPANS) throw new IllegalArgumentException("Too many cell spans");
            var snapshot = new DocumentSnapshot("cell", 0, text, false);
            if (!formatting.isEmpty()) new DocumentFormatting("cell", 0, formatting).validateAgainst(snapshot);
            if (!links.isEmpty()) new DocumentLinks("cell", 0, links).validateAgainst(snapshot);
            if (text.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0x200b || c == 0x2028
                    || c == 0x2029 || c == 0xfffc || c == 0xfffd || c == 0xfeff || c == 0x2063 || c == 0x2065)) {
                throw new IllegalArgumentException("Cell contains editor controls or line separators");
            }
        }
    }
    /** Bounded table read result. A null table means that the requested paragraph is not a table. */
    public record Snapshot(String documentId, long revision, int position, int start, int end, DocumentTable table, boolean readOnly) {
        /** Validates response metadata, including absent-table bounds. */
        public Snapshot {
            new DocumentPosition(documentId, revision, position);
            if (start < 0 || end < start || position < start || position > end
                    || table == null && (start != position || end != position)) throw new IllegalArgumentException("Invalid table snapshot");
            if (table != null) {
                int length = table.rows().size() * table.rows().getFirst().size() - 1;
                for (var row : table.rows()) for (var cell : row) length += cell.text().length();
                if (end - start != length) throw new IllegalArgumentException("Invalid table text bounds");
            }
        }
    }
}
