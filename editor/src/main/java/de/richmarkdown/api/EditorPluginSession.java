/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.features.editing.DocumentEdits;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.PluginContext;
import javafx.application.Platform;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** Trusted host adapter. The sandbox broker retains this object inside the editor process. */
public final class EditorPluginSession implements PluginContext, de.richmarkdown.plugins.PluginWorkspace, de.richmarkdown.plugins.EditorHooks.Host, de.richmarkdown.plugins.PluginLiveModel, de.richmarkdown.plugins.PluginPresentation, de.richmarkdown.plugins.PluginUi, de.richmarkdown.plugins.PluginDocumentReads.Provider, AutoCloseable {
    private static final java.util.concurrent.ThreadPoolExecutor PREPARATION = new java.util.concurrent.ThreadPoolExecutor(
            4, 4, 10, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(16),
            runnable -> { var thread = new Thread(runnable, "plugin-edit-preparation"); thread.setDaemon(true); return thread; });
    static { PREPARATION.allowCoreThreadTimeOut(true); }
    private de.richmarkdown.ui.EditorWindow workspaceWindow;
    private volatile java.util.Map<String,java.nio.file.Path> workspaceRoots = java.util.Map.of();
    private final java.util.Map<de.richmarkdown.ui.EditorWindow,String> workspaceIds = new java.util.IdentityHashMap<>();
    synchronized void setWorkspace(de.richmarkdown.ui.EditorWindow window, java.util.Map<String,java.nio.file.Path> roots) {
        requireFx(); workspaceWindow = window; workspaceRoots = roots;
    }
    @Override public CompletionStage<Boolean> executeHostCommand(de.richmarkdown.plugins.HostCommand request) {
        return onFx(() -> {
            authorize(request.documentId(), request.requiredPermission());
            var window = workspaceWindow;
            if (window == null || window.getWorkspace() != null && window.getWorkspace().activeDocument() != window) throw new SecurityException("Active host document required");
            if (request.requiredPermission().equals("host.commands.editing") && !editor.getControl().isEditable()) throw new SecurityException("Read-only document");
            var commands = window.getCommandRegistry(); commands.refresh();
            return commands.execute(request.commandId());
        });
    }
    @Override public CompletionStage<de.richmarkdown.plugins.PluginWorkspace.Result> workspace(de.richmarkdown.plugins.PluginWorkspace.Request request) {
        if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.READ_FILE
                || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.WRITE_FILE
                || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN
                || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.LIST_MARKDOWN
                || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_FILE) {
            try {
                final java.util.Map<String,java.nio.file.Path> roots;
                synchronized (this) {
                    authorize(request.documentId(), request.requiredPermission());
                    if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_FILE
                            || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN)
                        authorize(request.documentId(), "workspace.files.read");
                    roots = workspaceRoots;
                    if (!roots.containsKey(request.target())) throw new SecurityException("Root denied");
                }
                return CompletableFuture.supplyAsync(() -> {
                    Runnable check = () -> {
                        authorize(request.documentId(), request.requiredPermission());
                        if (roots != workspaceRoots) throw new SecurityException("Workspace roots revoked");
                    };
                    try {
                        if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.LIST_MARKDOWN) {
                            var listing = PluginWorkspaceFiles.markdownFiles(roots.get(request.target()), check);
                            synchronized (this) { check.run(); }
                            return workspaceResult(request.target(), String.join("\n", listing.paths()), 0, listing.complete());
                        }
                        if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.WRITE_FILE) {
                            byte[] bytes = java.util.Base64.getDecoder().decode(request.content());
                            PluginWorkspaceFiles.write(roots.get(request.target()), request.path(), bytes, this, check);
                            return workspaceResult("", "", bytes.length, true);
                        }
                        if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN) {
                            var root = roots.get(request.target());
                            byte[] bytes = PluginWorkspaceFiles.read(root, request.path(), 0, 262145);
                            if (bytes.length > 262144) throw new IllegalArgumentException("Open file budget");
                            var installed = ProjectMarkdown.prepare(root.resolve(request.path()), bytes, request.offset());
                            return onFx(() -> {
                                check.run();
                                authorize(request.documentId(), "workspace.files.read");
                                workspaceWindows();
                                var workspace = workspaceWindow.getWorkspace();
                                if (workspace == null) throw new UnsupportedOperationException("Tab host unavailable");
                                workspace.openProjectMarkdown(installed.file(), installed.document(),
                                        installed.fingerprint(), installed.position());
                                return workspaceResult("", "", 0, true);
                            }).toCompletableFuture().join();
                        }
                        int limit = request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_FILE ? 262145 : 65536;
                        byte[] bytes = PluginWorkspaceFiles.read(roots.get(request.target()), request.path(), request.offset(), limit);
                        synchronized (this) { check.run(); }
                        if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_FILE) {
                            if (bytes.length > 262144) throw new IllegalArgumentException("Open file budget");
                            String source = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                            return onFx(() -> { check.run(); return newWorkspaceTab(source); }).toCompletableFuture().join();
                        }
                        return workspaceResult("", java.util.Base64.getEncoder().encodeToString(bytes), request.offset() + bytes.length, bytes.length < limit);
                    } catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                }, PREPARATION);
            } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
        }
        return onFx(() -> {
            authorize(request.documentId(), request.requiredPermission());
            var windows = workspaceWindows();
            workspaceIds.keySet().retainAll(windows);
            for (var window : windows) workspaceIds.computeIfAbsent(window, ignored -> UUID.randomUUID().toString());
            return switch (request.operation()) {
                case LIST -> new de.richmarkdown.plugins.PluginWorkspace.Result(windows.stream().map(window ->
                    new de.richmarkdown.plugins.PluginWorkspace.OpenDocument(workspaceIds.get(window), window.getTitle(), window.isReadOnly(), window.getEditor().isModified(), "")).toList(), "", "", 0, true);
                case NEW_TAB -> newWorkspaceTab(request.content());
                case READ_DOCUMENT, FOCUS -> {
                    var target = windows.stream().filter(window -> request.target().equals(workspaceIds.get(window))).findFirst().orElseThrow(() -> new SecurityException("Foreign or closed workspace document"));
                    if (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.FOCUS) {
                        if (target.getWorkspace() != null) target.getWorkspace().focusDocument(target);
                        yield workspaceResult(request.target(), "", 0, true);
                    }
                    String text = target.getEditor().getDocumentSnapshot().getText();
                    if (request.offset() > text.length() || request.offset() > 0 && request.offset() < text.length() && Character.isLowSurrogate(text.charAt(request.offset()))) throw new IllegalArgumentException("Workspace source offset");
                    int end = Math.min(text.length(), request.offset() + 65536);
                    if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) end--;
                    yield workspaceResult(request.target(), text.substring(request.offset(), end), end, end == text.length());
                }
                default -> throw new IllegalArgumentException("Workspace operation");
            };
        });
    }
    private java.util.List<de.richmarkdown.ui.EditorWindow> workspaceWindows() {
        if (workspaceWindow == null) throw new UnsupportedOperationException("Host workspace unavailable");
        var workspace = workspaceWindow.getWorkspace();
        if (workspace == null) return java.util.List.of(workspaceWindow);
        var windows = workspace.openDocuments();
        if (!windows.contains(workspaceWindow)) throw new SecurityException("Origin document closed");
        return windows;
    }
    private de.richmarkdown.plugins.PluginWorkspace.Result newWorkspaceTab(String content) {
        workspaceWindows();
        if (workspaceWindow.getWorkspace() == null) throw new UnsupportedOperationException("Tab host unavailable");
        var target = workspaceWindow.getWorkspace().newDocument(); target.getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document(content));
        var id = UUID.randomUUID().toString(); workspaceIds.put(target, id);
        return workspaceResult(id, "", 0, true);
    }
    private static de.richmarkdown.plugins.PluginWorkspace.Result workspaceResult(String target, String content, int next, boolean eof) {
        return new de.richmarkdown.plugins.PluginWorkspace.Result(java.util.List.of(), target, content, next, eof);
    }
    private String pluginId = "";
    void setPluginId(String id) { requireFx(); pluginId = Objects.requireNonNull(id); }
    private MarkdownEditor editor;
    private final String documentId = UUID.randomUUID().toString();
    private final Set<String> permissions;
    private java.util.function.Consumer<de.richmarkdown.plugins.PluginView> viewHandler;
    private long lastView;
    private de.richmarkdown.plugins.PluginView currentView;
    private java.util.List<PluginDiagnosticRanges.Range> diagnosticRanges = java.util.List.of();
    private Document observed;
    private long revision;
    private java.util.Map<String,byte[]> exportAssets = java.util.Map.of();
    private PluginExportBundle activeResources;
    private PluginExportOutput activeOutput;
    private Object exportGeneration = new Object();

    void setExportAssets(java.util.Map<String,byte[]> assets) {
        requireFx();
        synchronized (this) { exportAssets = assets; exportGeneration = new Object(); activeResources = null; activeOutput = null; }
    }

    synchronized void requireResourceContent() {
        requireFieldContent(); authorize(documentId, de.richmarkdown.plugins.PluginResources.PERMISSION);
        requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT);
    }

    synchronized void requireStreamContent() {
        requireResourceContent(); authorize(documentId, de.richmarkdown.plugins.PluginStreamExport.PERMISSION);
    }

    synchronized void requireSourceContent() {
        requireStreamContent(); authorize(documentId, de.richmarkdown.plugins.PluginSourceExport.PERMISSION);
    }

    synchronized void beginSourceExport(PluginSourceBundles.Bundle bundle) {
        requireSourceContent(); beginExport(bundle); activeOutput = new PluginExportOutput();
    }

    synchronized void beginStreamExport(PluginResourceBundles.Bundle bundle) {
        requireStreamContent(); beginResourceExport(bundle); activeOutput = new PluginExportOutput();
    }

    byte[] finishStreamExport(PluginExportBundle bundle, de.richmarkdown.plugins.PluginStreamExport.Result summary) {
        java.util.List<byte[]> chunks;
        synchronized (this) {
            requireExportContent(bundle);
            if (activeResources != bundle || activeOutput == null) throw new SecurityException("Output revoked");
            chunks = activeOutput.seal(summary);
            // Seal against late output while checking the hash outside the session lock.
            activeOutput = null;
        }
        byte[] bytes = PluginExportOutput.collect(chunks, summary);
        synchronized (this) {
            requireExportContent(bundle);
            if (activeResources != bundle) throw new SecurityException("Output revoked");
            activeResources = null;
        }
        return bytes;
    }

    @Override public CompletionStage<Integer> writeExportChunk(de.richmarkdown.plugins.PluginStreamExport.Write write) {
        try {
            synchronized (this) {
                requireStreamContent();
                if (activeResources == null || activeOutput == null) throw new SecurityException("No active output");
                requireExportContent(activeResources);
                if (!activeResources.documentId().equals(write.documentId()) || activeResources.revision() != write.revision()
                        || !activeResources.exportId().equals(write.exportId())) throw new SecurityException("Foreign output");
                return CompletableFuture.completedFuture(activeOutput.append(write));
            }
        } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
    }

    private void requireExportContent(PluginExportBundle bundle) {
        if (bundle instanceof PluginSourceBundles.Bundle) requireSourceContent(); else requireStreamContent();
    }

    PluginSourceBundles.Capture captureSourceExport(String formatId) {
        int caret = modelExportCaret(de.richmarkdown.plugins.PluginSourceExport.MAX_BYTES); var current = snapshot();
        java.util.Map<String,byte[]> assets; Object generation;
        synchronized (this) { requireSourceContent(); assets = exportAssets; generation = exportGeneration; }
        return PluginSourceBundles.capture(observed, caret, documentId, current.revision(), formatId, assets, generation);
    }

    CompletionStage<PluginSourceBundles.Bundle> prepareSourceExport(PluginSourceBundles.Capture capture,
            java.util.function.BooleanSupplier cancelled) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return PluginSourceBundles.prepare(capture, () -> {
                        synchronized (this) { requireSourceContent(); requireResourceGeneration(capture.generation()); }
                        return !cancelled.getAsBoolean();
                    });
                } catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
            }, PREPARATION);
        } catch (java.util.concurrent.RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }

    @Override public CompletionStage<de.richmarkdown.plugins.PluginSourceExport.Chunk> readExportSource(de.richmarkdown.plugins.PluginSourceExport.Read read) {
        try {
            PluginSourceBundles.Bundle bundle;
            synchronized (this) {
                requireSourceContent();
                if (!(activeResources instanceof PluginSourceBundles.Bundle source)) throw new SecurityException("No active source export");
                bundle = source;
            }
            var chunk = bundle.readSource(read);
            synchronized (this) {
                requireSourceContent();
                if (bundle != activeResources) throw new SecurityException("Source export revoked");
                return CompletableFuture.completedFuture(chunk);
            }
        } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
    }

    PluginResourceBundles.Capture captureResourceExport(String formatId) {
        int caret = modelExportCaret(); var current = snapshot();
        java.util.Map<String,byte[]> assets; Object generation;
        synchronized (this) { requireResourceContent(); assets = exportAssets; generation = exportGeneration; }
        return PluginResourceBundles.capture(observed, caret, documentId, current.revision(), formatId, assets, generation);
    }

    CompletionStage<PluginResourceBundles.Bundle> prepareResourceExport(PluginResourceBundles.Capture capture,
            java.util.function.BooleanSupplier cancelled) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return PluginResourceBundles.prepare(capture, () -> {
                        requireResourceGeneration(capture.generation()); return !cancelled.getAsBoolean();
                    });
                } catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
            }, PREPARATION);
        } catch (java.util.concurrent.RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }

    private synchronized void requireResourceGeneration(Object generation) {
        requireResourceContent();
        if (generation != exportGeneration) throw new SecurityException("Resource selection replaced");
    }

    synchronized void beginResourceExport(PluginResourceBundles.Bundle bundle) {
        beginExport(bundle);
    }

    private void beginExport(PluginExportBundle bundle) {
        requireResourceGeneration(bundle.generation());
        if (activeResources != null) throw new IllegalStateException("Resource export already active");
        if (!bundle.documentId().equals(documentId)) throw new SecurityException("Foreign resource export");
        activeResources = bundle;
    }

    synchronized void finishResourceExport(PluginResourceBundles.Bundle bundle) {
        requireResourceContent();
        if (activeResources != bundle) throw new SecurityException("Resource export revoked");
        activeResources = null; activeOutput = null;
    }

    synchronized void endResourceExport(PluginExportBundle bundle) {
        if (activeResources == bundle) { activeResources = null; activeOutput = null; }
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.PluginResources.Chunk> readExportResource(de.richmarkdown.plugins.PluginResources.Read read) {
        try {
            PluginExportBundle bundle;
            synchronized (this) {
                requireResourceContent(); bundle = activeResources;
                if (bundle == null) throw new SecurityException("No active resource export");
                if (bundle instanceof PluginSourceBundles.Bundle) requireSourceContent();
            }
            var chunk = bundle.read(read);
            synchronized (this) {
                requireResourceContent();
                if (bundle instanceof PluginSourceBundles.Bundle) requireSourceContent();
                if (bundle != activeResources) throw new SecurityException("Resource export revoked");
                return CompletableFuture.completedFuture(chunk);
            }
        } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
    }
    private final java.util.concurrent.atomic.AtomicBoolean revoked = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.Semaphore admission = new java.util.concurrent.Semaphore(1);

    /** Registers one editor with the effective administrator and host permissions. Call on FX. */
    public EditorPluginSession(MarkdownEditor editor, Set<String> permissions) {
        requireFx();
        this.editor = Objects.requireNonNull(editor);
        this.permissions = Set.copyOf(permissions);
    }

    /** Registers a trusted host renderer. The renderer runs on FX and must only create host-owned UI. */
    public EditorPluginSession(MarkdownEditor editor, Set<String> permissions,
            java.util.function.Consumer<de.richmarkdown.plugins.PluginView> viewHandler) {
        this(editor, permissions);
        this.viewHandler = Objects.requireNonNull(viewHandler);
    }

    @Override
    public CompletionStage<Void> publishView(de.richmarkdown.plugins.PluginView view) {
        Objects.requireNonNull(view);
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(
                new IllegalStateException("Editor registration closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(view.documentId(), "views");
            if (viewHandler == null) throw new UnsupportedOperationException("No host renderer registered");
            long now = System.nanoTime();
            if (lastView != 0 && now - lastView < java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(100)) {
                throw new java.util.concurrent.RejectedExecutionException("View publication rate exceeded");
            }
            var current = snapshot(); view.validateAgainst(current);
            if (!view.diagnostics().isEmpty() && current.text().length() > 16 * 1024 * 1024) {
                throw new IllegalArgumentException("Document exceeds diagnostic preparation limit");
            }
            return observed;
        }).thenCompose(document -> CompletableFuture.supplyAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Editor registration revoked");
            return PluginDiagnosticRanges.prepare(document, view);
        }, PREPARATION)).thenCompose(ranges -> dispatchFx(() -> {
            authorize(view.documentId(), "views"); view.validateAgainst(snapshot());
            var previous = currentView; var previousRanges = diagnosticRanges;
            currentView = view; diagnosticRanges = ranges;
            lastView = System.nanoTime();
            try { viewHandler.accept(view); }
            catch (RuntimeException failure) { currentView = previous; diagnosticRanges = previousRanges; throw failure; }
            return (Void) null;
        }));
        return releaseAfter(operation);
    }

    /** Host-only presentation data; never exposed through PluginContext or the broker. */
    java.util.List<PluginDiagnosticRanges.Range> diagnosticRanges(de.richmarkdown.plugins.PluginView view) {
        requireFx();
        authorize(view.documentId(), "views");
        if (view != currentView) throw new IllegalStateException("View replaced");
        return diagnosticRanges;
    }

    /** A user gesture on host-owned diagnostics, not a service plugins can invoke. */
    CompletionStage<Void> navigateDiagnostic(de.richmarkdown.plugins.PluginView view, int index) {
        return onFx(() -> {
            authorize(view.documentId(), "views");
            if (view != currentView) throw new IllegalStateException("View replaced");
            view.validateAgainst(snapshot());
            var range = diagnosticRanges.get(index);
            if (!(editor.getControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) {
                throw new IllegalStateException("Editor is not ready");
            }
            var model = skin.getViewModel();
            model.setCaretPosition(range.end());
            model.setSelection(range.start() == range.end() ? com.gluonhq.richtextarea.Selection.UNDEFINED
                    : new com.gluonhq.richtextarea.Selection(range.start(), range.end()));
            editor.revealPosition(range.start());
            editor.getControl().requestFocus();
            return null;
        });
    }

    /** Captures lifecycle metadata for this scope. Only trusted host code calls this method, on FX. */
    public de.richmarkdown.plugins.DocumentEvent documentEvent(de.richmarkdown.plugins.DocumentEvent.Kind kind) {
        requireFx();
        authorize(documentId, "document.events");
        var current = snapshot();
        return new de.richmarkdown.plugins.DocumentEvent(documentId, current.revision(), kind, current.readOnly());
    }

    de.richmarkdown.plugins.DocumentSnapshot eventSnapshotV2() {
        requireFx(); authorize(documentId, "document.events.v2"); return snapshot();
    }

    /** Stable identifier to pass through the authorized broker context. */
    public String documentId() { return documentId; }

    record RenderSource(DocumentSnapshot snapshot, Document document) { }

    RenderSource captureRender(de.richmarkdown.plugins.PluginRenderers.Kind kind) {
        requireFx();
        authorize(documentId, kind.permission()); authorize(documentId, "document.read");
        var current = snapshot();
        if (current.text().length() > de.richmarkdown.plugins.PluginRenderers.MAX_BYTES || observed.getDecorations().size() > 4096) {
            throw new IllegalArgumentException("Document exceeds render source limit");
        }
        return new RenderSource(current, observed);
    }

    CompletionStage<String> renderInput(RenderSource source) {
        return CompletableFuture.supplyAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Renderer registration revoked");
            validateRenderBudget(source.document());
            return new de.richmarkdown.markdown.MarkdownWriter().write(source.document());
        }, PREPARATION);
    }

    CompletionStage<Document> renderOutput(de.richmarkdown.plugins.PluginDocument.Result content, Document source) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                if (revoked.get()) throw new IllegalStateException("Renderer registration revoked");
                return PluginRenderedDocuments.create(content, source);
            }, PREPARATION);
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            return CompletableFuture.failedFuture(busy);
        }
    }

    /** Bounds metadata expansion before constructing the Markdown model or output string. */
    private static void validateRenderBudget(Document document) { validateRenderBudget(document, 4L * de.richmarkdown.plugins.PluginRenderers.MAX_BYTES); }

    private static void validateRenderBudget(Document document, long budget) {
        long cost = document.getText().length();
        for (var run : document.getDecorations()) {
            long metadata = 0;
            if (run.getDecoration() instanceof com.gluonhq.richtextarea.model.TextDecoration text) {
                // The normal transparent background contributes no Markdown data or marker decoding.
                long background = "transparent".equals(text.getBackground()) ? 0 : renderLength(text.getBackground());
                metadata = renderLength(text.getURL()) + background + renderLength(text.getCodeLanguage());
            } else if (run.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration image) {
                metadata = renderLength(image.getUrl()) + renderLength(image.getLink());
            }
            var paragraph = run.getParagraphDecoration();
            if (paragraph != null) {
                int indentation = paragraph.getIndentationLevel();
                if (indentation < 0 || indentation > 32) throw new IllegalArgumentException("Render indentation exceeds budget");
                metadata += 2L * indentation;
                var table = paragraph.getTableDecoration();
                if (table != null && (long) table.getRows() * table.getColumns() > 4096) {
                    throw new IllegalArgumentException("Render table exceeds budget");
                }
            }
            cost += Math.max(1L, run.getLength()) * metadata;
            if (cost > budget) {
                throw new IllegalArgumentException("Render source metadata exceeds budget");
            }
        }
    }

    private static long renderLength(String value) { return value == null ? 0 : value.length(); }

    void validateRender(RenderSource source, de.richmarkdown.plugins.PluginRenderers.Kind kind) {
        requireFx(); authorize(documentId, kind.permission()); authorize(documentId, "document.read");
        if (snapshot().revision() != source.snapshot().revision()) throw new IllegalStateException("Render source changed");
    }

    CompletionStage<Long> applyRendered(RenderSource source, de.richmarkdown.plugins.PluginDocument.Result content,
            Set<String> signedPermissions, java.util.function.BooleanSupplier cancelled) {
        var required = new java.util.HashSet<>(content.document().mutationPermissions());
        required.addAll(Set.of("markdown.render", "document.read"));
        if (signedPermissions.contains(de.richmarkdown.plugins.PluginDocument.PERMISSION)) required.add(de.richmarkdown.plugins.PluginDocument.PERMISSION);
        if (!signedPermissions.containsAll(required)) return CompletableFuture.failedFuture(new SecurityException("Markdown replacement not granted"));
        var effective = new java.util.HashSet<>(permissions); effective.retainAll(signedPermissions);
        var edit = new DocumentEdit(documentId, source.snapshot().revision(), java.util.List.of(
                new de.richmarkdown.plugins.TextEdit(0, source.snapshot().text().length(), "")));
        return prepareTransaction(documentId, "markdown.render", current -> {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Render cancelled");
            for (String permission : required) authorize(documentId, permission);
            edit.validateAgainst(current);
        }, original -> {
            PluginContentEdits.text(original, edit, effective);
            return PluginRenderedDocuments.create(content, original);
        });
    }

    synchronized void requireRichContent() { authorize(documentId, de.richmarkdown.plugins.PluginDocument.PERMISSION); }

    synchronized void requireModelContent() { authorize(documentId, de.richmarkdown.plugins.PluginModelExport.PERMISSION); }

    synchronized void requireFieldContent() { requireModelContent(); authorize(documentId, de.richmarkdown.plugins.PluginFieldModelExport.PERMISSION); }

    de.richmarkdown.plugins.PluginModelExport.Request captureModelExport(String formatId) {
        int caret = modelExportCaret(); var current = snapshot();
        return new de.richmarkdown.plugins.PluginModelExport.Request(documentId, current.revision(), formatId, PluginModelSnapshots.capture(observed, caret));
    }

    de.richmarkdown.plugins.PluginFieldModelExport.Request captureFieldModelExport(String formatId) {
        int caret = modelExportCaret(); requireFieldContent(); var current = snapshot();
        var captured = PluginModelSnapshots.captureFields(observed, caret);
        return new de.richmarkdown.plugins.PluginFieldModelExport.Request(
                new de.richmarkdown.plugins.PluginModelExport.Request(documentId, current.revision(), formatId, captured.model()), captured.fields());
    }

    private int modelExportCaret() { return modelExportCaret(de.richmarkdown.plugins.PluginModelExport.MAX_BYTES); }

    private int modelExportCaret(int maxText) {
        requireFx(); requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT); requireModelContent();
        snapshot();
        if (observed.getText().length() > maxText) {
            throw new IllegalArgumentException("Document exceeds model export budget");
        }
        if (!(editor.getControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) {
            throw new IllegalStateException("Editor is not ready");
        }
        var model = skin.getViewModel();
        int position = model.getCaretPosition();
        // The shared content snapshot deliberately caches a neutral caret.
        return position < 0 ? observed.getText().length() : model.getTextBuffer().getText(0, position).length();
    }

    RenderSource captureBinaryExport() {
        requireFx(); requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT); requireRichContent();
        var current = snapshot();
        if (current.text().length() > de.richmarkdown.plugins.PluginRenderers.MAX_BYTES || observed.getDecorations().size() > 4096) {
            throw new IllegalArgumentException("Document exceeds export source limit");
        }
        return new RenderSource(current, observed);
    }

    CompletionStage<Long> appendRichImport(DocumentSnapshot captured, de.richmarkdown.plugins.PluginDocument content,
            Set<String> signedPermissions, java.util.function.BooleanSupplier cancelled) {
        var required = new java.util.HashSet<>(content.mutationPermissions());
        required.add(de.richmarkdown.plugins.PluginDocument.PERMISSION); required.add("file.import");
        if (!signedPermissions.containsAll(required)) return CompletableFuture.failedFuture(new SecurityException("Rich import not granted"));
        return prepareTransaction(documentId, "file.import", current -> {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Import cancelled");
            for (String permission : required) authorize(documentId, permission);
            if (current.readOnly() || current.revision() != captured.revision()) throw new IllegalStateException("Import source changed");
        }, original -> {
            var insertion = PluginRenderedDocuments.create(new de.richmarkdown.plugins.PluginDocument.Result(true, content), original);
            if (!original.getText().isEmpty() && !original.getText().endsWith("\n") && !content.blocks().isEmpty()) {
                insertion = PluginTableEdits.splice(new Document("\n"), 1, 1, insertion);
            }
            if ((long) original.getText().length() + insertion.getText().length() > 16 * 1024 * 1024) throw new IllegalArgumentException("Import exceeds document limit");
            return PluginTableEdits.splice(original, original.getText().length(), original.getText().length(), insertion);
        });
    }

    /** Host-only import capture. File bytes do not grant the plugin access to existing document text. */
    DocumentSnapshot captureFileImport() {
        requireFx();
        requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction.IMPORT);
        var current = snapshot();
        if (current.readOnly() || current.text().length() > 16 * 1024 * 1024) {
            throw new IllegalStateException("Document cannot accept file import");
        }
        return current;
    }

    /** Host-only access check, also usable before background file I/O. */
    synchronized void requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction direction) {
        authorize(documentId, direction.permission());
        authorize(documentId, direction == de.richmarkdown.plugins.PluginFileFormats.Direction.IMPORT
                ? "document.edit" : "document.read");
    }

    /** Appends a literal import in one revision-bound undo transaction. */
    CompletionStage<Long> appendFileImport(DocumentSnapshot captured, de.richmarkdown.plugins.PluginFileFormats.Content content,
            java.util.function.BooleanSupplier cancelled) {
        var edit = new DocumentEdit(documentId, captured.revision(), java.util.List.of(
                new de.richmarkdown.plugins.TextEdit(captured.text().length(), captured.text().length(), content.text())));
        return prepareTransaction(documentId, "file.import", current -> {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Import cancelled");
            authorize(documentId, "document.edit"); edit.validateAgainst(current);
            if ((long) current.text().length() + content.text().length() > 16 * 1024 * 1024) {
                throw new IllegalArgumentException("Imported document exceeds preparation limit");
            }
        }, document -> PluginContentEdits.text(document, edit, permissions));
    }

    java.nio.file.Path currentFileForExport() {
        requireFx(); requireFilePermission(de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT);
        return editor.getCurrentFile().map(file -> file.toPath().toAbsolutePath().normalize()).orElse(null);
    }

    @Override
    public CompletionStage<DocumentSnapshot> readDocument(String id) {
        return readDocument(id, 1);
    }

    /** Trusted v2 host read; the broker separately checks signed grants and document registration. */
    @Override
    public CompletionStage<DocumentSnapshot> readDocumentV2(String id) {
        return readDocument(id, 2);
    }

    private CompletionStage<DocumentSnapshot> readDocument(String id, int apiVersion) {
        return onFx(() -> {
            authorize(id, "document.read");
            var current = snapshot();
            de.richmarkdown.plugins.PluginDocumentReads.validate(current, apiVersion);
            return current;
        });
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentCaret> readDocumentCaret(String id) {
        return onFx(() -> {
            authorize(id, "document.caret.read");
            var current = snapshot();
            int caret = editor.getControl().getCaretPosition();
            if (caret < 0 || caret > current.text().length()
                    || caret > 0 && caret < current.text().length()
                    && Character.isSurrogatePair(current.text().charAt(caret - 1), current.text().charAt(caret))) {
                throw new IllegalStateException("Editor caret unavailable");
            }
            return new de.richmarkdown.plugins.DocumentCaret(id, current.revision(), caret);
        });
    }

    @Override
    public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
        return onFx(() -> {
            authorize(id, "document.read");
            return DocumentSlice.from(snapshot(), start, end);
        });
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentCommand.Result> executeDocumentCommand(
            de.richmarkdown.plugins.DocumentCommand command) {
        Objects.requireNonNull(command);
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(
                new IllegalStateException("Editor registration closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(command.documentId(), command.requiredPermission());
            var current = snapshot(); command.validateAgainst(current);
            if (current.text().length() > 16 * 1024 * 1024) throw new IllegalArgumentException("Document exceeds command preparation limit");
            return observed;
        }).thenCompose(document -> CompletableFuture.runAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Editor registration revoked");
            if (command.kind() == de.richmarkdown.plugins.DocumentCommand.Kind.SELECT_RANGE) {
                validateAtomicBoundaries(document, new DocumentEdit(command.documentId(), command.revision(),
                        java.util.List.of(new de.richmarkdown.plugins.TextEdit(command.start(), command.end(), ""))));
            } else if (command.kind() == de.richmarkdown.plugins.DocumentCommand.Kind.REVEAL_POSITION) {
                validateAtomicBoundaries(document, new DocumentEdit(command.documentId(), command.revision(),
                        java.util.List.of(new de.richmarkdown.plugins.TextEdit(command.start(), command.start(), ""))));
            }
        }, PREPARATION)).thenCompose(ignored -> dispatchFx(() -> {
            authorize(command.documentId(), command.requiredPermission());
            command.validateAgainst(snapshot());
            if (!(editor.getControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) {
                throw new IllegalStateException("Editor is not ready");
            }
            var model = skin.getViewModel();
            boolean performed = true;
            switch (command.kind()) {
                case UNDO -> performed = model.undoImmediately();
                case REDO -> performed = model.redoImmediately();
                case SELECT_ALL -> {
                    model.setCaretPosition(model.getTextLength());
                    model.setSelection(new com.gluonhq.richtextarea.Selection(0, model.getTextLength()));
                }
                case CLEAR_SELECTION -> model.clearSelection();
                case SELECT_RANGE -> {
                    var buffer = model.getTextBuffer();
                    int start = buffer.getInternalPosition(command.start());
                    int end = buffer.getInternalPosition(command.end());
                    if (start < 0 || end < start) throw new IllegalArgumentException("Invalid editor range");
                    model.setCaretPosition(end);
                    model.setSelection(new com.gluonhq.richtextarea.Selection(start, end));
                }
                case REVEAL_POSITION -> {
                    int position = model.getTextBuffer().getInternalPosition(command.start());
                    if (position < 0) throw new IllegalArgumentException("Invalid editor position");
                    editor.revealPosition(position);
                }
            }
            return new de.richmarkdown.plugins.DocumentCommand.Result(documentId, snapshot().revision(), performed);
        }));
        return releaseAfter(operation);
    }

    @Override
    public CompletionStage<Long> applyEdit(DocumentEdit edit) {
        Objects.requireNonNull(edit);
        if (edit.changes().size() == 1) {
            var change = edit.changes().getFirst();
            if (change.end() - change.start() == 1 && isTaskState(change.text())) {
                return onFx(() -> replaceTaskState(edit, change))
                        .thenCompose(result -> result >= 0 ? CompletableFuture.completedFuture(result) : applyTextTransaction(edit));
            }
        }
        return applyTextTransaction(edit);
    }

    private static boolean isTaskState(String value) {
        return value.equals(" ") || value.equals("x") || value.equals("X");
    }

    /**
     * Replace only the marker. In particular, keep the styles on each side and
     * avoid rebuilding the text buffer, the undo history and the paragraph list.
     */
    private long replaceTaskState(DocumentEdit edit, de.richmarkdown.plugins.TextEdit change) {
        authorize(edit.documentId(), "document.edit");
        var current = snapshot();
        edit.validateAgainst(current);
        var text = current.text();
        int at = change.start();
        if (at == 0 || change.end() >= text.length() || text.charAt(at - 1) != '['
                || text.charAt(change.end()) != ']' || !isTaskState(text.substring(at, at + 1))
                || !(editor.getControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) return -1;
        var style = PluginDocumentStructure.decorationAt(observed, at);
        if (!(style.getDecoration() instanceof com.gluonhq.richtextarea.model.TextDecoration)) return -1;

        var model = skin.getViewModel();
        var buffer = model.getTextBuffer();
        int start = buffer.getInternalPosition(at);
        if (start < 0 || buffer.getInternalPosition(at + 1) != start + 1
                || buffer.getExportedPosition(start) != at
                || buffer.getExportedPosition(start + 1) != at + 1) return -1;
        boolean[] ordinary = {false};
        buffer.walkFragments((unit, decoration) -> ordinary[0] = unit instanceof com.gluonhq.richtextarea.model.TextUnit,
                start, start + 1);
        if (!ordinary[0]) return -1;
        int caret = buffer.getExportedPosition(Math.max(0, model.getCaretPosition()));
        var selection = model.getSelection();
        var exportedSelection = selection.isDefined() ? new com.gluonhq.richtextarea.Selection(
                buffer.getExportedPosition(selection.getStart()), buffer.getExportedPosition(selection.getEnd()))
                : com.gluonhq.richtextarea.Selection.UNDEFINED;
        var run = new com.gluonhq.richtextarea.model.DecorationModel(0, 1, style.getDecoration(),
                style.getParagraphDecoration());
        editor.replaceRange(at, at + 1, new Document(change.text(), java.util.List.of(run), caret), exportedSelection);
        return snapshot().revision();
    }

    private CompletionStage<Long> applyTextTransaction(DocumentEdit edit) {
        return prepareTransaction(edit.documentId(), "document.edit", snapshot -> {
            edit.validateAgainst(snapshot);
            long length = snapshot.text().length();
            for (var change : edit.changes()) length += (long) change.text().length() - (change.end() - change.start());
            if (length > 16 * 1024 * 1024) throw new IllegalArgumentException("Plugin edit exceeds document preparation limit");
        }, document -> PluginContentEdits.text(document, edit, permissions));
    }

    @Override
    public CompletionStage<Long> applyFormatting(de.richmarkdown.plugins.DocumentFormatting formatting) {
        Objects.requireNonNull(formatting);
        return prepareTransaction(formatting.documentId(), "document.format", formatting::validateAgainst,
                document -> formatted(document, formatting));
    }

    @Override
    public CompletionStage<Long> applyParagraphFormatting(de.richmarkdown.plugins.DocumentParagraphFormatting formatting) {
        Objects.requireNonNull(formatting);
        return prepareTransaction(formatting.documentId(), "document.paragraphs", formatting::validateAgainst,
                document -> PluginParagraphEdits.apply(document, formatting));
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentTable.Snapshot> readTable(de.richmarkdown.plugins.DocumentPosition query) {
        Objects.requireNonNull(query);
        return prepareRead(query.documentId(), query::validateAgainst,
                (document, readOnly) -> PluginTableEdits.read(document, query, readOnly));
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentObjects> readObjects(de.richmarkdown.plugins.DocumentObjects.Query query) {
        Objects.requireNonNull(query);
        return prepareRead(query.documentId(), query::validateAgainst,
                (document, readOnly) -> PluginDocumentObjects.read(document, query, readOnly));
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentTable.Snapshot> readRichTable(de.richmarkdown.plugins.DocumentPosition query) {
        Objects.requireNonNull(query);
        return prepareRead(query.documentId(), query::validateAgainst,
                (document, readOnly) -> PluginTableEdits.readRich(document, query, readOnly));
    }

    @Override
    public CompletionStage<de.richmarkdown.plugins.DocumentStructure> readStructure(de.richmarkdown.plugins.DocumentStructure.Query query) {
        Objects.requireNonNull(query);
        return prepareRead(query.documentId(), query::validateAgainst,
                (document, readOnly) -> PluginDocumentStructure.read(document, query, readOnly));
    }

    @Override
    public CompletionStage<Long> applyTableEdit(de.richmarkdown.plugins.DocumentTableEdit edit) {
        Objects.requireNonNull(edit);
        return prepareTransaction(edit.documentId(), "document.tables", snapshot -> {
            for (String permission : edit.requiredPermissions()) authorize(edit.documentId(), permission);
            edit.validateAgainst(snapshot);
        }, document -> PluginTableEdits.apply(document, edit));
    }

    @Override
    public CompletionStage<Long> applyLinks(de.richmarkdown.plugins.DocumentLinks links) {
        Objects.requireNonNull(links);
        return prepareTransaction(links.documentId(), "document.links", links::validateAgainst, document -> PluginContentEdits.links(document, links));
    }

    @Override
    public CompletionStage<Long> applyImageEdit(de.richmarkdown.plugins.DocumentImageEdit edit) {
        Objects.requireNonNull(edit);
        return prepareTransaction(edit.documentId(), "document.images", edit::validateAgainst, document -> PluginContentEdits.image(document, edit));
    }

    @Override
    public CompletionStage<Long> applyBlockEdit(de.richmarkdown.plugins.DocumentBlockEdit edit) {
        Objects.requireNonNull(edit);
        return prepareTransaction(edit.documentId(), "document.blocks", edit::validateAgainst, document -> PluginContentEdits.block(document, edit));
    }

    private de.richmarkdown.plugins.EditorHooks.Registration hookRegistration;
    private EditorInputHooks inputHooks;
    private javafx.event.EventHandler<javafx.scene.input.MouseEvent> interactionFilter;
    private void updateInteractions(boolean enabled) {
        if (interactionFilter != null) editor.getControl().removeEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, interactionFilter);
        interactionFilter = null;
        if (!enabled) return;
        interactionFilter = event -> {
            if (EditorInputHooks.isHostReplay(editor.getControl()) || event.isConsumed() || event.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            javafx.scene.Node target = event.getTarget() instanceof javafx.scene.Node node ? node : null;
            String link = null; String interactionKind = "LINK";
            for (var node = target; node != null && node != editor.getControl(); node = node.getParent()) {
                Object value = node.getProperties().get("rta.link"); if (value instanceof String text) { link = text; break; }
                Object object = node.getProperties().get("rta.object"); if (object instanceof String text) { link = text; interactionKind = "OBJECT"; break; }
            }
            if (link == null || link.length() > 16384) return;
            var control = editor.getControl();
            if (!(control.getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) return;
            var buffer = skin.getViewModel().getTextBuffer(); long current = buffer.getRevision();
            event.consume(); var originalTarget = target;
            invokeHook(interactionKind, link).toCompletableFuture().completeOnTimeout(de.richmarkdown.plugins.EditorHooks.Result.declined(), hookRegistration.timeoutMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                    .whenComplete((result, failure) -> Platform.runLater(() -> {
                        if (control.getSkin() != skin || skin.getViewModel().getTextBuffer() != buffer || buffer.getRevision() != current) return;
                        if (revoked.get() || failure != null || result == null || !result.handled()) {
                            EditorInputHooks.hostReplay(control, () -> originalTarget.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                                    event.getX(), event.getY(), event.getScreenX(), event.getScreenY(), event.getButton(), event.getClickCount(),
                                    event.isShiftDown(), event.isControlDown(), event.isAltDown(), event.isMetaDown(), event.isPrimaryButtonDown(),
                                    event.isMiddleButtonDown(), event.isSecondaryButtonDown(), event.isSynthesized(), event.isPopupTrigger(), event.isStillSincePress(), event.getPickResult())));
                        }
                    }));
        };
        editor.getControl().addEventFilter(javafx.scene.input.MouseEvent.MOUSE_CLICKED, interactionFilter);
    }
    private java.util.function.Function<de.richmarkdown.plugins.EditorHooks.Request,CompletionStage<de.richmarkdown.plugins.EditorHooks.Result>> hookHandler;
    private final java.util.function.Function<MarkdownEditor.ActionRequest,CompletionStage<String>> lifecycleHook = this::beforeAction;
    void setHookHandler(java.util.function.Function<de.richmarkdown.plugins.EditorHooks.Request,CompletionStage<de.richmarkdown.plugins.EditorHooks.Result>> handler) { requireFx(); hookHandler = handler; }
    @Override public CompletionStage<Void> registerHooks(de.richmarkdown.plugins.EditorHooks.Registration registration) {
        return onFx(() -> {
            authorize(registration.documentId(), "document.read");
            if (!registration.rules().isEmpty()) authorize(registration.documentId(), "input.rules.v2");
            if (!registration.keys().isEmpty()) authorize(registration.documentId(), "editor.keyhooks");
            if (registration.interactions()) authorize(registration.documentId(), "editor.interactions");
            if (!registration.lifecycle().isEmpty()) authorize(registration.documentId(), "document.lifecycle.hooks");
            for (var rule : registration.rules()) {
                authorize(registration.documentId(), "document.edit");
                if (rule.action().textStyle() != null) authorize(registration.documentId(), "document.format");
                if (rule.action().paragraphStyle() != null) authorize(registration.documentId(), "document.paragraphs");
                if (rule.action().widget() != null) authorize(registration.documentId(), "editor.widgets");
            }
            if (inputHooks != null) inputHooks.close(); editor.removeActionHook(lifecycleHook);
            hookRegistration = registration; updateInteractions(registration.interactions());
            inputHooks = new EditorInputHooks(editor, registration, key -> invokeHook(key.name(), ""), widget -> {
                var current = snapshot();
                replaceWidgets(new de.richmarkdown.plugins.EditorWidgetContribution(documentId, current.revision(), java.util.List.of(widget)));
            });
            if (!registration.lifecycle().isEmpty()) editor.addActionHook(lifecycleHook);
            return null;
        });
    }
    private CompletionStage<de.richmarkdown.plugins.EditorHooks.Result> invokeHook(String kind, String text) {
        if (hookHandler == null || revoked.get()) return CompletableFuture.failedFuture(new IllegalStateException("Hook unavailable"));
        var current = snapshot(); int position = Math.max(0, editor.getControl().getCaretPosition());
        return hookHandler.apply(new de.richmarkdown.plugins.EditorHooks.Request(documentId, current.revision(), "host", kind, position, text));
    }
    private CompletionStage<String> beforeAction(MarkdownEditor.ActionRequest action) {
        var registration = hookRegistration;
        if (registration == null || !registration.lifecycle().contains(de.richmarkdown.plugins.EditorHooks.Lifecycle.valueOf(action.kind().name())))
            return CompletableFuture.completedFuture(action.text());
        var result = new CompletableFuture<de.richmarkdown.plugins.EditorHooks.Result>();
        try { invokeHook(action.kind().name(), action.text()).whenComplete((value, failure) -> {
            if (failure != null) result.completeExceptionally(failure); else result.complete(value);
        }); } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        return result.orTimeout(registration.timeoutMillis(), java.util.concurrent.TimeUnit.MILLISECONDS).handle((value, failure) -> {
            if (revoked.get() && failure == null) throw new IllegalStateException("Hook registration revoked");
            if (failure != null) {
                if (registration.timeoutPolicy() == de.richmarkdown.plugins.EditorHooks.TimeoutPolicy.ALLOW) return action.text();
                throw new java.util.concurrent.CompletionException(failure);
            }
            if (!value.allow()) throw new IllegalStateException(value.reason().isBlank() ? "Plugin veto" : value.reason());
            return action.kind() == MarkdownEditor.BeforeAction.PASTE_TRANSFORM && value.handled() ? value.text() : action.text();
        });
    }

    private final PluginImageUploads imageUploads = new PluginImageUploads();
    @Override public CompletionStage<Long> uploadImage(de.richmarkdown.plugins.DocumentImageStreamEdit request) {
        var query = new de.richmarkdown.plugins.DocumentModelV2.Query(request.documentId(), request.revision());
        // Validate every chunk, including freshness and write access, before retaining any bytes.
        return onFx(() -> {
            authorize(request.documentId(), "document.model.import"); authorize(request.documentId(), "document.edit");
            validateQuery(query, snapshot(), true); return imageUploads.accept(request);
        }).thenCompose(bytes -> {
            if (bytes == null) return CompletableFuture.completedFuture(request.revision());
            return writeLive(query, "document.model.import", source -> {
                PluginImageUploads.validate(bytes, request.mediaType());
                var boundary = new DocumentEdit(request.documentId(), request.revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(request.start(), request.end(), "")));
                boundary.validateAgainst(new DocumentSnapshot(request.documentId(), request.revision(), source.getText(), false)); validateAtomicBoundaries(source, boundary);
                String url = "data:" + request.mediaType() + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes);
                var run = new com.gluonhq.richtextarea.model.DecorationModel(0, url.length(), new com.gluonhq.richtextarea.model.ImageDecoration(url, -1, -1, null),
                        com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build());
                var result = DocumentEdits.replace(source, request.start(), request.end(), new Document(url, java.util.List.of(run), 0));
                return new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(),
                        source.getAttributes().edited(request.start(), request.end() - request.start(), url.length()));
            });
        }).whenComplete((value, failure) -> { if (failure != null) imageUploads.clear(); });
    }

    private <T> CompletionStage<T> readLive(de.richmarkdown.plugins.DocumentModelV2.Query query, String permission,
            java.util.function.Function<Document,T> prepare) {
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(new IllegalStateException("Editor closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(query.documentId(), permission); authorize(query.documentId(), "document.read");
            validateQuery(query, snapshot(), false); return sourceAtCaret();
        }).thenCompose(source -> CompletableFuture.supplyAsync(() -> prepare.apply(source), PREPARATION))
          .thenCompose(result -> dispatchFx(() -> { authorize(query.documentId(), permission); validateQuery(query, snapshot(), false); return result; }));
        return releaseAfter(operation);
    }
    private static void validateQuery(de.richmarkdown.plugins.DocumentModelV2.Query query, DocumentSnapshot current, boolean write) {
        if (!query.documentId().equals(current.documentId()) || query.revision() != current.revision()) throw new java.util.ConcurrentModificationException("Document revision changed");
        if (write && current.readOnly()) throw new IllegalStateException("Document is read-only");
    }
    private CompletionStage<Long> writeLive(de.richmarkdown.plugins.DocumentModelV2.Query query, String permission,
            java.util.function.Function<Document,Document> prepare) {
        return prepareTransaction(query.documentId(), permission, current -> {
            authorize(query.documentId(), "document.edit"); validateQuery(query, current, true);
        }, prepare);
    }
    @Override public CompletionStage<de.richmarkdown.plugins.DocumentModelV2.Snapshot> readDocumentModel(de.richmarkdown.plugins.DocumentModelV2.Query query) {
        return readLive(query, "document.model.import", source -> new de.richmarkdown.plugins.DocumentModelV2.Snapshot(query.documentId(), query.revision(), PluginModelSnapshots.captureV2(source, source.getCaretPosition())));
    }
    @Override public CompletionStage<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Field>> readFields(de.richmarkdown.plugins.DocumentModelV2.Query query) {
        return readLive(query, "document.fields", PluginModelSnapshots::captureLiveFields);
    }
    @Override public CompletionStage<de.richmarkdown.plugins.DocumentModelV2.Layout> readLayout(de.richmarkdown.plugins.DocumentModelV2.Query query) {
        return readLive(query, "document.layout", PluginModelSnapshots::captureLiveLayout);
    }
    @Override public CompletionStage<java.util.Map<String,String>> readMetadata(de.richmarkdown.plugins.DocumentModelV2.Query query) {
        return readLive(query, "document.metadata", source -> source.getAttributes().properties());
    }
    @Override public CompletionStage<java.util.List<de.richmarkdown.plugins.DocumentModelV2.Annotation>> readAnnotations(de.richmarkdown.plugins.DocumentModelV2.Query query) {
        return readLive(query, "document.annotations", source -> source.getAttributes().annotations().stream().map(a ->
                new de.richmarkdown.plugins.DocumentModelV2.Annotation(a.id(), a.start(), a.end(), a.kind(), a.text(), a.tags())).toList());
    }
    @Override public CompletionStage<Long> editLayout(de.richmarkdown.plugins.DocumentModelV2.LayoutEdit edit) {
        return writeLive(edit.query(), "document.layout", source -> new Document(source.getText(), source.getDecorations(), source.getCaretPosition(),
                PluginLiveDocuments.page(edit.layout()), PluginLiveDocuments.headers(edit.layout()), source.getAttributes()));
    }
    @Override public CompletionStage<Long> editMetadata(de.richmarkdown.plugins.DocumentModelV2.MetadataEdit edit) {
        return writeLive(edit.query(), "document.metadata", source -> new Document(source.getText(), source.getDecorations(), source.getCaretPosition(),
                source.getPageFormat(), source.getHeadersFooters(), new com.gluonhq.richtextarea.model.DocumentAttributes(edit.properties(), source.getAttributes().annotations())));
    }
    @Override public CompletionStage<Long> editAnnotations(de.richmarkdown.plugins.DocumentModelV2.AnnotationsEdit edit) {
        return writeLive(edit.query(), "document.annotations", source -> {
            var ids = new java.util.HashSet<String>();
            for (var annotation : edit.annotations()) {
                if (annotation.end() > source.getText().length() || !ids.add(annotation.id())) throw new IllegalArgumentException("Invalid annotation anchor");
                validateAtomicBoundaries(source, new DocumentEdit(edit.query().documentId(), edit.query().revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(annotation.start(), annotation.end(), ""))));
            }
            return new Document(source.getText(), source.getDecorations(), source.getCaretPosition(), source.getPageFormat(), source.getHeadersFooters(),
                    PluginLiveDocuments.attributes(source.getAttributes().properties(), edit.annotations()));
        });
    }
    @Override public CompletionStage<Long> importDocumentModel(de.richmarkdown.plugins.DocumentModelV2.Transaction edit) {
        var query = new de.richmarkdown.plugins.DocumentModelV2.Query(edit.documentId(), edit.revision());
        return writeLive(query, "document.model.import", source -> {
            var imported = PluginLiveDocuments.convert(edit.model(), pluginId);
            if (edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.REPLACE_DOCUMENT) return imported;
            int start = edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.INSERT_AT_CARET ? source.getCaretPosition() : edit.start();
            int end = edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.INSERT_AT_CARET ? start : edit.end();
            var boundary = new DocumentEdit(edit.documentId(), edit.revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(start, end, "")));
            boundary.validateAgainst(new DocumentSnapshot(edit.documentId(), edit.revision(), source.getText(), false)); validateAtomicBoundaries(source, boundary);
            var result = DocumentEdits.replace(source, start, end, imported);
            var attributes = source.getAttributes().edited(start, end - start, imported.getText().length());
            var annotations = new java.util.ArrayList<>(attributes.annotations());
            for (var a : imported.getAttributes().annotations()) annotations.add(new com.gluonhq.richtextarea.model.DocumentAttributes.Annotation(
                    a.id(), start + a.start(), start + a.end(), a.kind(), a.text(), a.tags()));
            if (annotations.stream().map(com.gluonhq.richtextarea.model.DocumentAttributes.Annotation::id).distinct().count() != annotations.size()) throw new IllegalArgumentException("Duplicate annotation ID");
            return new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(),
                    new com.gluonhq.richtextarea.model.DocumentAttributes(attributes.properties(), annotations));
        });
    }
    @Override public CompletionStage<Long> editField(de.richmarkdown.plugins.DocumentModelV2.FieldEdit edit) {
        return writeLive(edit.query(), "document.fields", source -> {
            var boundary = new DocumentEdit(edit.query().documentId(), edit.query().revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(edit.start(), edit.end(), "")));
            boundary.validateAgainst(new DocumentSnapshot(edit.query().documentId(), edit.query().revision(), source.getText(), false)); validateAtomicBoundaries(source, boundary);
            com.gluonhq.richtextarea.model.DecorationModel previousField = null;
            if (edit.operation() != de.richmarkdown.plugins.DocumentModelV2.FieldOperation.INSERT) {
                var old = source.getDecorations().stream().filter(run -> run.getStart() == edit.start() && run.getStart() + run.getLength() == edit.end()
                        && run.getDecoration() instanceof com.gluonhq.richtextarea.model.FieldDecoration).findFirst().orElseThrow(() -> new IllegalArgumentException("Range must identify a field"));
                previousField = old;
                var field = ((com.gluonhq.richtextarea.model.FieldDecoration) old.getDecoration()).getField();
                if (field instanceof com.gluonhq.richtextarea.model.Fields.PluginField custom && !custom.getPluginId().equals(pluginId)) throw new SecurityException("Field belongs to another plugin");
            } else if (edit.start() != edit.end()) throw new IllegalArgumentException("Field insertion must be a point");
            String value = edit.operation() == de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE ? "" : edit.field().value();
            if (value.isEmpty() && edit.operation() != de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE) value = "\u200b";
            Document insertion;
            if (edit.operation() == de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE) insertion = new Document("");
            else {
                var style = previousField == null ? com.gluonhq.richtextarea.model.TextDecoration.builder().presets().build()
                        : ((com.gluonhq.richtextarea.model.FieldDecoration)previousField.getDecoration()).textStyle();
                var decoration = com.gluonhq.richtextarea.model.FieldDecoration.styled(PluginLiveDocuments.field(edit.field(), pluginId), style);
                insertion = new Document(value, java.util.List.of(new com.gluonhq.richtextarea.model.DecorationModel(0, value.length(), decoration,
                        previousField == null ? com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build() : previousField.getParagraphDecoration())), 0);
            }
            var result = DocumentEdits.replace(source, edit.start(), edit.end(), insertion);
            return new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(),
                    source.getAttributes().edited(edit.start(), edit.end() - edit.start(), value.length()));
        });
    }

    private record ReadSource(Document document, boolean readOnly) { }

    private <T> CompletionStage<T> prepareRead(String id, java.util.function.Consumer<DocumentSnapshot> validate,
            java.util.function.BiFunction<Document, Boolean, T> prepare) {
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(
                new IllegalStateException("Editor registration closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(id, "document.structure");
            var current = snapshot(); validate.accept(current);
            if (current.text().length() > 16 * 1024 * 1024) throw new IllegalArgumentException("Document exceeds preparation limit");
            return new ReadSource(observed, current.readOnly());
        }).thenCompose(source -> CompletableFuture.supplyAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Editor registration revoked");
            return prepare.apply(source.document(), source.readOnly());
        }, PREPARATION)).thenCompose(result -> dispatchFx(() -> {
            authorize(id, "document.structure"); validate.accept(snapshot()); return result;
        }));
        return releaseAfter(operation);
    }

    private CompletionStage<Long> prepareTransaction(String id, String permission,
            java.util.function.Consumer<DocumentSnapshot> validate, java.util.function.Function<Document, Document> prepare) {
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(
                new IllegalStateException("Editor registration closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(id, permission);
            DocumentSnapshot current = snapshot();
            validate.accept(current);
            if (current.text().length() > 16 * 1024 * 1024) {
                throw new IllegalArgumentException("Plugin edit exceeds document preparation limit");
            }
            return sourceAtCaret();
        }).thenCompose(original -> CompletableFuture.supplyAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Editor registration revoked");
            return prepare.apply(original);
        }, PREPARATION)).thenCompose(prepared -> dispatchFx(() -> {
            authorize(id, permission);
            validate.accept(snapshot());
            editor.replaceDocument(prepared);
            return snapshot().revision();
        }));
        return releaseAfter(operation);
    }

    static Document formatted(Document original, de.richmarkdown.plugins.DocumentFormatting formatting) {
        validateAtomicBoundaries(original, formatting.boundaryEdit());
        var parts = new java.util.ArrayList<Document>();
        int position = 0;
        for (var span : formatting.spans()) {
            if (position < span.start()) parts.add(DocumentEdits.slice(original, position, span.start()));
            Document selected = DocumentEdits.slice(original, span.start(), span.end());
            var runs = new java.util.ArrayList<com.gluonhq.richtextarea.model.DecorationModel>();
            for (var run : selected.getDecorations()) {
                var decoration = run.getDecoration();
                if (decoration instanceof com.gluonhq.richtextarea.model.TextDecoration text) {
                    var builder = com.gluonhq.richtextarea.model.TextDecoration.builder().fromDecoration(text);
                    if (span.bold() != null) builder.fontWeight(span.bold() ? javafx.scene.text.FontWeight.BOLD : javafx.scene.text.FontWeight.NORMAL);
                    if (span.italic() != null) builder.fontPosture(span.italic() ? javafx.scene.text.FontPosture.ITALIC : javafx.scene.text.FontPosture.REGULAR);
                    if (span.underline() != null) builder.underline(span.underline());
                    if (span.strikethrough() != null) builder.strikethrough(span.strikethrough());
                    var style = span.style();
                    if (style != null) {
                        if (style.fontFamily() != null) builder.fontFamily(style.fontFamily());
                        if (style.fontSize() != null) builder.fontSize(style.fontSize());
                        if (style.weight() != null) builder.fontWeight(javafx.scene.text.FontWeight.valueOf(style.weight().name()));
                        if (style.foreground() != null) builder.foreground(style.foreground());
                        if (style.background() != null) builder.background(style.background());
                        if (style.codeLanguage() != null) builder.codeLanguage(style.codeLanguage());
                    }
                    decoration = builder.build();
                }
                runs.add(new com.gluonhq.richtextarea.model.DecorationModel(run.getStart(), run.getLength(),
                        decoration, run.getParagraphDecoration()));
            }
            parts.add(new Document(selected.getText(), java.util.List.copyOf(runs), 0,
                    selected.getPageFormat(), selected.getHeadersFooters(), selected.getAttributes()));
            position = span.end();
        }
        if (position < original.getText().length()) parts.add(DocumentEdits.slice(original, position, original.getText().length()));
        return DocumentEdits.join(original, parts, original.getCaretPosition());
    }

    static Document replacement(Document original, DocumentEdit edit) {
        validateAtomicBoundaries(original, edit);
        var parts = new java.util.ArrayList<Document>();
        int position = 0;
        for (var change : edit.changes()) {
            if (position < change.start()) parts.add(DocumentEdits.slice(original, position, change.start()));
            if (change.start() == change.end() && (change.text().equals("[ ] ") || change.text().equals("\n[ ] "))) {
                int context = change.text().startsWith("\n") && change.start() == original.getText().length()
                        ? Math.max(0, change.start() - 1) : change.start();
                var paragraph = PluginDocumentStructure.decorationAt(original, context).getParagraphDecoration();
                var normal = com.gluonhq.richtextarea.model.TextDecoration.builder().presets().build();
                var run = new com.gluonhq.richtextarea.model.DecorationModel(0, change.text().length(), normal, paragraph);
                parts.add(new Document(change.text(), java.util.List.of(run), 0));
            } else {
                parts.add(new Document(change.text()));
            }
            position = change.end();
        }
        if (position < original.getText().length()) parts.add(DocumentEdits.slice(original, position, original.getText().length()));
        return DocumentEdits.join(original, parts, 0);
    }

    static void validateAtomicBoundaries(Document original, DocumentEdit edit) {
        var boundaries = new java.util.TreeSet<Integer>();
        for (var change : edit.changes()) { boundaries.add(change.start()); boundaries.add(change.end()); }
        for (var run : original.getDecorations()) {
            int start = run.getStart();
            if (!(run.getDecoration() instanceof com.gluonhq.richtextarea.model.TextDecoration)) {
                requireBoundary(boundaries, start, start + run.getLength());
                continue;
            }
            var units = com.gluonhq.richtextarea.model.UnitBuffer.convertTextToUnits(
                    original.getText().substring(start, start + run.getLength()));
            for (var unit : units.getUnitList()) {
                int end = start + unit.getText().length();
                if (!(unit instanceof com.gluonhq.richtextarea.model.TextUnit)) requireBoundary(boundaries, start, end);
                start = end;
            }
        }
    }

    private static void requireBoundary(java.util.NavigableSet<Integer> boundaries, int start, int end) {
        Integer boundary = boundaries.higher(start);
        if (boundary != null && boundary < end) throw new IllegalArgumentException("Range splits an atomic editor object");
    }

    CompletionStage<Long> refreshFields(java.util.function.Function<de.richmarkdown.plugins.DocumentModelV2.Field,CompletionStage<String>> refresh) {
        return onFx(() -> {
            authorize(documentId, "document.fields"); authorize(documentId, "document.edit");
            var state = snapshot(); validateQuery(new de.richmarkdown.plugins.DocumentModelV2.Query(documentId, state.revision()), state, true);
            return new RenderSource(state, sourceAtCaret());
        }).thenCompose(source -> {
            var changes = new java.util.LinkedHashMap<Integer,String>();
            CompletionStage<Void> pending = CompletableFuture.completedFuture(null);
            var runs = source.document().getDecorations();
            for (int i = 0; i < runs.size(); i++) {
                int index = i;
                if (runs.get(i).getDecoration() instanceof com.gluonhq.richtextarea.model.FieldDecoration decoration
                        && decoration.getField() instanceof com.gluonhq.richtextarea.model.Fields.PluginField field && field.getPluginId().equals(pluginId)) {
                    var data = new de.richmarkdown.plugins.DocumentModelV2.Field(index, "PLUGIN_FIELD", field.getName(), "", "", field.getValue(), field.getPluginId(), field.getFieldType(), field.getConfigJson());
                    pending = pending.thenCompose(ignored -> refresh.apply(data).thenAccept(value -> {
                        if (value == null || value.length() > 16384 || value.indexOf('\0') >= 0) throw new IllegalArgumentException("Invalid refreshed field value");
                        changes.put(index, value);
                    }));
                }
            }
            return pending.thenCompose(ignored -> {
                var query = new de.richmarkdown.plugins.DocumentModelV2.Query(documentId, source.snapshot().revision());
                if (changes.isEmpty()) return CompletableFuture.completedFuture(query.revision());
                return writeLive(query, "document.fields", current -> {
                    Document result = current;
                    for (int index : changes.keySet().stream().sorted(java.util.Comparator.reverseOrder()).toList()) {
                        var run = runs.get(index); var old = (com.gluonhq.richtextarea.model.FieldDecoration) run.getDecoration();
                        var field = (com.gluonhq.richtextarea.model.Fields.PluginField) old.getField(); String value = changes.get(index);
                        var updated = new com.gluonhq.richtextarea.model.Fields.PluginField(field.getName(), field.getPluginId(), field.getFieldType(), field.getConfigJson(), value);
                        String text = value.isEmpty() ? "\u200b" : value;
                        var insertion = new Document(text, java.util.List.of(new com.gluonhq.richtextarea.model.DecorationModel(0, text.length(),
                                com.gluonhq.richtextarea.model.FieldDecoration.styled(updated, old.textStyle()), run.getParagraphDecoration())), 0);
                        var attributes = result.getAttributes().edited(run.getStart(), run.getLength(), text.length());
                        result = DocumentEdits.replace(result, run.getStart(), run.getStart() + run.getLength(), insertion);
                        result = new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(), attributes);
                    }
                    return result;
                });
            });
        });
    }

    private java.util.function.Consumer<de.richmarkdown.plugins.UiView> uiHandler;
    private final java.util.Set<javafx.scene.control.Dialog<de.richmarkdown.plugins.DialogResult>> dialogs = new java.util.HashSet<>();
    void setUiHandler(java.util.function.Consumer<de.richmarkdown.plugins.UiView> handler) { requireFx(); uiHandler = handler; }
    @Override public CompletionStage<Void> publishUiView(de.richmarkdown.plugins.UiView view) {
        return onFx(() -> {
            authorize(view.documentId(), "ui.panels");
            if (!view.commands().isEmpty()) authorize(view.documentId(), "ui.commands.v2");
            if (!view.status().isEmpty()) authorize(view.documentId(), "ui.statusbar");
            if (uiHandler == null) throw new UnsupportedOperationException("Host UI unavailable");
            uiHandler.accept(view); return null;
        });
    }
    @Override public CompletionStage<de.richmarkdown.plugins.DialogResult> showDialog(de.richmarkdown.plugins.DialogSpec spec) {
        var result = new CompletableFuture<de.richmarkdown.plugins.DialogResult>();
        dispatchFx(() -> {
            authorize(spec.documentId(), "ui.dialogs");
            if (!dialogs.isEmpty()) throw new IllegalStateException("A plugin dialog is already open");
            var renderer = new PluginUiRenderer((id, values) -> { });
            var dialog = new javafx.scene.control.Dialog<de.richmarkdown.plugins.DialogResult>();
            var scene = editor.getControl().getScene(); if (scene != null) dialog.initOwner(scene.getWindow());
            dialog.setTitle(spec.title()); dialog.getDialogPane().getStyleClass().add("rme-dialog");
            if (scene != null) dialog.getDialogPane().getStylesheets().setAll(scene.getStylesheets());
            dialog.getDialogPane().setContent(renderer.render(spec.root()));
            var confirm = new javafx.scene.control.ButtonType(spec.confirmLabel(), javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
            var cancel = new javafx.scene.control.ButtonType(spec.cancelLabel(), javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
            dialog.getDialogPane().getButtonTypes().setAll(confirm, cancel);
            Runnable validate = () -> dialog.getDialogPane().lookupButton(confirm).setDisable(!renderer.valid());
            renderer.onValidityChanged(validate); validate.run();
            dialog.setResultConverter(button -> new de.richmarkdown.plugins.DialogResult(button == confirm, button == confirm ? renderer.values() : java.util.Map.of()));
            var timeout = new javafx.animation.PauseTransition(javafx.util.Duration.millis(spec.timeoutMillis()));
            timeout.setOnFinished(event -> dialog.close());
            dialog.setOnHidden(event -> {
                timeout.stop(); timeout.setOnFinished(null); renderer.close(); dialogs.remove(dialog);
                result.complete(java.util.Objects.requireNonNullElseGet(dialog.getResult(), () -> new de.richmarkdown.plugins.DialogResult(false, java.util.Map.of())));
            });
            dialogs.add(dialog); dialog.show(); timeout.play(); return null;
        }).whenComplete((value, failure) -> { if (failure != null) result.completeExceptionally(failure); });
        return result;
    }

    private final java.util.Set<javafx.scene.control.Dialog<Void>> interactivePreviews = new java.util.HashSet<>();
    private java.util.function.Function<de.richmarkdown.plugins.UiEvent,CompletionStage<Void>> previewHandler = event -> CompletableFuture.failedFuture(new IllegalStateException("Preview callback unavailable"));
    synchronized void setPreviewHandler(java.util.function.Function<de.richmarkdown.plugins.UiEvent,CompletionStage<Void>> handler) { requireFx(); previewHandler = java.util.Objects.requireNonNull(handler); }
    @Override public CompletionStage<Void> showInteractivePreview(de.richmarkdown.plugins.PluginRenderersV2.Preview spec) {
        return onFx(() -> {
            authorize(spec.documentId(), "preview.render.v2");
            if (snapshot().revision() != spec.revision() || !interactivePreviews.isEmpty()) throw new IllegalStateException("Stale or duplicate preview");
            var dialog = new javafx.scene.control.Dialog<Void>();
            var scene = editor.getControl().getScene(); if (scene != null) dialog.initOwner(scene.getWindow());
            var renderer = new PluginUiRenderer((id, values) -> {
                synchronized (this) {
                    if (revoked.get() || snapshot().revision() != spec.revision()) { dialog.close(); return; }
                    previewHandler.apply(new de.richmarkdown.plugins.UiEvent(documentId, spec.id(), id, "action", values))
                            .whenComplete((unused, failure) -> { if (failure != null) Platform.runLater(dialog::close); });
                }
            });
            dialog.setTitle(spec.title()); dialog.getDialogPane().setContent(renderer.render(spec.root()));
            dialog.getDialogPane().getButtonTypes().setAll(javafx.scene.control.ButtonType.CLOSE);
            dialog.setOnHidden(event -> { renderer.close(); interactivePreviews.remove(dialog); });
            interactivePreviews.add(dialog); dialog.show(); return null;
        });
    }
    CompletionStage<com.gluonhq.richtextarea.model.Document> renderV2(de.richmarkdown.plugins.PluginRenderersV2.Result result, com.gluonhq.richtextarea.model.Document source) {
        return CompletableFuture.supplyAsync(() -> PluginRenderedDocumentsV2.create(result, source), PREPARATION);
    }
    CompletionStage<String> renderInputV2(RenderSource source) {
        return CompletableFuture.supplyAsync(() -> {
            if (revoked.get()) throw new IllegalStateException("Renderer registration revoked");
            validateRenderBudget(source.document(), 4L * 524288);
            return new de.richmarkdown.markdown.MarkdownWriter().write(source.document());
        }, PREPARATION);
    }
    CompletionStage<Long> applyRenderedV2(RenderSource source, Document rendered, Set<String> signedPermissions) {
        var required = new java.util.HashSet<>(Set.of("markdown.render.v2", "document.read", "document.edit", "document.format", "document.paragraphs"));
        if (rendered.getDecorations().stream().anyMatch(run -> run.getParagraphDecoration() != null && run.getParagraphDecoration().hasTableDecoration())) required.add("document.tables");
        if (rendered.getDecorations().stream().anyMatch(run -> run.getDecoration() instanceof com.gluonhq.richtextarea.model.TextDecoration text && text.getURL() != null && !text.getURL().isEmpty())) required.add("document.links");
        if (!signedPermissions.containsAll(required)) return CompletableFuture.failedFuture(new SecurityException("Markdown replacement not granted"));
        var effective = new java.util.HashSet<>(permissions); effective.retainAll(signedPermissions);
        var edit = new DocumentEdit(documentId, source.snapshot().revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(0, source.snapshot().text().length(), "")));
        return prepareTransaction(documentId, "markdown.render.v2", current -> {
            for (String permission : required) authorize(documentId, permission);
            edit.validateAgainst(current);
        }, original -> { PluginContentEdits.text(original, edit, effective); return rendered; });
    }
    DocumentSnapshot captureV2Render(String permission, com.gluonhq.richtextarea.model.Document original) {
        requireV2Render(permission, original); return snapshot();
    }
    void requireV2Render(String permission, com.gluonhq.richtextarea.model.Document original) {
        authorize(documentId, permission); authorize(documentId, "document.read");
        if (editor.getDocumentSnapshot() != original) throw new IllegalStateException("Render source changed");
    }
    private EditorPluginPresentation presentation;
    private java.util.function.Function<de.richmarkdown.plugins.WidgetActionEvent, CompletionStage<Void>> widgetHandler =
            event -> CompletableFuture.failedFuture(new IllegalStateException("Widget callback unavailable"));

    void setWidgetHandler(java.util.function.Function<de.richmarkdown.plugins.WidgetActionEvent, CompletionStage<Void>> handler) {
        requireFx(); widgetHandler = java.util.Objects.requireNonNull(handler);
    }

    private EditorPluginPresentation presentation() {
        requireFx();
        if (presentation == null) presentation = new EditorPluginPresentation(editor, documentId, event -> {
            authorize(event.documentId(), "editor.widgets");
            if (snapshot().revision() != event.revision()) throw new IllegalStateException("Stale widget");
            return widgetHandler.apply(event);
        });
        return presentation;
    }

    private CompletionStage<Void> preparePresentation(String id, long expected, String permission,
            java.util.List<PluginDiagnosticRanges.Range> requested,
            java.util.function.Consumer<java.util.List<PluginDiagnosticRanges.Range>> commit) {
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(new IllegalStateException("Registration closed or busy"));
        var operation = dispatchFx(() -> {
            authorize(id, permission);
            var current = snapshot();
            if (current.revision() != expected) throw new IllegalStateException("Stale presentation");
            for (var range : requested) if (range.start() < 0 || range.end() > current.text().length())
                throw new IllegalArgumentException("Presentation outside document");
            return observed;
        }).thenCompose(document -> CompletableFuture.supplyAsync(() -> PluginDiagnosticRanges.prepare(document, requested), PREPARATION))
          .thenCompose(ranges -> dispatchFx(() -> {
              authorize(id, permission);
              if (snapshot().revision() != expected) throw new IllegalStateException("Stale presentation");
              commit.accept(ranges); return (Void) null;
          }));
        return releaseAfter(operation);
    }

    @Override public CompletionStage<Void> replaceOverlays(de.richmarkdown.plugins.EditorOverlays layer) {
        return preparePresentation(layer.documentId(), layer.revision(), "editor.overlays",
                layer.ranges().stream().map(r -> new PluginDiagnosticRanges.Range(r.start(), r.end())).toList(),
                mapped -> presentation().overlays(layer, mapped));
    }
    @Override public CompletionStage<Void> replaceWidgets(de.richmarkdown.plugins.EditorWidgetContribution widgets) {
        return preparePresentation(widgets.documentId(), widgets.revision(), "editor.widgets",
                widgets.widgets().stream().map(w -> new PluginDiagnosticRanges.Range(w.position(), w.position())).toList(),
                mapped -> presentation().widgets(widgets, mapped));
    }
    @Override public CompletionStage<Void> replaceFoldRanges(de.richmarkdown.plugins.EditorFoldRanges folds) {
        return preparePresentation(folds.documentId(), folds.revision(), "editor.folding",
                folds.ranges().stream().map(r -> new PluginDiagnosticRanges.Range(r.start(), r.end())).toList(),
                mapped -> presentation().folds(mapped));
    }

    private Document sourceAtCaret() {
        var source = observed;
        int caret = editor.getControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin
                ? skin.getViewModel().getTextBuffer().getExportedPosition(Math.max(0, skin.getViewModel().getCaretPosition())) : 0;
        return new Document(source.getText(), source.getDecorations(), caret, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }

    private DocumentSnapshot snapshot() {
        Document current = editor.getDocumentSnapshot();
        if (current != observed) {
            observed = current;
            revision++;
        }
        return new DocumentSnapshot(documentId, revision, current.getText(), !editor.getControl().isEditable());
    }

    private void authorize(String id, String permission) {
        if (revoked.get() || editor == null) throw new IllegalStateException("Editor registration is closed");
        if (!documentId.equals(id) || !permissions.contains(permission)) throw new SecurityException("Document access denied");
    }

    private <T> CompletionStage<T> onFx(Supplier<T> operation) {
        if (revoked.get() || !admission.tryAcquire()) return CompletableFuture.failedFuture(
                new IllegalStateException("Editor registration closed or busy"));
        return releaseAfter(dispatchFx(operation));
    }

    private <T> CompletionStage<T> releaseAfter(CompletionStage<T> operation) {
        var result = new CompletableFuture<T>();
        operation.whenComplete((value, failure) -> {
            admission.release();
            if (failure == null) result.complete(value); else result.completeExceptionally(failure);
        });
        return result;
    }

    private <T> CompletionStage<T> dispatchFx(Supplier<T> operation) {
        var result = new CompletableFuture<T>();
        Runnable action = () -> {
            T value;
            try { synchronized (this) { value = operation.get(); } }
            catch (RuntimeException failure) { result.completeExceptionally(failure); return; }
            result.complete(value);
        };
        if (Platform.isFxApplicationThread()) action.run();
        else {
            try { Platform.runLater(action); }
            catch (IllegalStateException shutdown) { result.completeExceptionally(shutdown); }
        }
        return result;
    }

    /** Invalidates future requests and releases references to the editor. Call on FX. */
    @Override
    public void close() {
        requireFx();
        if (editor == null) return;
        revoke();
        if (inputHooks != null) { inputHooks.close(); inputHooks = null; }
        updateInteractions(false); editor.removeActionHook(lifecycleHook); hookRegistration = null; hookHandler = null;
        for (var preview : java.util.List.copyOf(interactivePreviews)) preview.close(); interactivePreviews.clear();
        for (var dialog : java.util.List.copyOf(dialogs)) dialog.close(); dialogs.clear(); uiHandler = null;
        if (presentation != null) { presentation.close(); presentation = null; }
        widgetHandler = event -> CompletableFuture.failedFuture(new IllegalStateException("Registration closed"));
        editor = null;
        observed = null;
        viewHandler = null;
        currentView = null; diagnosticRanges = java.util.List.of();
    }

    /** Immediately rejects queued and future operations; safe to call from the broker watchdog. */
    public synchronized void revoke() {
        revoked.set(true);
        workspaceRoots = java.util.Map.of();
        imageUploads.clear(); activeResources = null; activeOutput = null; exportAssets = java.util.Map.of();
        Runnable cleanup = () -> {
            workspaceIds.clear();
            for (var preview : java.util.List.copyOf(interactivePreviews)) preview.close();
        };
        if (Platform.isFxApplicationThread()) cleanup.run(); else Platform.runLater(cleanup);
    }

    private static void requireFx() {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Requires JavaFX application thread");
    }
}
