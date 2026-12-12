/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentModelV2;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Stored document extension used by the Markdown reader and writer, without executable objects. */
public final class PluginDocumentCodec {
    private static final String PREFIX = "<!-- mardexas-model-v2 ";
    private static final com.google.gson.Gson JSON = new com.google.gson.GsonBuilder().serializeNulls().create();
    private PluginDocumentCodec() { }
    public static String append(Document document, String markdown) {
        boolean extended = !document.getAttributes().equals(DocumentAttributes.EMPTY) || !document.getHeadersFooters().isEmpty()
                || nonDefault(document.getPageFormat()) || document.getDecorations().stream().anyMatch(run ->
                    run.getDecoration() instanceof FieldDecoration || run.getParagraphDecoration() != null && run.getParagraphDecoration().hasTableDecoration()
                        && run.getParagraphDecoration().getTableDecoration().getColumnWidths().length > 0);
        if (!extended) return markdown;
        byte[] bytes = JSON.toJson(PluginModelSnapshots.captureV2(document, document.getCaretPosition())).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 4 * 1024 * 1024) throw new IllegalArgumentException("Stored model budget exceeded");
        return PREFIX + digest(markdown) + " " + Base64.getEncoder().encodeToString(bytes) + " -->\n" + markdown;
    }
    /** A body modified by another Markdown editor invalidates the extension; ordinary Markdown then wins. */
    public static Optional<Document> read(String markdown) {
        if (!markdown.startsWith(PREFIX)) return Optional.empty();
        int end = markdown.indexOf(" -->\n", PREFIX.length());
        if (end < 0 || end > 6 * 1024 * 1024) return Optional.empty();
        String[] parts = markdown.substring(PREFIX.length(), end).split(" ", -1);
        String body = markdown.substring(end + 5);
        if (parts.length != 2 || !digest(body).equals(parts[0])) return Optional.empty();
        try {
            byte[] data = Base64.getDecoder().decode(parts[1]);
            if (data.length > 4 * 1024 * 1024) return Optional.empty();
            var model = JSON.fromJson(new String(data, StandardCharsets.UTF_8), DocumentModelV2.Model.class);
            return Optional.of(PluginLiveDocuments.convert(model, null));
        } catch (RuntimeException invalid) { return Optional.empty(); }
    }
    private static boolean nonDefault(PageFormat page) {
        return page.getPageSize() != PageFormat.PageSize.A4 || page.getOrientation() != PageFormat.Orientation.PORTRAIT
                || !page.getMargins().equals(new javafx.geometry.Insets(72));
    }
    private static String digest(String text) {
        try { return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
