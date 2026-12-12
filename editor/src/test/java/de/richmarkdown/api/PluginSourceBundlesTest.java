/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.richmarkdown.plugins.PluginSourceExport;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginSourceBundlesTest {
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    @Test void largeStoredUnicodeManyRunsFieldsAndAssetsSurviveChunkBoundaries() throws Exception {
        String text = "Grüße 😀 日本語\n".repeat(10_000);
        var field = new Fields.VariableField("stored", "literal 😀");
        var runs = new ArrayList<DecorationModel>();
        runs.add(new DecorationModel(0, 1, new FieldDecoration(field), null));
        runs.add(new DecorationModel(1, 1, new ImageDecoration("asset", 1, 1), null));
        var style = TextDecoration.builder().presets().underline(true).build();
        for (int i = 2; i < 600; i++) runs.add(new DecorationModel(i, 0, style, null));
        runs.add(new DecorationModel(2, text.length() - 2, style, null));
        // Zero-length stored runs still must be on UTF-16 boundaries.
        runs.removeIf(run -> run.getLength() == 0 && Character.isLowSurrogate(text.charAt(run.getStart())));
        var document = new Document(text, runs, 0);
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.captureResources(document, 0));
        var capture = PluginSourceBundles.capture(document, 0, "doc", 7, "literal", Map.of("asset", PluginResourceBundlesTest.image(20)), new Object());
        field.setValue("changed"); style.setUnderline(false);
        var bundle = PluginSourceBundles.prepare(capture, () -> true); var request = bundle.request();
        var bytes = new java.io.ByteArrayOutputStream();
        for (int offset = 0; offset < request.length(); offset += 65537) {
            bytes.write(Base64.getDecoder().decode(bundle.readSource(new PluginSourceExport.Read("doc", 7, request.exportId(), offset, 65537)).data()));
        }
        assertTrue(bytes.size() > 65536);
        assertEquals(request.sha256(), java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())));
        var model = JSON.fromJson(bytes.toString(StandardCharsets.UTF_8), PluginSourceExport.Model.class);
        assertEquals(text, model.rawText()); assertTrue(model.runs().size() > 512);
        assertEquals("literal 😀", model.fields().getFirst().value()); assertTrue(model.runs().getLast().text().underline());
        assertEquals("resource:r1", model.runs().get(1).image().url());
        assertArrayEquals(PluginResourceBundlesTest.image(20), Base64.getDecoder().decode(bundle.read(
                new de.richmarkdown.plugins.PluginResources.Read("doc", 7, request.exportId(), "r1", 0, 20)).data()));
        assertThrows(SecurityException.class, () -> bundle.readSource(new PluginSourceExport.Read("other", 7, request.exportId(), 0, 1)));
        assertThrows(SecurityException.class, () -> bundle.readSource(new PluginSourceExport.Read("doc", 8, request.exportId(), 0, 1)));
        assertThrows(SecurityException.class, () -> bundle.readSource(new PluginSourceExport.Read("doc", 7, "stale", 0, 1)));
        assertThrows(IllegalArgumentException.class, () -> bundle.readSource(new PluginSourceExport.Read("doc", 7, request.exportId(), request.length() + 1, 0)));
    }
    @Test void encodedJsonExpansionIsRejectedBeforeGrowingPastTheByteBudget() {
        var capture = PluginSourceBundles.capture(new Document("\u0001".repeat(3_000_000)), 0, "doc", 1, "literal", Map.of(), new Object());
        assertThrows(IllegalArgumentException.class, () -> PluginSourceBundles.prepare(capture, () -> true));
    }
    @Test void cancellationIsCheckedDuringEncodingAndUnregisteredResourcesAreNeverLoaded() {
        var capture = PluginSourceBundles.capture(new Document("x".repeat(300_000)), 0, "doc", 1, "literal", Map.of(), new Object());
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertThrows(java.util.concurrent.CancellationException.class, () -> PluginSourceBundles.prepare(capture, () -> checks.incrementAndGet() < 4));
        assertTrue(checks.get() >= 4);
        var external = PluginSourceBundles.capture(PluginResourceBundlesTest.document("file:///never-read"), 0, "doc", 1, "literal", Map.of(), new Object());
        assertThrows(SecurityException.class, () -> PluginSourceBundles.prepare(external, () -> true));
    }
    @Test void unsupportedFieldImplementationsAreRejectedBeforeCallingTheirMethods() {
        var custom = new Fields.VariableField("unknown") {
            @Override public String getName() { throw new AssertionError("Unknown getter evaluated"); }
            @Override public String getValue() { throw new AssertionError("Unknown field evaluated"); }
        };
        var source = new Document("x", List.of(new DecorationModel(0, 1, new FieldDecoration(custom), null)), 0);
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.captureSource(source, 0));
    }
}
