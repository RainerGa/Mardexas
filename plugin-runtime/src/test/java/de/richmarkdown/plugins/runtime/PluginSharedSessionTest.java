/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Shared processes retain independent, bounded and immediately revocable document scopes. */
class PluginSharedSessionTest {
    @TempDir Path temporary;

    private PluginRegistry registry(TestPackages fixture, SandboxLauncher launcher) throws Exception {
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        return new PluginRegistry(store, fixture.policy, launcher, event -> { }, Duration.ofSeconds(3));
    }

    private static PluginContext context(String document, AtomicInteger reads) {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                assertEquals(document, id);
                reads.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentSnapshot(id, 0, id, true));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return CompletableFuture.failedFuture(new SecurityException("Read-only document"));
            }
        };
    }

    private static PluginContributions contributions() {
        return new PluginContributions(List.of(new PluginContributions.Command("probe", "Probe",
                Set.of(PluginContributions.Location.MENU))), List.of(), new PluginSettings.Schema(List.of(
                new PluginSettings.Field("enabled", "Enabled", PluginSettings.Type.BOOLEAN, "true", null, null, List.of()))));
    }

    private static void activate(InputStream input, OutputStream output) throws IOException {
        long id = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
        JsonFrames.write(output, PluginWire.response(id, contributions()));
    }

    @Test void pendingHttpKeepsTheOriginalRunnerUntilDelivery() throws Exception {
        var fixture = new TestPackages(Set.of());
        var grants = Set.of("commands", "net.http.async");
        var policy = new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), grants);
        var store = new PluginStore(temporary.resolve("pending"));
        store.install(fixture.archive("""
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":9,
                 "publisher":"test","entryPoint":"example.Tools","permissions":["commands","net.http.async"]}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "test.plugin", policy);
        var delivered = new CompletableFuture<String>();
        try (var server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
                var registry = new PluginRegistry(store, policy, _ -> new Script((input, output) -> {
                    long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                    JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of(
                            new PluginContributions.Command("probe", "Probe", Set.of(PluginContributions.Location.MENU))))));
                    var command = JsonFrames.read(input).getAsJsonObject();
                    var request = new PluginExternalServices.AsyncHttpRequest("doc", "late", "e30=");
                    JsonFrames.write(output, PluginWire.request(1, "net.http.async", request));
                    JsonFrames.read(input);
                    JsonFrames.write(output, PluginWire.response(PluginWire.id(command), true));
                    var callback = JsonFrames.read(input).getAsJsonObject();
                    var result = PluginWire.JSON.fromJson(callback.get("argument"), PluginExternalServices.AsyncHttpResult.class);
                    JsonFrames.write(output, PluginWire.response(PluginWire.id(callback), true));
                    delivered.complete(result.requestId() + "/" + result.response().status());
                    while (JsonFrames.read(input) != null) { }
                }), _ -> { }, Duration.ofSeconds(5))) {
            server.setSoTimeout(5000);
            String origin = "http://127.0.0.1:" + server.getLocalPort();
            registry.updateServicePolicy(policy.withExternalServices(Map.of("test.plugin",
                    Set.of(new PluginServicePolicy.Endpoint(origin, "/api")))));
            registry.configureHttpEndpoint("test.plugin", origin + "/api", "");
            try (var registration = registry.registerDocument("test.plugin", "doc", context("doc", new AtomicInteger()),
                    () -> {}, grants).toCompletableFuture().get(5, TimeUnit.SECONDS)) {
                var handle = registration.handle();
                long generation = handle.generation();
                handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(5, TimeUnit.SECONDS);
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                    while (!reader.readLine().isEmpty()) { }
                    assertEquals('{', reader.read());
                    assertEquals('}', reader.read());
                    assertFalse(handle.isBusy());
                    var failure = assertThrows(ExecutionException.class,
                            () -> handle.restart().toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertInstanceOf(RejectedExecutionException.class, failure.getCause());
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\n{}".getBytes(
                            java.nio.charset.StandardCharsets.US_ASCII));
                }
                assertEquals("late/200", delivered.get(5, TimeUnit.SECONDS));
                assertEquals(generation, handle.generation());
                assertFalse(handle.isStopped());
            }
        }
    }

    @Test void configuredHttpRejectsTheOldGenerationWhenAnIdenticallyNamedServiceChanges() throws Exception {
        var fixture = new TestPackages(Set.of());
        var grants = Set.of("commands", "net.http.async");
        var policy = new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), grants);
        var store = new PluginStore(temporary.resolve("network"));
        store.install(fixture.archive("""
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":9,
                 "publisher":"test","entryPoint":"example.Tools","permissions":["commands","net.http.async"],
                 "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/api",
                 "parameterLabel":"Service ID","parameterExample":"model"}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "test.plugin", policy);
        var firstConfiguration = new CompletableFuture<PluginExternalServices.HttpConfiguration>();
        var nextConfiguration = new CompletableFuture<PluginExternalServices.HttpConfiguration>();
        try (var registry = new PluginRegistry(store, policy, _ -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of(
                    new PluginContributions.Command("probe", "Probe", Set.of(PluginContributions.Location.MENU))))));
            var first = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.request(1, "net.http.configuration.details", "doc"));
            var old = PluginWire.JSON.fromJson(JsonFrames.read(input).getAsJsonObject().get("result"),
                    PluginExternalServices.HttpConfiguration.class);
            firstConfiguration.complete(old);
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), true));
            var second = JsonFrames.read(input).getAsJsonObject();
            var request = new PluginExternalServices.ConfiguredHttpRequest(
                    new PluginExternalServices.AsyncHttpRequest("doc", "test", "e30="), old.generation());
            JsonFrames.write(output, PluginWire.request(2, "net.http.async.configured", request));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.request(3, "net.http.configuration.details", "doc"));
            nextConfiguration.complete(PluginWire.JSON.fromJson(JsonFrames.read(input).getAsJsonObject().get("result"),
                    PluginExternalServices.HttpConfiguration.class));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), true));
            while (JsonFrames.read(input) != null) { }
        }), _ -> { }, Duration.ofSeconds(3))) {
            registry.updateServicePolicy(policy.withExternalServices(Map.of("test.plugin",
                    Set.of(new PluginServicePolicy.Endpoint("https://example.org", "/api")))));
            registry.configureHttpEndpoint("test.plugin", "https://example.org/api/first", "", false, "same-model");
            var registration = registry.registerDocument("test.plugin", "doc", context("doc", new AtomicInteger()),
                    () -> {}, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            try {
                var handle = registration.handle();
                handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(3, TimeUnit.SECONDS);
                var old = firstConfiguration.get(3, TimeUnit.SECONDS);
                assertEquals("same-model", old.parameter());
                registry.configureHttpEndpoint("test.plugin", "https://example.org/api/second", "", false, "same-model");
                handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(3, TimeUnit.SECONDS);
                var current = nextConfiguration.get(3, TimeUnit.SECONDS);
                assertEquals(old.parameter(), current.parameter());
                assertNotEquals(old.generation(), current.generation());
            } finally { registration.close(); }
        }
    }

    @Test void closingOneDocumentDiscardsItsPendingFullAndRangeReadWithoutStoppingItsSibling() throws Exception {
        for (boolean ranged : List.of(false, true)) {
            var fixture = new TestPackages();
            var entered = new CountDownLatch(1);
            var denied = new CountDownLatch(1);
            var pending = new CompletableFuture<DocumentSnapshot>();
            PluginContext deferred = new PluginContext() {
                @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                    entered.countDown(); return pending;
                }
                @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
                    entered.countDown(); return pending.thenApply(snapshot -> DocumentSlice.from(snapshot, start, end));
                }
                @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                    return CompletableFuture.failedFuture(new SecurityException());
                }
            };
            var reads = new AtomicInteger();
            var revocations = new AtomicInteger();
            try (var registry = registry(fixture, verified -> new Script((input, output) -> {
                activate(input, output);
                var first = JsonFrames.read(input).getAsJsonObject();
                JsonFrames.write(output, PluginWire.request(1, ranged ? "document.readRange" : "document.read",
                        ranged ? Map.of("documentId", "a", "start", 0, "end", 1) : "a"));
                var late = JsonFrames.read(input).getAsJsonObject();
                assertEquals(Set.of("id", "failed"), late.keySet());
                assertTrue(late.get("failed").getAsBoolean()); denied.countDown();
                JsonFrames.write(output, PluginWire.failure(PluginWire.id(first)));
                var second = JsonFrames.read(input).getAsJsonObject();
                JsonFrames.write(output, PluginWire.request(2, "document.read", "b"));
                assertEquals("b", JsonFrames.read(input).getAsJsonObject().getAsJsonObject("result").get("text").getAsString());
                JsonFrames.write(output, PluginWire.response(PluginWire.id(second), true));
                while (JsonFrames.read(input) != null) { /* Await host cleanup. */ }
            }))) {
                var a = registry.registerDocument("test.plugin", "a", deferred, revocations::incrementAndGet, Set.of())
                        .toCompletableFuture().get(3, TimeUnit.SECONDS);
                var b = registry.registerDocument("test.plugin", "b", context("b", reads), revocations::incrementAndGet, Set.of())
                        .toCompletableFuture().get(3, TimeUnit.SECONDS);
                var operation = a.handle().execute(new PluginCommand("probe", "a")).toCompletableFuture();
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                a.close(); pending.complete(new DocumentSnapshot("a", 0, "private revoked text", true));
                assertTrue(denied.await(2, TimeUnit.SECONDS));
                assertThrows(ExecutionException.class, () -> operation.get(2, TimeUnit.SECONDS));
                assertFalse(b.handle().isStopped()); assertEquals(1, revocations.get());
                b.handle().execute(new PluginCommand("probe", "b")).toCompletableFuture().get(2, TimeUnit.SECONDS);
                assertEquals(1, reads.get());
                b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
                assertEquals(2, revocations.get());
            } finally { pending.completeExceptionally(new CancellationException()); }
        }
    }

    @Test void concurrentRegistrationRevocationAndReplacementKeepSixtyFourScopesIndependent() throws Exception {
        var fixture = new TestPackages();
        var launches = new AtomicInteger();
        var reads = new AtomicInteger();
        var revocations = new AtomicInteger();
        try (var callers = Executors.newFixedThreadPool(4);
                var registry = registry(fixture, verified -> {
                    launches.incrementAndGet();
                    return new Script((input, output) -> {
                        activate(input, output);
                        long service = 0;
                        for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                            var request = frame.getAsJsonObject();
                            var command = PluginWire.JSON.fromJson(request.get("argument"), PluginCommand.class);
                            JsonFrames.write(output, PluginWire.request(++service, "document.read", command.documentId()));
                            var response = JsonFrames.read(input).getAsJsonObject();
                            assertEquals(command.documentId(), response.getAsJsonObject("result").get("text").getAsString());
                            JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
                        }
                    });
                })) {
            var registrations = new ArrayList<PluginRegistry.DocumentRegistration>();
            var batches = new ArrayList<Future<List<PluginRegistry.DocumentRegistration>>>();
            var start = new CyclicBarrier(4);
            for (int batch = 0; batch < 4; batch++) {
                int first = batch * 16;
                batches.add(callers.submit(() -> {
                    start.await(3, TimeUnit.SECONDS);
                    var result = new ArrayList<PluginRegistry.DocumentRegistration>();
                    for (int i = first; i < first + 16; i++) {
                        String id = "doc" + i;
                        result.add(registry.registerDocument("test.plugin", id, context(id, reads), revocations::incrementAndGet, Set.of())
                                .toCompletableFuture().get(4, TimeUnit.SECONDS));
                    }
                    return result;
                }));
            }
            for (var batch : batches) registrations.addAll(batch.get(10, TimeUnit.SECONDS));
            var handle = registrations.getFirst().handle();
            assertEquals(1, launches.get());
            assertTrue(registrations.stream().allMatch(registration -> registration.handle() == handle));
            assertThrows(ExecutionException.class, () -> registry.registerDocument("test.plugin", "overflow",
                    context("overflow", reads), () -> { }, Set.of()).toCompletableFuture().get(3, TimeUnit.SECONDS));
            for (int round = 0; round < 2; round++) {
                for (int i = 0; i < 64; i++) handle.execute(new PluginCommand("probe", "doc" + i)).toCompletableFuture().get(3, TimeUnit.SECONDS);
            }
            var closings = new ArrayList<Future<?>>();
            for (int i = 0; i < 64; i += 2) closings.add(callers.submit(registrations.get(i)::close));
            for (var closing : closings) closing.get(3, TimeUnit.SECONDS);
            assertEquals(32, revocations.get()); assertFalse(handle.isStopped());
            for (int i = 0; i < 64; i += 2) {
                String closed = "doc" + i;
                assertThrows(CompletionException.class, () -> handle.execute(new PluginCommand("probe", closed)).toCompletableFuture().join());
                String fresh = "reopened" + i;
                var replacement = registry.registerDocument("test.plugin", fresh, context(fresh, reads), revocations::incrementAndGet, Set.of())
                        .toCompletableFuture().get(3, TimeUnit.SECONDS);
                assertSame(handle, replacement.handle()); registrations.add(replacement);
            }
            for (int i = 0; i < 64; i++) {
                String active = i % 2 == 0 ? "reopened" + i : "doc" + i;
                handle.execute(new PluginCommand("probe", active)).toCompletableFuture().get(3, TimeUnit.SECONDS);
            }
            assertEquals(192, reads.get()); assertEquals(1, launches.get());
            closings.clear();
            for (var registration : registrations) closings.add(callers.submit(registration::close));
            for (var closing : closings) closing.get(3, TimeUnit.SECONDS);
            handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(96, revocations.get());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {64, 100})
    void documentsShareOneProcessAndClosingOneKeepsOthersUsable(int count) throws Exception {
        var fixture = new TestPackages();
        var launches = new AtomicInteger();
        var reads = new AtomicInteger();
        var revocations = new AtomicInteger();
        var deniedStaleRead = new CountDownLatch(1);
        var lastDocument = "doc" + (count - 1);
        SandboxLauncher launcher = _ -> {
            launches.incrementAndGet();
            return new Script((input, output) -> {
                activate(input, output);
                long service = 0;
                for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                    var request = frame.getAsJsonObject();
                    var command = PluginWire.JSON.fromJson(request.get("argument"), PluginCommand.class);
                    JsonFrames.write(output, PluginWire.request(++service, "document.read", command.documentId()));
                    var read = JsonFrames.read(input).getAsJsonObject();
                    assertFalse(read.has("failed"));
                    assertEquals(command.documentId(), read.getAsJsonObject("result").get("text").getAsString());
                    if (command.documentId().equals(lastDocument)) {
                        JsonFrames.write(output, PluginWire.request(++service, "document.read", "doc0"));
                        assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
                        deniedStaleRead.countDown();
                    }
                    JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
                }
            });
        };
        var store = new PluginStore(temporary.resolve("store"));
        var archive = fixture.write(temporary);
        store.install(archive, fixture.policy);
        var trust = new DesktopPluginTrust(temporary.resolve("trust"), () -> null);
        trust.approve(java.nio.file.Files.readAllBytes(archive), fixture.key.getPublic(), Set.of());
        try (var registry = count == 64
                ? new PluginRegistry(store, fixture.policy, launcher, _ -> { }, Duration.ofSeconds(3))
                : new PluginRegistry(store, trust, launcher, _ -> { }, Duration.ofSeconds(3))) {
            var registrations = new ArrayList<PluginRegistry.DocumentRegistration>();
            for (int i = 0; i < count; i++) {
                String document = "doc" + i;
                registrations.add(registry.registerDocument("test.plugin", document, context(document, reads),
                        revocations::incrementAndGet, Set.of()).toCompletableFuture().get(4, TimeUnit.SECONDS));
            }
            var handle = registrations.getFirst().handle();
            assertTrue(registrations.stream().allMatch(registration -> registration.handle() == handle));
            assertEquals(1, launches.get());
            assertThrows(ExecutionException.class, () -> registry.registerDocument("test.plugin", "overflow",
                    context("overflow", reads), () -> { }, Set.of()).toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> registry.registerDocument("test.plugin", "doc1",
                    context("doc1", reads), () -> { }, Set.of()).toCompletableFuture().get(2, TimeUnit.SECONDS));
            handle.execute(new PluginCommand("probe", "doc0")).toCompletableFuture().get(3, TimeUnit.SECONDS);
            registrations.getFirst().close();
            assertTrue(registrations.getFirst().isClosed());
            assertSame(handle, registrations.getFirst().handle());
            assertThrows(IllegalStateException.class, registrations.getFirst()::get);
            assertThrows(CompletionException.class, () -> handle.execute(new PluginCommand("probe", "doc0")).toCompletableFuture().join());
            handle.execute(new PluginCommand("probe", lastDocument)).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertTrue(deniedStaleRead.await(1, TimeUnit.SECONDS));
            assertEquals(2, reads.get());
            assertFalse(handle.isStopped());
            registrations.forEach(PluginRegistry.DocumentRegistration::close);
            handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(count, revocations.get());
        }
    }

    @Test void cancellingPendingActivationRevokesItsDocumentAndReleasesTheProcess() throws Exception {
        var fixture = new TestPackages();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var revoked = new CountDownLatch(1);
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            var request = JsonFrames.read(input).getAsJsonObject();
            entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(request), contributions()));
            while (JsonFrames.read(input) != null) { /* Keep the shared transport open. */ }
        }))) {
            var first = registry.registerDocument("test.plugin", "a", context("a", new AtomicInteger()), revoked::countDown, Set.of())
                    .toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            first.cancel(false);
            assertTrue(revoked.await(2, TimeUnit.SECONDS));
            release.countDown();
            registry.closeAsync().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertTrue(first.isCancelled());
        } finally { release.countDown(); }
    }

    @Test void localPauseCoalescesOnlyItsOwnEvents() throws Exception {
        var fixture = new TestPackages();
        var observed = new LinkedBlockingQueue<DocumentEvent>();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            activate(input, output);
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                observed.add(PluginWire.JSON.fromJson(request.get("argument"), DocumentEvent.class));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        }))) {
            var a = registry.registerDocument("test.plugin", "a", context("a", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context("b", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            a.pause();
            assertTrue(a.isPaused()); assertFalse(b.isPaused());
            for (int i = 0; i < 1000; i++) a.handle().offerDocumentEvent(new DocumentEvent("a", i, DocumentEvent.Kind.CHANGED, true));
            b.handle().offerDocumentEvent(new DocumentEvent("b", 1, DocumentEvent.Kind.OPENED, true));
            assertEquals("b", Objects.requireNonNull(observed.poll(2, TimeUnit.SECONDS)).documentId());
            assertNull(observed.poll(200, TimeUnit.MILLISECONDS));
            a.resume();
            var latest = Objects.requireNonNull(observed.poll(2, TimeUnit.SECONDS));
            assertEquals("a", latest.documentId()); assertEquals(999, latest.revision());
            a.pause();
            a.handle().offerDocumentEvent(new DocumentEvent("a", 1000, DocumentEvent.Kind.CHANGED, true));
            a.close();
            b.handle().offerDocumentEvent(new DocumentEvent("b", 2, DocumentEvent.Kind.SAVED, true));
            assertEquals("b", Objects.requireNonNull(observed.poll(2, TimeUnit.SECONDS)).documentId());
            assertNull(observed.poll(200, TimeUnit.MILLISECONDS));
            b.close();
            b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test void failedCallbackForClosedDocumentDoesNotStopSibling() throws Exception {
        var fixture = new TestPackages();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            activate(input, output);
            var first = JsonFrames.read(input).getAsJsonObject();
            entered.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.failure(PluginWire.id(first)));
            var second = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), true));
        }))) {
            var a = registry.registerDocument("test.plugin", "a", context("a", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context("b", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var running = a.handle().execute(new PluginCommand("probe", "a")).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            a.close(); release.countDown();
            assertThrows(ExecutionException.class, () -> running.get(2, TimeUnit.SECONDS));
            assertFalse(b.handle().isStopped());
            b.handle().execute(new PluginCommand("probe", "b")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }

    @Test void settingsConsentIsNotInheritedFromAnotherDocument() throws Exception {
        var fixture = new TestPackages();
        var denials = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            activate(input, output);
            long service = 0;
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                JsonFrames.write(output, PluginWire.request(++service, "settings.read", null));
                var response = JsonFrames.read(input).getAsJsonObject();
                if (response.has("failed")) denials.incrementAndGet();
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        }))) {
            var a = registry.registerDocument("test.plugin", "a", context("a", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context("b", new AtomicInteger()), () -> { }, Set.of("settings"))
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            a.handle().execute(new PluginCommand("probe", "a")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(1, denials.get());
            b.handle().execute(new PluginCommand("probe", "b")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(1, denials.get());
            assertEquals("true", b.handle().readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS).values().get("enabled"));
            b.close();
            assertThrows(ExecutionException.class, () -> a.handle().readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertFalse(a.handle().isStopped());
            a.close(); a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test void richContentUsesOnlyItsOwnDocumentContextAndClosingOneDoesNotGrantSiblingAccess() throws Exception {
        var fixture = new TestPackages();
        var accepted = new AtomicInteger();
        var denied = new AtomicInteger();
        PluginContext writable = new PluginContext() {
            private CompletionStage<Long> changed(String document) {
                assertEquals("a", document); accepted.incrementAndGet();
                return CompletableFuture.completedFuture(0L);
            }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Unexpected read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Unexpected text edit"); }
            @Override public CompletionStage<Long> applyLinks(DocumentLinks links) { return changed(links.documentId()); }
            @Override public CompletionStage<Long> applyImageEdit(DocumentImageEdit edit) { return changed(edit.documentId()); }
            @Override public CompletionStage<Long> applyBlockEdit(DocumentBlockEdit edit) { return changed(edit.documentId()); }
            @Override public CompletionStage<DocumentObjects> readObjects(DocumentObjects.Query query) {
                changed(query.documentId());
                return CompletableFuture.completedFuture(new DocumentObjects("a", 0, 1, 0, 1, false, false, List.of()));
            }
            @Override public CompletionStage<DocumentTable.Snapshot> readRichTable(DocumentPosition query) {
                changed(query.documentId());
                return CompletableFuture.completedFuture(new DocumentTable.Snapshot("a", 0, 0, 0, 0, null, false));
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            activate(input, output);
            long service = 0; int invocation = 0;
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                var command = PluginWire.JSON.fromJson(request.get("argument"), PluginCommand.class);
                String document = ++invocation == 3 ? "a" : command.documentId();
                var operations = List.of(
                        PluginWire.request(++service, "document.links", new DocumentLinks(document, 0, List.of(new DocumentLinks.Span(0, 1, "")))),
                        PluginWire.request(++service, "document.images", new DocumentImageEdit(document, 0, 0, 0, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="))),
                        PluginWire.request(++service, "document.blocks", new DocumentBlockEdit(document, 0, 0, 0, "@Name")),
                        PluginWire.request(++service, "document.objects", new DocumentObjects.Query(document, 0, 0, 64)),
                        PluginWire.request(++service, "document.richTable", new DocumentPosition(document, 0, 0)));
                for (var operation : operations) {
                    JsonFrames.write(output, operation);
                    boolean failed = JsonFrames.read(input).getAsJsonObject().has("failed");
                    assertEquals(invocation > 1, failed);
                    if (failed) denied.incrementAndGet();
                }
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        }))) {
            var a = registry.registerDocument("test.plugin", "a", writable, () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context("b", new AtomicInteger()), () -> { }, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            a.handle().execute(new PluginCommand("probe", "a")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            b.handle().execute(new PluginCommand("probe", "b")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(5, accepted.get()); assertEquals(5, denied.get());
            a.close();
            // A registered command still addresses b; its service payload attempts the revoked a.
            b.handle().execute(new PluginCommand("probe", "b")).toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertEquals(5, accepted.get()); assertEquals(10, denied.get());
            assertFalse(b.handle().isStopped());
            b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test void policyRevocationClosesEveryDocumentExactlyOnce() throws Exception {
        var fixture = new TestPackages();
        var revoked = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            activate(input, output);
            while (JsonFrames.read(input) != null) { /* Wait for revocation. */ }
        }))) {
            var a = registry.registerDocument("test.plugin", "a", context("a", new AtomicInteger()), revoked::incrementAndGet, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context("b", new AtomicInteger()), revoked::incrementAndGet, Set.of())
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            registry.updatePolicy(new PluginPolicy(Map.of(), Set.of(), Set.of("test.plugin"), Set.of()));
            a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertTrue(a.isClosed()); assertTrue(b.isClosed());
            a.close(); b.close();
            assertEquals(2, revoked.get());
        }
    }

    @FunctionalInterface private interface ScriptBody { void run(InputStream input, OutputStream output) throws Exception; }
    private static final class Script implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream scriptInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream scriptOutput = new PipedOutputStream();
        private final Thread script;
        Script(ScriptBody body) throws IOException {
            hostInput.connect(scriptOutput); scriptInput.connect(hostOutput);
            script = new Thread(() -> {
                try { body.run(scriptInput, scriptOutput); }
                catch (Exception ignored) { /* Assertions on the host verify completion and observable effects. */ }
            }, "shared-session-transport");
            script.setDaemon(true); script.start();
        }
        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() {
            for (var stream : List.<Closeable>of(hostInput, hostOutput, scriptInput, scriptOutput)) {
                try { stream.close(); } catch (IOException ignored) { }
            }
            script.interrupt();
        }
    }
}
