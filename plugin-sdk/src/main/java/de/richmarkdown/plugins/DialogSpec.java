/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Bounded modal host dialog. Required inputs must be valid before confirmation is enabled. */
public record DialogSpec(String documentId, String id, String title, UiNode root, String confirmLabel, String cancelLabel, int timeoutMillis) {
    public DialogSpec {
        documentId = V2Checks.id(documentId); id = V2Checks.id(id); title = V2Checks.text(title, 128);
        java.util.Objects.requireNonNull(root); confirmLabel = V2Checks.text(confirmLabel, 128); cancelLabel = V2Checks.text(cancelLabel, 128);
        if (confirmLabel.isBlank() || cancelLabel.isBlank() || timeoutMillis < 1000 || timeoutMillis > 180000) throw new IllegalArgumentException("Invalid dialog");
    }
}
