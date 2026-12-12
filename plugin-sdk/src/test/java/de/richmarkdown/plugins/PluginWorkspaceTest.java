/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginWorkspaceTest {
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
