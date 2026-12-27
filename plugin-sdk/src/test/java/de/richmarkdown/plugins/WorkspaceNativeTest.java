/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceNativeTest {
    private static final WorkspaceAutomation.Reference TARGET = new WorkspaceAutomation.Reference("doc", 2);

    private static WorkspaceNative.Edit edit(WorkspaceNative.Kind kind, String json) {
        return new WorkspaceNative.Edit(kind, JsonParser.parseString(json).getAsJsonObject(), 0, 20);
    }

    @Test void decodesTypedOperationsAndCollectsPermissions() {
        var format = edit(WorkspaceNative.Kind.FORMAT, """
                {"spans":[{"start":0,"end":2,"bold":true}]}
                """);
        assertInstanceOf(DocumentFormatting.class, format.decode(TARGET));
        assertEquals(Set.of("document.format"), format.requiredPermissions(TARGET));
        var table = edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"SORT","columns":[1],"numeric":true}
                """);
        assertEquals(WorkspaceNative.TableAction.SORT,
                assertInstanceOf(WorkspaceNative.TableTransform.class, table.decode(TARGET)).operation());
        assertEquals(Set.of("document.tables"), table.requiredPermissions(TARGET));
        var compound = edit(WorkspaceNative.Kind.COMPOUND, """
                {"operations":[{"kind":"FORMAT","payload":{"spans":[{"start":0,"end":2,"bold":true}]},"scopeStart":0,"scopeEnd":20},
                {"kind":"CHAPTER_MOVE","payload":{"position":0,"direction":1},"scopeStart":0,"scopeEnd":20}]}
                """);
        assertEquals(Set.of("document.format", "document.paragraphs"), compound.requiredPermissions(TARGET));
        var change = new WorkspaceAutomation.Change(TARGET, List.of(), List.of(), null, null, compound);
        var request = new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.APPLY,
                null, 0, 0, List.of(TARGET), List.of(change), "");
        assertTrue(request.requiredPermissions().containsAll(Set.of("workspace.automation.edit", "document.format", "document.paragraphs")));
    }

    @Test void rejectsImplicitRemovalIdentityAndInvalidScope() {
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.BLOCK, "{\"start\":1,\"end\":2}").decode(TARGET));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.FORMAT, "{\"documentId\":\"foreign\"}"));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.CHAPTER_MOVE, "{\"position\":0,\"direction\":0}").decode(TARGET));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"TRANSPOSE"}
                """).requireRange(19, 21));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"REMOVE_ROW"}
                """).decode(TARGET));
    }
}
