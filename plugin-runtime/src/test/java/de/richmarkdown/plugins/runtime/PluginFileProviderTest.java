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

class PluginFileProviderTest {
    @TempDir Path temporary;
    private static final Set<String> GRANTS = Set.of("file.import", "file.export", "document.edit", "document.read");
    private static PluginFileFormats.Catalog catalog() {
        return new PluginFileFormats.Catalog(List.of(new PluginFileFormats.Format("literal", "Literal", "txt",
                Set.of(PluginFileFormats.Direction.IMPORT, PluginFileFormats.Direction.EXPORT))));
    }
    private static PluginContext context() {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit document read"); }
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
        var formats = JsonFrames.read(input).getAsJsonObject();
        assertEquals("file.formats", formats.get("method").getAsString());
        JsonFrames.write(output, PluginWire.response(PluginWire.id(formats), catalog()));
    }
    private static PluginFileFormats.Request request(String document, PluginFileFormats.Direction direction) {
        return new PluginFileFormats.Request(document, "literal", direction, "Grüße 😀");
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void modelExportChecksExactLeaseConsentAndRejectsLateRevokedResults(boolean fields) throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.add("content.model"); if (fields) grants.add("content.fields");
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output);
            var first = JsonFrames.read(input).getAsJsonObject(); assertEquals(fields ? "file.model.fields" : "file.model", first.get("method").getAsString());
            assertEquals("a", (fields ? PluginModelWire.fieldRequest(first.get("argument")).source() : PluginWire.modelRequest(first.get("argument"))).documentId()); entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), new PluginModelExport.Content("/wA=")));
            var second = JsonFrames.read(input).getAsJsonObject();
            assertEquals("b", (fields ? PluginModelWire.fieldRequest(second.get("argument")).source() : PluginWire.modelRequest(second.get("argument"))).documentId());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), new PluginModelExport.Content("AA==")));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", context(), () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context(), () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", context(), () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> export(denied.handle(), "denied", fields).toCompletableFuture().get());
            var pending = export(a.handle(), "a", fields).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS)); a.close(); release.countDown();
            assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS)); assertFalse(b.handle().isStopped());
            assertEquals("AA==", export(b.handle(), "b", fields).toCompletableFuture().get(3, TimeUnit.SECONDS).data());
            b.close(); denied.close(); a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void modelExportCannotBeEnabledByHostConsentWithoutTheSignedGrant(boolean fields) throws Exception {
        var consent = new java.util.HashSet<>(GRANTS); consent.add("content.model"); if (fields) consent.add("content.fields");
        try (var registry = registry(GRANTS, (input, output) -> {
            activate(input, output);
            assertNull(JsonFrames.read(input)); // Rejected before IPC; teardown closes the pipe.
        }, Duration.ofSeconds(3))) {
            var scope = registry.registerDocument("test.plugin", "doc", context(), () -> { }, consent).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> export(scope.handle(), "doc", fields).toCompletableFuture().get());
            assertFalse(scope.handle().isStopped()); scope.close(); scope.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    private static CompletionStage<PluginModelExport.Content> export(PluginRegistry.Handle handle, String document, boolean fields) {
        return fields ? handle.exportFieldModel(PluginModelWireTest.fieldRequest(document)) : handle.exportModel(PluginModelWireTest.request(document));
    }

    @Test void resourceServiceChecksEveryScopeAndOnlyRunsInsideResourceExport() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.addAll(Set.of("content.model", "content.fields", "content.resources"));
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Implicit edit"); }
            @Override public CompletionStage<PluginResources.Chunk> readExportResource(PluginResources.Read read) {
                reads.incrementAndGet(); return CompletableFuture.completedFuture(new PluginResources.Chunk(read, 3, "image/png", "AQID"));
            }
        };
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output);
            var operation = JsonFrames.read(input).getAsJsonObject(); assertEquals("file.resources", operation.get("method").getAsString());
            PluginResourceWire.export(operation.get("argument"));
            long sequence = 0;
            for (var invalid : List.of(new PluginResources.Read("sibling",7,"export-1","r1",0,3),
                    new PluginResources.Read("a",8,"export-1","r1",0,3), new PluginResources.Read("a",7,"stale","r1",0,3),
                    new PluginResources.Read("a",7,"export-1","unknown",0,3), new PluginResources.Read("a",7,"export-1","r1",4,0))) {
                JsonFrames.write(output, PluginWire.request(++sequence, "document.resource", invalid));
                assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            }
            var valid = new PluginResources.Read("a",7,"export-1","r1",0,3);
            JsonFrames.write(output, PluginWire.request(++sequence, "document.resource", valid));
            var reply = JsonFrames.read(input).getAsJsonObject(); assertEquals("AQID", PluginResourceWire.chunk(reply.get("result")).data());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginModelExport.Content("AA==")));
            var old = JsonFrames.read(input).getAsJsonObject(); assertEquals("file.model.fields", old.get("method").getAsString());
            JsonFrames.write(output, PluginWire.request(++sequence, "document.resource", valid));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(old), new PluginModelExport.Content("AA==")));
        }, Duration.ofSeconds(4))) {
            var scope = registry.registerDocument("test.plugin", "a", host, () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", host, () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> scope.handle().exportResources(PluginModelWireTest.resourceRequest("denied")).toCompletableFuture().get());
            assertEquals("AA==", scope.handle().exportResources(PluginModelWireTest.resourceRequest("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).data());
            assertEquals("AA==", scope.handle().exportFieldModel(PluginModelWireTest.fieldRequest("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).data());
            assertEquals(1, reads.get()); scope.close(); denied.close();
            scope.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @Test void lateResourceResultsAreRejectedWhenTheExactLeaseIsRevoked() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.addAll(Set.of("content.model", "content.fields", "content.resources"));
        var entered = new CountDownLatch(1); var response = new CompletableFuture<PluginResources.Chunk>();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Implicit edit"); }
            @Override public CompletionStage<PluginResources.Chunk> readExportResource(PluginResources.Read read) { entered.countDown(); return response; }
        };
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.request(1, "document.resource", new PluginResources.Read("a",7,"export-1","r1",0,3)));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginModelExport.Content("AA==")));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", host, () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context(), () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var pending = a.handle().exportResources(PluginModelWireTest.resourceRequest("a")).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS)); a.close();
            response.complete(new PluginResources.Chunk(new PluginResources.Read("a",7,"export-1","r1",0,3),3,"image/png","AQID"));
            assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS)); assertFalse(b.handle().isStopped());
            b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void streamOutputChecksScopeSequenceSummaryAndCannotRunInOldCallbacks(boolean tamperedSummary) throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.addAll(Set.of("content.model", "content.fields", "content.resources", "file.stream"));
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Implicit edit"); }
            @Override public CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write write) {
                writes.incrementAndGet(); return CompletableFuture.completedFuture(write.nextOffset());
            }
        };
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            assertEquals("file.stream", operation.get("method").getAsString());
            long sequence = 0;
            for (var invalid : List.of(new PluginStreamExport.Write("sibling",7,"export-1",0,"AQID"),
                    new PluginStreamExport.Write("a",8,"export-1",0,"AQID"), new PluginStreamExport.Write("a",7,"stale",0,"AQID"),
                    new PluginStreamExport.Write("a",7,"export-1",1,"AQID"))) {
                JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", invalid));
                assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            }
            var write = new PluginStreamExport.Write("a",7,"export-1",0,"AQID");
            JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", write));
            assertEquals(3, JsonFrames.read(input).getAsJsonObject().get("result").getAsInt());
            JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", write));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{1,2,3}));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(3, tamperedSummary ? "0".repeat(64) : hash)));
            if (tamperedSummary) return;
            var old = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", write));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(old), new PluginModelExport.Content("AA==")));
        }, Duration.ofSeconds(4))) {
            var scope = registry.registerDocument("test.plugin", "a", host, () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", host, () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> scope.handle().exportStream(PluginModelWireTest.resourceRequest("denied")).toCompletableFuture().get());
            var result = scope.handle().exportStream(PluginModelWireTest.resourceRequest("a"));
            if (tamperedSummary) assertThrows(ExecutionException.class, () -> result.toCompletableFuture().get(4, TimeUnit.SECONDS));
            else {
                assertEquals(3, result.toCompletableFuture().get(4, TimeUnit.SECONDS).length());
                assertEquals("AA==", scope.handle().exportResources(PluginModelWireTest.resourceRequest("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).data());
            }
            assertEquals(1, writes.get()); scope.close(); denied.close();
        }
    }

    @Test void deniedOutputAttemptsConsumeTheByteBudgetAndCannotBecomeHostWrites() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.addAll(Set.of("content.model", "content.fields", "content.resources", "file.stream"));
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write write) { writes.incrementAndGet(); return CompletableFuture.completedFuture(write.nextOffset()); }
        };
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            String data = java.util.Base64.getEncoder().encodeToString(new byte[PluginStreamExport.MAX_CHUNK_BYTES]);
            long sequence = 0;
            for (int i = 0; i < PluginStreamExport.MAX_BYTES / PluginStreamExport.MAX_CHUNK_BYTES; i++) {
                JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", new PluginStreamExport.Write("foreign",7,"export-1",0,data)));
                assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            }
            JsonFrames.write(output, PluginWire.request(++sequence, "file.writeChunk", new PluginStreamExport.Write("a",7,"export-1",0,"AQ==")));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(0,
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")));
        }, Duration.ofSeconds(10))) {
            var scope = registry.registerDocument("test.plugin", "a", host, () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(0, scope.handle().exportStream(PluginModelWireTest.resourceRequest("a")).toCompletableFuture().get(10, TimeUnit.SECONDS).length());
            assertEquals(0, writes.get()); scope.close();
        }
    }

    @Test void streamWriteCompletionIsRejectedAfterItsExactDocumentLeaseCloses() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.addAll(Set.of("content.model", "content.fields", "content.resources", "file.stream"));
        var entered = new CountDownLatch(1); var response = new CompletableFuture<Integer>();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write write) { entered.countDown(); return response; }
        };
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.request(1, "file.writeChunk", new PluginStreamExport.Write("a",7,"export-1",0,"AQID")));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(0,
                    "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", host, () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context(), () -> { }, grants).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var pending = a.handle().exportStream(PluginModelWireTest.resourceRequest("a"));
            assertTrue(entered.await(2, TimeUnit.SECONDS)); a.close(); response.complete(3);
            assertThrows(ExecutionException.class, () -> pending.toCompletableFuture().get(3, TimeUnit.SECONDS));
            assertFalse(b.handle().isStopped()); b.close();
        }
    }

    @Test void binaryConversionRequiresRichConsentAndRejectsWrongDirectionResults() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS); grants.add("content.rich");
        try (var registry = registry(grants, (input, output) -> {
            activate(input, output);
            var call = JsonFrames.read(input).getAsJsonObject();
            assertEquals("file.binary", call.get("method").getAsString());
            assertEquals(PluginFileFormats.Direction.IMPORT, PluginWire.binaryRequest(call.get("argument")).direction());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(call), new PluginBinaryFiles.Content(null, "")));
        }, Duration.ofSeconds(4))) {
            var accepted = registry.registerDocument("test.plugin", "accepted", context(), () -> { }, grants).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "denied", context(), () -> { }, GRANTS).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> denied.handle().convertBinaryFile(new PluginBinaryFiles.Request(
                    "denied", "literal", PluginFileFormats.Direction.IMPORT, "", "/wA=")).toCompletableFuture().get(3, TimeUnit.SECONDS));
            assertFalse(accepted.handle().isStopped());
            assertThrows(ExecutionException.class, () -> accepted.handle().convertBinaryFile(new PluginBinaryFiles.Request(
                    "accepted", "literal", PluginFileFormats.Direction.IMPORT, "", "/wA=")).toCompletableFuture().get(4, TimeUnit.SECONDS));
            accepted.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertTrue(accepted.handle().isStopped()); accepted.close(); denied.close();
        }
    }

    @Test void perDocumentConsentPauseAndLateRevocationRetainTheSiblingProcess() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var registry = registry(GRANTS, (input, output) -> {
            activate(input, output);
            var first = JsonFrames.read(input).getAsJsonObject(); entered.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), new PluginFileFormats.Content("revoked result")));
            var second = JsonFrames.read(input).getAsJsonObject();
            assertEquals("b", PluginWire.fileRequest(second.get("argument")).documentId());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), new PluginFileFormats.Content("accepted")));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", context(), () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", context(), () -> { }, Set.of("file.export", "document.read"))
                    .toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertSame(a.handle(), b.handle());
            assertThrows(ExecutionException.class, () -> b.handle().convertFile(request("b", PluginFileFormats.Direction.IMPORT)).toCompletableFuture().get());
            assertThrows(ExecutionException.class, () -> b.handle().convertFile(request("unknown", PluginFileFormats.Direction.EXPORT)).toCompletableFuture().get());
            b.pause();
            assertThrows(ExecutionException.class, () -> b.handle().convertFile(request("b", PluginFileFormats.Direction.EXPORT)).toCompletableFuture().get());
            b.resume();
            var first = a.handle().convertFile(request("a", PluginFileFormats.Direction.IMPORT)).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> b.handle().convertFile(request("b", PluginFileFormats.Direction.EXPORT)).toCompletableFuture().get());
            a.close(); release.countDown();
            assertThrows(ExecutionException.class, () -> first.get(3, TimeUnit.SECONDS));
            assertFalse(b.handle().isStopped());
            assertEquals("accepted", b.handle().convertFile(request("b", PluginFileFormats.Direction.EXPORT)).toCompletableFuture().get(3, TimeUnit.SECONDS).text());
            b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }

    @Test void catalogDirectionsRequireSignedPermissionsBeforeActivationCompletes() throws Exception {
        try (var registry = registry(Set.of("file.import", "document.edit"), PluginFileProviderTest::activate, Duration.ofSeconds(3))) {
            // Check the activation failure itself; shared document teardown can cancel its wrapper.
            var failure = assertThrows(ExecutionException.class, () -> registry.start("test.plugin", Set.of("doc"), context(), () -> { }, GRANTS)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertInstanceOf(SecurityException.class, failure.getCause());
        }
    }

    @Test void malformedAndOversizedConversionResponsesStopTheProcess() throws Exception {
        for (String invalid : List.of("{\"text\":42}", "{\"text\":\"x\",\"path\":\"/etc/passwd\"}",
                "{\"text\":\"" + "x".repeat(PluginFileFormats.MAX_BYTES + 1) + "\"}")) {
            try (var registry = registry(GRANTS, (input, output) -> {
                activate(input, output);
                long id = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                JsonFrames.write(output, PluginWire.response(id, com.google.gson.JsonParser.parseString(invalid)));
            }, Duration.ofSeconds(3))) {
                var registration = registry.registerDocument("test.plugin", "doc", context(), () -> { }, GRANTS).toCompletableFuture().get(4, TimeUnit.SECONDS);
                assertThrows(ExecutionException.class, () -> registration.handle().convertFile(request("doc", PluginFileFormats.Direction.EXPORT))
                        .toCompletableFuture().get(4, TimeUnit.SECONDS));
                assertTrue(registration.handle().isStopped());
                registration.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            }
        }
    }

    @Test void conversionDeadlineAndCancellationRevokePendingWork() throws Exception {
        for (boolean cancel : List.of(false, true)) {
            var entered = new CountDownLatch(1);
            try (var registry = registry(GRANTS, (input, output) -> {
                activate(input, output); JsonFrames.read(input); entered.countDown();
                while (JsonFrames.read(input) != null) { /* Wait for host termination. */ }
            }, Duration.ofMillis(800))) {
                var registration = registry.registerDocument("test.plugin", "doc", context(), () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
                var pending = registration.handle().convertFile(request("doc", PluginFileFormats.Direction.EXPORT)).toCompletableFuture();
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                if (cancel) assertTrue(pending.cancel(false));
                else assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS));
                registration.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
                assertTrue(registration.isClosed()); assertTrue(registration.handle().isStopped());
            }
        }
    }

    @Test void wireChecksCatalogAndDirectionCountsBeforeDecodingEntries() {
        var catalog = new com.google.gson.JsonObject();
        catalog.add("formats", PluginWire.JSON.toJsonTree(java.util.Collections.nCopies(17, null)));
        assertThrows(IOException.class, () -> PluginWire.fileFormats(catalog));
        var valid = PluginWire.JSON.toJsonTree(catalog()).getAsJsonObject();
        var format = valid.getAsJsonArray("formats").get(0).getAsJsonObject();
        format.add("directions", new com.google.gson.JsonArray());
        assertThrows(IOException.class, () -> PluginWire.fileFormats(valid));
        format.add("directions", PluginWire.JSON.toJsonTree(List.of("IMPORT", "EXPORT", "IMPORT")));
        assertThrows(IOException.class, () -> PluginWire.fileFormats(valid));
    }

    @Test void wireRejectsCoercedTypesDuplicatesAndUnknownFields() {
        for (String json : List.of("{\"formats\":[{\"id\":\"literal\",\"title\":4,\"extension\":\"txt\",\"directions\":[\"IMPORT\"]}]}",
                "{\"formats\":[{\"id\":\"literal\",\"title\":\"Text\",\"extension\":\"txt\",\"directions\":[\"IMPORT\",\"IMPORT\"]}]}",
                "{\"formats\":[],\"extra\":true}")) {
            assertThrows(Exception.class, () -> PluginWire.fileFormats(com.google.gson.JsonParser.parseString(json)));
        }
        assertThrows(IOException.class, () -> PluginWire.fileRequest(com.google.gson.JsonParser.parseString(
                "{\"documentId\":\"doc\",\"formatId\":\"literal\",\"direction\":\"IMPORT\",\"text\":false}")));
    }

    private static void activateExport(InputStream input, OutputStream output) throws IOException {
        var request = JsonFrames.read(input).getAsJsonObject();
        JsonFrames.write(output, PluginWire.response(PluginWire.id(request), new PluginContributions(List.of())));
        var formats = JsonFrames.read(input).getAsJsonObject();
        assertEquals("file.formats", formats.get("method").getAsString());
        // Source-export fixtures request no file.import permission: advertise only export.
        JsonFrames.write(output, PluginWire.response(PluginWire.id(formats), new PluginFileFormats.Catalog(List.of(
                new PluginFileFormats.Format("literal", "Literal", "txt", Set.of(PluginFileFormats.Direction.EXPORT))))));
    }

    private static Set<String> sourceGrants() {
        return Set.of("file.export", "document.read", "content.model", "content.fields", "content.resources", "file.stream", "content.source");
    }
    private static PluginSourceExport.Export sourceRequest(String document) {
        return new PluginSourceExport.Export(document, 7, "literal", "source-1", 3, "a".repeat(64),
                List.of(new PluginResources.Resource("r1", 1, "image/png", 3, null)));
    }
    @Test void sourceReadsAreConfinedToTheExactOperationDocumentRevisionTokenAndLease() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Implicit source read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Source edit"); }
            @Override public CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read read) {
                reads.incrementAndGet(); return CompletableFuture.completedFuture(new PluginSourceExport.Chunk(read, 3, "AQID"));
            }
        };
        try (var registry = registry(sourceGrants(), (input, output) -> {
            activateExport(input, output);
            var operation = JsonFrames.read(input).getAsJsonObject(); assertEquals("file.source", operation.get("method").getAsString());
            assertEquals(sourceRequest("a"), PluginSourceWire.export(operation.get("argument")));
            long sequence = 0;
            for (var invalid : List.of(new PluginSourceExport.Read("b", 7, "source-1", 0, 3),
                    new PluginSourceExport.Read("a", 8, "source-1", 0, 3), new PluginSourceExport.Read("a", 7, "stale", 0, 3),
                    new PluginSourceExport.Read("a", 7, "source-1", 4, 0))) {
                JsonFrames.write(output, PluginWire.request(++sequence, "document.source", invalid));
                assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            }
            JsonFrames.write(output, PluginWire.request(++sequence, "document.read", "a"));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.request(++sequence, "document.source", new PluginSourceExport.Read("a", 7, "source-1", 0, 3)));
            assertEquals("AQID", PluginSourceWire.chunk(JsonFrames.read(input).getAsJsonObject().get("result")).data());
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[0]));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(0, hash)));
            var old = JsonFrames.read(input).getAsJsonObject(); assertEquals("file.model", old.get("method").getAsString());
            JsonFrames.write(output, PluginWire.request(++sequence, "document.source", new PluginSourceExport.Read("a", 7, "source-1", 0, 3)));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            JsonFrames.write(output, PluginWire.response(PluginWire.id(old), new PluginModelExport.Content("AA==")));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", host, () -> { }, sourceGrants()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var denied = registry.registerDocument("test.plugin", "b", host, () -> { }, GRANTS).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> a.handle().exportSource(sourceRequest("b")).toCompletableFuture().get());
            assertEquals(0, a.handle().exportSource(sourceRequest("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).length());
            assertEquals("AA==", a.handle().exportModel(PluginModelWireTest.request("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).data());
            assertEquals(1, reads.get()); a.close(); denied.close();
            a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }
    @Test void sourceTransfersHaveAnAggregateBudgetEvenForRepeatedSmallSourceReads() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read read) {
                reads.incrementAndGet(); return CompletableFuture.completedFuture(new PluginSourceExport.Chunk(read, 3, "AQID"));
            }
        };
        try (var registry = registry(sourceGrants(), (input, output) -> {
            activateExport(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            for (int i = 1; i <= 65; i++) {
                JsonFrames.write(output, PluginWire.request(i, "document.source", new PluginSourceExport.Read("a", 7, "source-1", 0, PluginSourceExport.MAX_CHUNK_BYTES)));
                var reply = JsonFrames.read(input).getAsJsonObject();
                if (i <= 64) assertTrue(reply.has("result")); else assertTrue(reply.get("failed").getAsBoolean());
            }
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[0]));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(0, hash)));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", host, () -> { }, sourceGrants()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(0, a.handle().exportSource(sourceRequest("a")).toCompletableFuture().get(4, TimeUnit.SECONDS).length());
            assertEquals(64, reads.get()); a.close(); a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void lateOrForeignSourceResponsesCannotCrossALeaseBoundary(boolean revoked) throws Exception {
        var entered = new CountDownLatch(1); var response = new CompletableFuture<PluginSourceExport.Chunk>();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read read) { entered.countDown(); return response; }
        };
        try (var registry = registry(sourceGrants(), (input, output) -> {
            activateExport(input, output); var operation = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.request(1, "document.source", new PluginSourceExport.Read("a", 7, "source-1", 0, 3)));
            assertTrue(JsonFrames.read(input).getAsJsonObject().get("failed").getAsBoolean());
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[0]));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(operation), new PluginStreamExport.Result(0, hash)));
        }, Duration.ofSeconds(4))) {
            var a = registry.registerDocument("test.plugin", "a", host, () -> { }, sourceGrants()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "b", host, () -> { }, sourceGrants()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var pending = a.handle().exportSource(sourceRequest("a")).toCompletableFuture();
            assertTrue(entered.await(2, TimeUnit.SECONDS)); if (revoked) a.close();
            response.complete(new PluginSourceExport.Chunk(new PluginSourceExport.Read(revoked ? "a" : "b", 7, "source-1", 0, 3), 3, "AQID"));
            if (revoked) assertThrows(ExecutionException.class, () -> pending.get(3, TimeUnit.SECONDS)); else assertEquals(0, pending.get(3, TimeUnit.SECONDS).length());
            assertFalse(b.handle().isStopped()); a.close(); b.close(); b.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
        }
    }
    @Test void hostConsentCannotAddAnUnsignedSourceGrant() throws Exception {
        var signed = new java.util.HashSet<>(sourceGrants()); signed.remove("content.source");
        try (var registry = registry(signed, (input, output) -> {
            activateExport(input, output); assertNull(JsonFrames.read(input));
        }, Duration.ofSeconds(3))) {
            var a = registry.registerDocument("test.plugin", "a", context(), () -> { }, sourceGrants()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> a.handle().exportSource(sourceRequest("a")).toCompletableFuture().get());
            assertFalse(a.handle().isStopped()); a.close(); a.handle().termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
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
            }, "file-provider-transport"); worker.setDaemon(true); worker.start();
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
