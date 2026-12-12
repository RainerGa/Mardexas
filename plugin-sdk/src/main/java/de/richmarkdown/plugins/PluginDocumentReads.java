/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Version-specific full-document read budgets, applied before JSON serialization. */
public final class PluginDocumentReads {
    /** Optional trusted-host adapter for the independently bounded v2 read path. */
    @FunctionalInterface
    public interface Provider {
        /** Returns text for a registered document; the broker validates identity and size again. */
        java.util.concurrent.CompletionStage<DocumentSnapshot> readDocumentV2(String documentId);
    }

    /** V2 text ceiling in UTF-16 units; even worst-case JSON escaping fits a 4 MiB message. */
    public static final int V2_MAX_TEXT_LENGTH = 512 * 1024;

    private PluginDocumentReads() { }

    /** Validates a host snapshot without allocating an encoded copy of its text. */
    public static void validate(DocumentSnapshot snapshot, int apiVersion) {
        Objects.requireNonNull(snapshot);
        if (apiVersion == 1) {
            DocumentSlice.from(snapshot, 0, snapshot.text().length());
        } else if (apiVersion == 2) {
            if (snapshot.documentId().length() > 128 || snapshot.text().length() > V2_MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("Document read exceeds v2 budget");
            }
            TextEdit.requireUnicode(snapshot.documentId());
            TextEdit.requireUnicode(snapshot.text());
        } else {
            throw new IllegalArgumentException("Unsupported document read contract");
        }
    }
}
