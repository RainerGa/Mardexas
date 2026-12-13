/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Real installed-backend checks; these deliberately have no mock launcher or fallback. */
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PlatformSandboxTest {
    @TempDir Path temporary;

    @Test void installedBackendRunsBothSignedContracts() throws Exception {
        PluginInstallationProbe.main(new String[]{temporary.resolve("installation").toString()});
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsDeniesHostFilesLoopbackAndChildProcessesAndTerminatesThreadExhaustion() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store")); store.install(fixture.write(temporary), fixture.policy);
        Path canary = temporary.resolve("private-host-data"); Files.writeString(canary, "host only");
        try (var listener = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            var state = new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("doc", 1, canary.toString(), false));
            PluginContext context = new PluginContext() {
                @Override public java.util.concurrent.CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.completedFuture(state.get()); }
                @Override public java.util.concurrent.CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            };
            try (var registry = new PluginRegistry(store, fixture.policy, SandboxLaunchers.fromInstallation(temporary.resolve("runtime")), event -> { }, Duration.ofSeconds(20))) {
                var handle = registry.start("test.plugin", Set.of("doc"), context, () -> { }).toCompletableFuture().get(30, TimeUnit.SECONDS);
                Path profile;
                try (var entries = Files.list(temporary.resolve("runtime"))) {
                    Path runner = entries.filter(path -> path.getFileName().toString().startsWith("runner-"))
                            .findFirst().orElseThrow();
                    profile = Path.of(System.getenv("LOCALAPPDATA"), "Packages", "Mardexas-" + runner.getFileName());
                    assertTrue(Files.isDirectory(profile), "Expected a temporary AppContainer profile");
                }
                handle.execute(new PluginCommand("host-file-probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                state.set(new DocumentSnapshot("doc", 2, Integer.toString(listener.getLocalPort()), false));
                handle.execute(new PluginCommand("loopback-probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                listener.setSoTimeout(300);
                assertThrows(java.net.SocketTimeoutException.class, listener::accept);
                assertThrows(Exception.class, () -> handle.execute(new PluginCommand("threads", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS));
                handle.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("host only", Files.readString(canary));
                assertTrue(Files.notExists(profile), "AppContainer profile survived runner termination");
                try (var entries = Files.list(temporary.resolve("runtime"))) {
                    assertFalse(entries.anyMatch(path -> path.getFileName().toString().startsWith("runner-")));
                }
            }
        }
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsCleanupWaitsForTransientLocksButRejectsPersistentOnes() throws Exception {
        Path jar = Files.writeString(temporary.resolve("plugin.jar"), "locked");
        // FileInputStream opens without FILE_SHARE_DELETE on Windows.
        CompletableFuture<Void> deletion;
        try (var lock = new java.io.FileInputStream(jar.toFile())) {
            assertTrue(lock.getFD().valid());
            assertThrows(java.nio.file.FileSystemException.class,
                    () -> WindowsSandboxLauncher.deleteAfterExit(jar, System.nanoTime()));
            deletion = CompletableFuture.runAsync(() -> {
                try { WindowsSandboxLauncher.deleteAfterExit(jar, System.nanoTime() + TimeUnit.SECONDS.toNanos(3)); }
                catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            });
            assertThrows(java.util.concurrent.TimeoutException.class, () -> deletion.get(100, TimeUnit.MILLISECONDS));
        }
        deletion.get(5, TimeUnit.SECONDS);
        assertTrue(Files.notExists(jar));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void windowsPolicyCannotBeEstablishedByUserOwnedFiles() throws Exception {
        Path policy = temporary.resolve("policy.json"); Files.writeString(policy, "{}");
        assertThrows(java.io.IOException.class, () -> PluginPolicyFiles.readServices(policy));
    }
}
