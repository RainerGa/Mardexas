/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginWorkspaceTest {
    @Test void workspaceOperationsRequireOnlyTheirOwnGrantsAndArguments() {
        assertEquals("workspace.documents", request("LIST", "", "", "", 0).requiredPermission());
        assertEquals("workspace.documents", request("READ_DOCUMENT", "tab", "", "", 42).requiredPermission());
        assertEquals("workspace.tabs", request("FOCUS", "tab", "", "", 0).requiredPermission());
        assertEquals("workspace.tabs", request("NEW_TAB", "", "", "draft", 0).requiredPermission());
        assertEquals("workspace.tabs", request("OPEN_FILE", "root", "note.md", "", 0).requiredPermission());
        assertEquals("workspace.files.read", request("READ_FILE", "root", "note.md", "", 42).requiredPermission());
        assertEquals("workspace.files.read", request("LIST_MARKDOWN", "root", "", "", 0).requiredPermission());
        assertEquals("workspace.files.write", request("WRITE_FILE", "root", "note.md", "AQ==", 0).requiredPermission());
        for (String file : List.of("Notes.MD", "dir/notes.markdown")) {
            assertEquals("workspace.tabs", request("OPEN_PROJECT_MARKDOWN", "root", file, "", 1).requiredPermission());
        }
        assertThrows(IllegalArgumentException.class, () -> request("FOCUS", "tab", "", "", 1));
        assertThrows(IllegalArgumentException.class, () -> request("NEW_TAB", "tab", "", "", 0));
        assertThrows(IllegalArgumentException.class, () -> request("LIST_MARKDOWN", "root", "", "", 1));
        assertThrows(IllegalArgumentException.class, () -> request("OPEN_PROJECT_MARKDOWN", "root", "a.md", "", 0));
        assertThrows(IllegalArgumentException.class, () -> request("OPEN_PROJECT_MARKDOWN", "root", "a.md.txt", "", 1));
        assertThrows(IllegalArgumentException.class, () -> request("READ_FILE", "root", "a", "AQ==", 0));
        assertThrows(IllegalArgumentException.class, () -> request("READ_FILE", "root", "a", "", 16777217));
        assertThrows(IllegalArgumentException.class, () -> request("WRITE_FILE", "root", "a", "AQ", 0));
        assertThrows(IllegalArgumentException.class, () -> request("WRITE_FILE", "root", "a", "AQ==", 1));
        String oversized = Base64.getEncoder().encodeToString(new byte[65537]);
        assertThrows(IllegalArgumentException.class, () -> request("WRITE_FILE", "root", "a", oversized, 0));
    }

    private static PluginWorkspace.Request request(String operation, String target, String path, String content, int offset) {
        return new PluginWorkspace.Request("doc", PluginWorkspace.Operation.valueOf(operation), target, path, content, offset);
    }

    @Test void workspacePagesPreserveTabStateAndBoundTheNextOffset() {
        var tab = new PluginWorkspace.OpenDocument("tab", "Notes", true, false, "notes.md");
        var tabs = new ArrayList<>(List.of(tab));
        var page = new PluginWorkspace.Result(tabs, "tab", "Grüße", 5, false);
        tabs.clear();
        assertEquals(List.of(tab), page.documents());
        assertTrue(page.documents().getFirst().readOnly());
        assertEquals(5, page.nextOffset());
        assertThrows(UnsupportedOperationException.class, () -> page.documents().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginWorkspace.Result(Collections.nCopies(257, tab), "", "", 0, true));
        assertThrows(IllegalArgumentException.class, () -> new PluginWorkspace.Result(List.of(), "", "", -1, true));
        assertThrows(IllegalArgumentException.class, () -> new PluginWorkspace.Result(List.of(), "", "", 16777217, true));
    }

    @Test void pathsCommandsAndPayloadsAreBoundedBeforeTransport() {
        for (String path : List.of("../x", "/etc/passwd", "a/../x", "a//x", "C:/x", "a\\x", "a/.", "a/", "a/\u0001"))
            assertThrows(IllegalArgumentException.class, () -> PluginWorkspace.relativePath(path), path);
        assertEquals("a/b.md", PluginWorkspace.relativePath("a/b.md"));
        assertThrows(IllegalArgumentException.class, () -> new HostCommand("doc", "menu.open", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new HostCommand("doc", "tabs.new", Map.of("path", "/tmp")));
        assertEquals("host.commands.editing", new HostCommand("doc", "edit.uppercase", Map.of()).requiredPermission());
        assertThrows(IllegalArgumentException.class, () -> new PluginWorkspace.Request("doc", PluginWorkspace.Operation.WRITE_FILE, "root", "a", "!", 0));
        assertThrows(IllegalArgumentException.class, () -> new PluginWorkspace.Request("doc", PluginWorkspace.Operation.LIST, "", "", "secret", 0));
        assertThrows(IllegalArgumentException.class, () -> new PluginManifest("test.plugin", "1", 1, "test", "example.Plugin", Set.of("workspace.documents")));
    }
}
