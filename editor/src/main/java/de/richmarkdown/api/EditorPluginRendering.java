/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.ui.AccessibilityOptions;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginRenderers;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import de.richmarkdown.ui.EditorWindow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import javafx.application.Platform;

/** Host-initiated rendering with deterministic priority, built-in fallback and disposable document consent. */
public final class EditorPluginRendering {
    record Binding(EditorPluginSession session, PluginRegistry.Handle handle) { }
    private record Attempt(Binding binding, PluginRenderers.Provider provider, EditorPluginSession.RenderSource source) { }
    private record Resolved(Attempt attempt, de.richmarkdown.plugins.PluginDocument.Result content, Document document) { }
    /** Verified attribution and a host-created immutable document. Empty IDs identify the built-in fallback. */
    public record Output(String pluginId, String providerId, Document document) { }
    private final MarkdownEditor editor;
    private final EditorWindow window;
    private final List<Binding> bindings;
    private final java.util.Set<javafx.scene.control.Dialog<Void>> previews;
    private final java.util.function.BooleanSupplier closed;

    EditorPluginRendering(MarkdownEditor editor, EditorWindow window, List<Binding> bindings,
            java.util.Set<javafx.scene.control.Dialog<Void>> previews, java.util.function.BooleanSupplier closed) {
        this.editor = editor; this.window = window; this.bindings = List.copyOf(bindings);
        this.previews = previews; this.closed = closed;
    }

    /** Explicit v2 provider selection. Output remains an immutable copy with source revision checked at completion. */
    public CompletionStage<Output> renderV2(String pluginId, String providerId, PluginRenderers.Kind kind) {
        if (!Platform.isFxApplicationThread()) return CompletableFuture.failedFuture(new IllegalStateException("FX thread required"));
        var binding = bindings.stream().filter(value -> value.handle().manifest().id().equals(pluginId)).findFirst().orElseThrow(() -> new IllegalArgumentException("Plugin unavailable"));
        String permission = kind.permission() + ".v2"; var original = editor.getDocumentSnapshot();
        binding.session().requireV2Render(permission, original);
        var snapshot = binding.session().captureV2Render(permission, original);
        return binding.session().renderInputV2(new EditorPluginSession.RenderSource(snapshot, original))
                .thenCompose(source -> binding.handle().renderV2(new de.richmarkdown.plugins.PluginRenderersV2.Request(snapshot.documentId(), snapshot.revision(), providerId, kind, source)))
                .thenCompose(content -> {
            if (!content.handled()) return onFx(() -> {
                if (closed.getAsBoolean()) throw new IllegalStateException("Host closed");
                binding.session().requireV2Render(permission, original); return new Output("", "", original);
            });
            return binding.session().renderV2(content, original).thenCompose(document -> onFx(() -> {
                if (closed.getAsBoolean()) throw new IllegalStateException("Host closed");
                binding.session().requireV2Render(permission, original); return new Output(pluginId, providerId, document);
            }));
        });
    }

    /** Applies a selected v2 Markdown provider as one revision-checked native undo transaction. */
    public CompletionStage<Boolean> applyMarkdownV2(String pluginId, String providerId) {
        EditorPane.checkThread();
        var original = editor.getDocumentSnapshot();
        var binding = bindings.stream().filter(value -> value.handle().manifest().id().equals(pluginId)).findFirst().orElseThrow();
        var snapshot = binding.session().captureV2Render("markdown.render.v2", original);
        return renderV2(pluginId, providerId, PluginRenderers.Kind.MARKDOWN).thenCompose(output -> {
            if (output.pluginId().isEmpty()) return CompletableFuture.completedFuture(false);
            return binding.session().applyRenderedV2(new EditorPluginSession.RenderSource(snapshot, original), output.document(), binding.handle().manifest().permissions()).thenApply(revision -> true);
        });
    }

    /** Shows a selected v2 preview in a read-only host window. */
    public CompletionStage<Void> showPreviewV2(String pluginId, String providerId) {
        return renderV2(pluginId, providerId, PluginRenderers.Kind.PREVIEW).thenCompose(output -> onFx(() -> {
            if (closed.getAsBoolean() || previews.size() >= 4) throw new IllegalStateException("Preview unavailable");
            var preview = new MarkdownEditor(); var dialog = new javafx.scene.control.Dialog<Void>();
            AccessibilityOptions.applyDialogFont(dialog);
            var control = preview.getControl();
            dialog.initModality(javafx.stage.Modality.NONE);
            var scene = editor.getControl().getScene(); if (scene != null && scene.getWindow() != null) dialog.initOwner(scene.getWindow());
            dialog.setTitle(I18n.text("plugins.render.preview") + " — " + output.pluginId());
            dialog.getDialogPane().setContent(control); dialog.getDialogPane().setPrefSize(760, 560);
            dialog.getDialogPane().getButtonTypes().add(javafx.scene.control.ButtonType.CLOSE);
            dialog.setOnShown(event -> { control.getActionFactory().open(output.document()).execute(null); control.setEditable(false); });
            dialog.setOnHidden(event -> { previews.remove(dialog); dialog.setOnShown(null); dialog.setOnHidden(null); dialog.getDialogPane().setContent(null); control.setSkin(null); });
            previews.add(dialog);
            try { dialog.show(); } catch (RuntimeException failure) { previews.remove(dialog); dialog.close(); throw failure; }
            return (Void)null;
        }));
    }

    /** Renders an immutable copy. Rendering never changes saved state, selection, history or file association. */
    public CompletionStage<Output> render(PluginRenderers.Kind kind) {
        return execute(kind, (resolved, cancelled) -> CompletableFuture.completedFuture(new Output(
                resolved.attempt() == null ? "" : resolved.attempt().binding().handle().manifest().id(),
                resolved.attempt() == null ? "" : resolved.attempt().provider().id(), resolved.document())));
    }

    /** Replaces Markdown through one native undo step, requiring edit, format and paragraph grants as well. */
    public CompletionStage<Boolean> applyMarkdown() {
        return execute(PluginRenderers.Kind.MARKDOWN, (resolved, cancelled) -> {
            if (resolved.attempt() == null) return CompletableFuture.completedFuture(false);
            var binding = resolved.attempt().binding();
            return binding.session().applyRendered(resolved.attempt().source(), resolved.content(),
                    binding.handle().manifest().permissions(), cancelled).thenApply(revision -> true);
        });
    }

    /** Opens an attributed read-only host preview; contributed content contains no resource URLs. */
    public CompletionStage<Void> showPreview() {
        return execute(PluginRenderers.Kind.PREVIEW, (resolved, cancelled) -> onFx(() -> {
            if (previews.size() >= 4) throw new java.util.concurrent.RejectedExecutionException("Too many preview windows");
            var preview = new MarkdownEditor();
            var dialog = new javafx.scene.control.Dialog<Void>();
            AccessibilityOptions.applyDialogFont(dialog);
            try {
                var control = preview.getControl();
                dialog.initModality(javafx.stage.Modality.NONE);
                var owner = editor.getControl().getScene() == null ? null : editor.getControl().getScene().getWindow();
                if (owner != null) dialog.initOwner(owner);
                dialog.setTitle(I18n.text("plugins.render.preview") + (resolved.attempt() == null ? ""
                        : " — " + resolved.attempt().binding().handle().manifest().id()));
                dialog.getDialogPane().setContent(control);
                dialog.getDialogPane().setPrefSize(760, 560);
                dialog.getDialogPane().getButtonTypes().add(javafx.scene.control.ButtonType.CLOSE);
                dialog.setOnShown(event -> { control.getActionFactory().open(resolved.document()).execute(null); control.setEditable(false); });
                dialog.setOnHidden(event -> {
                    previews.remove(dialog); dialog.setOnShown(null); dialog.setOnHidden(null);
                    dialog.getDialogPane().setContent(null); control.setSkin(null);
                });
                previews.add(dialog);
                dialog.show();
                return (Void) null;
            } catch (RuntimeException failure) { previews.remove(dialog); dialog.close(); throw failure; }
        }));
    }

    /** Admits a rendered copy to the window's normal host-owned printer dialog; a plugin cannot call this service. */
    public CompletionStage<Void> print() {
        EditorPane.checkThread();
        if (window == null) return CompletableFuture.failedFuture(new UnsupportedOperationException("Print requires a host window"));
        return execute(PluginRenderers.Kind.PRINT, (resolved, cancelled) -> onFx(() -> {
            window.printSnapshot(resolved.document()); return (Void) null;
        }));
    }

    private <T> CompletionStage<T> execute(PluginRenderers.Kind kind, BiFunction<Resolved, java.util.function.BooleanSupplier, CompletionStage<T>> finish) {
        EditorPane.checkThread(); java.util.Objects.requireNonNull(kind);
        if (closed.getAsBoolean()) throw new IllegalStateException("Rendering registration closed");
        var result = new CompletableFuture<T>();
        var current = new java.util.concurrent.atomic.AtomicReference<CompletableFuture<?>>();
        var original = editor.getDocumentSnapshot();
        var attempts = new ArrayList<Attempt>();
        var inputs = new java.util.IdentityHashMap<EditorPluginSession.RenderSource, CompletionStage<String>>();
        for (var binding : bindings) {
            if (binding.handle().isStopped()) continue;
            if (!binding.handle().manifest().permissions().containsAll(java.util.Set.of(kind.permission(), "document.read"))) continue;
            EditorPluginSession.RenderSource source;
            try {
                if (binding.handle().manifest().permissions().contains(de.richmarkdown.plugins.PluginDocument.PERMISSION)) binding.session().requireRichContent();
                source = binding.session().captureRender(kind);
            }
            catch (SecurityException denied) { continue; }
            catch (IllegalStateException revoked) { continue; }
            catch (IllegalArgumentException oversized) { continue; }
            for (var provider : binding.handle().renderers().providers()) {
                if (provider.kind() == kind) attempts.add(new Attempt(binding, provider, source));
            }
        }
        attempts.sort(Comparator.<Attempt>comparingInt(a -> a.provider().priority()).reversed()
                .thenComparing(a -> a.binding().handle().manifest().id()).thenComparing(a -> a.provider().id()));
        result.whenComplete((value, failure) -> { if (result.isCancelled()) { var pending = current.get(); if (pending != null) pending.cancel(false); } });
        class Operation {
            void next(int index) {
                if (result.isDone()) return;
                onFx(() -> {
                    if (closed.getAsBoolean() || editor.getDocumentSnapshot() != original) throw new IllegalStateException("Render source changed or closed");
                    return (Void) null;
                }).whenComplete((unused, changed) -> {
                    if (changed != null) { result.completeExceptionally(changed); return; }
                    if (index == attempts.size()) { complete(new Resolved(null, null, original)); return; }
                    var attempt = attempts.get(index);
                    var source = attempt.source();
                    CompletionStage<String> input;
                    try { input = inputs.computeIfAbsent(source, key -> attempt.binding().session().renderInput(key)); }
                    catch (RuntimeException unavailable) { result.completeExceptionally(unavailable); return; }
                    var rendering = input.thenCompose(text -> {
                        if (result.isDone()) return CompletableFuture.<de.richmarkdown.plugins.PluginDocument.Result>failedFuture(
                                new java.util.concurrent.CancellationException("Render cancelled"));
                        var pending = attempt.binding().handle().renderDocument(new PluginRenderers.Request(source.snapshot().documentId(),
                                source.snapshot().revision(), attempt.provider().id(), kind, text)).toCompletableFuture();
                        current.set(pending);
                        if (result.isCancelled()) pending.cancel(false);
                        return pending;
                    });
                    rendering.whenComplete((content, failure) -> {
                        if (result.isDone()) return;
                        if (failure != null || !content.handled()) { next(index + 1); return; }
                        attempt.binding().session().renderOutput(content, original).thenCompose(rendered -> onFx(() -> {
                            attempt.binding().session().validateRender(source, kind);
                            if (attempt.binding().handle().manifest().permissions().contains(de.richmarkdown.plugins.PluginDocument.PERMISSION)) {
                                attempt.binding().session().requireRichContent();
                            }
                            return new Resolved(attempt, content, rendered);
                        })).whenComplete((resolved, invalid) -> {
                            if (invalid != null) result.completeExceptionally(invalid); else complete(resolved);
                        });
                    });
                });
            }
            void complete(Resolved resolved) {
                onFx(() -> {
                    if (result.isDone()) throw new java.util.concurrent.CancellationException("Render cancelled");
                    if (closed.getAsBoolean() || editor.getDocumentSnapshot() != original) throw new IllegalStateException("Render source changed or closed");
                    if (resolved.attempt() != null) resolved.attempt().binding().session().validateRender(resolved.attempt().source(), kind);
                    return finish.apply(resolved, result::isCancelled);
                }).thenCompose(stage -> stage).whenComplete((value, failure) -> {
                    if (failure == null) result.complete(value); else result.completeExceptionally(failure);
                });
            }
        }
        new Operation().next(0);
        return result;
    }

    private static <T> CompletionStage<T> onFx(Supplier<T> action) {
        var result = new CompletableFuture<T>();
        Runnable task = () -> { try { result.complete(action.get()); } catch (RuntimeException failure) { result.completeExceptionally(failure); } };
        try { if (Platform.isFxApplicationThread()) task.run(); else Platform.runLater(task); }
        catch (RuntimeException unavailable) { result.completeExceptionally(unavailable); }
        return result;
    }
}
