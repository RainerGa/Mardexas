/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.PluginStreamExport;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginExportOutputTest {
    @Test void exactMaximumAndEmptyOutputAreVerifiedWithoutPermittingDuplicateOffsets() throws Exception {
        var empty = new PluginExportOutput(); var digest = java.security.MessageDigest.getInstance("SHA-256");
        var zero = new PluginStreamExport.Result(0, HexFormat.of().formatHex(digest.digest()));
        assertArrayEquals(new byte[0], PluginExportOutput.collect(empty.seal(zero), zero));
        var output = new PluginExportOutput(); byte[] block = new byte[PluginStreamExport.MAX_CHUNK_BYTES];
        String encoded = Base64.getEncoder().encodeToString(block);
        for (int offset = 0; offset < PluginStreamExport.MAX_BYTES; offset += block.length) {
            assertEquals(offset + block.length, output.append(new PluginStreamExport.Write("doc", 1, "e", offset, encoded))); digest.update(block);
        }
        var summary = new PluginStreamExport.Result(PluginStreamExport.MAX_BYTES, HexFormat.of().formatHex(digest.digest()));
        assertEquals(PluginStreamExport.MAX_BYTES, PluginExportOutput.collect(output.seal(summary), summary).length);
        assertThrows(SecurityException.class, () -> output.append(new PluginStreamExport.Write("doc", 1, "e", 0, "AQ==")));
        assertThrows(IllegalArgumentException.class, () -> output.seal(zero));
        var wrongHash = new PluginStreamExport.Result(summary.length(), "0".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> PluginExportOutput.collect(output.seal(wrongHash), wrongHash));
    }
}
