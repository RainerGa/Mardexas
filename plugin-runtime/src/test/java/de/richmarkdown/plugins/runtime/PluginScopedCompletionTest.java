/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Async forwarding must check the same live lease when a host operation completes. */
class PluginScopedCompletionTest {
    @Test void removalAndReplacementBothDiscardAllKindsOfLateHostResults() {
        for (boolean replacement : List.of(false, true)) {
            var old = new DeferredHost();
            var contexts = new ConcurrentHashMap<String, Supplier<PluginContext>>();
            contexts.put("doc", () -> old);
            var scoped = new ScopedPluginContext(contexts);
            var pending = begin(scoped);
            var fresh = new DeferredHost();
            if (replacement) contexts.put("doc", () -> fresh); else contexts.remove("doc");
            old.complete();
            assertDenied(pending);
            if (replacement) {
                var accepted = begin(scoped); fresh.complete();
                accepted.forEach(future -> assertDoesNotThrow(future::join));
            }
        }
    }

    @Test void disposalIsCheckedEvenBeforeTheRoutingEntryHasBeenRemoved() {
        var host = new DeferredHost();
        var revoked = new AtomicBoolean();
        var scoped = new ScopedPluginContext(Map.of("doc", () -> {
            if (revoked.get()) throw new IllegalStateException("Disposed lease");
            return host;
        }));
        var pending = begin(scoped); revoked.set(true); host.complete();
        for (var future : pending) {
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, future::join).getCause());
        }
    }

    @Test void liveCompletionAndOriginalHostFailureKeepTheirMeaning() {
        var host = new DeferredHost();
        var scoped = new ScopedPluginContext(Map.of("doc", () -> host));
        var pending = begin(scoped); host.complete();
        assertSame(host.read.join(), pending.get(0).join());
        assertSame(host.range.join(), pending.get(1).join());
        assertEquals(2L, pending.get(2).join()); assertNull(pending.get(3).join());
        var failed = new DeferredHost();
        var fault = new IllegalArgumentException("Host validation");
        var result = new ScopedPluginContext(Map.of("doc", () -> failed)).readDocument("doc");
        failed.read.completeExceptionally(fault);
        assertSame(fault, assertThrows(CompletionException.class, () -> result.toCompletableFuture().join()).getCause());
    }

    private static List<CompletableFuture<?>> begin(PluginContext context) {
        return List.of(context.readDocument("doc").toCompletableFuture(),
                context.readDocumentRange("doc", 0, 1).toCompletableFuture(),
                context.applyEdit(new DocumentEdit("doc", 1, List.of(new TextEdit(0, 1, "x")))).toCompletableFuture(),
                context.publishView(new PluginView("doc", 1, List.of(), List.of())).toCompletableFuture());
    }

    private static void assertDenied(List<CompletableFuture<?>> pending) {
        for (var future : pending) {
            assertInstanceOf(SecurityException.class, assertThrows(CompletionException.class, future::join).getCause());
        }
    }

    private static final class DeferredHost implements PluginContext {
        private final CompletableFuture<DocumentSnapshot> read = new CompletableFuture<>();
        private final CompletableFuture<DocumentSlice> range = new CompletableFuture<>();
        private final CompletableFuture<Long> edit = new CompletableFuture<>();
        private final CompletableFuture<Void> view = new CompletableFuture<>();
        @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return read; }
        @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) { return range; }
        @Override public CompletionStage<Long> applyEdit(DocumentEdit change) { return edit; }
        @Override public CompletionStage<Void> publishView(PluginView replacement) { return view; }
        void complete() {
            read.complete(new DocumentSnapshot("doc", 1, "private", false));
            range.complete(new DocumentSlice("doc", 1, 7, 0, "p", false));
            edit.complete(2L); view.complete(null);
        }
    }

    @Test void scopedV2ServicesFailClosedForMissingCapabilitiesAndRevokedDocuments() {
        var host = new DeferredHost();
        var contexts = new ConcurrentHashMap<String, Supplier<PluginContext>>();
        contexts.put("doc", () -> host);
        var scoped = new ScopedPluginContext(contexts);
        var query = new DocumentModelV2.Query("doc", 1);
        var page = new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72);
        var layout = new DocumentModelV2.Layout(page, List.of());
        var model = new DocumentModelV2.Model("", List.of(), 0, layout, List.of(), Map.of(), List.of(), List.of());
        var root = UiNode.leaf("label", UiNode.Kind.LABEL, "Text", "");
        var services = List.<java.util.function.Supplier<CompletionStage<?>>>of(
                () -> scoped.readDocumentCaret("doc"),
                () -> scoped.applyFormatting(new DocumentFormatting("doc", 1,
                        List.of(new DocumentFormatting.Span(0, 1, true, null, null, null)))),
                () -> scoped.applyParagraphFormatting(new DocumentParagraphFormatting("doc", 1,
                        List.of(new DocumentParagraphFormatting.Span(0, 1,
                                new DocumentParagraphFormatting.Style(2, null, null, null, null, null, null, null, null))))),
                () -> scoped.applyTableEdit(new DocumentTableEdit("doc", 1, 0, DocumentTableEdit.Operation.REMOVE, null)),
                () -> scoped.readTable(new DocumentPosition("doc", 1, 0)),
                () -> scoped.readStructure(new DocumentStructure.Query("doc", 1, 0, 1)),
                () -> scoped.workspace(new PluginWorkspace.Request("doc", PluginWorkspace.Operation.LIST, "", "", "", 0)),
                () -> scoped.automateWorkspace(new WorkspaceAutomation.Request("doc", WorkspaceAutomation.Operation.LIST,
                        null, 0, 0, List.of(), List.of(), "")),
                () -> scoped.executeHostCommand(new HostCommand("doc", "menu.selectAll", Map.of())),
                () -> scoped.readDocumentModel(query),
                () -> scoped.importDocumentModel(new DocumentModelV2.Transaction("doc", 1,
                        DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model)),
                () -> scoped.readFields(query),
                () -> scoped.editField(new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.REMOVE, 0, 1, null)),
                () -> scoped.readLayout(query),
                () -> scoped.editLayout(new DocumentModelV2.LayoutEdit(query, layout)),
                () -> scoped.readMetadata(query),
                () -> scoped.editMetadata(new DocumentModelV2.MetadataEdit(query, Map.of())),
                () -> scoped.readAnnotations(query),
                () -> scoped.editAnnotations(new DocumentModelV2.AnnotationsEdit(query, List.of())),
                () -> scoped.uploadImage(new DocumentImageStreamEdit("doc", 1, "upload", 0, 0,
                        "image/png", 1, "a".repeat(64), 0, "AA==", true)),
                () -> scoped.registerHooks(new EditorHooks.Registration("doc", List.of(), List.of(), java.util.Set.of(),
                        false, java.util.Set.of(), 100, EditorHooks.TimeoutPolicy.BLOCK)),
                () -> scoped.showInteractivePreview(new PluginRenderersV2.Preview("doc", 1, "view", "Preview", root)),
                () -> scoped.publishUiView(new UiView("doc", "view", "Title", UiView.Dock.RIGHT, true, root, List.of(), List.of())),
                () -> scoped.showDialog(new DialogSpec("doc", "dlg", "Title", root, "OK", "Cancel", 1000)),
                () -> scoped.replaceOverlays(new EditorOverlays("doc", 1, "layer", false, List.of())),
                () -> scoped.replaceWidgets(new EditorWidgetContribution("doc", 1, List.of())),
                () -> scoped.replaceFoldRanges(new EditorFoldRanges("doc", 1, List.of())));
        for (var service : services) {
            var error = assertThrows(CompletionException.class, () -> service.get().toCompletableFuture().join());
            assertInstanceOf(UnsupportedOperationException.class, error.getCause());
        }
        contexts.clear();
        for (var service : services) {
            var error = assertThrows(CompletionException.class, () -> service.get().toCompletableFuture().join());
            assertInstanceOf(SecurityException.class, error.getCause());
        }
    }

    @Test void legacyDocumentReadFallbackIsScopedToTheRegisteredDocument() {
        var host = new DeferredHost();
        var scoped = new ScopedPluginContext(Map.of("doc", () -> host));
        var pending = scoped.readDocumentV2("doc");
        host.complete();
        assertSame(host.read.join(), pending.toCompletableFuture().join());
        assertDenied(List.of(scoped.readDocumentV2("other").toCompletableFuture()));
    }

    @Test void runnerSerializesOneOutstandingServiceAndRejectsBadReplies() throws Exception {
        var stream = new java.io.ByteArrayOutputStream();
        var output = new PluginRunner.ProtocolOutput(stream);
        var pending = new ConcurrentHashMap<Long, CompletableFuture<com.google.gson.JsonElement>>();
        var busy = new java.util.concurrent.atomic.AtomicBoolean();
        var negotiated = new java.util.concurrent.atomic.AtomicReference<HostCapabilities>();
        var context = PluginRunner.context(output, pending, new java.util.concurrent.atomic.AtomicLong(),
                busy, negotiated);
        assertThrows(NullPointerException.class, context::capabilities);
        assertThrows(CompletionException.class, () -> context.readDocument("doc").toCompletableFuture().join());
        assertTrue(pending.isEmpty());
        busy.set(true);
        var range = context.readDocumentRange("doc", 2, 4);
        assertThrows(CompletionException.class, () -> context.readSession("key").toCompletableFuture().join());
        var request = JsonFrames.read(new java.io.ByteArrayInputStream(stream.toByteArray())).getAsJsonObject();
        assertEquals("document.readRange", request.get("method").getAsString());
        assertEquals("doc", request.getAsJsonObject("argument").get("documentId").getAsString());
        assertEquals(2, request.getAsJsonObject("argument").get("start").getAsInt());
        assertEquals(4, request.getAsJsonObject("argument").get("end").getAsInt());
        var slice = new DocumentSlice("doc", 3, 4, 2, "ab", false);
        pending.remove(1L).complete(PluginWire.JSON.toJsonTree(slice));
        assertEquals(slice, range.toCompletableFuture().join());
        var caret = context.readDocumentCaret("doc");
        pending.remove(2L).complete(PluginWire.JSON.toJsonTree(new DocumentCaret("doc", 3, 2)));
        assertEquals(new DocumentCaret("doc", 3, 2), caret.toCompletableFuture().join());
        var malformed = context.readDocumentCaret("doc");
        pending.remove(3L).complete(com.google.gson.JsonParser.parseString(
                "{\"documentId\":\"doc\",\"revision\":3,\"position\":-1}"));
        assertThrows(CompletionException.class, () -> malformed.toCompletableFuture().join());
        var block = new PluginStreamExport.Write("doc", 3, "export", 0, "AQ==");
        var write = context.writeExportChunk(block);
        pending.remove(4L).complete(new com.google.gson.JsonPrimitive(2));
        assertThrows(CompletionException.class, () -> write.toCompletableFuture().join());
        var accepted = context.writeExportChunk(block);
        pending.remove(5L).complete(new com.google.gson.JsonPrimitive(1));
        assertEquals(1, accepted.toCompletableFuture().join());
        var session = context.readSession("key");
        var data = new PluginSessionData("key", 1, "saved");
        pending.remove(6L).complete(PluginWire.JSON.toJsonTree(data));
        assertEquals(data, session.toCompletableFuture().join());
        var snapshot = context.readDocument("doc");
        var document = new DocumentSnapshot("doc", 3, "text", false);
        pending.remove(7L).complete(PluginWire.JSON.toJsonTree(document));
        assertEquals(document, snapshot.toCompletableFuture().join());
        var closed = java.io.OutputStream.nullOutputStream();
        closed.close();
        var broken = new PluginRunner.ProtocolOutput(closed);
        var rejected = PluginRunner.context(broken, pending, new java.util.concurrent.atomic.AtomicLong(),
                busy, negotiated);
        assertTrue(pending.isEmpty());
        var failure = assertThrows(CompletionException.class, () -> rejected.readDocument("doc").toCompletableFuture().join());
        assertInstanceOf(java.io.IOException.class, failure.getCause());
        assertTrue(pending.isEmpty());
    }

    @Test void runnerRequiresAllKernelLimitsBeforeStartup(@org.junit.jupiter.api.io.TempDir java.nio.file.Path limits)
            throws java.io.IOException {
        var settings = Map.of("memory.max", "536870912", "pids.max", "64", "cpu.max", "1000 5000", "cpu.weight", "1");
        for (var entry : settings.entrySet()) {
            java.nio.file.Files.writeString(limits.resolve(entry.getKey()), entry.getValue());
        }
        PluginRunner.verifyLimits(limits);
        for (var entry : Map.of("memory.max", "536870913", "pids.max", "65", "cpu.max", "1001 5000",
                "cpu.weight", "2").entrySet()) {
            var file = limits.resolve(entry.getKey());
            java.nio.file.Files.writeString(file, entry.getValue());
            assertThrows(SecurityException.class, () -> PluginRunner.verifyLimits(limits), entry.getKey());
            java.nio.file.Files.writeString(file, settings.get(entry.getKey()));
        }
        java.nio.file.Files.delete(limits.resolve("memory.max"));
        assertThrows(java.io.IOException.class, () -> PluginRunner.verifyLimits(limits));
    }

    @Test void runnerOnlyAcceptsChunksForTheOutstandingSourceOrResourceRequest() {
        var pending = new ConcurrentHashMap<Long, CompletableFuture<com.google.gson.JsonElement>>();
        var context = PluginRunner.context(new PluginRunner.ProtocolOutput(java.io.OutputStream.nullOutputStream()),
                pending, new java.util.concurrent.atomic.AtomicLong(), new AtomicBoolean(true),
                new java.util.concurrent.atomic.AtomicReference<>());
        var source = new PluginSourceExport.Read("doc", 7, "export", 0, 3);
        var sourceChunk = new PluginSourceExport.Chunk(source, 3, "AQID");
        var fromSource = context.readExportSource(source);
        pending.remove(1L).complete(PluginWire.JSON.toJsonTree(sourceChunk));
        assertEquals(sourceChunk, fromSource.toCompletableFuture().join());
        var wrongSource = context.readExportSource(new PluginSourceExport.Read("doc", 8, "export", 0, 3));
        pending.remove(2L).complete(PluginWire.JSON.toJsonTree(sourceChunk));
        assertInstanceOf(java.io.IOException.class,
                assertThrows(CompletionException.class, () -> wrongSource.toCompletableFuture().join()).getCause());

        var resource = new PluginResources.Read("doc", 7, "export", "image-1", 0, 3);
        var chunk = new PluginResources.Chunk(resource, 3, "image/png", "AQID");
        var fromResource = context.readExportResource(resource);
        pending.remove(3L).complete(PluginWire.JSON.toJsonTree(chunk));
        assertEquals(chunk, fromResource.toCompletableFuture().join());
        var wrongResource = context.readExportResource(new PluginResources.Read("doc", 7, "export", "image-2", 0, 3));
        pending.remove(4L).complete(PluginWire.JSON.toJsonTree(chunk));
        assertInstanceOf(java.io.IOException.class,
                assertThrows(CompletionException.class, () -> wrongResource.toCompletableFuture().join()).getCause());
        var malformed = context.readExportResource(resource);
        pending.remove(5L).complete(new com.google.gson.JsonObject());
        assertInstanceOf(java.io.IOException.class,
                assertThrows(CompletionException.class, () -> malformed.toCompletableFuture().join()).getCause());
        assertTrue(pending.isEmpty());
    }

    private static final class RunnerProtocol {
        final java.io.ByteArrayOutputStream stream = new java.io.ByteArrayOutputStream();
        final ConcurrentHashMap<Long, CompletableFuture<com.google.gson.JsonElement>> pending = new ConcurrentHashMap<>();
        final PluginContextV2 context = PluginRunner.context(new PluginRunner.ProtocolOutput(stream), pending,
                new java.util.concurrent.atomic.AtomicLong(), new AtomicBoolean(true),
                new java.util.concurrent.atomic.AtomicReference<>());

        <T> void reply(String method, CompletionStage<T> call, T result) throws Exception {
            var request = JsonFrames.read(new java.io.ByteArrayInputStream(stream.toByteArray())).getAsJsonObject();
            stream.reset();
            assertEquals(method, request.get("method").getAsString());
            assertEquals(1, pending.size());
            var response = pending.remove(PluginWire.id(request));
            assertNotNull(response);
            response.complete(PluginWire.JSON.toJsonTree(result));
            assertEquals(result, call.toCompletableFuture().join());
        }
    }

    @Test void runnerDecodesSettingsAndServicesAndAcknowledgesAsyncRequests() throws Exception {
        var protocol = new RunnerProtocol();
        var context = protocol.context;
        var session = new PluginSessionData("key", 1, "saved");
        protocol.reply("session.write", context.writeSession(session), session);
        var settings = new PluginSettings.Snapshot(1, Map.of("name", "value"));
        protocol.reply("settings.read", context.readSettings(), settings);
        protocol.reply("settings.write", context.writeSettings(new PluginSettings.Update(0, settings.values())), settings);
        var request = new PluginExternalServices.HttpRequest("doc", "https://example.org", "POST", "application/json", "AQ==");
        protocol.reply("net.http", context.http(request), new PluginExternalServices.HttpResult(200, Map.of(), "AQ=="));
        protocol.reply("net.http.configuration", context.httpConfiguration("doc"), "api");
        protocol.reply("net.http.configuration.details", context.httpConfigurationDetails("doc"),
                new PluginExternalServices.HttpConfiguration("api", "generation"));
        var async = new PluginExternalServices.AsyncHttpRequest("doc", "req", "AQ==");
        protocol.reply("net.http.async", context.submitHttp(async), null);
        protocol.reply("net.http.async.configured", context.submitConfiguredHttp(
                new PluginExternalServices.ConfiguredHttpRequest(async, "generation")), null);
        protocol.reply("net.http.cancel", context.cancelHttp(new PluginExternalServices.HttpCancellation("doc", "req")), null);
        protocol.reply("ipc.register", context.registerServices(
                new PluginExternalServices.Registration("doc", java.util.Set.of("lookup"))), null);
        var call = new PluginExternalServices.Call("doc", "target", "lookup", Map.of("key", "value"));
        protocol.reply("ipc.call", context.callService(call), new PluginExternalServices.Reply(call.values()));
    }

    @Test void runnerRoutesDocumentRequestsAndPreservesTypedResponses() throws Exception {
        var protocol = new RunnerProtocol();
        var context = protocol.context;
        var position = new DocumentPosition("doc", 1, 0);
        var table = new DocumentTable.Snapshot("doc", 1, 0, 0, 0, null, false);
        protocol.reply("document.table", context.readTable(position), table);
        protocol.reply("document.richTable", context.readRichTable(position), table);
        protocol.reply("document.objects", context.readObjects(new DocumentObjects.Query("doc", 1, 0, 1)),
                new DocumentObjects("doc", 1, 1, 0, 1, false, false, List.of()));
        var paragraph = new DocumentStructure.Paragraph(0, 0, 0, DocumentParagraphFormatting.Alignment.LEFT,
                DocumentParagraphFormatting.ListStyle.NONE, 0, 1, false, false, 0, 0);
        protocol.reply("document.structure", context.readStructure(new DocumentStructure.Query("doc", 1, 0, 1)),
                new DocumentStructure("doc", 1, 0, 0, 0, false, true, List.of(paragraph)));
        var command = new DocumentCommand("doc", 1, DocumentCommand.Kind.SELECT_ALL, 0, 0);
        protocol.reply("document.command", context.executeDocumentCommand(command), new DocumentCommand.Result("doc", 1, true));
        protocol.reply("document.edit", context.applyEdit(new DocumentEdit("doc", 1, List.of(new TextEdit(0, 0, "x")))), 2L);
        protocol.reply("document.links", context.applyLinks(new DocumentLinks("doc", 1,
                List.of(new DocumentLinks.Span(0, 1, "https://example.org")))), 2L);
        protocol.reply("document.blocks", context.applyBlockEdit(new DocumentBlockEdit("doc", 1, 0, 0, "@Name")), 2L);
        protocol.reply("document.images", context.applyImageEdit(new DocumentImageEdit("doc", 1, 0, 0,
                new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="))), 2L);
        protocol.reply("document.format", context.applyFormatting(new DocumentFormatting("doc", 1,
                List.of(new DocumentFormatting.Span(0, 1, true, null, null, null)))), 2L);
        protocol.reply("document.paragraphs", context.applyParagraphFormatting(new DocumentParagraphFormatting("doc", 1,
                List.of(new DocumentParagraphFormatting.Span(0, 1,
                        new DocumentParagraphFormatting.Style(2, null, null, null, null, null, null, null, null))))), 2L);
        protocol.reply("document.tables", context.applyTableEdit(new DocumentTableEdit("doc", 1, 0,
                DocumentTableEdit.Operation.REMOVE, null)), 2L);
        protocol.reply("views", context.publishView(new PluginView("doc", 1, List.of(), List.of())), null);
    }

    @Test void runnerExchangesWorkspaceAndLiveModelRequestsWithTheHost() throws Exception {
        var protocol = new RunnerProtocol();
        var context = protocol.context;
        var query = new DocumentModelV2.Query("doc", 1);
        var page = new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72);
        var layout = new DocumentModelV2.Layout(page, List.of());
        var model = new DocumentModelV2.Model("", List.of(), 0, layout, List.of(), Map.of(), List.of(), List.of());
        protocol.reply("workspace.request", context.workspace(new PluginWorkspace.Request("doc",
                PluginWorkspace.Operation.LIST, "", "", "", 0)), new PluginWorkspace.Result(List.of(), "", "", 0, true));
        protocol.reply("workspace.automation", context.automateWorkspace(new WorkspaceAutomation.Request("doc",
                WorkspaceAutomation.Operation.LIST, null, 0, 0, List.of(), List.of(), "")),
                new WorkspaceAutomation.Result(List.of(), null, null, ""));
        protocol.reply("host.command", context.executeHostCommand(new HostCommand("doc", "menu.selectAll", Map.of())), true);
        protocol.reply("document.model.read", context.readDocumentModel(query), new DocumentModelV2.Snapshot("doc", 1, model));
        protocol.reply("document.model.write", context.importDocumentModel(new DocumentModelV2.Transaction("doc", 1,
                DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model)), 2L);
        protocol.reply("document.fields.read", context.readFields(query), List.of());
        protocol.reply("document.fields.write", context.editField(
                new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.REMOVE, 0, 1, null)), 2L);
        protocol.reply("document.layout.read", context.readLayout(query), layout);
        protocol.reply("document.layout.write", context.editLayout(new DocumentModelV2.LayoutEdit(query, layout)), 2L);
        protocol.reply("document.metadata.read", context.readMetadata(query), Map.of("name", "value"));
        protocol.reply("document.metadata.write", context.editMetadata(new DocumentModelV2.MetadataEdit(query, Map.of())), 2L);
        protocol.reply("document.annotations.read", context.readAnnotations(query), List.of());
        protocol.reply("document.annotations.write", context.editAnnotations(new DocumentModelV2.AnnotationsEdit(query, List.of())), 2L);
        protocol.reply("document.image.stream", context.uploadImage(new DocumentImageStreamEdit("doc", 1, "upload", 0, 0,
                "image/png", 1, "a".repeat(64), 0, "AA==", true)), 2L);
    }

    @Test void runnerRoutesEditorHooksAndPresentationRequests() throws Exception {
        var protocol = new RunnerProtocol();
        var context = protocol.context;
        var root = UiNode.leaf("label", UiNode.Kind.LABEL, "Text", "");
        protocol.reply("editor.hooks", context.registerHooks(new EditorHooks.Registration("doc", List.of(), List.of(),
                java.util.Set.of(), false, java.util.Set.of(), 100, EditorHooks.TimeoutPolicy.BLOCK)), null);
        protocol.reply("preview.interactive", context.showInteractivePreview(
                new PluginRenderersV2.Preview("doc", 1, "view", "Preview", root)), null);
        protocol.reply("ui.panels", context.publishUiView(
                new UiView("doc", "view", "Title", UiView.Dock.RIGHT, true, root, List.of(), List.of())), null);
        protocol.reply("ui.dialogs", context.showDialog(new DialogSpec("doc", "dlg", "Title", root, "OK", "Cancel", 1000)),
                new DialogResult(false, Map.of()));
        protocol.reply("editor.overlays", context.replaceOverlays(new EditorOverlays("doc", 1, "layer", false, List.of())), null);
        protocol.reply("editor.widgets", context.replaceWidgets(new EditorWidgetContribution("doc", 1, List.of())), null);
        protocol.reply("editor.folding", context.replaceFoldRanges(new EditorFoldRanges("doc", 1, List.of())), null);
    }

    private static com.google.gson.JsonObject dispatch(Plugin plugin, HostCapabilities capabilities,
            String method, Object argument) throws Exception {
        var protocol = new RunnerProtocol();
        var busy = new AtomicBoolean(true);
        var request = PluginWire.request(7, method, argument);
        PluginRunner.dispatch(plugin, protocol.context, capabilities, request, method, 7, busy,
                new PluginRunner.ProtocolOutput(protocol.stream));
        assertFalse(busy.get());
        var reply = JsonFrames.read(new java.io.ByteArrayInputStream(protocol.stream.toByteArray())).getAsJsonObject();
        assertEquals(7, PluginWire.id(reply));
        return reply;
    }

    @Test void runnerRepliesWithContributionsAndTypedResultsOrReportsCallbackFailure() throws Exception {
        var capabilities = new HostCapabilities(2, 1, java.util.Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        var plugin = new PluginV2() {
            @Override public CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities host) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<Void> execute(PluginCommand command) {
                return CompletableFuture.failedFuture(new IllegalStateException("Command denied"));
            }
            @Override public void close() { }
        };
        assertEquals(PluginWire.response(7, plugin.contributions()), dispatch(plugin, capabilities, "activate", capabilities));
        assertEquals(PluginWire.response(7, plugin.fileFormats()), dispatch(plugin, capabilities, "file.formats", null));
        assertEquals(PluginWire.response(7, plugin.renderers()), dispatch(plugin, capabilities, "renderers", null));
        var hook = new EditorHooks.Request("doc", 1, "host", "ENTER", 0, "abc");
        assertEquals(PluginWire.response(7, EditorHooks.Result.declined()), dispatch(plugin, capabilities, "editor.hook", hook));
        var rendered = new PluginRenderersV2.Request("doc", 1, "preview", PluginRenderers.Kind.PREVIEW, "# Title");
        assertEquals(PluginWire.response(7, new PluginRenderersV2.Result(false, List.of())),
                dispatch(plugin, capabilities, "render.v2", rendered));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "execute", new PluginCommand("probe", "doc")));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "file.convert", new PluginFileFormats.Request(
                "doc", "literal", PluginFileFormats.Direction.IMPORT, "hello")));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "file.binary", new PluginBinaryFiles.Request(
                "doc", "literal", PluginFileFormats.Direction.IMPORT, "", "/wA=")));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "render", Map.of()));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "render.document", Map.of()));
        var failure = dispatch(new PluginV2SandboxTest.BrokenActivation(), capabilities, "activate", capabilities);
        assertTrue(failure.get("failed").getAsBoolean());
        assertTrue(failure.get("diagnostic").getAsString().contains("BrokenActivation"));
    }

    @Test void runnerAcknowledgesEventsAfterThePluginCallback() throws Exception {
        var plugin = new FixturePluginV2();
        var capabilities = new HostCapabilities(2, 1, java.util.Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        var success = PluginWire.response(7, true);
        assertEquals(success, dispatch(plugin, capabilities, "ui.show", "doc"));
        assertEquals(success, dispatch(plugin, capabilities, "ui.event", new UiEvent("doc", "view", "button", "click", Map.of())));
        assertEquals(success, dispatch(plugin, capabilities, "widget.action", new WidgetActionEvent("doc", 1, "check", true)));
        assertEquals(success, dispatch(plugin, capabilities, "document.event", new DocumentEvent("doc", 1, DocumentEvent.Kind.OPENED, false)));
        assertEquals(success, dispatch(plugin, capabilities, "document.event.v2",
                new DocumentEventV2("doc", 1, DocumentEventV2.Kind.OPENED, List.of(), 0, 0, 0)));
        assertEquals(success, dispatch(plugin, capabilities, "net.http.result",
                new PluginExternalServices.AsyncHttpResult("doc", "req", null, "timeout")));
        assertEquals(PluginWire.failure(7), dispatch(plugin, capabilities, "service.call",
                new PluginExternalServices.Invocation("doc", "caller", "lookup", Map.of())));
    }

    @Test void runnerDeliversLegacyConversionsAndRenderingsWithTheirOriginalPayloads() throws Exception {
        var plugin = new FixturePlugin();
        assertEquals(PluginWire.response(7, plugin.contributions()), dispatch(plugin, null, "activate", null));
        var conversion = new PluginFileFormats.Request("doc", "literal", PluginFileFormats.Direction.IMPORT, "Grüße");
        assertEquals(PluginWire.response(7, new PluginFileFormats.Content("I:Grüße")),
                dispatch(plugin, null, "file.convert", conversion));
        var binary = new PluginBinaryFiles.Request("doc", "literal", PluginFileFormats.Direction.IMPORT, "", "/wA=");
        assertEquals(PluginWire.response(7, plugin.convertBinaryFile(binary).toCompletableFuture().join()),
                dispatch(plugin, null, "file.binary", binary));
        var rendering = new PluginRenderers.Request("doc", 1, "preview", PluginRenderers.Kind.PREVIEW, "# Title");
        assertEquals(PluginWire.response(7, plugin.render(rendering).toCompletableFuture().join()),
                dispatch(plugin, null, "render", rendering));
        assertEquals(PluginWire.response(7, plugin.renderDocument(rendering).toCompletableFuture().join()),
                dispatch(plugin, null, "render.document", rendering));
    }

    @Test void runnerDistinguishesExportFormatsAndReturnsTheRefreshedFieldValue() throws Exception {
        var capabilities = new HostCapabilities(2, 1, java.util.Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        var plugin = new FixturePluginV2();
        var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "Name", "", "", "value", "provider", "name", "{}");
        assertEquals(PluginWire.response(7, "value"), dispatch(plugin, capabilities, "field.refresh",
                new DocumentModelV2.RefreshRequest("doc", field)));
        var model = PluginModelWireTest.request("doc");
        var fields = new PluginFieldModelExport.Request(model, List.of());
        var resources = PluginModelWireTest.resourceRequest("doc");
        var source = new PluginSourceExport.Export("doc", 7, "literal", "export", 3, "a".repeat(64), List.of());
        var unsupported = PluginWire.failure(7);
        assertEquals(unsupported, dispatch(plugin, capabilities, "file.model", model));
        assertEquals(unsupported, dispatch(plugin, capabilities, "file.model.fields", fields));
        assertEquals(unsupported, dispatch(plugin, capabilities, "file.resources", resources));
        assertEquals(unsupported, dispatch(plugin, capabilities, "file.stream", resources));
        assertEquals(unsupported, dispatch(plugin, capabilities, "file.source", source));
    }

}
