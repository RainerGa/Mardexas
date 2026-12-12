/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Exported document text. Positions count Java UTF-16 code units. */
public record DocumentSnapshot(String documentId, long revision, String text, boolean readOnly) {
    /** Creates a snapshot with a nonnegative revision and a stable document identifier. */
    public DocumentSnapshot {
        Objects.requireNonNull(documentId);
        Objects.requireNonNull(text);
        if (documentId.isBlank() || revision < 0) throw new IllegalArgumentException("Invalid document identity");
    }
}
