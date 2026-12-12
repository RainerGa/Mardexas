/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import de.richmarkdown.plugins.PluginFieldModelExport;
import de.richmarkdown.plugins.PluginModelExport;
import de.richmarkdown.plugins.PluginResources;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Host-owned asset capture. No plugin path is accepted; no filesystem or network access is performed. */
final class PluginResourceBundles {
    private PluginResourceBundles() { }
    record Reference(int runIndex, String url) { }
    record Capture(PluginFieldModelExport.Request source, List<Reference> references, Map<String,byte[]> assets, Object generation) { }

    static Capture capture(Document document, int caret, String documentId, long revision, String format, Map<String,byte[]> assets) {
        return capture(document, caret, documentId, revision, format, assets, new Object());
    }

    static Capture capture(Document document, int caret, String documentId, long revision, String format, Map<String,byte[]> assets, Object generation) {
        var source = PluginModelSnapshots.captureResources(document, caret);
        return new Capture(new PluginFieldModelExport.Request(new PluginModelExport.Request(documentId,revision,format,source.model()),source.fields()),
                references(document), assets, generation);
    }

    static List<Reference> references(Document document) {
        var refs = new ArrayList<Reference>(); long encoded = 0;
        for (int i = 0; i < document.getDecorations().size(); i++) {
            var decoration = document.getDecorations().get(i).getDecoration();
            if (decoration != null && decoration.getClass() == ImageDecoration.class) {
                if (refs.size() == 512) throw new IllegalArgumentException("Too many resource references");
                String url = ((ImageDecoration) decoration).getUrl();
                if (url == null || (!url.startsWith("data:") && url.length() > 4096)) throw new IllegalArgumentException("Resource reference exceeds budget");
                encoded += url.length();
                if (encoded > ((long) PluginResources.MAX_TOTAL_BYTES + 2) / 3 * 4 + 512 * 128L) throw new IllegalArgumentException("Resource source exceeds budget");
                refs.add(new Reference(i,url));
            }
        }
        return List.copyOf(refs);
    }

    static final class Bundle implements PluginExportBundle {
        private final PluginResources.Export request;
        private final Map<String,byte[]> assets;
        private final Object generation;
        Bundle(PluginResources.Export request, Map<String,byte[]> assets, Object generation) { this.request=request; this.assets=Map.copyOf(assets); this.generation=generation; }
        @Override public Object generation() { return generation; }
        @Override public String documentId() { return request.source().source().documentId(); }
        @Override public long revision() { return request.source().source().revision(); }
        @Override public String exportId() { return request.exportId(); }
        PluginResources.Export request() { return request; }
        @Override public PluginResources.Chunk read(PluginResources.Read read) {
            return readAsset(documentId(), revision(), exportId(), request.resources(), assets, read);
        }
    }

    static PluginResources.Chunk readAsset(String documentId, long revision, String exportId,
            List<PluginResources.Resource> descriptions, Map<String,byte[]> assets, PluginResources.Read read) {
        if (!documentId.equals(read.documentId()) || revision != read.revision() || !exportId.equals(read.exportId())) {
            throw new SecurityException("Resource export revoked or foreign");
        }
        var resource = descriptions.stream().filter(item -> item.id().equals(read.resourceId())).findFirst().orElseThrow();
        byte[] data = assets.get(resource.id());
        if (read.offset() > data.length) throw new IllegalArgumentException("Resource range outside asset");
        int end = read.offset() + Math.min(read.length(), data.length - read.offset());
        return new PluginResources.Chunk(read, data.length, resource.mediaType(), Base64.getEncoder().encodeToString(Arrays.copyOfRange(data, read.offset(), end)));
    }

    record Prepared(List<PluginResources.Resource> descriptions, Map<String,byte[]> assets) { }

    static Bundle prepare(Capture capture, BooleanSupplier allowed) throws IOException {
        var prepared = prepareAssets(capture.references(), capture.assets(), allowed);
        return new Bundle(new PluginResources.Export(capture.source(), UUID.randomUUID().toString(), prepared.descriptions()), prepared.assets(), capture.generation());
    }

    static Prepared prepareAssets(List<Reference> references, Map<String,byte[]> supplied, BooleanSupplier allowed) throws IOException {
        var descriptions=new ArrayList<PluginResources.Resource>();
        var assets=new HashMap<String,byte[]>(); int total=0;
        for (var reference:references) {
            check(allowed); String url=reference.url(); byte[] bytes;
            if (url.startsWith("data:")) {
                int comma=url.indexOf(',');
                if (comma<0 || comma>64 || !url.substring(0,comma).endsWith(";base64")) throw new IOException("Unsupported inline resource");
                String declared=url.substring(5,comma-7);
                if (!List.of("image/png","image/jpeg","image/gif","image/bmp").contains(declared)) throw new IOException("Unsupported inline media type");
                int remaining=PluginResources.MAX_TOTAL_BYTES-total;
                if (url.length()-comma-1 > ((long)remaining+2)/3*4) throw new IOException("Resource byte budget exceeded");
                try { bytes=Base64.getDecoder().decode(url.substring(comma+1)); }
                catch (IllegalArgumentException invalid) { throw new IOException("Invalid inline resource",invalid); }
                if (!declared.equals(media(bytes))) throw new IOException("Inline signature differs from media type");
            } else {
                bytes=supplied.get(url);
                if (bytes==null) throw new SecurityException("Resource was not supplied by the host");
                if (bytes.length>PluginResources.MAX_TOTAL_BYTES-total) throw new IOException("Resource byte budget exceeded");
            }
            total=Math.addExact(total,bytes.length);
            if (total>PluginResources.MAX_TOTAL_BYTES) throw new IOException("Resource byte budget exceeded");
            check(allowed); String id="r"+reference.runIndex();
            descriptions.add(new PluginResources.Resource(id,reference.runIndex(),media(bytes),bytes.length,url.startsWith("data:")?null:url));
            assets.put(id,bytes);
        }
        check(allowed);
        return new Prepared(List.copyOf(descriptions),Map.copyOf(assets));
    }

    /** Copy once at the trusted API boundary, with a total budget before any allocation. */
    static Map<String,byte[]> copyAssets(Map<String,byte[]> source) {
        java.util.Objects.requireNonNull(source);
        if (source.size()>PluginModelExport.MAX_RUNS) throw new IllegalArgumentException("Too many host resources");
        long total=0;
        for (var entry:source.entrySet()) {
            String key=java.util.Objects.requireNonNull(entry.getKey());
            new PluginResources.Resource("check",0,"image/png",1,key);
            if (key.isEmpty() || key.length()>4096 || key.startsWith("data:")) throw new IllegalArgumentException("Invalid host resource reference");
            total+=java.util.Objects.requireNonNull(entry.getValue()).length;
            if (entry.getValue().length==0 || total>PluginResources.MAX_TOTAL_BYTES) throw new IllegalArgumentException("Host resource budget exceeded");
        }
        var copy=new HashMap<String,byte[]>();
        source.forEach((key,value)->copy.put(key,value.clone()));
        return Map.copyOf(copy);
    }
    private static void check(BooleanSupplier allowed) {
        if (!allowed.getAsBoolean()) throw new java.util.concurrent.CancellationException("Resource export revoked or cancelled");
    }
    private static String media(byte[] bytes) throws IOException {
        if (bytes.length>=8 && Arrays.equals(Arrays.copyOf(bytes,8),new byte[]{(byte)137,80,78,71,13,10,26,10})) return "image/png";
        if (bytes.length>=3 && bytes[0]==(byte)255 && bytes[1]==(byte)216 && bytes[2]==(byte)255) return "image/jpeg";
        if (bytes.length>=6 && bytes[0]=='G' && bytes[1]=='I' && bytes[2]=='F' && bytes[3]=='8' && (bytes[4]=='7'||bytes[4]=='9') && bytes[5]=='a') return "image/gif";
        if (bytes.length>=2 && bytes[0]=='B' && bytes[1]=='M') return "image/bmp";
        throw new IOException("Unsupported resource signature");
    }
}
