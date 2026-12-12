/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentCommandTest {
    @Test void selectionWorksReadOnlyAndLargeRangesDoNotBecomeTextReads() {
        var snapshot = new DocumentSnapshot("doc", 7, "a".repeat(100000) + "😀", true);
        var command = new DocumentCommand("doc", 7, DocumentCommand.Kind.SELECT_RANGE, 0, snapshot.text().length());
        command.validateAgainst(snapshot);
        assertEquals("document.selection", command.requiredPermission());
        for (var kind : List.of(DocumentCommand.Kind.SELECT_ALL, DocumentCommand.Kind.CLEAR_SELECTION)) {
            new DocumentCommand("doc", 7, kind, 0, 0).validateAgainst(snapshot);
        }
    }

    @Test void historyHasAnIndependentGrantAndRequiresWriteAccess() {
        for (var kind : List.of(DocumentCommand.Kind.UNDO, DocumentCommand.Kind.REDO)) {
            var command = new DocumentCommand("doc", 7, kind, 0, 0);
            assertEquals("document.history", command.requiredPermission());
            command.validateAgainst(new DocumentSnapshot("doc", 7, "hello", false));
            assertThrows(IllegalStateException.class, () -> command.validateAgainst(new DocumentSnapshot("doc", 7, "hello", true)));
        }
    }

    @Test void rejectsStaleForeignOutOfRangeAndSplitUnicodePositions() {
        var command = new DocumentCommand("doc", 7, DocumentCommand.Kind.SELECT_RANGE, 1, 3);
        command.validateAgainst(new DocumentSnapshot("doc", 7, "a😀", false));
        assertThrows(Exception.class, () -> command.validateAgainst(new DocumentSnapshot("doc", 8, "a😀", false)));
        assertThrows(Exception.class, () -> command.validateAgainst(new DocumentSnapshot("foreign", 7, "a😀", false)));
        assertThrows(Exception.class, () -> command.validateAgainst(new DocumentSnapshot("doc", 7, "a", false)));
        assertThrows(Exception.class, () -> new DocumentCommand("doc", 7, DocumentCommand.Kind.SELECT_RANGE, 2, 3)
                .validateAgainst(new DocumentSnapshot("doc", 7, "a😀", false)));
    }

    @Test void rejectsAmbiguousArgumentsAndInvalidAcknowledgements() {
        assertThrows(Exception.class, () -> new DocumentCommand("", 0, DocumentCommand.Kind.UNDO, 0, 0));
        assertThrows(Exception.class, () -> new DocumentCommand("doc", -1, DocumentCommand.Kind.UNDO, 0, 0));
        assertThrows(Exception.class, () -> new DocumentCommand("doc", 0, DocumentCommand.Kind.UNDO, 1, 1));
        assertThrows(Exception.class, () -> new DocumentCommand("doc", 0, DocumentCommand.Kind.REVEAL_POSITION, 0, 1));
        assertThrows(Exception.class, () -> new DocumentCommand("doc", 0, DocumentCommand.Kind.SELECT_RANGE, 4, 3));
        assertThrows(Exception.class, () -> new DocumentCommand.Result("doc", -1, true));
    }

    @Test void olderHostsRejectAddedServiceByDefault() {
        PluginContext old = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.completedFuture(new DocumentSnapshot(id, 0, "", false));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.completedFuture(0L); }
        };
        assertThrows(Exception.class, () -> old.executeDocumentCommand(new DocumentCommand("doc", 0,
                DocumentCommand.Kind.SELECT_ALL, 0, 0)).toCompletableFuture().join());
    }
}
