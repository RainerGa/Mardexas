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

    private PluginRegistry callbackRegistry(Set<String> grants, ScriptBody body) throws Exception {
        return callbackRegistry(grants, Map.of(), body);
    }

    private PluginRegistry callbackRegistry(Set<String> grants, Map<String, Set<PluginServicePolicy.Endpoint>> endpoints,
            ScriptBody body) throws Exception {
        var fixture = new TestPackages(Set.of());
        var policy = new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), grants);
        var store = new PluginStore(temporary.resolve("callbacks"));
        var metadata = """
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":11,
                 "publisher":"test","entryPoint":"example.Tools","permissions":%s}
                """.formatted(PluginWire.JSON.toJson(grants));
        store.install(fixture.archive(metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8)), "test.plugin", policy);
        return new PluginRegistry(store, policy.withExternalServices(endpoints), _ -> new Script((input, output) -> {
            long id = PluginWire.id(JsonFrames.read(input).getAsJsonObject());
            JsonFrames.write(output, PluginWire.response(id, new PluginContributions(List.of())));
            body.run(input, output);
        }), _ -> { }, Duration.ofSeconds(4));
    }

    private static PluginRegistry.Handle startCallbacks(PluginRegistry registry, Set<String> grants) throws Exception {
        return registry.start("test.plugin", Set.of("doc"), context("doc", new AtomicInteger()), () -> { }, grants)
                .toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    private static com.google.gson.JsonObject service(InputStream input, OutputStream output, long id,
            String method, Object argument) throws IOException {
        JsonFrames.write(output, PluginWire.request(id, method, argument));
        return JsonFrames.read(input).getAsJsonObject();
    }

    @Test void v2LifecycleDeliversDeltasBeforeCloseAndIgnoresUnregisteredDocuments() throws Exception {
        var grants = Set.of("document.events.v2");
        var observed = new CopyOnWriteArrayList<DocumentEventV2>();
        try (var registry = callbackRegistry(grants, (input, output) -> {
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                observed.add(PluginV2Wire.read(request.get("argument"), DocumentEventV2.class));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        })) {
            var handle = startCallbacks(registry, grants);
            var opened = new DocumentEventV2("doc", 1, DocumentEventV2.Kind.OPENED, List.of(), 0, 0, 0);
            var changed = new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CHANGED,
                    List.of(new DocumentEventV2.TextDelta(1, 0, 1)), 2, 2, 2, 1);
            var closed = new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CLOSED, List.of(), 2, 2, 2);
            var foreign = new DocumentEventV2("other", 2, DocumentEventV2.Kind.CLOSED, List.of(), 0, 0, 0);
            handle.offerDocumentEventV2(foreign);
            handle.offerDocumentEventV2(opened);
            handle.offerDocumentEventV2(changed);
            handle.closeDocumentEventV2(closed).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(List.of(opened, changed, closed), observed);
            var denied = assertThrows(ExecutionException.class,
                    () -> handle.closeDocumentEventV2(foreign).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertInstanceOf(SecurityException.class, denied.getCause());
            handle.close();
            handle.closeDocumentEventV2(closed).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(List.of(opened, changed, closed), observed);
        }
    }

    @Test void terminalEventWaitsForPausedRunnerAndPreservesPendingDeltas() throws Exception {
        var grants = Set.of("document.events.v2");
        var observed = new CopyOnWriteArrayList<DocumentEventV2>();
        try (var registry = callbackRegistry(grants, (input, output) -> {
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                observed.add(PluginV2Wire.read(request.get("argument"), DocumentEventV2.class));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
            }
        })) {
            var handle = startCallbacks(registry, grants);
            var opened = new DocumentEventV2("doc", 1, DocumentEventV2.Kind.OPENED, List.of(), 0, 0, 0);
            var closed = new DocumentEventV2("doc", 1, DocumentEventV2.Kind.CLOSED, List.of(), 0, 0, 0);
            handle.pause();
            var terminal = handle.closeDocumentEventV2(closed).toCompletableFuture();
            assertFalse(terminal.isDone());
            handle.resume();
            terminal.get(4, TimeUnit.SECONDS);
            assertEquals(List.of(closed), observed);
            handle.pause();
            handle.offerDocumentEventV2(opened);
            var next = handle.closeDocumentEventV2(closed).toCompletableFuture();
            assertThrows(TimeoutException.class, () -> next.get(250, TimeUnit.MILLISECONDS));
            handle.resume();
            next.get(4, TimeUnit.SECONDS);
            assertEquals(List.of(closed, opened, closed), observed);
        }
    }

    @Test void v2CallbacksRespectDocumentScopePauseAndViewGeneration() throws Exception {
        var grants = Set.of("ui.panels", "editor.widgets", "editor.keyhooks", "editor.interactions",
                "document.lifecycle.hooks", "document.fields");
        var observed = new CopyOnWriteArrayList<String>();
        try (var registry = callbackRegistry(grants, (input, output) -> {
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                String method = request.get("method").getAsString();
                observed.add(method);
                Object value = switch (method) {
                    case "editor.hook" -> EditorHooks.Result.declined();
                    case "field.refresh" -> "updated";
                    default -> true;
                };
                JsonFrames.write(output, PluginWire.response(PluginWire.id(request), value));
            }
        })) {
            var handle = startCallbacks(registry, grants);
            var widget = new WidgetActionEvent("doc", 1, "check", true);
            var click = new UiEvent("doc", "view", "button", "click", Map.of());
            var foreign = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "value",
                    "other.plugin", "reference", "{}");
            assertInstanceOf(SecurityException.class, assertThrows(ExecutionException.class,
                    () -> handle.refreshField("doc", foreign).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(SecurityException.class, assertThrows(ExecutionException.class,
                    () -> handle.showView("other").toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(SecurityException.class, assertThrows(ExecutionException.class,
                    () -> handle.widgetAction(new WidgetActionEvent("other", 1, "check", true))
                            .toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(SecurityException.class, assertThrows(ExecutionException.class,
                    () -> handle.uiEvent(new UiEvent("other", "view", "button", "click", Map.of()))
                            .toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            handle.pause();
            assertInstanceOf(RejectedExecutionException.class, assertThrows(ExecutionException.class,
                    () -> handle.widgetAction(widget).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(RejectedExecutionException.class, assertThrows(ExecutionException.class,
                    () -> handle.uiEvent(click).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            handle.resume();
            handle.uiEvent(click, handle.generation() + 1).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertTrue(observed.isEmpty());
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.widgetAction(widget).toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.uiEvent(click).toCompletableFuture().get(4, TimeUnit.SECONDS);
            for (String kind : List.of("ENTER", "LINK", "WILL_SAVE")) {
                var request = new EditorHooks.Request("doc", 1, "host", kind, 0, "abc");
                assertEquals(EditorHooks.Result.declined(),
                        handle.editorHook(request).toCompletableFuture().get(4, TimeUnit.SECONDS));
            }
            var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "value",
                    "test.plugin", "reference", "{}");
            assertEquals("updated", handle.refreshField("doc", field).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertEquals(List.of("ui.show", "widget.action", "ui.event", "editor.hook", "editor.hook",
                    "editor.hook", "field.refresh"), observed);
        }
    }

    @Test void invalidCallbackResultsAndRejectedActionsLeaveTheRunnerAvailable() throws Exception {
        var grants = Set.of("editor.widgets", "ui.panels", "editor.keyhooks", "document.fields");
        try (var registry = callbackRegistry(grants, (input, output) -> {
            for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
                var request = frame.getAsJsonObject();
                long id = PluginWire.id(request);
                var response = switch (request.get("method").getAsString()) {
                    case "widget.action", "ui.event" -> PluginWire.failure(id);
                    case "editor.hook" -> PluginWire.response(id, "invalid");
                    case "field.refresh" -> PluginWire.response(id, "x".repeat(16385));
                    default -> PluginWire.response(id, true);
                };
                JsonFrames.write(output, response);
            }
        })) {
            var handle = startCallbacks(registry, grants);
            var widget = new WidgetActionEvent("doc", 1, "check", true);
            var click = new UiEvent("doc", "view", "button", "click", Map.of());
            var hook = new EditorHooks.Request("doc", 1, "host", "ENTER", 0, "abc");
            var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "value",
                    "test.plugin", "reference", "{}");
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class,
                    () -> handle.widgetAction(widget).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class,
                    () -> handle.uiEvent(click).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class,
                    () -> handle.editorHook(hook).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            assertInstanceOf(IllegalArgumentException.class, assertThrows(ExecutionException.class,
                    () -> handle.refreshField("doc", field).toCompletableFuture().get(4, TimeUnit.SECONDS)).getCause());
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(handle.isStopped());
        }
    }

    @Test void signedUiRevisionAppliesToNestedControlsAndDialogsStayWithinDocumentScope() throws Exception {
        var grants = Set.of("ui.panels", "ui.dialogs");
        var label = UiNode.leaf("text", UiNode.Kind.LABEL, "Title", "");
        var icon = new UiNode("icon", UiNode.Kind.ICON_BUTTON, "Save", "", true, true, false,
                0, 100, List.of("save"), List.of(), List.of(), List.of());
        var root = new UiNode("root", UiNode.Kind.VBOX, "", "", true, true, false,
                0, 100, List.of(), List.of(), List.of(), List.of(icon));
        var modern = new UiView("doc", "view", "Panel", UiView.Dock.RIGHT, false, root, List.of(), List.of());
        var scroll = new UiNode("scroll", UiNode.Kind.SCROLL, "", "", true, true, false,
                50, 100, List.of("limit"), List.of(), List.of(), List.of(label));
        var limited = new UiView("doc", "view", "Panel", UiView.Dock.RIGHT, false, scroll, List.of(), List.of());
        var allowed = new UiView("doc", "view", "Panel", UiView.Dock.RIGHT, false, label, List.of(), List.of());
        var dialog = new DialogSpec("doc", "dialog", "Title", label, "OK", "Cancel", 1000);
        var foreign = new DialogSpec("other", "dialog", "Title", label, "OK", "Cancel", 1000);
        var result = new DialogResult(true, Map.of("name", "Result"));
        var published = new CopyOnWriteArrayList<UiView>();
        var dialogs = new CopyOnWriteArrayList<DialogSpec>();
        var replies = new CopyOnWriteArrayList<com.google.gson.JsonObject>();
        class Host implements PluginContext, PluginUi {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.failedFuture(new SecurityException());
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return CompletableFuture.failedFuture(new SecurityException());
            }
            @Override public CompletionStage<Void> publishUiView(UiView view) {
                published.add(view);
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<DialogResult> showDialog(DialogSpec spec) {
                dialogs.add(spec);
                return CompletableFuture.completedFuture(result);
            }
        }
        try (var registry = callbackRegistry(grants, (input, output) -> {
            var request = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 1, "ui.panels", modern));
            replies.add(service(input, output, 2, "ui.panels", allowed));
            replies.add(service(input, output, 3, "ui.dialogs", foreign));
            replies.add(service(input, output, 4, "ui.dialogs", dialog));
            replies.add(service(input, output, 5, "ui.panels", limited));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(request), true));
        })) {
            var handle = registry.start("test.plugin", Set.of("doc"), new Host(), () -> { }, grants)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(List.of(allowed), published);
            assertEquals(List.of(dialog), dialogs);
            assertEquals(List.of(PluginWire.failure(1), PluginWire.response(2, true),
                    PluginWire.failure(3), PluginWire.response(4, result), PluginWire.failure(5)), replies);
        }
    }

    @Test void networkConfigurationUsesDocumentScopeAndRejectsAnObsoleteGeneration() throws Exception {
        var grants = Set.of("ui.panels", "net.http.async");
        var replies = new CopyOnWriteArrayList<com.google.gson.JsonObject>();
        var endpoint = new PluginServicePolicy.Endpoint("https://example.org", "/api");
        try (var registry = callbackRegistry(grants, Map.of("test.plugin", Set.of(endpoint)), (input, output) -> {
            var first = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 1, "net.http.configuration", "other"));
            replies.add(service(input, output, 2, "net.http.configuration.details", "other"));
            replies.add(service(input, output, 3, "net.http.configuration.details", "doc"));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(first), true));
            var second = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 4, "net.http.configuration", "doc"));
            replies.add(service(input, output, 5, "net.http.configuration.details", "doc"));
            replies.add(service(input, output, 6, "net.http.configuration.details", "doc"));
            var cancellation = new PluginExternalServices.HttpCancellation("doc", "missing");
            replies.add(service(input, output, 7, "net.http.cancel", cancellation));
            replies.add(service(input, output, 8, "net.http.cancel",
                    new PluginExternalServices.HttpCancellation("other", "missing")));
            var request = new PluginExternalServices.AsyncHttpRequest("doc", "stale", "e30=");
            replies.add(service(input, output, 9, "net.http.async.configured",
                    new PluginExternalServices.ConfiguredHttpRequest(request, "obsolete")));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(second), true));
        })) {
            var handle = startCallbacks(registry, grants);
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(List.of(PluginWire.failure(1), PluginWire.failure(2),
                    PluginWire.response(3, new PluginExternalServices.HttpConfiguration("", ""))), replies);
            registry.configureHttpEndpoint("test.plugin", "https://example.org/api", "secret");
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(PluginWire.response(4, ""), replies.get(3));
            var configuration = PluginV2Wire.read(replies.get(4).get("result"), PluginExternalServices.HttpConfiguration.class);
            assertEquals("", configuration.parameter());
            assertFalse(configuration.generation().isBlank());
            assertEquals(PluginWire.response(6, configuration), replies.get(5));
            assertEquals(PluginWire.response(7, true), replies.get(6));
            assertEquals(PluginWire.failure(8), replies.get(7));
            assertEquals(PluginWire.failure(9), replies.get(8));
        }
    }

    @Test void recyclingRejectsChangedFileFormatsAndRenderers() throws Exception {
        var format = new PluginFileFormats.Format("literal", "Literal", "txt", Set.of(PluginFileFormats.Direction.EXPORT));
        var provider = new PluginRenderers.Provider("preview", "Preview", PluginRenderers.Kind.PREVIEW, 0);
        for (boolean changeFormat : List.of(true, false)) {
            var grants = Set.of("file.export", "preview.render.v2", "document.read");
            var launches = new AtomicInteger();
            try (var registry = callbackRegistry(grants, (input, output) -> {
                boolean restarted = launches.incrementAndGet() > 1;
                var formats = JsonFrames.read(input).getAsJsonObject();
                var catalog = new PluginFileFormats.Catalog(restarted && changeFormat ? List.of() : List.of(format));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(formats), catalog));
                if (restarted && changeFormat) return;
                var renderers = JsonFrames.read(input).getAsJsonObject();
                var providers = new PluginRenderers.Catalog(restarted ? List.of() : List.of(provider));
                JsonFrames.write(output, PluginWire.response(PluginWire.id(renderers), providers));
                JsonFrames.read(input);
            })) {
                var handle = startCallbacks(registry, grants);
                assertEquals(List.of(format), handle.fileFormats().formats());
                assertEquals(List.of(provider), handle.renderers().providers());
                var error = assertThrows(ExecutionException.class,
                        () -> handle.restart().toCompletableFuture().get(4, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, error.getCause());
                assertEquals((changeFormat ? "File formats" : "Renderers") + " changed during recycling",
                        error.getCause().getMessage());
                assertEquals(2, launches.get());
                var stopped = assertThrows(CompletionException.class, () -> handle.restart().toCompletableFuture().join());
                assertInstanceOf(RejectedExecutionException.class, stopped.getCause());
            }
        }
    }

    @Test void workspaceAndPreviewCallbacksRequireTheRegisteredDocument() throws Exception {
        var grants = Set.of("workspace.files.read", "workspace.tabs", "workspace.automation",
                "preview.render.v2", "document.read");
        var list = new PluginWorkspace.Request("doc", PluginWorkspace.Operation.LIST_MARKDOWN, "project", "", "", 0);
        var read = new PluginWorkspace.Request("doc", PluginWorkspace.Operation.READ_FILE, "project", "a.md", "", 0);
        var foreign = new PluginWorkspace.Request("other", PluginWorkspace.Operation.OPEN_FILE, "project", "a.md", "", 0);
        var automation = new WorkspaceAutomation.Request("doc", WorkspaceAutomation.Operation.LIST,
                null, 0, 0, List.of(), List.of(), "");
        var other = new WorkspaceAutomation.Request("other", WorkspaceAutomation.Operation.LIST,
                null, 0, 0, List.of(), List.of(), "");
        var label = UiNode.leaf("text", UiNode.Kind.LABEL, "Title", "");
        var preview = new PluginRenderersV2.Preview("doc", 1, "view", "Preview", label);
        var denied = new PluginRenderersV2.Preview("other", 1, "view", "Preview", label);
        var files = new PluginWorkspace.Result(List.of(), "", "", 0, true);
        var tabs = new WorkspaceAutomation.Result(List.of(), null, null, "");
        var calls = new CopyOnWriteArrayList<Object>();
        var replies = new CopyOnWriteArrayList<com.google.gson.JsonObject>();
        class Host implements PluginContext, PluginWorkspace, PluginUi {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.failedFuture(new SecurityException());
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return CompletableFuture.failedFuture(new SecurityException());
            }
            @Override public CompletionStage<PluginWorkspace.Result> workspace(PluginWorkspace.Request request) {
                calls.add(request);
                return CompletableFuture.completedFuture(files);
            }
            @Override public CompletionStage<WorkspaceAutomation.Result> automateWorkspace(WorkspaceAutomation.Request request) {
                calls.add(request);
                return CompletableFuture.completedFuture(tabs);
            }
            @Override public CompletionStage<Void> showInteractivePreview(PluginRenderersV2.Preview request) {
                calls.add(request);
                return CompletableFuture.completedFuture(null);
            }
        }
        try (var registry = callbackRegistry(grants, (input, output) -> {
            var catalog = JsonFrames.read(input).getAsJsonObject();
            var provider = new PluginRenderers.Provider("preview", "Preview", PluginRenderers.Kind.PREVIEW, 0);
            JsonFrames.write(output, PluginWire.response(PluginWire.id(catalog), new PluginRenderers.Catalog(List.of(provider))));
            var event = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 1, "workspace.request", list));
            replies.add(service(input, output, 2, "workspace.request", read));
            replies.add(service(input, output, 3, "workspace.request", foreign));
            replies.add(service(input, output, 4, "workspace.automation", automation));
            replies.add(service(input, output, 5, "workspace.automation", other));
            replies.add(service(input, output, 6, "preview.interactive", preview));
            replies.add(service(input, output, 7, "preview.interactive", denied));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(event), true));
            var render = JsonFrames.read(input).getAsJsonObject();
            JsonFrames.write(output, PluginWire.response(PluginWire.id(render), Map.of("handled", true)));
        })) {
            var handle = registry.start("test.plugin", Set.of("doc"), new Host(), () -> { }, grants)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            var invalid = new UiEvent("other", "view", "button", "click", Map.of());
            var revoked = assertThrows(CompletionException.class, () -> handle.previewEvent(invalid).toCompletableFuture().join());
            assertInstanceOf(SecurityException.class, revoked.getCause());
            handle.previewEvent(new UiEvent("doc", "view", "button", "click", Map.of()))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(List.of(list, read, automation, preview), calls);
            assertEquals(List.of(PluginWire.response(1, files), PluginWire.response(2, files), PluginWire.failure(3),
                    PluginWire.response(4, tabs), PluginWire.failure(5), PluginWire.response(6, true), PluginWire.failure(7)), replies);
            var request = new PluginRenderersV2.Request("doc", 1, "preview", PluginRenderers.Kind.PREVIEW, "text");
            var error = assertThrows(ExecutionException.class,
                    () -> handle.renderV2(request).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertInstanceOf(IOException.class, error.getCause());
        }
    }

    @Test void caretReadsRequireAnActiveActionAndTheHostMustReturnTheRequestedScope() throws Exception {
        var grants = Set.of("ui.panels", "document.read", "document.caret.read");
        var replies = new CopyOnWriteArrayList<com.google.gson.JsonObject>();
        var caretReads = new AtomicInteger();
        var rangeReads = new AtomicInteger();
        var caret = new DocumentCaret("doc", 1, 2);
        var slice = new DocumentSlice("doc", 1, 3, 0, "ab", false);
        var host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.completedFuture(new DocumentSnapshot(id, 1, "abc", false));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return CompletableFuture.failedFuture(new SecurityException());
            }
            @Override public CompletionStage<DocumentCaret> readDocumentCaret(String id) {
                return CompletableFuture.completedFuture(caretReads.incrementAndGet() == 1
                        ? new DocumentCaret("other", 1, 2) : caret);
            }
            @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
                return CompletableFuture.completedFuture(rangeReads.incrementAndGet() == 1
                        ? new DocumentSlice("doc", 1, 3, 0, "a", false) : slice);
            }
        };
        try (var registry = callbackRegistry(grants, (input, output) -> {
            var panel = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 1, "document.readCaret", "doc"));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(panel), true));
            var click = JsonFrames.read(input).getAsJsonObject();
            replies.add(service(input, output, 2, "document.readCaret", "other"));
            replies.add(service(input, output, 3, "document.readCaret", "doc"));
            replies.add(service(input, output, 4, "document.readCaret", "doc"));
            var range = Map.of("documentId", "doc", "start", 0, "end", 2);
            replies.add(service(input, output, 5, "document.readRange", range));
            replies.add(service(input, output, 6, "document.readRange", range));
            JsonFrames.write(output, PluginWire.response(PluginWire.id(click), true));
        })) {
            var handle = registry.start("test.plugin", Set.of("doc"), host, () -> { }, grants)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.showView("doc").toCompletableFuture().get(4, TimeUnit.SECONDS);
            handle.uiEvent(new UiEvent("doc", "view", "button", "click", Map.of()))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, caretReads.get());
            assertEquals(2, rangeReads.get());
            assertEquals(List.of(PluginWire.failure(1), PluginWire.failure(2), PluginWire.failure(3),
                    PluginWire.response(4, caret), PluginWire.failure(5), PluginWire.response(6, slice)), replies);
        }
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
