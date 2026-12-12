/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Revision 10 immutable stored-model input transferred as bounded UTF-8 JSON byte slices. */
public final class PluginSourceExport {
    public static final String PERMISSION = "content.source";
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    public static final int MAX_RUNS = 16384;
    public static final int MAX_METADATA_BYTES = 4 * 1024 * 1024;
    public static final int MAX_CHUNK_BYTES = 256 * 1024;
    private PluginSourceExport() { }

    /** One immutable source and its explicitly captured assets. No paths or implicit resource loading. */
    public record Export(String documentId, long revision, String formatId, String exportId,
            int length, String sha256, List<PluginResources.Resource> resources) {
        public Export {
            new DocumentPosition(documentId, revision, 0);
            new PluginFileFormats.Request(documentId, formatId, PluginFileFormats.Direction.EXPORT, "");
            token(exportId);
            if (length < 1 || length > MAX_BYTES || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid source summary");
            }
            resources = List.copyOf(resources);
            if (resources.size() > 512) throw new IllegalArgumentException("Too many source assets");
            var ids = new HashSet<String>(); int previous = -1; long total = 0;
            var metadata = new Budget(PluginModelExport.MAX_BYTES);
            for (var resource : resources) {
                if (!ids.add(resource.id()) || resource.runIndex() <= previous || resource.runIndex() >= MAX_RUNS) {
                    throw new IllegalArgumentException("Invalid source asset reference");
                }
                previous = resource.runIndex(); total += resource.length();
                if (total > PluginResources.MAX_TOTAL_BYTES) throw new IllegalArgumentException("Source assets exceed budget");
                metadata.add(resource.id()); metadata.add(resource.mediaType()); metadata.add(resource.reference());
            }
        }
    }

    /** Byte positions in the encoded source; chunks may divide a multibyte UTF-8 character. */
    public record Read(String documentId, long revision, String exportId, int offset, int length) {
        public Read {
            new DocumentPosition(documentId, revision, 0); token(exportId);
            if (offset < 0 || offset > MAX_BYTES || length < 0 || length > MAX_CHUNK_BYTES) {
                throw new IllegalArgumentException("Invalid source range");
            }
        }
    }

    /** Canonical Base64 of exactly the requested slice, shortened only at EOF. */
    public record Chunk(Read request, int totalLength, String data) {
        public Chunk {
            Objects.requireNonNull(request); Objects.requireNonNull(data);
            if (totalLength < 1 || totalLength > MAX_BYTES || request.offset() > totalLength
                    || data.length() > ((MAX_CHUNK_BYTES + 2) / 3) * 4) throw new IllegalArgumentException("Invalid source chunk");
            byte[] decoded = Base64.getDecoder().decode(data);
            if (decoded.length != Math.min(request.length(), totalLength - request.offset())
                    || !Base64.getEncoder().encodeToString(decoded).equals(data)) throw new IllegalArgumentException("Invalid source encoding");
        }
    }

    /**
     * JSON source schema. Coordinates are raw stored UTF-16 positions. All properties, including null
     * style attributes, are retained. Fields are stored configuration, never evaluated values.
     * Image references use resource:ID and match the export's separately captured asset descriptors.
     */
    public record Model(String rawText, List<PluginModelExport.Run> runs, int caretPosition,
            PluginModelExport.Page page, List<PluginModelExport.HeaderFooter> headersFooters,
            List<PluginFieldModelExport.Field> fields) {
        public Model {
            Objects.requireNonNull(rawText); Objects.requireNonNull(page);
            runs = List.copyOf(runs); headersFooters = List.copyOf(headersFooters); fields = List.copyOf(fields);
            if (runs.size() > MAX_RUNS || fields.size() > MAX_RUNS || headersFooters.size() > 8) {
                throw new IllegalArgumentException("Source object budget exceeded");
            }
            var textBudget = new Budget(MAX_BYTES); textBudget.add(rawText); boundary(rawText, caretPosition);
            var metadata = new Budget(MAX_METADATA_BYTES); long cells = 0;
            for (var run : runs) {
                boundary(rawText, run.start()); boundary(rawText, Math.addExact(run.start(), run.length()));
                if (run.text() != null) {
                    var text = run.text(); metadata.add(text.foreground()); metadata.add(text.background());
                    metadata.add(text.fontFamily()); metadata.add(text.url()); metadata.add(text.codeLanguage());
                } else {
                    metadata.add(run.image().url()); metadata.add(run.image().link());
                }
                if (run.paragraph() != null && run.paragraph().table() != null) {
                    var table = run.paragraph().table(); cells += (long) table.rows() * table.columns();
                }
            }
            if (cells > 4096) throw new IllegalArgumentException("Source table budget exceeded");
            for (var header : headersFooters) metadata.add(header.content());
            int previous = -1;
            for (var field : fields) {
                if (field.runIndex() <= previous || field.runIndex() >= runs.size() || runs.get(field.runIndex()).text() == null) {
                    throw new IllegalArgumentException("Invalid source field reference");
                }
                previous = field.runIndex();
                metadata.add(field.type()); metadata.add(field.name()); metadata.add(field.pattern());
                metadata.add(field.locale()); metadata.add(field.value());
            }
        }
    }

    private static void boundary(String text, int position) {
        if (position < 0 || position > text.length() || position > 0 && position < text.length()
                && Character.isHighSurrogate(text.charAt(position - 1)) && Character.isLowSurrogate(text.charAt(position))) {
            throw new IllegalArgumentException("Invalid source model boundary");
        }
    }
    private static void token(String value) {
        if (value == null || !value.matches("[A-Za-z0-9-]{1,64}")) throw new IllegalArgumentException("Invalid source token");
    }
    private static final class Budget {
        private final int limit;
        private int bytes;
        Budget(int limit) { this.limit = limit; }
        void add(String value) {
            if (value == null) return;
            if (value.length() > limit - bytes) throw new IllegalArgumentException("Source string budget exceeded");
            TextEdit.requireUnicode(value);
            for (int i = 0; i < value.length(); i++) {
                char character = value.charAt(i);
                if (character < 0x80) bytes++;
                else if (character < 0x800) bytes += 2;
                else if (Character.isHighSurrogate(character)) { bytes += 4; i++; }
                else bytes += 3;
                if (bytes > limit) throw new IllegalArgumentException("Source string budget exceeded");
            }
            if (bytes > limit) throw new IllegalArgumentException("Source string budget exceeded");
        }
    }
}
