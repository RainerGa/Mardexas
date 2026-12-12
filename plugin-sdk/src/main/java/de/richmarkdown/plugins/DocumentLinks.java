/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.net.URI;
import java.util.List;
import java.util.Objects;

/** Revision-bound link changes, with an independent document.links grant. Empty targets remove links. */
public record DocumentLinks(String documentId, long revision, List<Span> spans) {
    /** Copies ordered nonoverlapping spans before any host operation. */
    public DocumentLinks {
        Objects.requireNonNull(documentId); spans = List.copyOf(spans);
        if (documentId.isBlank() || revision < 0 || spans.isEmpty() || spans.size() > 1000) {
            throw new IllegalArgumentException("Invalid link transaction");
        }
        int end = -1;
        for (var span : spans) {
            if (span.start() < end) throw new IllegalArgumentException("Overlapping link spans");
            end = span.end();
        }
    }
    /** A text or image range and an absolute HTTP(S)/mailto target, or empty string for removal. */
    public record Span(int start, int end, String target) {
        /** Bounds positions and validates the URI without accessing files or networks. */
        public Span {
            if (start < 0 || end <= start) throw new IllegalArgumentException("Invalid link range");
            requireTarget(target);
        }
    }
    /** Rejects executable, local, relative, ambiguous and control-bearing link targets. */
    public static void requireTarget(String target) {
        Objects.requireNonNull(target);
        TextEdit.requireUnicode(target);
        if (target.isEmpty()) return;
        if (target.length() > 2048 || !target.equals(target.strip())
                || target.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT)
                || target.matches("(?is).*%(?:0[0-9a-f]|1[0-9a-f]|7f).*")) {
            throw new IllegalArgumentException("Invalid link target");
        }
        URI uri = URI.create(target);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("http") || scheme.equals("https")) {
            if (uri.isOpaque() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() > 65535) throw new IllegalArgumentException("Invalid web target");
        } else if (!scheme.equals("mailto") || !uri.isOpaque() || uri.getRawSchemeSpecificPart().isBlank()) {
            throw new IllegalArgumentException("Unsupported link target");
        }
    }
    /** Validated ranges for shared Unicode, revision and atomic-object checks. */
    public DocumentEdit boundaryEdit() {
        return new DocumentEdit(documentId, revision, spans.stream().map(s -> new TextEdit(s.start(), s.end(), "")).toList());
    }
    /** Rejects stale, foreign and read-only documents. */
    public void validateAgainst(DocumentSnapshot snapshot) { boundaryEdit().validateAgainst(snapshot); }
}
