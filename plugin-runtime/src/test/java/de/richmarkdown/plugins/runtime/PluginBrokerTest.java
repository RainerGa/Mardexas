/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonObject;
import de.richmarkdown.plugins.*;
import java.io.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Attacks the broker directly, bypassing the cooperative runner deliberately. */
class PluginBrokerTest {
    @TempDir Path temporary;

    private PluginRegistry registry(TestPackages fixture, SandboxLauncher launcher) throws Exception {
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        return new PluginRegistry(store, fixture.policy, launcher, event -> { }, Duration.ofSeconds(2));
    }

    private static PluginContext inaccessible(AtomicInteger calls) {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("Unauthorized host read"));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("Unauthorized host mutation"));
            }
        };
    }

    @Test void validatesServicesEvenWhenSentDuringActivation() throws Exception {
        var fixture = new TestPackages();
        var calls = new AtomicInteger();
        var denied = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (var request : List.of(PluginWire.request(1, "document.read", "foreign"),
                    PluginWire.request(2, "filesystem.read", "/etc/passwd"), editRequest(3, "doc", "0.5"),
                    editRequest(4, "foreign", "0"))) {
                JsonFrames.write(output, request);
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
                denied.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), inaccessible(calls), () -> { })
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(4, denied.get());
            assertEquals(0, calls.get());
        }
    }

    @Test void killsServiceFloodAndInvalidatesHostCapability() throws Exception {
        var fixture = new TestPackages();
        var calls = new AtomicInteger();
        var revoked = new AtomicBoolean();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            JsonFrames.read(input);
            for (int i = 1; i <= 65; i++) {
                JsonFrames.write(output, PluginWire.request(i, "document.read", "foreign"));
                if (i <= 64) assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
            }
        }))) {
            assertThrows(ExecutionException.class, () -> registry.start("test.plugin", Set.of("doc"),
                    inaccessible(calls), () -> revoked.set(true)).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertTrue(revoked.get());
            assertEquals(0, calls.get());
        }
    }

    @Test void boundsHostReadResultsBeforeSerializationAndChecksReturnedScope() throws Exception {
        var fixture = new TestPackages();
        String large = "x".repeat(1024 * 1024);
        String escaped = "\u0001".repeat(DocumentSlice.MAX_TEXT_LENGTH);
        var reads = new AtomicInteger();
        var ranges = new AtomicInteger();
        var replies = new AtomicInteger();
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                int call = reads.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentSnapshot(call == 2 ? "foreign" : id, 9,
                        call == 1 ? large : escaped, false));
            }
            @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
                ranges.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentSlice(id, 9, large.length(), 0,
                        start == 0 ? escaped : "x", false));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            var requests = List.of(PluginWire.request(1, "document.read", "doc"), rangeRequest(2, "doc", 0, 65536),
                    rangeRequest(3, "doc", 65536, 65537), rangeRequest(4, "doc", 0, 65537),
                    rangeRequest(5, "foreign", 0, 0), PluginWire.request(6, "document.read", "doc"),
                    PluginWire.request(7, "document.read", "doc"));
            for (var request : requests) {
                JsonFrames.write(output, request);
                var response = JsonFrames.read(input).getAsJsonObject();
                long id = PluginWire.id(request);
                if (id == 2 || id == 7) {
                    assertEquals(escaped, response.getAsJsonObject("result").get("text").getAsString());
                } else assertTrue(response.has("failed"));
                replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), context, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(7, replies.get());
            assertEquals(3, reads.get());
            assertEquals(2, ranges.get());
        }
    }

    @Test void extendedFormattingRejectsCoercedTypesAndUnsafeStyleValuesBeforeCallingHost() throws Exception {
        var fixture = new TestPackages();
        var accepted = new AtomicInteger();
        var denied = new AtomicInteger();
        var style = new DocumentFormatting.Style("Noto Sans", 20.0, DocumentFormatting.Weight.MEDIUM, "#123456", null, "java");
        var formatting = new DocumentFormatting("doc", 9, List.of(new DocumentFormatting.Span(0, 5, null, true, null, null, style)));
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyFormatting(DocumentFormatting request) {
                if (request.spans().getFirst().style() == null) {
                    assertEquals(new DocumentFormatting("doc", 9, List.of(new DocumentFormatting.Span(0, 5, null, true, null, null))), request);
                } else assertEquals(formatting, request);
                accepted.incrementAndGet(); return CompletableFuture.completedFuture(10L);
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            long sequence = 0;
            for (String attack : List.of("sizeType", "weight", "color", "label", "sizeLimit", "extra")) {
                var argument = PluginWire.JSON.toJsonTree(formatting).getAsJsonObject();
                var attributes = argument.getAsJsonArray("spans").get(0).getAsJsonObject().getAsJsonObject("style");
                switch (attack) {
                    case "sizeType" -> attributes.addProperty("fontSize", "20");
                    case "weight" -> attributes.addProperty("weight", "UNKNOWN");
                    case "color" -> attributes.addProperty("foreground", "url(file:/secret)");
                    case "label" -> attributes.addProperty("fontFamily", "font\u202ename");
                    case "sizeLimit" -> attributes.addProperty("fontSize", 1000000);
                    case "extra" -> attributes.addProperty("url", "file:/secret");
                    default -> throw new AssertionError(attack);
                }
                JsonFrames.write(output, PluginWire.request(++sequence, "document.format", argument));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
                denied.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.request(++sequence, "document.format", formatting));
            assertEquals(10, JsonFrames.read(input).getAsJsonObject().get("result").getAsInt());
            var legacy = PluginWire.JSON.toJsonTree(formatting).getAsJsonObject();
            legacy.getAsJsonArray("spans").get(0).getAsJsonObject().remove("style");
            JsonFrames.write(output, PluginWire.request(++sequence, "document.format", legacy));
            assertEquals(10, JsonFrames.read(input).getAsJsonObject().get("result").getAsInt());
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), context, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(6, denied.get());
            assertEquals(2, accepted.get());
        }
    }

    @Test void paragraphRequestsCheckDocumentScopeAndStrictTypesBeforeHostInvocation() throws Exception {
        var fixture = new TestPackages();
        var accepted = new AtomicInteger();
        var formatting = new DocumentParagraphFormatting("doc", 9, List.of(new DocumentParagraphFormatting.Span(0, 5,
                new DocumentParagraphFormatting.Style(2, null, null, null, null, null, null, null, null))));
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyParagraphFormatting(DocumentParagraphFormatting request) {
                assertEquals(formatting, request); accepted.incrementAndGet(); return CompletableFuture.completedFuture(10L);
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            long sequence = 0;
            for (String attack : List.of("scope", "coercion", "extra")) {
                var json = PluginWire.JSON.toJsonTree(formatting).getAsJsonObject();
                switch (attack) {
                    case "scope" -> json.addProperty("documentId", "foreign");
                    case "coercion" -> json.getAsJsonArray("spans").get(0).getAsJsonObject().getAsJsonObject("style").addProperty("headingLevel", "2");
                    case "extra" -> json.addProperty("path", "file:/secret");
                    default -> throw new AssertionError(attack);
                }
                JsonFrames.write(output, PluginWire.request(++sequence, "document.paragraphs", json));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
            }
            JsonFrames.write(output, PluginWire.request(++sequence, "document.paragraphs", formatting));
            assertEquals(10, JsonFrames.read(input).getAsJsonObject().get("result").getAsLong());
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), context, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(1, accepted.get());
        }
    }

    @Test void structureServicesCheckScopeTypesGrantsAndHostResponseScope() throws Exception {
        var fixture = new TestPackages(); var accepted = new AtomicInteger();
        var position = new DocumentPosition("doc", 9, 0);
        var query = new DocumentStructure.Query("doc", 9, 0, 1);
        var table = new DocumentTable(List.of(List.of(new DocumentTable.Cell("text", DocumentTable.Alignment.LEFT))));
        var edit = new DocumentTableEdit("doc", 9, 0, DocumentTableEdit.Operation.INSERT, table);
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit request) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyTableEdit(DocumentTableEdit request) {
                assertEquals(edit, request); accepted.incrementAndGet(); return CompletableFuture.completedFuture(10L);
            }
            @Override public CompletionStage<DocumentTable.Snapshot> readTable(DocumentPosition request) {
                assertEquals(position, request); accepted.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentTable.Snapshot("foreign", 9, 0, 0, 0, null, false));
            }
            @Override public CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query request) {
                assertEquals(query, request); accepted.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentStructure("doc", 8, 0, 0, 0, false, false, List.of(
                        new DocumentStructure.Paragraph(0, 0, 0, DocumentParagraphFormatting.Alignment.LEFT,
                                DocumentParagraphFormatting.ListStyle.NONE, 0, 1, false, false, 0, 0))));
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject()); long sequence = 0;
            for (String method : List.of("document.tables", "document.table", "document.structure")) {
                Object value = method.equals("document.tables") ? edit : method.equals("document.table") ? position : query;
                for (String attack : List.of("scope", "type", "extra")) {
                    var json = PluginWire.JSON.toJsonTree(value).getAsJsonObject();
                    switch (attack) {
                        case "scope" -> json.addProperty("documentId", "foreign");
                        case "type" -> json.addProperty("revision", "9");
                        case "extra" -> json.addProperty("path", "file:/secret");
                        default -> throw new AssertionError(attack);
                    }
                    JsonFrames.write(output, PluginWire.request(++sequence, method, json));
                    assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
                }
                JsonFrames.write(output, PluginWire.request(++sequence, method, value));
                var response = JsonFrames.read(input).getAsJsonObject();
                if (method.equals("document.tables")) assertEquals(10, response.get("result").getAsLong());
                else assertTrue(response.has("failed"), "Reject host response with a different scope or revision");
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), context, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(3, accepted.get());
        }
    }

    @Test void structureAndTablesRequireTheirOwnManifestGrants() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "document.edit", "document.paragraphs", "commands")); var calls = new AtomicInteger();
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query query) { calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError()); }
            @Override public CompletionStage<DocumentTable.Snapshot> readTable(DocumentPosition query) { calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError()); }
            @Override public CompletionStage<Long> applyTableEdit(DocumentTableEdit edit) { calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError()); }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject()); long sequence = 0;
            for (String method : List.of("document.tables", "document.table", "document.structure")) {
                JsonFrames.write(output, PluginWire.request(++sequence, method, new DocumentPosition("doc", 1, 0)));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            registry.start("test.plugin", Set.of("doc"), context, () -> { })
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(0, calls.get());
        }
    }

    @Test void settingsBrokerChecksConsentActivationSchemaTypesAndRevisionConflicts() throws Exception {
        var fixture = new TestPackages();
        var replies = new AtomicInteger();
        var schema = new PluginSettings.Schema(List.of(new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER,
                "2", 1L, 10L, List.of())));
        var contributions = new PluginContributions(List.of(new PluginContributions.Command("settings", "Settings",
                Set.of(PluginContributions.Location.MENU))), List.of(), schema);
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.request(1, "settings.read", null));
            assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed"));
            JsonFrames.write(output, PluginWire.response(activation, contributions));
            long execute = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            long sequence = 1;
            for (String attack : List.of("scope", "revisionType", "valueType", "key", "bounds")) {
                var update = PluginWire.JSON.toJsonTree(new PluginSettings.Update(0, java.util.Map.of("count", "3"))).getAsJsonObject();
                switch (attack) {
                    case "scope" -> update.addProperty("pluginId", "foreign.plugin");
                    case "revisionType" -> update.addProperty("expectedRevision", "0");
                    case "valueType" -> update.getAsJsonObject("values").addProperty("count", 3);
                    case "key" -> update.getAsJsonObject("values").addProperty("foreign", "3");
                    case "bounds" -> update.getAsJsonObject("values").addProperty("count", "99");
                    default -> throw new AssertionError(attack);
                }
                JsonFrames.write(output, PluginWire.request(++sequence, "settings.write", update));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.request(++sequence, "settings.read", "foreign.plugin"));
            assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            JsonFrames.write(output, PluginWire.request(++sequence, "settings.read", null));
            var before = PluginWire.JSON.fromJson(JsonFrames.read(input).getAsJsonObject().get("result"), PluginSettings.Snapshot.class);
            assertEquals(0, before.revision()); assertEquals("2", before.values().get("count"));
            var replacement = new PluginSettings.Update(0, java.util.Map.of("count", "3"));
            JsonFrames.write(output, PluginWire.request(++sequence, "settings.write", replacement));
            assertEquals(1, JsonFrames.read(input).getAsJsonObject().getAsJsonObject("result").get("revision").getAsLong());
            JsonFrames.write(output, PluginWire.request(++sequence, "settings.write", replacement));
            assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            JsonFrames.write(output, PluginWire.response(execute, null));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> { }, Set.of("settings"))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("settings", "doc")).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(7, replies.get());
            assertEquals(new PluginSettings.Snapshot(1, java.util.Map.of("count", "3")),
                    handle.readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
            CompletionStage<PluginSettings.Snapshot> chained = handle.readSettings().thenCompose(snapshot ->
                    handle.writeSettings(new PluginSettings.Update(snapshot.revision(), snapshot.values())));
            for (int i = 0; i < 32; i++) {
                chained = chained.thenCompose(snapshot -> handle.readSettings());
            }
            var saved = chained.toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, saved.revision());
            boolean rateLimited = false;
            for (int i = 0; i < 64; i++) {
                try {
                    saved = handle.writeSettings(new PluginSettings.Update(saved.revision(), saved.values()))
                            .toCompletableFuture().get(2, TimeUnit.SECONDS);
                } catch (ExecutionException failure) {
                    assertInstanceOf(RejectedExecutionException.class, failure.getCause());
                    rateLimited = true;
                    break;
                }
            }
            assertTrue(rateLimited, "Excess writes must fail instead of accumulating disk work");
            assertEquals(saved, handle.readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
            handle.close();
            assertThrows(ExecutionException.class, () -> handle.readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
        }
    }

    @Test void cancelledQueuedSettingsReadReleasesAdmissionUnderFullBrokerLoad() throws Exception {
        var fixture = new TestPackages();
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        var registries = new java.util.ArrayList<PluginRegistry>();
        var handles = new java.util.ArrayList<PluginRegistry.Handle>();
        var operations = new java.util.ArrayList<CompletableFuture<Void>>();
        try {
            for (int index = 0; index < 4; index++) {
                var registry = registry(fixture, verified -> new Script((input, output) -> {
                    long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                    JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of(
                            new PluginContributions.Command("hold", "Hold", Set.of(PluginContributions.Location.MENU))))));
                    long execute = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                    entered.countDown(); release.await();
                    JsonFrames.write(output, PluginWire.response(execute, null));
                }));
                registries.add(registry);
                handles.add(registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> { }, Set.of("settings"))
                        .toCompletableFuture().get(4, TimeUnit.SECONDS));
            }
            for (var handle : handles) operations.add(handle.execute(new PluginCommand("hold", "doc")).toCompletableFuture());
            assertTrue(entered.await(1, TimeUnit.SECONDS), "All four broker workers must be occupied");
            var cancelled = handles.getFirst().readSettings().toCompletableFuture();
            assertFalse(cancelled.isDone(), "Read must wait behind the occupied broker workers");
            assertTrue(cancelled.cancel(false));
            release.countDown(); CompletableFuture.allOf(operations.toArray(CompletableFuture<?>[]::new)).get(4, TimeUnit.SECONDS);
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
                while (true) {
                    try {
                        assertEquals(0, handles.getFirst().readSettings().toCompletableFuture().get(1, TimeUnit.SECONDS).revision());
                        break;
                    } catch (ExecutionException busy) {
                        if (!(busy.getCause() instanceof RejectedExecutionException)) throw busy;
                        Thread.sleep(5);
                    }
                }
            });
            assertTrue(cancelled.isCancelled());
        } finally {
            release.countDown();
            for (var registry : registries) registry.close();
        }
    }

    @Test void settingsRequireExplicitHostConsentEvenForCorrectlySignedManifest() throws Exception {
        var fixture = new TestPackages();
        var denied = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of(
                    new PluginContributions.Command("settings", "Settings", Set.of(PluginContributions.Location.MENU))))));
            long execute = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.request(1, "settings.read", null));
            assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            JsonFrames.write(output, PluginWire.response(execute, null));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> { })
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> handle.readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> handle.writeSettings(new PluginSettings.Update(0, java.util.Map.of()))
                    .toCompletableFuture().get(2, TimeUnit.SECONDS));
            handle.execute(new PluginCommand("settings", "doc")).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(1, denied.get());
        }
    }

    private static JsonObject rangeRequest(long sequence, String id, int start, int end) {
        var argument = new JsonObject(); argument.addProperty("documentId", id);
        argument.addProperty("start", start); argument.addProperty("end", end);
        return PluginWire.request(sequence, "document.readRange", argument);
    }

    @Test void cancellationRevokesTheExactActivationAndReleasesItsProcess() throws Exception {
        var fixture = new TestPackages();
        var activated = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            JsonFrames.read(input); activated.countDown();
            new CountDownLatch(1).await();
        }))) {
            var activation = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()),
                    () -> revoked.set(true)).toCompletableFuture();
            assertTrue(activated.await(3, TimeUnit.SECONDS));
            assertTrue(activation.cancel(false));
            assertTrue(revoked.get());
            assertTrue(activation.isCancelled());
        }
    }

    @Test void enforcesProcessLimitAcrossRegistries() throws Exception {
        var fixture = new TestPackages();
        var registries = new java.util.ArrayList<PluginRegistry>();
        try {
            for (int i = 0; i < 5; i++) {
                var registry = registry(fixture, verified -> new Script((input, output) -> {
                    long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                    JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
                }));
                registries.add(registry);
                var activation = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> { });
                if (i < 4) assertNotNull(activation.toCompletableFuture().get(4, TimeUnit.SECONDS));
                else assertThrows(ExecutionException.class, () -> activation.toCompletableFuture().get(4, TimeUnit.SECONDS));
            }
        } finally { for (var registry : registries.reversed()) registry.close(); }
    }

    @Test void asynchronousCloseRevokesBeforeWaitingForOperatingSystemCleanup() throws Exception {
        var fixture = new TestPackages();
        var cleanupEntered = new CountDownLatch(1);
        var finishCleanup = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        var registry = registry(fixture, verified -> {
            var transport = new Script((input, output) -> {
                long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
                JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
            });
            return new SandboxProcess() {
                @Override public InputStream input() { return transport.input(); }
                @Override public OutputStream output() { return transport.output(); }
                @Override public void close() {
                    cleanupEntered.countDown();
                    try { assertTrue(finishCleanup.await(5, TimeUnit.SECONDS)); }
                    catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
                    finally { transport.close(); }
                }
            };
        });
        try {
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()),
                    () -> revoked.set(true)).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var cleanup = registry.closeAsync().toCompletableFuture();
            assertTrue(revoked.get());
            assertTrue(handle.isStopped());
            assertTrue(cleanupEntered.await(1, TimeUnit.SECONDS));
            assertFalse(cleanup.isDone(), "UI revocation must return while OS cleanup is still pending");
            finishCleanup.countDown();
            cleanup.get(2, TimeUnit.SECONDS);
            assertTrue(handle.termination().toCompletableFuture().isDone());
        } finally { finishCleanup.countDown(); registry.close(); }
    }

    @Test void closeDoesNotWaitForAnAdmittedLauncherAndAwaitsItsLateProcess() throws Exception {
        var fixture = new TestPackages();
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        var terminated = new AtomicBoolean();
        var registry = registry(fixture, verified -> {
            entered.countDown();
            try { if (!finish.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("Test launch timeout"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new java.io.IOException(interrupted); }
            return new SandboxProcess() {
                @Override public InputStream input() { return InputStream.nullInputStream(); }
                @Override public OutputStream output() { return OutputStream.nullOutputStream(); }
                @Override public void close() { terminated.set(true); }
            };
        });
        try {
            var activation = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> revoked.set(true));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var cleanup = assertTimeoutPreemptively(Duration.ofSeconds(1), registry::closeAsync).toCompletableFuture();
            assertFalse(cleanup.isDone(), "The admitted launch still owns its reserved slot");
            finish.countDown();
            assertThrows(java.util.concurrent.CancellationException.class, () -> activation.toCompletableFuture().get(3, TimeUnit.SECONDS));
            cleanup.get(3, TimeUnit.SECONDS);
            assertTrue(revoked.get());
            assertTrue(terminated.get());
            registry.closeAsync().toCompletableFuture().get(1, TimeUnit.SECONDS);
        } finally { finish.countDown(); registry.close(); }
    }

    @Test void pausesAndCoalescesLifecycleEventsWhileACommandIsBusy() throws Exception {
        var fixture = new TestPackages();
        var firstEvent = new CountDownLatch(1);
        var secondEvent = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var observed = new java.util.concurrent.CopyOnWriteArrayList<DocumentEvent>();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            var command = new PluginContributions.Command("hold", "Hold", Set.of(PluginContributions.Location.MENU));
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of(command))));
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                if (request.get("method").getAsString().equals("execute")) {
                    entered.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS));
                } else {
                    observed.add(PluginWire.JSON.fromJson(request.get("argument"), DocumentEvent.class));
                    if (observed.size() == 1) firstEvent.countDown(); else secondEvent.countDown();
                }
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(new AtomicInteger()), () -> { })
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertThrows(SecurityException.class, () -> handle.offerDocumentEvent(new DocumentEvent("foreign", 1,
                    DocumentEvent.Kind.CHANGED, false)));
            handle.pause();
            assertTrue(handle.isPaused());
            for (int revision = 1; revision <= 1000; revision++) {
                handle.offerDocumentEvent(new DocumentEvent("doc", revision, DocumentEvent.Kind.CHANGED, false));
            }
            handle.offerDocumentEvent(new DocumentEvent("doc", 1000, DocumentEvent.Kind.SAVED, false));
            handle.offerDocumentEvent(new DocumentEvent("doc", 1000, DocumentEvent.Kind.CHANGED, false));
            assertThrows(Exception.class, () -> handle.execute(new PluginCommand("hold", "doc")).toCompletableFuture().join());
            assertFalse(firstEvent.await(150, TimeUnit.MILLISECONDS));
            handle.resume();
            assertTrue(firstEvent.await(2, TimeUnit.SECONDS));
            assertEquals(1000, observed.getFirst().revision());
            assertEquals(DocumentEvent.Kind.SAVED, observed.getFirst().kind());
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                while (handle.isBusy()) Thread.sleep(1);
            });
            var hold = handle.execute(new PluginCommand("hold", "doc"));
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int revision = 1001; revision <= 2000; revision++) {
                handle.offerDocumentEvent(new DocumentEvent("doc", revision, DocumentEvent.Kind.CHANGED, true));
            }
            release.countDown(); hold.toCompletableFuture().get(2, TimeUnit.SECONDS);
            assertTrue(secondEvent.await(2, TimeUnit.SECONDS));
            assertEquals(2, observed.size());
            assertEquals(2000, observed.getLast().revision());
            assertTrue(observed.getLast().readOnly());
        } finally { release.countDown(); }
    }

    @Test void typedCommandsCannotBypassManifestScopeOrStrictParsing() throws Exception {
        var fixture = new TestPackages(Set.of("document.selection"));
        var calls = new AtomicInteger();
        var denials = new AtomicInteger();
        var valid = new DocumentCommand("doc", 4, DocumentCommand.Kind.SELECT_RANGE, 0, 2);
        var extra = PluginWire.JSON.toJsonTree(valid).getAsJsonObject(); extra.addProperty("command", "menu.quit");
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Unexpected read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Unexpected edit"); }
            @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
                calls.incrementAndGet(); assertEquals(valid, command);
                return CompletableFuture.completedFuture(new DocumentCommand.Result("doc", 4, true));
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            long service = 0;
            for (var invalid : List.of(new DocumentCommand("doc", 4, DocumentCommand.Kind.UNDO, 0, 0),
                    new DocumentCommand("foreign", 4, DocumentCommand.Kind.SELECT_ALL, 0, 0), extra)) {
                JsonFrames.write(output, PluginWire.request(++service, "document.command", invalid));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denials.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.request(++service, "document.command", valid));
            var result = JsonFrames.read(input).getAsJsonObject(); assertFalse(result.has("failed"));
            assertEquals("doc", result.getAsJsonObject("result").get("documentId").getAsString());
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(3, denials.get()); assertEquals(1, calls.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void commandAcknowledgementsCannotChangeIdentityOrMoveRevisionBackwards() throws Exception {
        var fixture = new TestPackages(Set.of("document.selection"));
        var calls = new AtomicInteger();
        var denied = new AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Unexpected read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Unexpected edit"); }
            @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
                return CompletableFuture.completedFuture(calls.incrementAndGet() == 1
                        ? new DocumentCommand.Result("foreign", 4, true) : new DocumentCommand.Result("doc", 3, true));
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (int id = 1; id <= 2; id++) {
                JsonFrames.write(output, PluginWire.request(id, "document.command", new DocumentCommand("doc", 4,
                        DocumentCommand.Kind.SELECT_ALL, 0, 0)));
                assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, denied.get()); assertEquals(2, calls.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    private static List<JsonObject> contentRequests(String document) {
        return List.of(PluginWire.request(1, "document.links", new DocumentLinks(document, 4, List.of(new DocumentLinks.Span(0, 1, "https://example.org")))),
                PluginWire.request(2, "document.images", new DocumentImageEdit(document, 4, 0, 0, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="))),
                PluginWire.request(3, "document.blocks", new DocumentBlockEdit(document, 4, 0, 0, "@Name")));
    }

    private static PluginContext contentHost(AtomicInteger calls, long result) {
        return new PluginContext() {
            private CompletionStage<Long> accepted() { calls.incrementAndGet(); return CompletableFuture.completedFuture(result); }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Unexpected read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Unexpected edit"); }
            @Override public CompletionStage<Long> applyLinks(DocumentLinks links) {
                links.validateAgainst(new DocumentSnapshot("doc", 4, "a", false)); return accepted();
            }
            @Override public CompletionStage<Long> applyImageEdit(DocumentImageEdit edit) {
                edit.validateAgainst(new DocumentSnapshot("doc", 4, "a", false)); return accepted();
            }
            @Override public CompletionStage<Long> applyBlockEdit(DocumentBlockEdit edit) {
                edit.validateAgainst(new DocumentSnapshot("doc", 4, "a", false)); return accepted();
            }
        };
    }

    @Test void textAndFormattingManifestGrantsCannotAuthorizeRichContent() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "document.edit", "document.format"));
        var calls = new AtomicInteger(); var denied = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (var request : contentRequests("doc")) {
                JsonFrames.write(output, request); assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), contentHost(calls, 4), () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(3, denied.get()); assertEquals(0, calls.get()); handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void contentBrokerChecksScopeAndNestedPayloadBeforeCallingHost() throws Exception {
        var fixture = new TestPackages(Set.of("document.links", "document.images", "document.blocks"));
        var calls = new AtomicInteger(); var denied = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            long sequence = 0;
            for (var request : contentRequests("foreign")) {
                request.addProperty("id", ++sequence);
                JsonFrames.write(output, request); assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            }
            var malformed = contentRequests("doc").get(1);
            malformed.addProperty("id", ++sequence);
            malformed.getAsJsonObject("argument").getAsJsonObject("image").addProperty("url", "file:/secret");
            JsonFrames.write(output, malformed); assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            for (var request : contentRequests("doc")) {
                request.addProperty("id", ++sequence);
                JsonFrames.write(output, request); var response = JsonFrames.read(input).getAsJsonObject();
                assertFalse(response.has("failed")); assertEquals(4, response.get("result").getAsLong());
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), contentHost(calls, 4), () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(4, denied.get()); assertEquals(3, calls.get()); handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void contentAcknowledgementsCannotMoveRevisionBackwards() throws Exception {
        var fixture = new TestPackages(Set.of("document.links", "document.images", "document.blocks"));
        var calls = new AtomicInteger(); var denied = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activate = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (var request : contentRequests("doc")) {
                JsonFrames.write(output, request); assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); denied.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activate, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), contentHost(calls, 3), () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(3, denied.get()); assertEquals(3, calls.get()); handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void richTablesCannotSmuggleFormatOrLinkRightsThroughTheTableGrant() throws Exception {
        var fixture = new TestPackages(Set.of("document.tables"));
        var accepted = new AtomicInteger(); var replies = new AtomicInteger();
        var style = new DocumentFormatting.Span(0, 1, true, null, null, null);
        var link = new DocumentLinks.Span(0, 1, "https://example.org");
        var cells = List.of(new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT, List.of(style), List.of()),
                new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT, List.of(), List.of(link)),
                new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT, List.of(style), List.of(link)),
                new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT));
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyTableEdit(DocumentTableEdit edit) {
                accepted.incrementAndGet(); return CompletableFuture.completedFuture(3L);
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (int i = 0; i < cells.size(); i++) {
                var edit = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT, new DocumentTable(List.of(List.of(cells.get(i)))));
                JsonFrames.write(output, PluginWire.request(i + 1, "document.tables", edit));
                assertEquals(i < 3, JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(1, accepted.get()); assertEquals(4, replies.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void objectAndRichTableReadsValidateRequestsAndHostResponseScopes() throws Exception {
        var fixture = new TestPackages(Set.of("document.structure"));
        var objects = new AtomicInteger(); var tables = new AtomicInteger(); var replies = new AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError(); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError(); }
            @Override public CompletionStage<DocumentObjects> readObjects(DocumentObjects.Query query) {
                int call = objects.incrementAndGet();
                var entries = call == 3 ? List.of(new DocumentObjects.Entry(0, 1, DocumentObjects.Kind.IMAGE, -1, -1, "", false, "", false),
                        new DocumentObjects.Entry(1, 2, DocumentObjects.Kind.IMAGE, -1, -1, "", false, "", false)) : List.<DocumentObjects.Entry>of();
                return CompletableFuture.completedFuture(new DocumentObjects(call == 1 ? "foreign" : "doc", 3, 2, 0, 2, false, false, entries));
            }
            @Override public CompletionStage<DocumentTable.Snapshot> readRichTable(DocumentPosition query) {
                return CompletableFuture.completedFuture(new DocumentTable.Snapshot(tables.incrementAndGet() == 1 ? "foreign" : "doc", 3, 0, 0, 0, null, false));
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            var malformed = PluginWire.request(2, "document.objects", new DocumentObjects.Query("doc", 3, 0, 1));
            malformed.getAsJsonObject("argument").addProperty("limit", "1");
            var requests = List.of(PluginWire.request(1, "document.objects", new DocumentObjects.Query("foreign", 3, 0, 1)), malformed,
                    PluginWire.request(3, "document.objects", new DocumentObjects.Query("doc", 3, 0, 1)),
                    PluginWire.request(4, "document.objects", new DocumentObjects.Query("doc", 3, 0, 1)),
                    PluginWire.request(5, "document.objects", new DocumentObjects.Query("doc", 3, 0, 1)),
                    PluginWire.request(6, "document.richTable", new DocumentPosition("doc", 3, 0)),
                    PluginWire.request(7, "document.richTable", new DocumentPosition("doc", 3, 0)));
            for (var request : requests) {
                JsonFrames.write(output, request); long id = PluginWire.id(request);
                assertEquals(id != 4 && id != 7, JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(3, objects.get()); assertEquals(2, tables.get()); assertEquals(7, replies.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void objectAndRichTableReadsRequireTheStructureManifestGrant() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "document.images", "document.links", "document.blocks"));
        var calls = new AtomicInteger(); var replies = new AtomicInteger();
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            for (var request : List.of(PluginWire.request(1, "document.objects", new DocumentObjects.Query("doc", 3, 0, 1)),
                    PluginWire.request(2, "document.richTable", new DocumentPosition("doc", 3, 0)))) {
                JsonFrames.write(output, request); assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), inaccessible(calls), () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, replies.get()); assertEquals(0, calls.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void diagnosticViewsRejectForeignScopesCoercionsMarkupFieldsAndExcessElementsBeforeHost() throws Exception {
        var fixture = new TestPackages(Set.of("views"));
        var calls = new AtomicInteger(); var replies = new AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("No text grant"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("No edit grant"); }
            @Override public CompletionStage<Void> publishView(PluginView view) {
                calls.incrementAndGet();
                assertEquals("doc", view.documentId()); assertEquals(1, view.revision());
                assertEquals(256, view.diagnostics().size());
                assertTrue(view.diagnostics().getFirst().message().contains("<script>"));
                return CompletableFuture.completedFuture(null);
            }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            var diagnostic = new PluginView.Diagnostic(0, 0, PluginView.Severity.WARNING, "<script>literal</script>");
            var valid = PluginWire.JSON.toJsonTree(new PluginView("doc", 1,
                    java.util.Collections.nCopies(256, diagnostic), List.of())).getAsJsonObject();
            var foreign = valid.deepCopy(); foreign.addProperty("documentId", "foreign");
            var revision = valid.deepCopy(); revision.addProperty("revision", "1");
            var offset = valid.deepCopy(); offset.getAsJsonArray("diagnostics").get(0).getAsJsonObject().addProperty("start", "0");
            var renderer = valid.deepCopy(); renderer.getAsJsonArray("diagnostics").get(0).getAsJsonObject().addProperty("onClick", "execute");
            var excess = valid.deepCopy(); excess.getAsJsonArray("diagnostics").add(PluginWire.JSON.toJsonTree(diagnostic));
            var textBudget = valid.deepCopy();
            for (var element : textBudget.getAsJsonArray("diagnostics")) element.getAsJsonObject().addProperty("message", "x".repeat(512));
            for (int i = 0; i < 4; i++) textBudget.getAsJsonArray("panels").add(PluginWire.JSON.toJsonTree(new PluginView.Panel("Title", "x".repeat(16384))));
            long id = 0;
            for (var value : List.of(foreign, revision, offset, renderer, excess, textBudget, valid)) {
                JsonFrames.write(output, PluginWire.request(++id, "views", value));
                assertEquals(id != 7, JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            }
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(7, replies.get()); assertEquals(1, calls.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    @Test void selectionAndReadGrantsDoNotImplicitlyPermitDiagnosticPublication() throws Exception {
        var fixture = new TestPackages(Set.of("document.selection", "document.read"));
        var calls = new AtomicInteger(); var replies = new AtomicInteger();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { throw new AssertionError("Unexpected read"); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { throw new AssertionError("Unexpected edit"); }
            @Override public CompletionStage<Void> publishView(PluginView view) { calls.incrementAndGet(); return CompletableFuture.completedFuture(null); }
        };
        try (var registry = registry(fixture, verified -> new Script((input, output) -> {
            long activation = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.request(1, "views", new PluginView("doc", 1, List.of(), List.of())));
            assertTrue(JsonFrames.read(input).getAsJsonObject().has("failed")); replies.incrementAndGet();
            JsonFrames.write(output, PluginWire.response(activation, new PluginContributions(List.of())));
        }))) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(1, replies.get()); assertEquals(0, calls.get());
            handle.closeAsync().toCompletableFuture().get(2, TimeUnit.SECONDS);
        }
    }

    private static JsonObject editRequest(long id, String document, String start) {
        var edit = new JsonObject(); edit.addProperty("documentId", document); edit.addProperty("revision", 1);
        var change = new JsonObject(); change.addProperty("start", new java.math.BigDecimal(start));
        change.addProperty("end", 1); change.addProperty("text", "x");
        var changes = new com.google.gson.JsonArray(); changes.add(change); edit.add("changes", changes);
        return PluginWire.request(id, "document.edit", edit);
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
                catch (Exception ignored) { /* Host assertions verify protocol outcomes. */ }
            }, "adversarial-transport");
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
