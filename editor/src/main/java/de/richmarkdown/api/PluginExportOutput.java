/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.PluginStreamExport;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Host-owned bounded output, never a plugin-visible file. Access is guarded by its session. */
final class PluginExportOutput {
    private final List<byte[]> chunks = new ArrayList<>();
    private int length;
    int append(PluginStreamExport.Write write) {
        if (write.offset() != length) throw new SecurityException("Nonsequential output");
        byte[] bytes = Base64.getDecoder().decode(write.data());
        if (bytes.length > PluginStreamExport.MAX_BYTES - length || chunks.size() >= 1280) throw new IllegalArgumentException("Output budget exceeded");
        chunks.add(bytes); length += bytes.length; return length;
    }
    List<byte[]> seal(PluginStreamExport.Result summary) {
        if (summary.length() != length) throw new IllegalArgumentException("Output length mismatch");
        return List.copyOf(chunks);
    }
    static byte[] collect(List<byte[]> chunks, PluginStreamExport.Result summary) {
        byte[] result = new byte[summary.length()]; int offset = 0;
        for (byte[] chunk : chunks) { System.arraycopy(chunk, 0, result, offset, chunk.length); offset += chunk.length; }
        try {
            var actual = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(result));
            if (!summary.sha256().equals(actual)) throw new IllegalArgumentException("Output hash mismatch");
        } catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
        return result;
    }
}
