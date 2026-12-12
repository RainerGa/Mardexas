/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginSettings;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyPairGenerator;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginSettingsStoreTest {
    @TempDir Path temporary;
    private static final PluginSettings.Schema SCHEMA = new PluginSettings.Schema(List.of(
            new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER, "2", 1L, 10L, List.of())));
    private static final String OWNER = "a".repeat(64);
    private static PluginSettings.Update update(long revision, String count) {
        return new PluginSettings.Update(revision, Map.of("count", count));
    }

    @Test void persistsAcrossInstancesAndRejectsStaleOrInvalidReplacements() throws Exception {
        var store = new PluginSettingsStore(temporary);
        assertEquals(new PluginSettings.Snapshot(0, Map.of("count", "2")), store.read(OWNER, SCHEMA));
        assertFalse(Files.exists(temporary.resolve(OWNER + ".json")));
        assertEquals(1, store.write(OWNER, SCHEMA, update(0, "3"), () -> true).revision());
        var reopened = new PluginSettingsStore(temporary);
        assertEquals("3", reopened.read(OWNER, SCHEMA).values().get("count"));
        assertThrows(ConcurrentModificationException.class, () -> reopened.write(OWNER, SCHEMA, update(0,"4"), () -> true));
        assertThrows(IllegalArgumentException.class, () -> store.write(OWNER, SCHEMA, update(1,"99"), () -> true));
        assertEquals("3", store.read(OWNER, SCHEMA).values().get("count"));
        var migration = new PluginSettings.Schema(List.of(new PluginSettings.Field("count", "Count", PluginSettings.Type.BOOLEAN,
                "false", null, null, List.of())));
        assertEquals("false", store.read(OWNER, migration).values().get("count"));
        assertEquals("3", store.read(OWNER, SCHEMA).values().get("count"), "Reading a new schema must not rewrite storage");
    }

    @Test void verifiedIdentityAndSigningKeyBothScopeStorage() throws Exception {
        var generator = KeyPairGenerator.getInstance("Ed25519");
        var key = generator.generateKeyPair().getPublic();
        String first = PluginSettingsStore.owner("one.plugin", key);
        String second = PluginSettingsStore.owner("two.plugin", key);
        String rotated = PluginSettingsStore.owner("one.plugin", generator.generateKeyPair().getPublic());
        assertEquals(first, PluginSettingsStore.owner("one.plugin", key));
        assertNotEquals(first, second); assertNotEquals(first, rotated);
        var store = new PluginSettingsStore(temporary);
        store.write(first, SCHEMA, update(0,"7"), () -> true);
        assertEquals(0, store.read(second, SCHEMA).revision());
        assertEquals(0, store.read(rotated, SCHEMA).revision());
        assertThrows(IOException.class, () -> store.read("../escape", SCHEMA));
    }

    @Test void revocationAndCrossProcessLockLeaveThePreviousRevisionIntact() throws Exception {
        var store = new PluginSettingsStore(temporary);
        store.write(OWNER, SCHEMA, update(0,"3"), () -> true);
        assertThrows(SecurityException.class, () -> store.write(OWNER, SCHEMA, update(1,"4"), () -> false));
        var checks = new AtomicInteger();
        assertThrows(SecurityException.class, () -> store.write(OWNER, SCHEMA, update(1,"4"), () -> checks.incrementAndGet() == 1));
        assertEquals(2, checks.get());
        try (var channel = FileChannel.open(temporary.resolve(OWNER + ".lock"), StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> store.write(OWNER, SCHEMA, update(1,"4"), () -> true));
        }
        assertEquals(1, store.read(OWNER, SCHEMA).revision());
        assertEquals(2, store.write(OWNER, SCHEMA, update(1,"4"), () -> true).revision());
        try (var files = Files.list(temporary)) { assertTrue(files.noneMatch(p -> p.toString().endsWith(".tmp"))); }
    }

    @Test void corruptOversizedAndExhaustedStorageFailClosed() throws Exception {
        var store = new PluginSettingsStore(temporary);
        Path file = temporary.resolve(OWNER + ".json");
        for (String invalid : List.of("", "{}", "{\"revision\":0,\"revision\":1,\"values\":{}}",
                "{\"revision\":\"1\",\"values\":{}}", "{\"revision\":1.0,\"values\":{}}",
                "{\"revision\":0,\"values\":{\"count\":3}}", "x".repeat(512 * 1024 + 1))) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> store.read(OWNER, SCHEMA));
        }
        Files.write(file, new byte[]{(byte)0xc3, 0x28});
        assertThrows(IOException.class, () -> store.read(OWNER, SCHEMA));
        Files.writeString(file, PluginWire.JSON.toJson(new PluginSettings.Snapshot(PluginSettings.MAX_REVISION, Map.of("count","3"))));
        assertThrows(IOException.class, () -> store.write(OWNER, SCHEMA, update(PluginSettings.MAX_REVISION,"4"), () -> true));
    }

    @Test void rejectsSymbolicLinksAtStorageBoundaries() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(System.getProperty("os.name", "").startsWith("Windows"));
        var store = new PluginSettingsStore(temporary.resolve("store"));
        Path target = temporary.resolve("target.json"); Files.writeString(target, "unchanged");
        Path link = temporary.resolve("store").resolve(OWNER + ".json"); Files.createSymbolicLink(link, target);
        assertThrows(IOException.class, () -> store.read(OWNER, SCHEMA));
        assertThrows(IOException.class, () -> store.write(OWNER, SCHEMA, update(0,"3"), () -> true));
        Files.delete(link);
        Files.delete(temporary.resolve("store").resolve(OWNER + ".lock"));
        Files.createSymbolicLink(temporary.resolve("store").resolve(OWNER + ".lock"), target);
        assertThrows(IOException.class, () -> store.write(OWNER, SCHEMA, update(0,"3"), () -> true));
        Path linkedDirectory = temporary.resolve("linked"); Files.createSymbolicLink(linkedDirectory, temporary.resolve("store"));
        assertThrows(IOException.class, () -> new PluginSettingsStore(linkedDirectory));
        assertEquals("unchanged", Files.readString(target));
    }
}
