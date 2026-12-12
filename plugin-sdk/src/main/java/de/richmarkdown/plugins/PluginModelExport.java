/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/** Revision 5 read-only, lossless export of the supported stored editor model, without JavaFX objects. */
public final class PluginModelExport {
    /** Separate signed and document-specific consent for model metadata and resource references. */
    public static final String PERMISSION = "content.model";
    /** Aggregate UTF-8 bytes of raw text and all string metadata. */
    public static final int MAX_BYTES = 65536;
    /** Bounds repeated style metadata independently of the text budget. */
    public static final int MAX_RUNS = 512;
    private PluginModelExport() { }

    /** The model is a copy of one revision. Coordinates inside it refer to rawText, not editing API positions. */
    public record Request(String documentId, long revision, String formatId, Model model) {
        /** Validates scope and an explicitly selected export format. */
        public Request {
            new DocumentPosition(documentId, revision, 0);
            new PluginFileFormats.Request(documentId, formatId, PluginFileFormats.Direction.EXPORT, "");
            Objects.requireNonNull(model);
        }
    }

    /** Bounded canonical Base64 bytes; output is never a host path or an executable instruction. */
    public record Content(String data) {
        /** Uses the same decoded 64 KiB binary bound as revision 4 file providers. */
        public Content { new PluginBinaryFiles.Content(null, data); }
    }

    /** Raw stored content, ordered decoration runs, caret, page format and literal headers/footers. */
    public record Model(String rawText, List<Run> runs, int caretPosition, Page page, List<HeaderFooter> headersFooters) {
        /** Deep immutable payload. Oversized or unrepresentable models are rejected, never truncated. */
        public Model {
            Objects.requireNonNull(rawText);
            runs = List.copyOf(runs); headersFooters = List.copyOf(headersFooters); Objects.requireNonNull(page);
            if (runs.size() > MAX_RUNS || headersFooters.size() > 8) throw new IllegalArgumentException("Model exceeds object budget");
            var budget = new Budget(); budget.add(rawText);
            boundary(rawText, caretPosition);
            long cells = 0;
            for (var run : runs) {
                boundary(rawText, run.start()); boundary(rawText, Math.addExact(run.start(), run.length()));
                if (run.text() != null) {
                    var text = run.text();
                    budget.add(text.foreground()); budget.add(text.background()); budget.add(text.fontFamily());
                    budget.add(text.url()); budget.add(text.codeLanguage());
                } else { budget.add(run.image().url()); budget.add(run.image().link()); }
                if (run.paragraph() != null && run.paragraph().table() != null) {
                    var table = run.paragraph().table(); cells += (long) table.rows() * table.columns();
                }
            }
            for (var header : headersFooters) budget.add(header.content());
            if (cells > 4096) throw new IllegalArgumentException("Model exceeds table budget");
        }
    }

    /** One stored raw-text range, including zero-length terminal paragraph decorations. */
    public record Run(int start, int length, Text text, Image image, Paragraph paragraph) {
        /** Exactly one supported decoration type; paragraph metadata may be absent in a stored model. */
        public Run {
            if (start < 0 || length < 0 || (text == null) == (image == null)) throw new IllegalArgumentException("Invalid model run");
        }
    }

    /** Stored text properties. Null strings/enums preserve absent attributes; references remain literal data. */
    public record Text(String foreground, String background, String fontFamily, double fontSize,
            String fontPosture, String fontWeight, boolean strikethrough, boolean underline, String url, String codeLanguage) {
        /** No paint/font/resource objects are created by this contract. */
        public Text {
            finite(fontSize);
            choice(fontPosture, "REGULAR", "ITALIC");
            choice(fontWeight, "THIN", "EXTRA_LIGHT", "LIGHT", "NORMAL", "MEDIUM", "SEMI_BOLD", "BOLD", "EXTRA_BOLD", "BLACK");
        }
    }

    /** Stored image reference and layout dimensions. Export does not read or resolve the reference. */
    public record Image(String url, int width, int height, String link) {
        /** Allows the host's -1 automatic-size sentinel. */
        public Image { Objects.requireNonNull(url); if (width < -1 || height < -1) throw new IllegalArgumentException("Invalid image dimensions"); }
    }

    /** Complete stored paragraph metadata, including tables and explicit page breaks. */
    public record Paragraph(double spacing, String alignment, double topInset, double rightInset, double bottomInset,
            double leftInset, int indentation, String graphicType, int startNumber, boolean pageBreakBefore,
            boolean pageBreakAfter, Table table) {
        /** Preserves numeric metadata without applying editing-contract mutation limits. */
        public Paragraph {
            finite(spacing); finite(topInset); finite(rightInset); finite(bottomInset); finite(leftInset);
            choice(alignment, "LEFT", "CENTER", "RIGHT", "JUSTIFY");
            choice(graphicType, "NONE", "NUMBERED_LIST", "BULLETED_LIST");
            if (indentation < -1 || startNumber < 1) throw new IllegalArgumentException("Invalid paragraph metadata");
        }
    }

    /** Cell alignment and dimensions; cell text, objects and formatting remain in the raw text and runs. */
    public record Table(int rows, int columns, List<List<String>> cellAlignment) {
        /** Copies both list levels and bounds the complete alignment matrix. */
        public Table {
            if (rows < 0 || columns < 0 || rows > 64 || columns > 64 || (rows == 0) != (columns == 0)) {
                throw new IllegalArgumentException("Invalid model table");
            }
            cellAlignment = List.copyOf(cellAlignment.stream().map(List::copyOf).toList());
            if (cellAlignment.size() != rows || cellAlignment.stream().anyMatch(row -> row.size() != columns)) {
                throw new IllegalArgumentException("Invalid model cell alignment");
            }
            for (var row : cellAlignment) for (var alignment : row) {
                Objects.requireNonNull(alignment); choice(alignment, "LEFT", "CENTER", "RIGHT", "JUSTIFY");
            }
        }
    }

    /** Stored page size/orientation and margins, in host layout units. */
    public record Page(String size, String orientation, double top, double right, double bottom, double left) {
        /** Preserves CUSTOM and all built-in page sizes. */
        public Page {
            Objects.requireNonNull(size); Objects.requireNonNull(orientation);
            choice(size, "A0", "A1", "A2", "A3", "A4", "A5", "A6", "LETTER", "LEGAL", "EXECUTIVE", "CUSTOM");
            choice(orientation, "PORTRAIT", "LANDSCAPE"); finite(top); finite(right); finite(bottom); finite(left);
        }
    }

    /** Literal stored header/footer configuration; no field evaluation occurs during export. */
    public record HeaderFooter(String type, String scope, String content, double height, double distanceFromEdge) {
        /** Restricts metadata enums and requires literal Unicode content. */
        public HeaderFooter {
            Objects.requireNonNull(type); Objects.requireNonNull(scope); Objects.requireNonNull(content);
            choice(type, "HEADER", "FOOTER"); choice(scope, "ALL_PAGES", "FIRST_PAGE", "LEFT_PAGES", "RIGHT_PAGES");
            finite(height); finite(distanceFromEdge);
        }
    }

    static int byteSize(Model model) {
        var budget = new Budget(); budget.add(model.rawText());
        for (var run : model.runs()) {
            if (run.text() != null) {
                var text = run.text();
                budget.add(text.foreground()); budget.add(text.background()); budget.add(text.fontFamily());
                budget.add(text.url()); budget.add(text.codeLanguage());
            } else { budget.add(run.image().url()); budget.add(run.image().link()); }
        }
        for (var header : model.headersFooters()) budget.add(header.content());
        return budget.bytes;
    }

    private static void finite(double value) { if (!Double.isFinite(value)) throw new IllegalArgumentException("Nonfinite model metric"); }
    private static void choice(String value, String... allowed) {
        if (value != null && !List.of(allowed).contains(value)) throw new IllegalArgumentException("Unknown model enum");
    }
    private static void boundary(String text, int position) {
        if (position < 0 || position > text.length() || position > 0 && position < text.length()
                && Character.isHighSurrogate(text.charAt(position - 1)) && Character.isLowSurrogate(text.charAt(position))) {
            throw new IllegalArgumentException("Invalid raw model boundary");
        }
    }
    private static final class Budget {
        private int bytes;
        void add(String value) {
            if (value == null) return;
            if (value.length() > MAX_BYTES) throw new IllegalArgumentException("Model exceeds text budget");
            TextEdit.requireUnicode(value); bytes += value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_BYTES) throw new IllegalArgumentException("Model exceeds text budget");
        }
    }
}
