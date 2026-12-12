/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginStreamExportTest {
    @Test void outputBlocksUseCanonicalBoundedBytesAndExactOffsets() {
        assertEquals(5, new PluginStreamExport.Write("doc", 3, "export-1", 3, "/wA=").nextOffset());
        byte[] chunk = new byte[PluginStreamExport.MAX_CHUNK_BYTES];
        var finalBlock = new PluginStreamExport.Write("doc", 3, "e", PluginStreamExport.MAX_BYTES - chunk.length, Base64.getEncoder().encodeToString(chunk));
        assertEquals(PluginStreamExport.MAX_BYTES, finalBlock.nextOffset());
        for (String invalid : new String[]{"", "AQ", "AR==", "/wA"}) assertThrows(IllegalArgumentException.class, () -> new PluginStreamExport.Write("doc", 3, "e", 0, invalid));
        assertThrows(IllegalArgumentException.class, () -> new PluginStreamExport.Write("doc", 3, "e", PluginStreamExport.MAX_BYTES, "AQ=="));
        assertThrows(IllegalArgumentException.class, () -> new PluginStreamExport.Write("doc", 3, "e", 0, Base64.getEncoder().encodeToString(new byte[chunk.length + 1])));
        assertThrows(IllegalArgumentException.class, () -> new PluginStreamExport.Write("doc", 3, "../bad", 0, "AQ=="));
        assertThrows(IllegalArgumentException.class, () -> new PluginStreamExport.Result(0, "x".repeat(64)));
        assertDoesNotThrow(() -> new PluginStreamExport.Result(0, "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"));
    }

    @Test void streamGrantRequiresSignedRevisionEightAndAllResourceExportGrants() throws Exception {
        var permissions = Set.of("file.stream", "file.export", "document.read", "content.model", "content.fields", "content.resources");
        var manifest = new PluginManifest("example.stream", "1", 1, "test", "example.Stream", permissions);
        var metadata = new com.google.gson.Gson().toJsonTree(manifest).getAsJsonObject();
        for (int revision = 1; revision <= 7; revision++) {
            metadata.addProperty("minimumApiRevision", revision); byte[] bytes = metadata.toString().getBytes(StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(bytes));
        }
        metadata.addProperty("minimumApiRevision", 8);
        assertEquals(permissions, PluginPackages.readManifest(metadata.toString().getBytes(StandardCharsets.UTF_8)).permissions());
        for (String permission : permissions) {
            if (permission.equals("file.stream")) continue;
            var copy = metadata.deepCopy(); var values = new com.google.gson.JsonArray();
            permissions.stream().filter(value -> !value.equals(permission)).sorted().forEach(values::add); copy.add("permissions", values);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(copy.toString().getBytes(StandardCharsets.UTF_8)));
        }
    }
}
