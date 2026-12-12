/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Revision 7 immutable export assets. Tokens authorize one export, never filesystem paths. */
public final class PluginResources {
    public static final String PERMISSION = "content.resources";
    public static final int MAX_TOTAL_BYTES = 16 * 1024 * 1024;
    public static final int MAX_CHUNK_BYTES = 256 * 1024;
    private PluginResources() { }

    /** Source image URLs are resource:ID references; original non-inline references remain literal metadata. */
    public record Export(PluginFieldModelExport.Request source, String exportId, List<Resource> resources) {
        public Export {
            Objects.requireNonNull(source); token(exportId); resources = List.copyOf(resources);
            if (resources.size() > PluginModelExport.MAX_RUNS) throw new IllegalArgumentException("Too many resources");
            int previous = -1; long total = 0;
            var ids = new HashSet<String>();
            int bytes = PluginModelExport.byteSize(source.source().model());
            for (var field : source.fields()) for (String value : new String[]{field.type(),field.name(),field.pattern(),field.locale(),field.value()}) {
                if (value != null) bytes += value.getBytes(StandardCharsets.UTF_8).length;
            }
            for (var resource : resources) {
                int index = resource.runIndex();
                if (index <= previous || index >= source.source().model().runs().size() || !ids.add(resource.id())) {
                    throw new IllegalArgumentException("Invalid resource reference");
                }
                var image = source.source().model().runs().get(index).image();
                if (image == null || !image.url().equals("resource:" + resource.id())) throw new IllegalArgumentException("Resource does not match image run");
                previous = index; total += resource.length();
                bytes += resource.id().length() + resource.mediaType().length();
                if (resource.reference() != null) bytes += resource.reference().getBytes(StandardCharsets.UTF_8).length;
                if (total > MAX_TOTAL_BYTES || bytes > PluginModelExport.MAX_BYTES) throw new IllegalArgumentException("Resource export budget exceeded");
            }
            if (source.source().model().runs().stream().filter(run -> run.image() != null).count() != resources.size()) {
                throw new IllegalArgumentException("Missing image resource");
            }
        }
    }

    /** One captured image, immutable for this export. Reference is null for inline data. */
    public record Resource(String id, int runIndex, String mediaType, int length, String reference) {
        public Resource {
            token(id); media(mediaType);
            if (runIndex < 0 || length < 1 || length > MAX_TOTAL_BYTES) throw new IllegalArgumentException("Invalid resource metadata");
            if (reference != null) {
                if (reference.length() > 4096) throw new IllegalArgumentException("Reference exceeds budget");
                TextEdit.requireUnicode(reference);
            }
        }
    }

    /** Offsets and lengths are bytes, independent of document UTF-16 positions. */
    public record Read(String documentId, long revision, String exportId, String resourceId, int offset, int length) {
        public Read {
            new DocumentPosition(documentId, revision, 0); token(exportId); token(resourceId);
            if (offset < 0 || offset > MAX_TOTAL_BYTES || length < 0 || length > MAX_CHUNK_BYTES) throw new IllegalArgumentException("Invalid resource range");
        }
    }

    /** Exactly the requested bounded slice, shortened only at EOF. */
    public record Chunk(Read request, int totalLength, String mediaType, String data) {
        public Chunk {
            Objects.requireNonNull(request); Objects.requireNonNull(data); media(mediaType);
            if (totalLength < 1 || totalLength > MAX_TOTAL_BYTES || request.offset() > totalLength
                    || data.length() > ((MAX_CHUNK_BYTES + 2) / 3) * 4) throw new IllegalArgumentException("Invalid resource chunk");
            byte[] decoded = Base64.getDecoder().decode(data);
            if (decoded.length != Math.min(request.length(), totalLength - request.offset())
                    || !Base64.getEncoder().encodeToString(decoded).equals(data)) throw new IllegalArgumentException("Invalid resource encoding");
        }
    }

    private static void token(String value) {
        if (value == null || !value.matches("[A-Za-z0-9-]{1,64}")) throw new IllegalArgumentException("Invalid resource token");
    }
    private static void media(String value) {
        if (!List.of("image/png", "image/jpeg", "image/gif", "image/bmp").contains(Objects.requireNonNull(value))) throw new IllegalArgumentException("Unsupported resource media type");
    }
}
