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
}
