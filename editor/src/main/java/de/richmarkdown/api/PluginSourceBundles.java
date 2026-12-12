/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.richmarkdown.plugins.PluginResources;
import de.richmarkdown.plugins.PluginSourceExport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Immutable captured source. Encoding and asset preparation run outside the FX thread. */
final class PluginSourceBundles {
    private static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private PluginSourceBundles() { }
    record Capture(String documentId, long revision, String formatId, PluginSourceExport.Model model,
            List<PluginResourceBundles.Reference> references, Map<String,byte[]> assets, Object generation) { }

    static Capture capture(Document document, int caret, String documentId, long revision, String format,
            Map<String,byte[]> assets, Object generation) {
        new de.richmarkdown.plugins.PluginFileFormats.Request(documentId, format, de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
        return new Capture(documentId, revision, format, PluginModelSnapshots.captureSource(document, caret),
                PluginResourceBundles.references(document), assets, generation);
    }

    static final class Bundle implements PluginExportBundle {
        private final PluginSourceExport.Export request;
        private final byte[] source;
        private final Map<String,byte[]> assets;
        private final Object generation;
        Bundle(PluginSourceExport.Export request, byte[] source, Map<String,byte[]> assets, Object generation) {
            this.request = request; this.source = source; this.assets = assets; this.generation = generation;
        }
        PluginSourceExport.Export request() { return request; }
        @Override public String documentId() { return request.documentId(); }
        @Override public long revision() { return request.revision(); }
        @Override public String exportId() { return request.exportId(); }
        @Override public Object generation() { return generation; }
        @Override public PluginResources.Chunk read(PluginResources.Read read) {
            return PluginResourceBundles.readAsset(documentId(), revision(), exportId(), request.resources(), assets, read);
        }
        PluginSourceExport.Chunk readSource(PluginSourceExport.Read read) {
            if (!documentId().equals(read.documentId()) || revision() != read.revision() || !exportId().equals(read.exportId())) {
                throw new SecurityException("Source export revoked or foreign");
            }
            if (read.offset() > source.length) throw new IllegalArgumentException("Source range outside model");
            int end = read.offset() + Math.min(read.length(), source.length - read.offset());
            return new PluginSourceExport.Chunk(read, source.length,
                    Base64.getEncoder().encodeToString(Arrays.copyOfRange(source, read.offset(), end)));
        }
    }

    static Bundle prepare(Capture capture, BooleanSupplier allowed) throws IOException {
        check(allowed);
        byte[] source = encode(capture.model(), allowed);
        var prepared = PluginResourceBundles.prepareAssets(capture.references(), capture.assets(), allowed);
        var request = new PluginSourceExport.Export(capture.documentId(), capture.revision(), capture.formatId(),
                UUID.randomUUID().toString(), source.length, digest(source), prepared.descriptions());
        check(allowed);
        return new Bundle(request, source, prepared.assets(), capture.generation());
    }

    private static byte[] encode(PluginSourceExport.Model model, BooleanSupplier allowed) throws IOException {
        var bytes = new BoundedBytes(allowed);
        try (var writer = new OutputStreamWriter(bytes, StandardCharsets.UTF_8)) { JSON.toJson(model, writer); }
        catch (com.google.gson.JsonIOException invalid) { throw new IOException("Source encoding failed", invalid); }
        check(allowed);
        return bytes.toByteArray();
    }
    private static String digest(byte[] source) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source)); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
    private static void check(BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) throw new java.util.concurrent.CancellationException("Source export revoked or cancelled");
    }
    private static final class BoundedBytes extends ByteArrayOutputStream {
        private final BooleanSupplier allowed;
        BoundedBytes(BooleanSupplier allowed) { super(8192); this.allowed = allowed; }
        @Override public synchronized void write(int value) {
            admit(1); super.write(value);
        }
        @Override public synchronized void write(byte[] value, int offset, int length) {
            java.util.Objects.checkFromIndexSize(offset, length, value.length);
            admit(length); super.write(value, offset, length);
        }
        private void admit(int length) {
            check(allowed);
            if (length > PluginSourceExport.MAX_BYTES - count) throw new IllegalArgumentException("Encoded source exceeds byte budget");
        }
    }
}
