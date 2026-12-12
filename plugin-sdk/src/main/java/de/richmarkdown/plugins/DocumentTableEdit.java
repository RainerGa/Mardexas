/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** One revision-bound table insertion, plain-text replacement or removal, committed as one undo step. */
public record DocumentTableEdit(String documentId, long revision, int position, Operation operation, DocumentTable table) {
    /** Table operations use a caret inside the target paragraph; INSERT requires an ordinary paragraph. */
    public enum Operation { INSERT, REPLACE, REMOVE }
    /** Validates the payload before table allocation. REMOVE alone requires a null table. */
    public DocumentTableEdit {
        new DocumentPosition(documentId, revision, position);
        Objects.requireNonNull(operation);
        if ((operation == Operation.REMOVE) != (table == null)) throw new IllegalArgumentException("Invalid table payload");
    }
    /** All required grants, including additional rights for typed cell styles and links. */
    public java.util.Set<String> requiredPermissions() {
        var result = new java.util.HashSet<String>(); result.add("document.tables");
        if (table != null) for (var row : table.rows()) for (var cell : row) {
            if (!cell.formatting().isEmpty()) result.add("document.format");
            if (!cell.links().isEmpty()) result.add("document.links");
        }
        return java.util.Set.copyOf(result);
    }
    /** Checks write access, revision and the caret boundary. The host also checks atomic objects. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        new DocumentPosition(documentId, revision, position).validateAgainst(snapshot);
        if (snapshot.readOnly()) throw new IllegalStateException("Document is read-only");
    }
    /** Caret boundary used by hosts to protect atomic editor objects. */
    public DocumentEdit boundaryEdit() {
        return new DocumentEdit(documentId, revision, List.of(new TextEdit(position, position, "")));
    }
}
