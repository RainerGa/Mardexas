/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginSessionData;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionMemoryTest {
    @Test void rejectsStaleAndOversizedUpdatesAndRevokesOnClose() {
        var memory = new SessionMemory();
        var initial = memory.read("key");
        var saved = memory.write(new PluginSessionData("key", initial.revision(), "first"));
        assertThrows(java.util.ConcurrentModificationException.class, () -> memory.write(initial));
        String large = "界".repeat(2_000_000);
        memory.write(new PluginSessionData("other", 0, large));
        assertThrows(IllegalStateException.class, () -> memory.write(new PluginSessionData("key", saved.revision(), large)));
        assertEquals(saved, memory.read("key"));
        memory.close();
        assertThrows(SecurityException.class, () -> memory.read("key"));
        assertThrows(SecurityException.class, () -> memory.write(saved));
    }
}
