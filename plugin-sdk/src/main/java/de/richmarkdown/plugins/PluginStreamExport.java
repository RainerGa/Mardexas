/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
import java.util.Objects;

/** Revision 8 bounded binary output. No path, filesystem handle or unbounded stream crosses IPC. */
public final class PluginStreamExport {
    public static final String PERMISSION = "file.stream";
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    public static final int MAX_CHUNK_BYTES = 256 * 1024;
    private PluginStreamExport() { }

    /** One nonempty sequential output block, bound to the supplied resource export identity. */
    public record Write(String documentId, long revision, String exportId, int offset, String data) {
        public Write {
            new DocumentPosition(documentId, revision, 0);
            if (exportId == null || !exportId.matches("[A-Za-z0-9-]{1,64}")) throw new IllegalArgumentException("Invalid export token");
            Objects.requireNonNull(data);
            if (offset < 0 || offset > MAX_BYTES || data.isEmpty()
                    || data.length() > ((MAX_CHUNK_BYTES + 2) / 3) * 4) throw new IllegalArgumentException("Invalid output block");
            byte[] decoded = Base64.getDecoder().decode(data);
            if (decoded.length > MAX_CHUNK_BYTES || decoded.length > MAX_BYTES - offset
                    || !Base64.getEncoder().encodeToString(decoded).equals(data)) throw new IllegalArgumentException("Invalid output encoding or size");
        }

        /** Required acknowledgement: the exclusive byte offset after this block. */
        public int nextOffset() {
            int padding = data.endsWith("==") ? 2 : data.endsWith("=") ? 1 : 0;
            return offset + data.length() / 4 * 3 - padding;
        }
    }

    /** Final byte count and lowercase SHA-256 of exactly the acknowledged output, including empty output. */
    public record Result(int length, String sha256) {
        public Result {
            if (length < 0 || length > MAX_BYTES || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid output summary");
            }
        }
    }
}
