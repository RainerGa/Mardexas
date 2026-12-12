/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Data-only UTF-8 import/export providers. Paths, streams and host UI never cross this contract. */
public final class PluginFileFormats {
    /** Maximum UTF-8 bytes in either conversion input or output. */
    public static final int MAX_BYTES = 64 * 1024;

    /** Independently granted host actions. */
    public enum Direction {
        /** Converts selected file text to literal editor text. */
        IMPORT,
        /** Converts literal editor text to selected file text. */
        EXPORT;

        /** Required signed and host-granted capability. */
        public String permission() { return this == IMPORT ? "file.import" : "file.export"; }
    }

    /** One attributed format. Extensions are suggestions for a host-owned chooser, never paths. */
    public record Format(String id, String title, String extension, Set<Direction> directions) {
        /** Checks bounded literal labels, safe extension syntax and nonempty directions. */
        public Format {
            Objects.requireNonNull(id); Objects.requireNonNull(title); Objects.requireNonNull(extension);
            directions = Set.copyOf(directions);
            if (!id.matches("[a-z][a-z0-9.-]{0,63}") || title.isBlank() || title.length() > 80
                    || title.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)
                    || !extension.matches("[a-z0-9]{1,12}") || directions.isEmpty()) {
                throw new IllegalArgumentException("Invalid file format");
            }
            TextEdit.requireUnicode(title);
        }
    }

    /** At most sixteen unique formats per plugin; retained unchanged during the activation. */
    public record Catalog(List<Format> formats) {
        /** Copies and validates provider declarations. */
        public Catalog {
            formats = List.copyOf(formats);
            if (formats.size() > 16 || formats.stream().map(Format::id).distinct().count() != formats.size()) {
                throw new IllegalArgumentException("Invalid file format catalog");
            }
        }
    }

    /** Host-selected conversion in a revocable document scope. No implicit document read is performed. */
    public record Request(String documentId, String formatId, Direction direction, String text) {
        /** Validates the scope, selected format and bounded Unicode input. */
        public Request {
            Objects.requireNonNull(documentId); Objects.requireNonNull(formatId); Objects.requireNonNull(direction);
            if (documentId.isBlank() || documentId.length() > 128 || !formatId.matches("[a-z][a-z0-9.-]{0,63}")) {
                throw new IllegalArgumentException("Invalid conversion request");
            }
            TextEdit.requireUnicode(documentId);
            requireText(text);
        }
    }

    /** Literal text only. Import results are not parsed as Markdown, HTML, paths or executable content. */
    public record Content(String text) {
        /** Validates bounded Unicode output before host use. */
        public Content { requireText(text); }
    }

    private static void requireText(String text) {
        Objects.requireNonNull(text);
        if (text.length() > MAX_BYTES) throw new IllegalArgumentException("Conversion text too large");
        TextEdit.requireUnicode(text);
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES || text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid conversion text");
        }
    }

    private PluginFileFormats() { }
}
