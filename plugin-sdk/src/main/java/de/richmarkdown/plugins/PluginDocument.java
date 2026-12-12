/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Revision 4 data-only document: literal styled paragraphs, raw pixels and typed tables. */
public record PluginDocument(List<Block> blocks) {
    /** Independent capability, in addition to the selected render/file service. */
    public static final String PERMISSION = "content.rich";
    /** Bounds shared across all blocks, rather than multiplied per object. */
    public PluginDocument {
        blocks = List.copyOf(blocks);
        if (blocks.size() > 256) throw new IllegalArgumentException("Too many document blocks");
        long bytes = Math.max(0, blocks.size() - 1), pixels = 0, spans = 0, cells = 0;
        for (var block : blocks) {
            if (block.paragraph() != null) {
                spans += block.paragraph().runs().size();
                for (var run : block.paragraph().runs()) bytes += size(run.text());
            } else if (block.image() != null) {
                pixels += (long) block.image().width() * block.image().height();
            } else {
                for (var row : block.table().rows()) for (var cell : row) {
                    cells++; bytes += size(cell.text()); spans += cell.formatting().size();
                    if (!cell.links().isEmpty()) throw new IllegalArgumentException("Document tables do not admit resource links");
                    for (var span : cell.formatting()) if (span.style() != null) {
                        var style = span.style();
                        bytes += size(style.fontFamily()) + size(style.foreground()) + size(style.background()) + size(style.codeLanguage());
                    }
                }
            }
            if (bytes > PluginRenderers.MAX_BYTES || pixels > DocumentImageEdit.Pixels.MAX_PIXELS || spans > 1024 || cells > 4096) {
                throw new IllegalArgumentException("Aggregate document budget exceeded");
            }
        }
    }
    private static int size(String value) { return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length; }
    /** Exactly one typed payload. A paragraph can contain empty literal runs. */
    public record Block(PluginRenderers.Block paragraph, DocumentImageEdit.Pixels image, DocumentTable table) {
        /** Rejects ambiguous or absent block kinds. */
        public Block {
            if ((paragraph == null ? 0 : 1) + (image == null ? 0 : 1) + (table == null ? 0 : 1) != 1) {
                throw new IllegalArgumentException("One document block kind required");
            }
        }
    }
    /** Handled empty documents are distinct from a declined provider. */
    public record Result(boolean handled, PluginDocument document) {
        /** A declined result has no document; a handled result always has one. */
        public Result {
            if (handled != (document != null)) throw new IllegalArgumentException("Invalid document result");
        }
    }
    /** Adapts the original text-only result without changing its contract. */
    public static Result from(PluginRenderers.Result result) {
        Objects.requireNonNull(result);
        return new Result(result.handled(), result.handled() ? new PluginDocument(result.blocks().stream()
                .map(block -> new Block(block, null, null)).toList()) : null);
    }
    /** Extra document mutation grants needed when importing or replacing with these objects. */
    public Set<String> mutationPermissions() {
        var result = new java.util.HashSet<>(Set.of("document.edit", "document.format", "document.paragraphs"));
        for (var block : blocks) {
            if (block.image() != null) result.add("document.images");
            if (block.table() != null) result.add("document.tables");
        }
        return Set.copyOf(result);
    }
}
