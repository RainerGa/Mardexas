/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
import java.util.Objects;

/** Revision 4 binary file conversion; paths and file handles remain exclusively with the host. */
public final class PluginBinaryFiles {
    /** Decoded binary bound, independent of the transport frame bound. */
    public static final int MAX_BYTES = 65536;
    private PluginBinaryFiles() { }
    /** Import supplies canonical Base64 bytes; export supplies bounded Markdown source. */
    public record Request(String documentId, String formatId, PluginFileFormats.Direction direction, String source, String data) {
        /** Validates direction and the exclusive input payload. */
        public Request {
            Objects.requireNonNull(direction); Objects.requireNonNull(source); Objects.requireNonNull(data);
            new PluginFileFormats.Request(documentId, formatId, direction, source);
            validateData(data);
            if (direction == PluginFileFormats.Direction.IMPORT ? !source.isEmpty() : !data.isEmpty()) {
                throw new IllegalArgumentException("Unexpected conversion input");
            }
        }
    }
    /** Import returns a typed document and empty data; export returns bytes and a null document. */
    public record Content(PluginDocument document, String data) {
        /** Validates the exclusive result payload; the broker also checks the requested direction. */
        public Content {
            Objects.requireNonNull(data); validateData(data);
            if (document != null && !data.isEmpty()) throw new IllegalArgumentException("Ambiguous conversion result");
        }
        /** Rejects results for the wrong direction, including an absent import document. */
        public void validateDirection(PluginFileFormats.Direction direction) {
            if ((direction == PluginFileFormats.Direction.IMPORT) != (document != null)) {
                throw new IllegalArgumentException("Wrong conversion result direction");
            }
        }
    }
    private static void validateData(String data) {
        if (data.length() > ((MAX_BYTES + 2) / 3) * 4) throw new IllegalArgumentException("Binary file exceeds limit");
        byte[] bytes = Base64.getDecoder().decode(data);
        if (bytes.length > MAX_BYTES || !Base64.getEncoder().encodeToString(bytes).equals(data)) {
            throw new IllegalArgumentException("Noncanonical or oversized binary file");
        }
    }
}
