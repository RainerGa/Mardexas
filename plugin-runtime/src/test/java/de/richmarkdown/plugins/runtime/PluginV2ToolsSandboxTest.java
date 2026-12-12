/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PluginV2ToolsSandboxTest {
    @TempDir Path temporary;
    @Test void signedToolsTraverseRealBrokerRunnerAndScopedServicesInBothDirections() throws Exception {
        var keys = new TestPackages(Set.of("document.read", "commands"));
        Set<String> grants = Set.of("workspace.documents", "host.commands.navigation", "document.read", "document.edit", "commands", "document.model.import", "document.fields", "document.layout", "document.metadata", "document.annotations",
                "editor.overlays", "editor.widgets", "editor.folding", "ui.panels", "ui.dialogs", "editor.keyhooks", "editor.interactions", "document.lifecycle.hooks", "document.events.v2");
        var policy = new PluginPolicy(Map.of("test", keys.key.getPublic()), Set.of("test.plugin"), Set.of(), grants);
        var metadata = PluginWire.JSON.toJsonTree(new PluginManifest("test.plugin", "2", 2, "test", FixtureToolsPluginV2.class.getName(), grants));
        var jarBytes = new ByteArrayOutputStream(); String resource = FixtureToolsPluginV2.class.getName().replace('.', '/') + ".class";
        try (var jar = new JarOutputStream(jarBytes); var input = FixtureToolsPluginV2.class.getResourceAsStream("/" + resource)) {
            jar.putNextEntry(new JarEntry(resource)); Objects.requireNonNull(input).transferTo(jar); jar.closeEntry();
        }
        Path archive = temporary.resolve("tools.mpx"); Files.write(archive, PluginPackager.sign(PluginWire.JSON.toJson(metadata).getBytes(StandardCharsets.UTF_8), jarBytes.toByteArray(), keys.key.getPrivate()));
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("work"));
        var calls = new AtomicInteger();
        var revoked = new java.util.concurrent.atomic.AtomicBoolean();
        var layout = new DocumentModelV2.Layout(new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72), List.of());
        var model = new DocumentModelV2.Model("x", List.of(new PluginModelExport.Run(0, 1, new PluginModelExport.Text("black", "transparent", "Serif", 14, "REGULAR", "NORMAL", false, false, null, null), null, null)),
                0, layout, List.of(), Map.of("TITLE", "Document"), List.of(), List.of());
        class Host implements PluginContext, PluginWorkspace, PluginLiveModel, PluginPresentation, PluginUi, EditorHooks.Host {
            private <T> CompletionStage<T> counted(T value) { calls.incrementAndGet(); return CompletableFuture.completedFuture(value); }
            @Override public CompletionStage<PluginWorkspace.Result> workspace(PluginWorkspace.Request request) { return counted(new PluginWorkspace.Result(List.of(), "", "", 0, true)); }
            @Override public CompletionStage<Boolean> executeHostCommand(HostCommand request) { return counted(true); }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return counted(new DocumentSnapshot(id, 1, "x", false)); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return counted(1L); }
            @Override public CompletionStage<DocumentModelV2.Snapshot> readDocumentModel(DocumentModelV2.Query q) { return counted(new DocumentModelV2.Snapshot(q.documentId(), 1, model)); }
            @Override public CompletionStage<Long> importDocumentModel(DocumentModelV2.Transaction edit) { return counted(1L); }
            @Override public CompletionStage<List<DocumentModelV2.Field>> readFields(DocumentModelV2.Query q) { return counted(List.of()); }
            @Override public CompletionStage<Long> editField(DocumentModelV2.FieldEdit edit) { return counted(1L); }
            @Override public CompletionStage<DocumentModelV2.Layout> readLayout(DocumentModelV2.Query q) { return counted(layout); }
            @Override public CompletionStage<Long> editLayout(DocumentModelV2.LayoutEdit edit) { return counted(1L); }
            @Override public CompletionStage<Map<String,String>> readMetadata(DocumentModelV2.Query q) { return counted(Map.of("TITLE", "Document")); }
            @Override public CompletionStage<Long> editMetadata(DocumentModelV2.MetadataEdit edit) { return counted(1L); }
            @Override public CompletionStage<List<DocumentModelV2.Annotation>> readAnnotations(DocumentModelV2.Query q) { return counted(List.of()); }
            @Override public CompletionStage<Long> editAnnotations(DocumentModelV2.AnnotationsEdit edit) { return counted(1L); }
            @Override public CompletionStage<Long> uploadImage(DocumentImageStreamEdit edit) { return counted(1L); }
            @Override public CompletionStage<Void> replaceOverlays(EditorOverlays layer) { return counted(null); }
            @Override public CompletionStage<Void> replaceWidgets(EditorWidgetContribution widgets) { return counted(null); }
            @Override public CompletionStage<Void> replaceFoldRanges(EditorFoldRanges folds) { return counted(null); }
            @Override public CompletionStage<Void> publishUiView(UiView view) { return counted(null); }
            @Override public CompletionStage<DialogResult> showDialog(DialogSpec spec) { return counted(new DialogResult(true, Map.of("name", "Result"))); }
            @Override public CompletionStage<Void> registerHooks(EditorHooks.Registration registration) { return counted(null); }
        }
        try (var registry = new PluginRegistry(store, policy, launcher, event -> { }, Duration.ofSeconds(25))) {
            var registration = registry.registerDocument("test.plugin", "doc", new Host(), () -> revoked.set(true), grants).toCompletableFuture().get(30, TimeUnit.SECONDS);
            var handle = registration.handle(); handle.execute(new PluginCommand("tools", "doc")).toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(19, calls.get());
            handle.widgetAction(new WidgetActionEvent("doc", 1, "check", true)).toCompletableFuture().get(10, TimeUnit.SECONDS);
            handle.uiEvent(new UiEvent("doc", "view", "button", "action", Map.of())).toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals("ABC", handle.editorHook(new EditorHooks.Request("doc", 1, "host", "ENTER", 0, "abc")).toCompletableFuture().get(10, TimeUnit.SECONDS).text());
            var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "value", "test.plugin", "reference", "{}");
            assertEquals("Refreshed value", handle.refreshField("doc", field).toCompletableFuture().get(10, TimeUnit.SECONDS));
            handle.documentEventV2(new DocumentEventV2("doc", 1, DocumentEventV2.Kind.CHANGED, List.of(new DocumentEventV2.TextDelta(0, 0, 1)), 1, 1, 1)).toCompletableFuture().get(10, TimeUnit.SECONDS);
            long started = System.nanoTime();
            assertThrows(ExecutionException.class, () -> handle.editorHook(new EditorHooks.Request("doc", 1, "host", "ENTER", 0, "hang")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            handle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(handle.isStopped()); assertTrue(revoked.get());
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5), "Hook must use its 1s budget rather than the 25s operation deadline");
            assertThrows(ExecutionException.class, () -> handle.refreshField("doc", field).toCompletableFuture().get(5, TimeUnit.SECONDS));
            registration.close(); handle.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }
}
