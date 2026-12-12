/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginResources;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class PluginResourceBundlesTest {
    @TempDir Path temporary;
    static byte[] image(int size) {
        byte[] bytes = new byte[size]; byte[] signature = {(byte)137,80,78,71,13,10,26,10};
        System.arraycopy(signature, 0, bytes, 0, signature.length); return bytes;
    }
    static Document document(String reference) {
        return new Document("x", List.of(new DecorationModel(0, 1, new ImageDecoration(reference, 1, 1), null)), 0);
    }
    static PluginResourceBundles.Bundle prepare(String reference, Map<String,byte[]> assets) throws Exception {
        return PluginResourceBundles.prepare(PluginResourceBundles.capture(document(reference), 0, "doc", 1, "literal", assets), () -> true);
    }
    @Test void largeInlineAssetsUseOpaqueModelReferencesAndExactImmutableByteRanges() throws Exception {
        byte[] original = image(300_001);
        String inline = "data:image/png;base64," + Base64.getEncoder().encodeToString(original);
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(document(inline)));
        var bundle = prepare(inline, Map.of()); var request = bundle.request();
        assertEquals("resource:r0", request.source().source().model().runs().getFirst().image().url());
        assertNull(request.resources().getFirst().reference());
        var out = new java.io.ByteArrayOutputStream();
        for (int offset = 0; offset < original.length; offset += PluginResources.MAX_CHUNK_BYTES) {
            var read = new PluginResources.Read("doc", 1, request.exportId(), "r0", offset, PluginResources.MAX_CHUNK_BYTES);
            out.write(Base64.getDecoder().decode(bundle.read(read).data()));
        }
        assertArrayEquals(original, out.toByteArray());
        assertThrows(SecurityException.class, () -> bundle.read(new PluginResources.Read("other", 1, request.exportId(), "r0", 0, 1)));
        assertThrows(SecurityException.class, () -> bundle.read(new PluginResources.Read("doc", 2, request.exportId(), "r0", 0, 1)));
        assertThrows(SecurityException.class, () -> bundle.read(new PluginResources.Read("doc", 1, "stale", "r0", 0, 1)));
        assertThrows(IllegalArgumentException.class, () -> bundle.read(new PluginResources.Read("doc", 1, request.exportId(), "r0", original.length + 1, 0)));
    }
    @Test void pathsAndNetworkReferencesRequireAnExplicitHostCopyAndAreNeverResolved() throws Exception {
        Path local = temporary.resolve("image.png"); java.nio.file.Files.write(local, image(20));
        for (String reference : List.of(local.toUri().toString(), "../image.png", "https://example.invalid/never-fetch", "file:///etc/passwd")) {
            assertThrows(SecurityException.class, () -> prepare(reference, Map.of()));
            byte[] host = image(21); var copy = PluginResourceBundles.copyAssets(Map.of(reference, host)); host[8] = 77;
            var bundle = prepare(reference, copy);
            var read = new PluginResources.Read("doc", 1, bundle.request().exportId(), "r0", 8, 1);
            assertArrayEquals(new byte[]{0}, Base64.getDecoder().decode(bundle.read(read).data()));
            assertEquals(reference, bundle.request().resources().getFirst().reference());
        }
    }
    @Test void cancellationUnsupportedMediaAndTotalBudgetsFailClosed() throws Exception {
        var capture = PluginResourceBundles.capture(document("image"), 0, "doc", 1, "literal", Map.of("image", image(20)));
        assertThrows(java.util.concurrent.CancellationException.class, () -> PluginResourceBundles.prepare(capture, () -> false));
        assertThrows(java.io.IOException.class, () -> prepare("image", Map.of("image", "<svg/>".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        assertThrows(java.io.IOException.class, () -> prepare("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(image(20)), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> PluginResourceBundles.copyAssets(Map.of("image", new byte[PluginResources.MAX_TOTAL_BYTES + 1])));
        var runs = List.of(new DecorationModel(0, 1, new ImageDecoration("one", 1, 1), null), new DecorationModel(1, 1, new ImageDecoration("two", 1, 1), null));
        var multiple = PluginResourceBundles.capture(new Document("xx", runs, 0), 0, "doc", 1, "literal",
                Map.of("one", image(PluginResources.MAX_TOTAL_BYTES), "two", image(8)));
        assertThrows(java.io.IOException.class, () -> PluginResourceBundles.prepare(multiple, () -> true));
    }
}
