/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginRendererBrokerTest {
    @TempDir Path temporary;
    private static final Set<String> GRANTS = Set.of("preview.render", "document.read");
    private static final PluginRenderers.Catalog CATALOG = new PluginRenderers.Catalog(List.of(
            new PluginRenderers.Provider("preview", "Preview", PluginRenderers.Kind.PREVIEW, 0)));
    private static PluginContext context() {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Implicit edit"); }
        };
    }
    private PluginRegistry registry(Set<String> grants, ScriptBody body, Duration deadline) throws Exception {
        var fixture = new TestPackages(grants);
        var store = new PluginStore(temporary.resolve("store")); store.install(fixture.write(temporary), fixture.policy);
        return new PluginRegistry(store, fixture.policy, verified -> new Transport(body), event -> { }, deadline);
    }
    private static void activate(InputStream input, OutputStream output) throws IOException {
        var request = JsonFrames.read(input).getAsJsonObject();
        JsonFrames.write(output, PluginWire.response(PluginWire.id(request), new PluginContributions(List.of())));
        var catalog = JsonFrames.read(input).getAsJsonObject();
        assertEquals("renderers", catalog.get("method").getAsString());
        JsonFrames.write(output, PluginWire.response(PluginWire.id(catalog), CATALOG));
    }
    private static PluginRenderers.Request request(String document) {
        return new PluginRenderers.Request(document, 0, "preview", PluginRenderers.Kind.PREVIEW, "Grüße 😀");
    }

    @Test void richConsentAndLateRevocationUseTheExactDocumentScope() throws Exception {
        var grants = Set.of("preview.render", "document.read", "content.rich");
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output);
            var first = JsonFrames.read(input).getAsJsonObject();
            assertEquals("render.document", first.get("method").getAsString()); entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), new PluginDocument.Result(true, new PluginDocument(List.of()))));
            var second = JsonFrames.read(input).getAsJsonObject();
            assertEquals("sibling", PluginWire.renderRequest(second.get("argument")).documentId());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), new PluginDocument.Result(true, new PluginDocument(List.of()))));
        }, Duration.ofSeconds(4))) {
            var first = registry.registerDocument("test.plugin", "first", context(), () -> { }, grants).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var sibling = registry.registerDocument("test.plugin", "sibling", context(), () -> { }, grants).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", context(), () -> { }, GRANTS).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var handle = first.handle();
            assertThrows(ExecutionException.class, () -> handle.renderDocument(request("denied")).toCompletableFuture().get(2, TimeUnit.SECONDS));
            var pending = handle.renderDocument(request("first"));
            assertTrue(entered.await(2, TimeUnit.SECONDS)); first.close(); release.countDown();
            assertThrows(ExecutionException.class, () -> pending.toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertFalse(handle.isStopped());
            assertTrue(handle.renderDocument(request("sibling")).toCompletableFuture().get(4, TimeUnit.SECONDS).handled());
            denied.close(); sibling.close(); handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }

    @Test void adaptingALegacyRendererPropagatesCancellationToItsBrokerOperation() throws Exception {
        var entered = new CountDownLatch(1);
        try (var registry = registry(GRANTS, (input, output) -> {
            activate(input, output); JsonFrames.read(input); entered.countDown();
            while (JsonFrames.read(input) != null) { }
        }, Duration.ofSeconds(4))) {
            var registration = registry.registerDocument("test.plugin", "doc", context(), () -> { }, GRANTS).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var pending = registration.handle().renderDocument(request("doc")).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS)); assertTrue(pending.cancel(false));
            registration.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertTrue(registration.handle().isStopped()); registration.close();
        }
    }

    @Test void documentConsentPauseAndLateRevocationRetainSiblingScope() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var registry = registry(GRANTS, (input, output) -> {
            activate(input, output);
            var first = JsonFrames.read(input).getAsJsonObject(); entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), new PluginRenderers.Result(false, List.of())));
            var second = JsonFrames.read(input).getAsJsonObject();
            assertEquals("second", PluginWire.renderRequest(second.get("argument")).documentId());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), new PluginRenderers.Result(true, List.of())));
        }, Duration.ofSeconds(4))) {
            var first = registry.registerDocument("test.plugin", "first", context(), () -> { }, GRANTS).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var second = registry.registerDocument("test.plugin", "second", context(), () -> { }, GRANTS).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", context(), () -> { }, Set.of("document.read")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var handle = first.handle();
            assertThrows(ExecutionException.class, () -> handle.render(request("denied")).toCompletableFuture().get(2, TimeUnit.SECONDS));
            first.pause();
            assertThrows(ExecutionException.class, () -> handle.render(request("first")).toCompletableFuture().get(2, TimeUnit.SECONDS));
            first.resume();
            var pending = handle.render(request("first"));
            assertTrue(entered.await(2, TimeUnit.SECONDS)); first.close(); release.countDown();
            assertThrows(ExecutionException.class, () -> pending.toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertFalse(handle.isStopped());
            assertTrue(handle.render(request("second")).toCompletableFuture().get(5, TimeUnit.SECONDS).handled());
            denied.close(); second.close(); handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test void malformedRenderResponseStopsTheProcess() throws Exception {
        try (var registry = registry(GRANTS, (input, output) -> {
            activate(input, output);
            var request = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.response(PluginWire.id(request),
                    com.google.gson.JsonParser.parseString("{\"handled\":true,\"blocks\":[],\"html\":\"unsafe\"}")));
        }, Duration.ofSeconds(3))) {
            var registration = registry.registerDocument("test.plugin", "doc", context(), () -> { }, GRANTS).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var handle = registration.handle();
            assertThrows(ExecutionException.class, () -> handle.render(request("doc")).toCompletableFuture().get(4, TimeUnit.SECONDS));
            handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS); assertTrue(handle.isStopped());
        }
    }

    @Test void deadlinesAndCancellationStopPendingRenderers() throws Exception {
        for (boolean cancel : List.of(false, true)) {
            var entered = new CountDownLatch(1);
            try (var registry = registry(GRANTS, (input, output) -> {
                activate(input, output); JsonFrames.read(input); entered.countDown();
                while (JsonFrames.read(input) != null) { }
            }, Duration.ofMillis(800))) {
                var registration = registry.registerDocument("test.plugin", "doc", context(), () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
                var pending = registration.handle().render(request("doc")).toCompletableFuture();
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                if (cancel) assertTrue(pending.cancel(false));
                else assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS));
                registration.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
                assertTrue(registration.handle().isStopped());
            }
        }
    }

    @Test void undeclaredCatalogCapabilitiesAreRejectedBeforeAdmissionCompletes() throws Exception {
        try (var registry = registry(Set.of("print.render", "document.read"), (input, output) -> activate(input, output), Duration.ofSeconds(3))) {
            assertThrows(ExecutionException.class, () -> registry.start("test.plugin", Set.of("doc"), context(), () -> { }, GRANTS)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS));
        }
    }

    @Test void rendererCannotUseOtherDocumentServicesAndSettingsConsentUsesItsExactScope() throws Exception {
        var grants = Set.of("preview.render", "document.read", "document.edit", "settings");
        var serviceFailures = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output);
            long serviceId = 0;
            for (int invocation = 0; invocation < 2; invocation++) {
                var render = JsonFrames.read(input).getAsJsonObject();
                var source = PluginWire.renderRequest(render.get("argument"));
                JsonFrames.write(output, PluginWire.request(++serviceId, "document.read", source.documentId()));
                serviceFailures.add(JsonFrames.read(input).getAsJsonObject().has("failed"));
                JsonFrames.write(output, PluginWire.request(++serviceId, "document.edit", new DocumentEdit(
                        source.documentId(), 0, List.of(new TextEdit(0, 0, "unexpected")))));
                serviceFailures.add(JsonFrames.read(input).getAsJsonObject().has("failed"));
                JsonFrames.write(output, PluginWire.request(++serviceId, "settings.read", null));
                serviceFailures.add(JsonFrames.read(input).getAsJsonObject().has("failed"));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(render), new PluginRenderers.Result(true, List.of())));
            }
        }, Duration.ofSeconds(4))) {
            var first = registry.registerDocument("test.plugin", "first", context(), () -> { }, grants).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var second = registry.registerDocument("test.plugin", "second", context(), () -> { }, GRANTS).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(first.handle().render(request("first")).toCompletableFuture().get(5, TimeUnit.SECONDS).handled());
            assertTrue(second.handle().render(request("second")).toCompletableFuture().get(5, TimeUnit.SECONDS).handled());
            assertEquals(List.of(true, true, false, true, true, true), serviceFailures);
            first.close(); second.close();
        }
    }

    @FunctionalInterface private interface ScriptBody { void run(InputStream input, OutputStream output) throws Exception; }
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream scriptInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream scriptOutput = new PipedOutputStream();
        private final Thread worker;
        Transport(ScriptBody body) throws IOException {
            hostInput.connect(scriptOutput); scriptInput.connect(hostOutput);
            worker = new Thread(() -> {
                try { body.run(scriptInput, scriptOutput); }
                catch (Exception ignored) { /* Host assertions verify observable completion and cleanup. */ }
            }, "renderer-transport"); worker.setDaemon(true); worker.start();
        }
        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() {
            for (var stream : List.<Closeable>of(hostInput, hostOutput, scriptInput, scriptOutput)) {
                try { stream.close(); } catch (IOException ignored) { }
            }
            worker.interrupt();
        }
    }
}
