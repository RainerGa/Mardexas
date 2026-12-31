/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceAutomationTest {
    @Test void transactionRequiresExplicitEditAndFormattingConsent() {
        var reference = new WorkspaceAutomation.Reference("doc", 1);
        var style = new DocumentParagraphFormatting.Style(1, null, null, null, null, null, null, null, null);
        var change = new WorkspaceAutomation.Change(reference, List.of(),
                List.of(new DocumentParagraphFormatting.Span(0, 3, style)));
        var request = new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.APPLY,
                null, 0, 0, List.of(reference), List.of(change), "");
        assertEquals(Set.of("workspace.automation", "workspace.automation.edit", "document.edit", "document.paragraphs"),
                request.requiredPermissions());
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.APPLY, null, 0, 0, List.of(), List.of(change, change), ""));
    }

    @Test void readingRequiresBoundedRevisionCoordinates() {
        var reference = new WorkspaceAutomation.Reference("doc", 4);
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.READ_RANGE, reference, 3, 65540, List.of(), List.of(), ""));
        assertDoesNotThrow(() -> new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.STRUCTURE, reference, 1000, 256, List.of(), List.of(), ""));
    }

    private static final WorkspaceAutomation.Reference DOC = new WorkspaceAutomation.Reference("doc", 5);

    private static WorkspaceAutomation.Request request(WorkspaceAutomation.Operation operation, int start,
            int end, String query) {
        return new WorkspaceAutomation.Request("origin", operation, DOC, start, end, List.of(), List.of(), "", query);
    }

    @Test void readNavigationAndCommandPermissionsFollowTheRequestedOperation() {
        var read = Set.of(WorkspaceAutomation.READ, "document.read");
        assertEquals(read, request(WorkspaceAutomation.Operation.READ_RANGE, 0, 10, "").requiredPermissions());
        assertEquals(read, request(WorkspaceAutomation.Operation.SEARCH, 3, 128, "x").requiredPermissions());
        assertEquals(Set.of(WorkspaceAutomation.READ, "document.structure"),
                request(WorkspaceAutomation.Operation.STRUCTURE, 0, 1, "").requiredPermissions());
        for (var operation : List.of(WorkspaceAutomation.Operation.FOCUS, WorkspaceAutomation.Operation.REVEAL)) {
            assertEquals(Set.of(WorkspaceAutomation.READ, "workspace.tabs"),
                    request(operation, 0, 0, "").requiredPermissions());
        }
        var commands = Set.of(WorkspaceAutomation.READ, "host.commands.automation");
        assertEquals(commands, request(WorkspaceAutomation.Operation.COMMANDS, 0, 0, "").requiredPermissions());
        assertEquals(commands, new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.COMMAND,
                DOC, 1, 2, List.of(DOC), List.of(), "", "format", "argument").requiredPermissions());
        for (var inspection : WorkspaceNative.Inspection.values()) {
            assertEquals(Set.of(WorkspaceAutomation.READ, "document.read", inspection.grant()),
                    request(WorkspaceAutomation.Operation.INSPECT, 2, 4, inspection.name()).requiredPermissions());
        }
        assertEquals(Set.of(WorkspaceAutomation.READ), new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.VERIFY, null, 0, 0, List.of(DOC), List.of(), "").requiredPermissions());
        assertEquals(Set.of(WorkspaceAutomation.READ, WorkspaceAutomation.EDIT, "document.edit"),
                new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.UNDO, null, 0, 0,
                        List.of(), List.of(), "transaction").requiredPermissions());
    }

    @Test void requestsRejectUnexpectedArgumentsAndExcessiveRanges() {
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.LIST, 0, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.FOCUS, 1, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.READ_RANGE, 3, 2, ""));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.REVEAL, 0, 1, ""));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.SEARCH, 0, 129, "x"));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.SEARCH, 0, 1, ""));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.COMMAND, 2, 1, "x"));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.INSPECT, 2, 1, "TABLE"));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.INSPECT, 0, 1, "OTHER"));
        assertThrows(IllegalArgumentException.class, () -> request(WorkspaceAutomation.Operation.STRUCTURE, 0, 0, ""));
        for (var operation : List.of(WorkspaceAutomation.Operation.APPLY, WorkspaceAutomation.Operation.PREVIEW,
                WorkspaceAutomation.Operation.VERIFY, WorkspaceAutomation.Operation.UNDO)) {
            assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Request("origin", operation,
                    null, 0, 0, List.of(), List.of(), ""));
        }
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.FOCUS, DOC, 0, 0, List.of(), List.of(), "", "", "x"));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Request("origin",
                WorkspaceAutomation.Operation.LIST, null, 0, 0, List.of(DOC), List.of(), ""));
    }

    @Test void previewValidatesOneEditKindPerTargetAndKeepsRevisionGuards() {
        var heading = new WorkspaceAutomation.HeadingChange(1, 0, 0, 5);
        var literal = new WorkspaceAutomation.LiteralChange("old", "new", 0, 5);
        var other = new WorkspaceAutomation.Reference("other", 2);
        var changes = List.of(new WorkspaceAutomation.Change(DOC, List.of(), List.of(), heading),
                new WorkspaceAutomation.Change(other, List.of(), List.of(), null, literal));
        var preview = new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.PREVIEW,
                null, 0, 0, List.of(DOC, other), changes, "");
        assertEquals(Set.of(WorkspaceAutomation.READ, WorkspaceAutomation.EDIT, "document.edit", "document.paragraphs"),
                preview.requiredPermissions());
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Change(DOC, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Change(DOC, List.of(), List.of(),
                heading, literal));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.HeadingChange(1, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.LiteralChange("", "", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Reference("doc", -1));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.OpenDocument(DOC, "doc",
                4, false, false, true, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Match(4, 3));
    }

    @Test void resultCopiesInspectionDataAndEnforcesResponseBudgets() {
        var doc = new WorkspaceAutomation.OpenDocument(DOC, "doc", 4, false, false, true, -1, -1);
        var match = new WorkspaceAutomation.Match(1, 3);
        var command = new WorkspaceAutomation.Command("open", "Open", true);
        var detail = new com.google.gson.JsonObject();
        detail.addProperty("rows", 3);
        var result = new WorkspaceAutomation.Result(List.of(doc), null, null, "", List.of(match), List.of(command), detail);
        detail.remove("rows");
        result.detail().getAsJsonObject().remove("rows");
        assertEquals(3, result.detail().getAsJsonObject().get("rows").getAsInt());
        assertNull(new WorkspaceAutomation.Result(List.of(doc), null, null, "").detail());
        assertEquals(List.of(match), new WorkspaceAutomation.Result(List.of(doc), null, null, "", List.of(match)).matches());
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Result(
                java.util.Collections.nCopies(257, doc), null, null, ""));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Result(List.of(), null, null, "",
                java.util.Collections.nCopies(129, match)));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceAutomation.Result(List.of(), null, null, "",
                List.of(), java.util.Collections.nCopies(257, command)));
    }
}
