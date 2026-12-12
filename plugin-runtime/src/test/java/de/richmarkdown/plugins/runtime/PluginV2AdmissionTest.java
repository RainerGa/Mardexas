/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginV2AdmissionTest {
    @TempDir Path temporary;

    @Test void signedOptionalGrantsSurviveStorageAndReachTheHandshakeOnlyAfterConsent() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "views", "settings"));
        byte[] metadata = """
                {"id":"test.plugin","version":"2","apiVersion":2,"publisher":"test",
                 "entryPoint":"example.Tools","permissions":["document.read"],
                 "optionalPermissions":["views","settings"]}
                """.getBytes(StandardCharsets.UTF_8);
        var store = new PluginStore(temporary.resolve("store"));
        var archive = temporary.resolve("v2.mpx");
        Files.write(archive, fixture.archive(metadata));
        store.install(archive, fixture.policy);
        assertEquals(Set.of("views", "settings"), store.loadPackage("test.plugin", fixture.policy).metadata().optionalPermissions());
        var sent = new ByteArrayOutputStream();
        var launches = new java.util.concurrent.atomic.AtomicInteger();
        var closes = new java.util.concurrent.atomic.AtomicInteger();
        var replies = new ByteArrayOutputStream();
        JsonFrames.write(replies, PluginWire.response(1, new PluginContributions(java.util.List.of())));
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            launches.incrementAndGet();
            assertEquals(Set.of("document.read", "views"), verified.manifest().permissions());
            return new SandboxProcess() {
                private final ByteArrayInputStream input = new ByteArrayInputStream(replies.toByteArray());
                @Override public java.io.InputStream input() { return input; }
                @Override public java.io.OutputStream output() { return sent; }
                private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
                @Override public void close() { if (closed.compareAndSet(false, true)) closes.incrementAndGet(); }
            };
        }, event -> { }, Duration.ofSeconds(2))) {
            var handle = registry.start("test.plugin", Set.of("doc"), denied(), () -> { }, Set.of("document.read", "views"))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            var frame = JsonFrames.read(new ByteArrayInputStream(sent.toByteArray())).getAsJsonObject();
            assertEquals("activate", frame.get("method").getAsString());
            assertEquals(handle.capabilities(), PluginWire.capabilities(frame.get("argument")));
            assertEquals(Set.of("document.read", "views"), handle.capabilities().permissions());
            assertFalse(handle.capabilities().supports("settings"));
            var contributions = handle.contributions();
            handle.restart().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, launches.get());
            assertEquals(1, closes.get());
            assertSame(contributions, handle.contributions());
            assertFalse(handle.isStopped());
            // Removing an optional grant revokes the existing effective session too.
            registry.updatePolicy(new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), Set.of("document.read")));
            assertTrue(handle.isStopped());
        }
    }

    @Test void malformedHandshakeIsRejectedByTheExactWireParser() {
        var valid = PluginWire.JSON.toJsonTree(new HostCapabilities(2, 1, Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES)).getAsJsonObject();
        var extra = valid.deepCopy(); extra.addProperty("untrusted", true);
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(extra));
        var type = valid.deepCopy(); type.addProperty("maxMessageBytes", "4194304");
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(type));
        var duplicate = valid.deepCopy(); duplicate.getAsJsonArray("permissions").add("views");
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(duplicate));
    }

    private static PluginContext denied() {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
    }
}
