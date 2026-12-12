/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** A host-invoked command scoped to an explicitly registered document. */
public record PluginCommand(String id, String documentId) {
    /** Validates the command identity and document scope. */
    public PluginCommand {
        Objects.requireNonNull(id);
        Objects.requireNonNull(documentId);
        if (!id.matches("[a-zA-Z][a-zA-Z0-9._-]{0,127}") || documentId.isBlank()) {
            throw new IllegalArgumentException("Invalid command");
        }
    }
}
