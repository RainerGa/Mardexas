/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonObject;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.Plugin;
import de.richmarkdown.plugins.PluginCommand;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Internal process entry point. Never invoke outside the mandatory OS sandbox. */
public final class PluginRunner {
    private PluginRunner() { }

    /** Verifies kernel limits and installs syscall restrictions before loading any plugin bytecode. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new SecurityException("Sandbox entry point required");
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        // The supervisor sets the protected stage as the working directory. Resolving
        // real paths here would require access to private ancestor directories.
        Path stage = windows ? Path.of("").toAbsolutePath().normalize() : Path.of("/plugin");
        if (windows && !stage.equals(Path.of(System.getProperty("mardexas.runner.stage")))) {
            throw new SecurityException("Unexpected Windows runner directory");
        }
        if (!windows) verifyLimits(Path.of("/limits"));
        System.load(windows ? stage.resolve("guard.dll").toString() : "/runner/libmardexas-sandbox.so");
        var input = new FileInputStream(FileDescriptor.in);
        var output = new ProtocolOutput(new FileOutputStream(FileDescriptor.out));
        // Plugin println output cannot corrupt or fill the protocol pipe accidentally.
        System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        System.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        var pending = new ConcurrentHashMap<Long, CompletableFuture<com.google.gson.JsonElement>>();
        var sequence = new AtomicLong();
        var busy = new java.util.concurrent.atomic.AtomicBoolean();
        var worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "plugin-callback"));
        var negotiated = new java.util.concurrent.atomic.AtomicReference<de.richmarkdown.plugins.HostCapabilities>();
        var context = context(output, pending, sequence, busy, negotiated);
        // Initialize worker machinery before applying TSYNC to all JVM threads.
        worker.submit(() -> { }).get();
        NativeSandbox.install();
        try (var loader = new URLClassLoader(new java.net.URL[]{stage.resolve("plugin.jar").toUri().toURL()},
                Plugin.class.getClassLoader())) {
            Plugin plugin;
            try {
                Class<?> entry = Class.forName(args[0], true, loader);
                if (entry.getClassLoader() != loader) throw new SecurityException("Entry point must belong to plugin JAR");
                plugin = entry.asSubclass(Plugin.class).getConstructor().newInstance();
            } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
                var frame = readFrame(input, negotiated.get());
                if (frame != null) {
                    var request = frame.getAsJsonObject();
                    output.write(PluginWire.activationFailure(PluginWire.id(request), failure));
                }
                return;
            }
            boolean activated = false;
            for (var frame = readFrame(input, negotiated.get()); frame != null; frame = readFrame(input, negotiated.get())) {
                JsonObject message = frame.getAsJsonObject();
                long id = PluginWire.id(message);
                if (!message.has("method")) {
                    var response = pending.remove(id);
                    if (response == null) throw new IOException("Unexpected service response");
                    if (message.has("failed")) {
                        PluginWire.fields(message, "id", "failed");
                        response.completeExceptionally(new SecurityException("Host denied service request"));
                    } else {
                        PluginWire.fields(message, "id", "result");
                        response.complete(message.get("result"));
                    }
                    continue;
                }
                PluginWire.fields(message, "id", "method", "argument");
                String method = PluginWire.string(message.get("method"));
                if (!busy.compareAndSet(false, true)) throw new IOException("Concurrent host request");
                if ((!activated && !method.equals("activate")) || (activated && !method.equals("execute") && !method.equals("document.event")
                        && !java.util.Set.of("render.v2", "net.http.result", "service.call", "ui.event", "ui.show", "widget.action", "editor.hook", "document.event.v2", "field.refresh").contains(method) && !method.equals("file.formats") && !method.equals("file.convert")
                        && !method.equals("renderers") && !method.equals("render") && !method.equals("render.document") && !method.equals("file.binary") && !method.equals("file.model") && !method.equals("file.model.fields") && !method.equals("file.resources") && !method.equals("file.stream") && !method.equals("file.source"))) {
                    throw new IOException("Invalid plugin lifecycle");
                }
                if (!activated) {
                    try {
                        var argument = message.get("argument");
                        if (argument != null && !argument.isJsonNull()) {
                            if (!(plugin instanceof de.richmarkdown.plugins.PluginV2)) throw new IOException("API v2 entry point required");
                            var capabilities = PluginWire.capabilities(argument);
                            negotiated.set(capabilities);
                            output.budget = capabilities.maxMessageBytes();
                        } else if (plugin instanceof de.richmarkdown.plugins.PluginV2) {
                            throw new IOException("API v2 handshake required");
                        }
                    } catch (IOException | RuntimeException failure) {
                        output.write(PluginWire.activationFailure(id, failure));
                        return;
                    }
                }
                activated = true;
                worker.execute(() -> dispatch(plugin, context, negotiated.get(), message, method, id, busy, output));
            }
            // Never let a malicious close hook delay host shutdown.
        } finally {
            for (var response : pending.values()) response.cancel(false);
            worker.shutdownNow();
            Runtime.getRuntime().halt(0);
        }
    }

    /** Dispatch a validated request on the runner's callback thread. */
    static void dispatch(Plugin plugin, de.richmarkdown.plugins.PluginContextV2 context,
            de.richmarkdown.plugins.HostCapabilities capabilities, JsonObject message, String method, long id,
            java.util.concurrent.atomic.AtomicBoolean busy, ProtocolOutput output) {
        try {
            CompletionStage<?> operation = switch (method) {
                case "activate" -> capabilities == null ? plugin.activate(context)
                        : ((de.richmarkdown.plugins.PluginV2) plugin).activate(context, capabilities);
                case "file.formats" -> CompletableFuture.completedFuture(plugin.fileFormats());
                case "file.convert" -> plugin.convertFile(PluginWire.fileRequest(message.get("argument")));
                case "renderers" -> CompletableFuture.completedFuture(plugin.renderers());
                case "render.document" -> plugin.renderDocument(PluginWire.renderRequest(message.get("argument")));
                case "file.resources" -> plugin.exportResources(PluginResourceWire.export(message.get("argument")));
                case "file.source" -> plugin.exportSource(PluginSourceWire.export(message.get("argument")));
                case "file.stream" -> plugin.exportStream(PluginResourceWire.export(message.get("argument")));
                case "file.model.fields" -> plugin.exportFieldModel(PluginModelWire.fieldRequest(message.get("argument")));
                case "file.model" -> plugin.exportModel(PluginWire.modelRequest(message.get("argument")));
                case "file.binary" -> plugin.convertBinaryFile(PluginWire.binaryRequest(message.get("argument")));
                case "render" -> plugin.render(PluginWire.renderRequest(message.get("argument")));
                case "render.v2" -> ((de.richmarkdown.plugins.PluginV2) plugin).renderV2(PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.PluginRenderersV2.Request.class));
                case "net.http.result" -> ((de.richmarkdown.plugins.PluginV2) plugin).onHttpResult(PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.PluginExternalServices.AsyncHttpResult.class));
                case "service.call" -> ((de.richmarkdown.plugins.PluginV2) plugin).onServiceCall(PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.PluginExternalServices.Invocation.class));
                case "editor.hook" -> ((de.richmarkdown.plugins.PluginV2) plugin).onEditorHook(PluginWire.JSON.fromJson(message.get("argument"), de.richmarkdown.plugins.EditorHooks.Request.class));
                case "document.event.v2" -> ((de.richmarkdown.plugins.PluginV2) plugin).onDocumentEventV2(PluginWire.JSON.fromJson(message.get("argument"), de.richmarkdown.plugins.DocumentEventV2.class));
                case "field.refresh" -> ((de.richmarkdown.plugins.PluginV2) plugin).onFieldRefresh(PluginWire.JSON.fromJson(message.get("argument"), de.richmarkdown.plugins.DocumentModelV2.RefreshRequest.class).field());
                case "ui.show" -> ((de.richmarkdown.plugins.PluginV2) plugin).onShowView(
                        PluginWire.string(message.get("argument")));
                case "ui.event" -> ((de.richmarkdown.plugins.PluginV2) plugin).onUiEvent(
                        PluginWire.JSON.fromJson(message.get("argument"), de.richmarkdown.plugins.UiEvent.class));
                case "widget.action" -> ((de.richmarkdown.plugins.PluginV2) plugin).onWidgetAction(
                        PluginWire.JSON.fromJson(message.get("argument"), de.richmarkdown.plugins.WidgetActionEvent.class));
                case "document.event" -> plugin.onDocumentEvent(PluginWire.JSON.fromJson(message.get("argument"),
                        de.richmarkdown.plugins.DocumentEvent.class));
                default -> plugin.execute(PluginWire.JSON.fromJson(message.get("argument"), PluginCommand.class));
            };
            Object value = operation.toCompletableFuture().join();
            Object result = method.equals("activate") ? plugin.contributions()
                    : method.equals("service.call") || method.equals("editor.hook") || method.equals("field.refresh") || method.startsWith("file.") || method.equals("renderers") || method.startsWith("render.") || method.equals("render") ? value : Boolean.TRUE;
            busy.set(false);
            output.write(PluginWire.response(id, result));
        } catch (Throwable failure) {
            busy.set(false);
            try { output.write(PluginWire.activationMethod(method)
                    ? PluginWire.activationFailure(id, failure) : PluginWire.failure(id)); }
            catch (IOException ignored) { /* Broker closes the process after transport failure. */ }
        }
    }

    static de.richmarkdown.plugins.PluginContextV2 context(ProtocolOutput output,
            ConcurrentHashMap<Long, CompletableFuture<com.google.gson.JsonElement>> pending, AtomicLong sequence,
            java.util.concurrent.atomic.AtomicBoolean busy,
            java.util.concurrent.atomic.AtomicReference<de.richmarkdown.plugins.HostCapabilities> negotiated) {
        return new de.richmarkdown.plugins.PluginContextV2() {
            @Override public de.richmarkdown.plugins.HostCapabilities capabilities() {
                return java.util.Objects.requireNonNull(negotiated.get(), "API v2 not activated");
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginSessionData> readSession(String key) {
                return call("session.read", key).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.PluginSessionData.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginSessionData> writeSession(de.richmarkdown.plugins.PluginSessionData value) {
                return call("session.write", value).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.PluginSessionData.class));
            }
            private final Object reservation = new Object();
            @Override public CompletionStage<de.richmarkdown.plugins.PluginSettings.Snapshot> readSettings() {
                return call("settings.read", null).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.PluginSettings.Snapshot.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginSettings.Snapshot> writeSettings(de.richmarkdown.plugins.PluginSettings.Update update) {
                return call("settings.write", update).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.PluginSettings.Snapshot.class));
            }
            private CompletionStage<com.google.gson.JsonElement> call(String method, Object argument) {
                if (!busy.get() || pending.size() >= 1) return CompletableFuture.failedFuture(
                        new IllegalStateException("No active host request or service request already in progress"));
                long id;
                var result = new CompletableFuture<com.google.gson.JsonElement>();
                // The singleton reservation also bounds concurrent plugin-created threads.
                synchronized (reservation) {
                    if (!pending.isEmpty()) return CompletableFuture.failedFuture(new IllegalStateException("Service busy"));
                    id = sequence.incrementAndGet();
                    pending.put(id, result);
                }
                try {
                    output.write(PluginWire.request(id, method, argument));
                } catch (IOException failure) { pending.remove(id); result.completeExceptionally(failure); }
                return result;
            }

            @Override public CompletionStage<de.richmarkdown.plugins.PluginSourceExport.Chunk> readExportSource(
                    de.richmarkdown.plugins.PluginSourceExport.Read request) {
                return call("document.source", request).thenApply(value -> {
                    try {
                        var chunk = PluginSourceWire.chunk(value);
                        if (!request.equals(chunk.request())) throw new IOException("Foreign source response");
                        return chunk;
                    } catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                });
            }
            @Override public CompletionStage<Integer> writeExportChunk(de.richmarkdown.plugins.PluginStreamExport.Write request) {
                return call("file.writeChunk", request).thenApply(value -> {
                    try {
                        int offset = PluginWire.index(value);
                        if (offset != request.nextOffset()) throw new IOException("Invalid output acknowledgement");
                        return offset;
                    } catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                });
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginResources.Chunk> readExportResource(
                    de.richmarkdown.plugins.PluginResources.Read request) {
                return call("document.resource", request).thenApply(value -> {
                    try {
                        var chunk = PluginResourceWire.chunk(value);
                        if (!request.equals(chunk.request())) throw new IOException("Foreign resource response");
                        return chunk;
                    } catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                });
            }
            @Override public CompletionStage<Long> applyLinks(de.richmarkdown.plugins.DocumentLinks links) {
                return call("document.links", links).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<Long> applyImageEdit(de.richmarkdown.plugins.DocumentImageEdit edit) {
                return call("document.images", edit).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<Long> applyBlockEdit(de.richmarkdown.plugins.DocumentBlockEdit edit) {
                return call("document.blocks", edit).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return call("document.read", id).thenApply(v -> PluginWire.JSON.fromJson(v, DocumentSnapshot.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginExternalServices.HttpResult> http(de.richmarkdown.plugins.PluginExternalServices.HttpRequest request) {
                return call("net.http", request).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.PluginExternalServices.HttpResult.class));
            }
            @Override public CompletionStage<String> httpConfiguration(String documentId) {
                return call("net.http.configuration", documentId).thenApply(com.google.gson.JsonElement::getAsString);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginExternalServices.HttpConfiguration> httpConfigurationDetails(String documentId) {
                return call("net.http.configuration.details", documentId).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.PluginExternalServices.HttpConfiguration.class));
            }
            @Override public CompletionStage<Void> submitConfiguredHttp(de.richmarkdown.plugins.PluginExternalServices.ConfiguredHttpRequest request) {
                return call("net.http.async.configured", request).thenApply(_ -> null);
            }
            @Override public CompletionStage<Void> submitHttp(de.richmarkdown.plugins.PluginExternalServices.AsyncHttpRequest request) {
                return call("net.http.async", request).thenApply(_ -> null);
            }
            @Override public CompletionStage<Void> cancelHttp(de.richmarkdown.plugins.PluginExternalServices.HttpCancellation request) {
                return call("net.http.cancel", request).thenApply(_ -> null);
            }
            @Override public CompletionStage<Void> registerServices(de.richmarkdown.plugins.PluginExternalServices.Registration request) {
                return call("ipc.register", request).thenApply(value -> null);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginExternalServices.Reply> callService(de.richmarkdown.plugins.PluginExternalServices.Call request) {
                return call("ipc.call", request).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.PluginExternalServices.Reply.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.PluginWorkspace.Result> workspace(de.richmarkdown.plugins.PluginWorkspace.Request request) {
                return call("workspace.request", request).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.PluginWorkspace.Result.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.WorkspaceAutomation.Result> automateWorkspace(de.richmarkdown.plugins.WorkspaceAutomation.Request request) {
                return call("workspace.automation", request).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.WorkspaceAutomation.Result.class));
            }
            @Override public CompletionStage<Boolean> executeHostCommand(de.richmarkdown.plugins.HostCommand request) {
                return call("host.command", request).thenApply(com.google.gson.JsonElement::getAsBoolean);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentModelV2.Snapshot> readDocumentModel(de.richmarkdown.plugins.DocumentModelV2.Query request) { return call("document.model.read", request).thenApply(value -> PluginWire.JSON.fromJson(value, new com.google.gson.reflect.TypeToken<de.richmarkdown.plugins.DocumentModelV2.Snapshot>() { }.getType())); }
            @Override public CompletionStage<Long> importDocumentModel(de.richmarkdown.plugins.DocumentModelV2.Transaction request) { return call("document.model.write", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Field>> readFields(de.richmarkdown.plugins.DocumentModelV2.Query request) { return call("document.fields.read", request).thenApply(value -> PluginWire.JSON.fromJson(value, new com.google.gson.reflect.TypeToken<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Field>>() { }.getType())); }
            @Override public CompletionStage<Long> editField(de.richmarkdown.plugins.DocumentModelV2.FieldEdit request) { return call("document.fields.write", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentModelV2.Layout> readLayout(de.richmarkdown.plugins.DocumentModelV2.Query request) { return call("document.layout.read", request).thenApply(value -> PluginWire.JSON.fromJson(value, new com.google.gson.reflect.TypeToken<de.richmarkdown.plugins.DocumentModelV2.Layout>() { }.getType())); }
            @Override public CompletionStage<Long> editLayout(de.richmarkdown.plugins.DocumentModelV2.LayoutEdit request) { return call("document.layout.write", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<java.util.Map<String,String>> readMetadata(de.richmarkdown.plugins.DocumentModelV2.Query request) { return call("document.metadata.read", request).thenApply(value -> PluginWire.JSON.fromJson(value, new com.google.gson.reflect.TypeToken<java.util.Map<String,String>>() { }.getType())); }
            @Override public CompletionStage<Long> editMetadata(de.richmarkdown.plugins.DocumentModelV2.MetadataEdit request) { return call("document.metadata.write", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Annotation>> readAnnotations(de.richmarkdown.plugins.DocumentModelV2.Query request) { return call("document.annotations.read", request).thenApply(value -> PluginWire.JSON.fromJson(value, new com.google.gson.reflect.TypeToken<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Annotation>>() { }.getType())); }
            @Override public CompletionStage<Long> editAnnotations(de.richmarkdown.plugins.DocumentModelV2.AnnotationsEdit request) { return call("document.annotations.write", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<Long> uploadImage(de.richmarkdown.plugins.DocumentImageStreamEdit request) { return call("document.image.stream", request).thenApply(value -> value.getAsLong()); }
            @Override public CompletionStage<Void> registerHooks(de.richmarkdown.plugins.EditorHooks.Registration request) { return call("editor.hooks", request).thenApply(value -> null); }
            @Override public CompletionStage<Void> showInteractivePreview(de.richmarkdown.plugins.PluginRenderersV2.Preview preview) {
                return call("preview.interactive", preview).thenApply(value -> null);
            }
            @Override public CompletionStage<Void> publishUiView(de.richmarkdown.plugins.UiView view) {
                return call("ui.panels", view).thenApply(value -> null);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DialogResult> showDialog(de.richmarkdown.plugins.DialogSpec dialog) {
                return call("ui.dialogs", dialog).thenApply(value -> PluginWire.JSON.fromJson(value, de.richmarkdown.plugins.DialogResult.class));
            }
            @Override public CompletionStage<Void> replaceOverlays(de.richmarkdown.plugins.EditorOverlays layer) {
                return call("editor.overlays", layer).thenApply(value -> null);
            }
            @Override public CompletionStage<Void> replaceWidgets(de.richmarkdown.plugins.EditorWidgetContribution widgets) {
                return call("editor.widgets", widgets).thenApply(value -> null);
            }
            @Override public CompletionStage<Void> replaceFoldRanges(de.richmarkdown.plugins.EditorFoldRanges folds) {
                return call("editor.folding", folds).thenApply(value -> null);
            }
            @Override public CompletionStage<Void> publishView(de.richmarkdown.plugins.PluginView view) {
                return call("views", view).thenApply(value -> null);
            }
            @Override public CompletionStage<Long> applyFormatting(de.richmarkdown.plugins.DocumentFormatting formatting) {
                return call("document.format", formatting).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<Long> applyParagraphFormatting(de.richmarkdown.plugins.DocumentParagraphFormatting formatting) {
                return call("document.paragraphs", formatting).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<Long> applyTableEdit(de.richmarkdown.plugins.DocumentTableEdit edit) {
                return call("document.tables", edit).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentTable.Snapshot> readTable(de.richmarkdown.plugins.DocumentPosition query) {
                return call("document.table", query).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentTable.Snapshot.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentTable.Snapshot> readRichTable(de.richmarkdown.plugins.DocumentPosition query) {
                return call("document.richTable", query).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentTable.Snapshot.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentObjects> readObjects(de.richmarkdown.plugins.DocumentObjects.Query query) {
                return call("document.objects", query).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentObjects.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentStructure> readStructure(de.richmarkdown.plugins.DocumentStructure.Query query) {
                return call("document.structure", query).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentStructure.class));
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentCommand.Result> executeDocumentCommand(de.richmarkdown.plugins.DocumentCommand command) {
                return call("document.command", command).thenApply(v -> PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentCommand.Result.class));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return call("document.edit", edit).thenApply(com.google.gson.JsonElement::getAsLong);
            }
            @Override public CompletionStage<de.richmarkdown.plugins.DocumentCaret> readDocumentCaret(String id) {
                return call("document.readCaret", id).thenApply(value -> {
                    try {
                        var result = value.getAsJsonObject();
                        PluginWire.fields(result, "documentId", "revision", "position");
                        return new de.richmarkdown.plugins.DocumentCaret(PluginWire.string(result.get("documentId")),
                                PluginWire.revision(result.get("revision")), PluginWire.index(result.get("position")));
                    } catch (IOException failure) {
                        throw new java.util.concurrent.CompletionException(failure);
                    }
                });
            }

            @Override public CompletionStage<de.richmarkdown.plugins.DocumentSlice> readDocumentRange(String id, int start, int end) {
                // This runner may itself live in a linked named module. Serialize this
                // internal request explicitly rather than opening broker internals to Gson.
                var range = new JsonObject();
                range.addProperty("documentId", id); range.addProperty("start", start); range.addProperty("end", end);
                return call("document.readRange", range).thenApply(v ->
                        PluginWire.JSON.fromJson(v, de.richmarkdown.plugins.DocumentSlice.class));
            }
        };
    }

    /** Owns the inherited protocol descriptor and serializes frames without exposing a stream monitor. */
    static final class ProtocolOutput {
        private final java.io.OutputStream stream;

        ProtocolOutput(java.io.OutputStream stream) {
            this.stream = stream;
        }

        private volatile int budget;
        synchronized void write(JsonObject frame) throws IOException {
            if (budget == 0) JsonFrames.write(stream, frame);
            else de.richmarkdown.plugins.ChunkedJsonFrames.write(stream, frame, budget);
        }
    }

    private static com.google.gson.JsonElement readFrame(FileInputStream input,
            de.richmarkdown.plugins.HostCapabilities capabilities) throws IOException {
        return capabilities == null ? JsonFrames.read(input)
                : de.richmarkdown.plugins.ChunkedJsonFrames.read(input, capabilities.maxMessageBytes());
    }

    static void verifyLimits(Path limits) throws IOException {
        Map<String, Long> maximum = Map.of("memory.max", 512L * 1024 * 1024, "pids.max", 64L);
        for (var entry : maximum.entrySet()) {
            long value = Long.parseLong(Files.readString(limits.resolve(entry.getKey())).strip());
            if (value <= 0 || value > entry.getValue()) throw new SecurityException("Missing kernel resource limit");
        }
        String[] cpu = Files.readString(limits.resolve("cpu.max")).strip().split("\\s+");
        long quota = Long.parseLong(cpu[0]);
        long period = Long.parseLong(cpu[1]);
        if (quota <= 0 || period <= 0 || period > 5_000 || (double) quota / period > 0.2
                || !Files.readString(limits.resolve("cpu.weight")).strip().equals("1")) {
            throw new SecurityException("Missing kernel CPU limit");
        }
    }
}
