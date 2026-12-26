/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginPolicy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginStoreTest {
    @TempDir Path temporary;
    @Test void installsAtomicallyAndRechecksTrustBeforeLoading() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        assertEquals(fixture.manifest, store.install(fixture.write(temporary), fixture.policy));
        assertEquals(java.util.List.of("test.plugin"), store.installedIds());
        assertEquals(fixture.manifest, store.load("test.plugin", fixture.policy).manifest());
        var denied = new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of());
        assertThrows(SecurityException.class, () -> store.load("test.plugin", denied));
        assertThrows(IllegalArgumentException.class, () -> store.remove("../test.plugin"));
        assertThrows(SecurityException.class, () -> store.install(fixture.write(temporary), denied));
        assertEquals(fixture.manifest, store.load("test.plugin", fixture.policy).manifest());
        try (var files = Files.list(temporary.resolve("store"))) { assertEquals(java.util.List.of(".network", ".settings", "test.plugin.mpx"),
                files.map(path -> path.getFileName().toString()).sorted().toList()); }
        store.remove("test.plugin");
        assertTrue(store.installedIds().isEmpty());
    }
}
