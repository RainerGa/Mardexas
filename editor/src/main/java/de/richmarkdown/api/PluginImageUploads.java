/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.DocumentImageStreamEdit;
import java.io.ByteArrayOutputStream;
import java.util.*;

/** One bounded, sequential image upload per document registration. */
final class PluginImageUploads {
    private DocumentImageStreamEdit scope;
    private ByteArrayOutputStream bytes;
    synchronized byte[] accept(DocumentImageStreamEdit request) {
        try {
            if (scope == null) {
                if (request.offset() != 0) throw new IllegalArgumentException("Image stream must begin at zero");
                scope = request; bytes = new ByteArrayOutputStream(Math.min(request.length(), 65536));
            }
            if (!scope.documentId().equals(request.documentId()) || scope.revision() != request.revision()
                    || !scope.uploadId().equals(request.uploadId()) || scope.start() != request.start() || scope.end() != request.end()
                    || !scope.mediaType().equals(request.mediaType()) || scope.length() != request.length()
                    || !scope.sha256().equals(request.sha256()) || request.offset() != bytes.size()) throw new IllegalArgumentException("Image stream scope or sequence changed");
            bytes.writeBytes(Base64.getDecoder().decode(request.data()));
            if (!request.commit()) return null;
            byte[] result = bytes.toByteArray();
            String hash;
            try { hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(result)); }
            catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
            if (result.length != scope.length() || !hash.equals(scope.sha256())) throw new IllegalArgumentException("Image stream checksum mismatch");
            clear(); return result;
        } catch (RuntimeException rejected) { clear(); throw rejected; }
    }
    synchronized void clear() { scope = null; bytes = null; }
    static long validate(byte[] bytes, String type) {
        boolean png = bytes.length >= 8 && bytes[0] == (byte)137 && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71;
        boolean jpeg = bytes.length >= 3 && bytes[0] == (byte)255 && bytes[1] == (byte)216 && bytes[2] == (byte)255;
        if (!(type.equals("image/png") ? png : jpeg)) throw new IllegalArgumentException("Image signature mismatch");
        long pixels;
        try (var input = javax.imageio.ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(bytes))) {
            var readers = javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Unsupported image data");
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                pixels = (long) width * height;
                if (width <= 0 || height <= 0 || width > 16384 || height > 16384 || (long) width * height > 16_777_216L)
                    throw new IllegalArgumentException("Image dimensions exceed decoding budget");
            } finally { reader.dispose(); }
        } catch (java.io.IOException invalid) { throw new IllegalArgumentException("Invalid image header", invalid); }
        var image = new javafx.scene.image.Image(new java.io.ByteArrayInputStream(bytes), 1, 1, true, false);
        if (image.isError()) throw new IllegalArgumentException("Invalid image data", image.getException());
        return pixels;
    }
}
