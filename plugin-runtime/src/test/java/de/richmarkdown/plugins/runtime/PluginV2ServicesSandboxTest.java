/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PluginV2ServicesSandboxTest {
    @TempDir Path temporary;
    @Test void signedPeersHaveAttributionCycleProtectionRevocationAndV2Renderers() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var grants = Set.of("commands", "views", "document.read", "ipc.services", "net.http", "preview.render.v2");
        var policy = new PluginPolicy(Map.of("test", keys.getPublic()), Set.of("test.plugin", "peer.plugin"), Set.of(), grants);
        var store = new PluginStore(temporary.resolve("store"));
        for (String id : policy.allowedIds()) {
            var manifest = new PluginManifest(id, "2", 2, "test", FixtureServicesPluginV2.class.getName(), grants);
            var bytes = new java.io.ByteArrayOutputStream(); var resource = FixtureServicesPluginV2.class.getName().replace('.', '/') + ".class";
            try (var jar = new JarOutputStream(bytes); var input = FixtureServicesPluginV2.class.getResourceAsStream("/" + resource)) {
                jar.putNextEntry(new JarEntry(resource)); Objects.requireNonNull(input).transferTo(jar); jar.closeEntry();
            }
            Path archive = temporary.resolve(id + ".mpx"); Files.write(archive, PluginPackager.sign(PluginWire.JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8), bytes.toByteArray(), keys.getPrivate())); store.install(archive, policy);
        }
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("work"));
        var server = new java.net.ServerSocket(0, 16, java.net.InetAddress.getLoopbackAddress());
        server.setSoTimeout(20000);
        String origin = "http://localhost:" + server.getLocalPort();
        var served = new java.util.concurrent.atomic.AtomicInteger();
        var serverTask = CompletableFuture.runAsync(() -> {
            try {
                for (int i = 0; i < 10; i++) try (var socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) { }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".getBytes(StandardCharsets.US_ASCII));
                    served.incrementAndGet();
                }
            } catch (java.io.IOException failure) { throw new CompletionException(failure); }
        });
        var replies = new java.util.concurrent.CopyOnWriteArrayList<String>();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.completedFuture(new DocumentSnapshot(id, 1, origin + "/allowed/item", false)); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Void> publishView(PluginView view) { replies.add(view.panels().getFirst().text()); return CompletableFuture.completedFuture(null); }
        };
        try (var registry = new PluginRegistry(store, policy, launcher, event -> { }, Duration.ofSeconds(10))) {
            var first = registry.registerDocument("test.plugin", "doc", host, () -> { }, grants).toCompletableFuture().get(15, TimeUnit.SECONDS);
            var second = registry.registerDocument("peer.plugin", "peer", host, () -> { }, grants).toCompletableFuture().get(15, TimeUnit.SECONDS);
            try {
                first.handle().execute(new PluginCommand("register", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                second.handle().execute(new PluginCommand("register", "peer")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                first.handle().execute(new PluginCommand("peer", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("test.plugin:Value", replies.getLast());
                first.handle().execute(new PluginCommand("cycle", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("cycle denied", replies.getLast());
                first.handle().execute(new PluginCommand("http", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("denied", replies.getLast());
                registry.updateServicePolicy(policy.withExternalServices(Map.of("test.plugin", Set.of(new PluginServicePolicy.Endpoint(origin, "/allowed")))));
                for (int i = 0; i < 10; i++) {
                    first.handle().execute(new PluginCommand("httpAllowed", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                    assertEquals("200:T0s=", replies.getLast());
                }
                first.handle().execute(new PluginCommand("httpAllowed", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("denied", replies.getLast(), "Eleventh request must hit the broker rate limit");
                serverTask.get(5, TimeUnit.SECONDS); assertEquals(10, served.get());
                registry.updateServicePolicy(policy.withExternalServices(Map.of()));
                first.handle().execute(new PluginCommand("httpAllowed", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertEquals("denied", replies.getLast());
                var rendered = first.handle().renderV2(new PluginRenderersV2.Request("doc", 1, "preview", PluginRenderers.Kind.PREVIEW, "Literal"))
                        .toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertTrue(rendered.handled()); assertTrue(rendered.blocks().getFirst().runs().getFirst().strikethrough());
                second.close(); second.handle().termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
                assertThrows(ExecutionException.class, () -> first.handle().execute(new PluginCommand("peer", "doc")).toCompletableFuture().get(10, TimeUnit.SECONDS));
            } finally { first.close(); second.close(); }
        } finally { server.close(); serverTask.cancel(true); }
    }
}
