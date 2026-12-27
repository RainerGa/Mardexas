/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginContext;
import de.richmarkdown.plugins.PluginContributions;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Installation, stored-file tampering and process admission use the same complete verifier. */
class PluginPackageAdmissionTest {
    @TempDir Path temporary;

    @Test void malformedUpdatesPreserveInstalledBytesSettingsAndLeaveNoTemporaryFiles() throws Exception {
        var fixture = new TestPackages();
        Path directory = temporary.resolve("store");
        var store = new PluginStore(directory);
        Path source = fixture.write(temporary);
        byte[] original = Files.readAllBytes(source);
        store.install(source, fixture.policy);
        Path preferences = directory.resolve(".settings/sentinel");
        Files.writeString(preferences, "retained preferences");
        for (byte[] attack : corpus(original)) {
            Files.write(source, attack);
            assertThrows(IOException.class, () -> store.install(source, fixture.policy));
            assertArrayEquals(original, Files.readAllBytes(directory.resolve("test.plugin.mpx")));
            assertEquals(fixture.manifest, store.load("test.plugin", fixture.policy).manifest());
            assertEquals("retained preferences", Files.readString(preferences));
            try (var files = Files.list(directory)) {
                assertEquals(List.of(".network", ".settings", "test.plugin.mpx"),
                        files.map(p -> p.getFileName().toString()).sorted().toList());
            }
        }
    }

    @Test void activationRejectsStoredEnvelopeTamperingBeforeLaunchAndReleasesAdmission() throws Exception {
        var fixture = new TestPackages();
        Path directory = temporary.resolve("store");
        var store = new PluginStore(directory);
        Path source = fixture.write(temporary);
        store.install(source, fixture.policy);
        byte[] original = Files.readAllBytes(source);
        var launches = new AtomicInteger();
        var revocations = new AtomicInteger();
        var calls = new AtomicInteger();
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            assertEquals(fixture.manifest, verified.manifest());
            launches.incrementAndGet(); return new Responses();
        }, event -> { }, Duration.ofSeconds(2))) {
            for (byte[] attack : corpus(original)) {
                Files.write(directory.resolve("test.plugin.mpx"), attack);
                var failure = assertThrows(ExecutionException.class, () -> registry.start("test.plugin", Set.of("doc"),
                        inaccessible(calls), revocations::incrementAndGet).toCompletableFuture().get(4, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, failure.getCause());
                assertEquals(0, launches.get()); assertEquals(0, calls.get()); assertEquals(0, revocations.get());
            }
            // Failed admission must not leak any of the global process slots.
            Files.write(directory.resolve("test.plugin.mpx"), original);
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(calls), revocations::incrementAndGet)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(1, launches.get());
            handle.closeAsync().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(1, revocations.get());
        }
    }

    @Test void rejectedRegistryUpdatesKeepTheActiveDocumentUsableWithoutSuccessAudit() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        Path source = fixture.write(temporary);
        byte[] original = Files.readAllBytes(source);
        store.install(source, fixture.policy);
        var launches = new AtomicInteger();
        var revocations = new AtomicInteger();
        var calls = new AtomicInteger();
        var audit = new java.util.concurrent.CopyOnWriteArrayList<PluginAudit.Event>();
        var responses = new Responses();
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            launches.incrementAndGet(); return responses;
        }, audit::add, Duration.ofSeconds(2))) {
            var registration = registry.registerDocument("test.plugin", "doc", inaccessible(calls),
                    revocations::incrementAndGet, Set.of()).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var handle = registration.handle();
            for (byte[] attack : corpus(original)) {
                Files.write(source, attack);
                var failure = assertThrows(ExecutionException.class,
                        () -> registry.install(source).toCompletableFuture().get(4, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, failure.getCause());
                assertFalse(handle.isStopped());
                assertEquals(0, revocations.get());
                handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(4, TimeUnit.SECONDS);
            }
            assertEquals(1, launches.get()); assertEquals(0, calls.get());
            assertTrue(audit.stream().noneMatch(e -> e.kind() == PluginAudit.Kind.INSTALLED));
            assertEquals(fixture.manifest, store.load("test.plugin", fixture.policy).manifest());
            try (var input = new ByteArrayInputStream(responses.output.toByteArray())) {
                assertEquals("activate", JsonFrames.read(input).getAsJsonObject().get("method").getAsString());
                for (int i = 0; i < corpus(original).size(); i++) {
                    assertEquals("execute", JsonFrames.read(input).getAsJsonObject().get("method").getAsString());
                }
                assertNull(JsonFrames.read(input));
            }
            registration.close();
            handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(1, revocations.get()); assertEquals(1, responses.closed.get());
        }
    }

    @Test void storedFilenameCannotReplaceSignedIdentity() throws Exception {
        var fixture = new TestPackages();
        Path directory = temporary.resolve("store");
        var store = new PluginStore(directory);
        Path source = fixture.write(temporary);
        Files.copy(source, directory.resolve("other.plugin.mpx"));
        assertEquals(List.of("other.plugin"), store.installedIds());
        assertThrows(SecurityException.class, () -> store.load("other.plugin", fixture.policy));
    }

    @Test void sourceStoreAndInstalledSymlinksAreRejectedWithoutChangingTheirTargets() throws Exception {
        var fixture = new TestPackages();
        Path source = fixture.write(temporary);
        byte[] original = Files.readAllBytes(source);
        Path directory = temporary.resolve("store");
        var store = new PluginStore(directory);
        Path link = Files.createSymbolicLink(temporary.resolve("source-link.mpx"), source);
        assertThrows(IOException.class, () -> store.install(link, fixture.policy));
        Path storeLink = Files.createSymbolicLink(temporary.resolve("store-link"), directory);
        assertThrows(IOException.class, () -> new PluginStore(storeLink));
        Files.createSymbolicLink(directory.resolve("test.plugin.mpx"), source);
        assertTrue(store.installedIds().isEmpty());
        assertThrows(IOException.class, () -> store.load("test.plugin", fixture.policy));
        assertArrayEquals(original, Files.readAllBytes(source));
        // Atomic replacement replaces the directory entry, never writes through the symlink.
        store.install(source, fixture.policy);
        assertFalse(Files.isSymbolicLink(directory.resolve("test.plugin.mpx")));
        assertArrayEquals(original, Files.readAllBytes(source));
    }

    private static List<byte[]> corpus(byte[] original) {
        var attacks = new ArrayList<byte[]>();
        attacks.add(Arrays.copyOf(original, original.length - 22)); // complete local entries, no EOCD
        attacks.add(Arrays.copyOf(original, original.length + 1)); // unsigned trailing data
        byte[] directory = original.clone();
        int offset = u32(directory, directory.length - 6);
        directory[offset + 46] ^= 1; // local name still valid, central name differs
        attacks.add(directory);
        byte[] multiDisk = original.clone(); multiDisk[multiDisk.length - 18] = 1;
        attacks.add(multiDisk);
        return attacks;
    }

    private static int u32(byte[] bytes, int p) {
        return (bytes[p] & 255) | (bytes[p + 1] & 255) << 8 | (bytes[p + 2] & 255) << 16 | (bytes[p + 3] & 255) << 24;
    }

    private static PluginContext inaccessible(AtomicInteger calls) {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("Unexpected document read"));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("Unexpected edit"));
            }
        };
    }

    /** Host-side protocol fixture; no plugin classes are loaded and no OS process is started. */
    private static final class Responses implements SandboxProcess {
        private final ByteArrayInputStream input;
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final AtomicInteger closed = new AtomicInteger();
        Responses() throws IOException {
            var bytes = new ByteArrayOutputStream();
            JsonFrames.write(bytes, PluginWire.response(1, new PluginContributions(List.of(
                    new PluginContributions.Command("probe", "Probe", Set.of(PluginContributions.Location.MENU))))));
            for (int i = 2; i <= 5; i++) JsonFrames.write(bytes, PluginWire.response(i, true));
            input = new ByteArrayInputStream(bytes.toByteArray());
        }
        @Override public InputStream input() { return input; }
        @Override public OutputStream output() { return output; }
        @Override public void close() { closed.incrementAndGet(); }
    }
}
