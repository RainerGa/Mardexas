/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.PluginFileFormats;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Host-only file actions for one revocable editor/plugin registration. Public entry points run on FX. */
public final class EditorPluginFiles {
    private static final java.util.concurrent.ThreadPoolExecutor IO = new java.util.concurrent.ThreadPoolExecutor(
            2, 2, 10, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(8),
            runnable -> { var thread = new Thread(runnable, "plugin-file-io"); thread.setDaemon(true); return thread; });
    static { IO.allowCoreThreadTimeOut(true); }
    private final EditorPluginSession session;
    private final PluginRegistry.Handle handle;
    EditorPluginFiles(EditorPluginSession session, PluginRegistry.Handle handle) {
        this.session = session; this.handle = handle;
    }

    /** Formats explicitly granted for this registration, in declaration order. */
    public List<PluginFileFormats.Format> formats(PluginFileFormats.Direction direction) {
        EditorPane.checkThread(); Objects.requireNonNull(direction);
        try { session.requireFilePermission(direction); }
        catch (SecurityException denied) { return List.of(); }
        if (handle.isStopped()) return List.of();
        if (model() && direction == PluginFileFormats.Direction.EXPORT) {
            try { if (source()) session.requireSourceContent(); else if (stream()) session.requireStreamContent(); else if (resources()) session.requireResourceContent(); else if (fields()) session.requireFieldContent(); else session.requireModelContent(); } catch (SecurityException denied) { return List.of(); }
        } else if (rich()) {
            try { session.requireRichContent(); } catch (SecurityException denied) { return List.of(); }
        }
        String document = direction == PluginFileFormats.Direction.IMPORT ? "document.edit" : "document.read";
        if (!handle.manifest().permissions().containsAll(java.util.Set.of(direction.permission(), document))) return List.of();
        return handle.fileFormats().formats().stream().filter(format -> format.directions().contains(direction)).toList();
    }

    private boolean rich() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginDocument.PERMISSION); }

    private boolean model() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginModelExport.PERMISSION); }

    private boolean fields() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginFieldModelExport.PERMISSION); }

    private boolean resources() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginResources.PERMISSION); }

    private boolean stream() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginStreamExport.PERMISSION); }

    private boolean source() { return handle.manifest().permissions().contains(de.richmarkdown.plugins.PluginSourceExport.PERMISSION); }

    /** Revision 10: exports a bounded stored model larger than one protocol frame. Call on FX. */
    public CompletionStage<byte[]> exportSourceBytes(String formatId) {
        EditorPane.checkThread(); session.requireSourceContent();
        var source = session.captureSourceExport(formatId);
        var result = new CompletableFuture<byte[]>();
        session.prepareSourceExport(source, result::isCancelled).whenComplete((bundle, preparationFailure) -> {
            if (preparationFailure != null) { result.completeExceptionally(preparationFailure); return; }
            if (result.isCancelled()) return;
            try {
                session.beginSourceExport(bundle);
                if (result.isCancelled()) { session.endResourceExport(bundle); return; }
                var conversion = handle.exportSource(bundle.request()).toCompletableFuture();
                result.whenComplete((value, failure) -> {
                    if (result.isCancelled()) { session.endResourceExport(bundle); conversion.cancel(false); }
                });
                conversion.whenComplete((summary, failure) -> {
                    byte[] value = null; Throwable rejected = failure;
                    try { if (failure == null) value = session.finishStreamExport(bundle, summary); }
                    catch (RuntimeException invalid) { rejected = invalid; }
                    finally { session.endResourceExport(bundle); }
                    if (rejected == null) result.complete(value); else result.completeExceptionally(rejected);
                });
            } catch (RuntimeException failure) {
                session.endResourceExport(bundle); result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /** Revision 8: collects at most 16 MiB from scoped output blocks, verifying the final size and SHA-256. */
    public CompletionStage<byte[]> exportStreamBytes(String formatId) {
        EditorPane.checkThread(); session.requireStreamContent();
        var source = session.captureResourceExport(formatId);
        var result = new CompletableFuture<byte[]>();
        session.prepareResourceExport(source, result::isCancelled).whenComplete((bundle, preparationFailure) -> {
            if (preparationFailure != null) { result.completeExceptionally(preparationFailure); return; }
            if (result.isCancelled()) return;
            try {
                session.beginStreamExport(bundle);
                var conversion = handle.exportStream(bundle.request()).toCompletableFuture();
                result.whenComplete((value, failure) -> {
                    if (result.isCancelled()) { session.endResourceExport(bundle); conversion.cancel(false); }
                });
                conversion.whenComplete((summary, failure) -> {
                    byte[] value = null; Throwable rejected = failure;
                    try { if (failure == null) value = session.finishStreamExport(bundle, summary); }
                    catch (RuntimeException invalid) { rejected = invalid; }
                    finally { session.endResourceExport(bundle); }
                    if (rejected == null) result.complete(value); else result.completeExceptionally(rejected);
                });
            } catch (RuntimeException failure) {
                session.endResourceExport(bundle); result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /** Exports model, stored fields and bounded image slices without file or network access (revision 7). */
    public CompletionStage<byte[]> exportResourceBytes(String formatId) {
        EditorPane.checkThread();
        var source = session.captureResourceExport(formatId);
        var result = new CompletableFuture<byte[]>();
        session.prepareResourceExport(source, result::isCancelled).whenComplete((bundle, preparationFailure) -> {
            if (preparationFailure != null) { result.completeExceptionally(preparationFailure); return; }
            if (result.isCancelled()) return;
            try {
                session.beginResourceExport(bundle);
                var conversion = handle.exportResources(bundle.request()).toCompletableFuture();
                result.whenComplete((value, failure) -> {
                    if (result.isCancelled()) { session.endResourceExport(bundle); conversion.cancel(false); }
                });
                conversion.whenComplete((content, failure) -> {
                    byte[] value = null; Throwable rejected = failure;
                    try {
                        if (failure == null) {
                            value = java.util.Base64.getDecoder().decode(content.data());
                            session.finishResourceExport(bundle);
                        }
                    } catch (RuntimeException invalid) { rejected = invalid; }
                    finally { session.endResourceExport(bundle); }
                    if (rejected == null) result.complete(value);
                    else result.completeExceptionally(rejected);
                });
            } catch (RuntimeException failure) {
                session.endResourceExport(bundle); result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /** Exports built-in stored field configuration and model data without evaluating fields (revision 6). */
    public CompletionStage<byte[]> exportFieldModelBytes(String formatId) {
        EditorPane.checkThread();
        var source = session.captureFieldModelExport(formatId);
        var result = new CompletableFuture<byte[]>();
        var conversion = handle.exportFieldModel(source).toCompletableFuture();
        result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
        conversion.thenApply(content -> {
            session.requireFilePermission(PluginFileFormats.Direction.EXPORT); session.requireFieldContent();
            return java.util.Base64.getDecoder().decode(content.data());
        }).whenComplete((value, failure) -> { if (failure == null) result.complete(value); else result.completeExceptionally(failure); });
        return result;
    }

    /** Exports the supported stored editor model without Markdown normalization (revision 5). */
    public CompletionStage<byte[]> exportModelBytes(String formatId) {
        EditorPane.checkThread();
        var source = session.captureModelExport(formatId);
        var result = new CompletableFuture<byte[]>();
        var conversion = handle.exportModel(source).toCompletableFuture();
        result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
        conversion.thenApply(content -> {
            session.requireFilePermission(PluginFileFormats.Direction.EXPORT); session.requireModelContent();
            return java.util.Base64.getDecoder().decode(content.data());
        }).whenComplete((value, failure) -> { if (failure == null) result.complete(value); else result.completeExceptionally(failure); });
        return result;
    }

    /** Converts host-supplied binary bytes into a typed append transaction (revision 4). */
    public CompletionStage<Long> importBytes(String formatId, byte[] bytes) {
        EditorPane.checkThread(); Objects.requireNonNull(bytes); session.requireRichContent();
        if (bytes.length > de.richmarkdown.plugins.PluginBinaryFiles.MAX_BYTES) throw new IllegalArgumentException("Import exceeds byte limit");
        return convertBinaryImport(formatId, CompletableFuture.completedFuture(java.util.Base64.getEncoder().encodeToString(bytes)), session.captureFileImport());
    }

    private CompletionStage<Long> convertBinaryImport(String formatId, CompletionStage<String> data,
            de.richmarkdown.plugins.DocumentSnapshot captured) {
        var result = new CompletableFuture<Long>();
        data.thenCompose(input -> {
            if (result.isCancelled()) throw new java.util.concurrent.CancellationException("Import cancelled");
            var conversion = handle.convertBinaryFile(new de.richmarkdown.plugins.PluginBinaryFiles.Request(session.documentId(),
                    formatId, PluginFileFormats.Direction.IMPORT, "", input)).toCompletableFuture();
            result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
            return conversion;
        }).thenCompose(content -> session.appendRichImport(captured, content.document(), handle.manifest().permissions(), result::isCancelled))
                .whenComplete((value, failure) -> { if (failure == null) result.complete(value); else result.completeExceptionally(failure); });
        return result;
    }

    /** Exports bounded Markdown source to binary bytes without changing the document or its file association. */
    public CompletionStage<byte[]> exportBytes(String formatId) {
        EditorPane.checkThread();
        var source = session.captureBinaryExport();
        var result = new CompletableFuture<byte[]>();
        session.renderInput(source).thenCompose(text -> {
            if (result.isCancelled()) throw new java.util.concurrent.CancellationException("Export cancelled");
            var conversion = handle.convertBinaryFile(new de.richmarkdown.plugins.PluginBinaryFiles.Request(session.documentId(),
                    formatId, PluginFileFormats.Direction.EXPORT, text, "")).toCompletableFuture();
            result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
            return conversion;
        }).thenApply(content -> {
            session.requireFilePermission(PluginFileFormats.Direction.EXPORT); session.requireRichContent();
            return java.util.Base64.getDecoder().decode(content.data());
        }).whenComplete((value, failure) -> { if (failure == null) result.complete(value); else result.completeExceptionally(failure); });
        return result;
    }

    /** Converts an immutable literal-text snapshot without changing selection, undo, file association or saved state. */
    public CompletionStage<String> exportText(String formatId) {
        EditorPane.checkThread(); session.requireFilePermission(PluginFileFormats.Direction.EXPORT);
        var result = new CompletableFuture<String>();
        session.readDocument(session.documentId()).thenCompose(snapshot -> {
            if (result.isCancelled()) throw new java.util.concurrent.CancellationException("Export cancelled");
            var conversion = handle.convertFile(new PluginFileFormats.Request(session.documentId(), formatId,
                    PluginFileFormats.Direction.EXPORT, snapshot.text())).toCompletableFuture();
            result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
            return conversion;
        })
                .thenApply(content -> {
                    session.requireFilePermission(PluginFileFormats.Direction.EXPORT);
                    return content.text();
                }).whenComplete((value, failure) -> {
                    if (failure == null) result.complete(value); else result.completeExceptionally(failure);
                });
        return result;
    }

    /** Converts selected UTF-8 text and appends the literal result with one undo step; intervening edits reject it. */
    public CompletionStage<Long> importText(String formatId, String text) {
        EditorPane.checkThread();
        var captured = session.captureFileImport();
        return convertImport(formatId, CompletableFuture.completedFuture(text), captured);
    }

    private CompletionStage<Long> convertImport(String formatId, CompletionStage<String> text,
            de.richmarkdown.plugins.DocumentSnapshot captured) {
        var result = new CompletableFuture<Long>();
        text.thenCompose(input -> {
            if (result.isCancelled()) return CompletableFuture.<PluginFileFormats.Content>failedFuture(
                    new java.util.concurrent.CancellationException("Import cancelled"));
            var conversion = handle.convertFile(new PluginFileFormats.Request(session.documentId(), formatId,
                    PluginFileFormats.Direction.IMPORT, input)).toCompletableFuture();
            result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
            return conversion;
        }).thenCompose(content -> session.appendFileImport(captured, content, result::isCancelled))
                .whenComplete((value, failure) -> {
                    if (failure == null) result.complete(value); else result.completeExceptionally(failure);
                });
        return result;
    }

    /** Reads only the host-selected file, strictly decodes UTF-8 and appends the conversion without changing file association. */
    public CompletionStage<Long> importFile(String formatId, Path source) {
        EditorPane.checkThread(); Objects.requireNonNull(source);
        var captured = session.captureFileImport();
        if (rich()) session.requireRichContent();
        CompletionStage<String> text = background(() -> {
            session.requireFilePermission(PluginFileFormats.Direction.IMPORT);
            if (!Files.isRegularFile(source) || Files.size(source) > PluginFileFormats.MAX_BYTES) {
                throw new IOException("Import requires a bounded regular file");
            }
            try (var input = Files.newInputStream(source)) {
                byte[] bytes = input.readNBytes(PluginFileFormats.MAX_BYTES + 1);
                if (bytes.length > PluginFileFormats.MAX_BYTES) throw new IOException("Import exceeds byte limit");
                return rich() ? java.util.Base64.getEncoder().encodeToString(bytes)
                        : StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            }
        });
        return rich() ? convertBinaryImport(formatId, text, captured) : convertImport(formatId, text, captured);
    }

    /** Atomically writes a host-selected copy. The current document and its aliases cannot be export targets. */
    public CompletionStage<Void> exportFile(String formatId, Path target) {
        EditorPane.checkThread(); Objects.requireNonNull(target);
        Path current = session.currentFileForExport();
        Path destination = target.toAbsolutePath().normalize();
        var result = new CompletableFuture<Void>();
        var conversion = (source() ? exportSourceBytes(formatId) : stream() ? exportStreamBytes(formatId) : resources() ? exportResourceBytes(formatId) : fields() ? exportFieldModelBytes(formatId) : model() ? exportModelBytes(formatId) : rich() ? exportBytes(formatId)
                : exportText(formatId).thenApply(value -> value.getBytes(StandardCharsets.UTF_8))).toCompletableFuture();
        result.whenComplete((value, failure) -> { if (result.isCancelled()) conversion.cancel(false); });
        conversion.thenCompose(text -> onFx(session::currentFileForExport).thenCompose(latest -> background(() -> {
            if (result.isCancelled()) throw new java.util.concurrent.CancellationException("Export cancelled");
            session.requireFilePermission(PluginFileFormats.Direction.EXPORT);
            if (source()) session.requireSourceContent();
            else if (stream()) session.requireStreamContent();
            else if (resources()) session.requireResourceContent();
            else if (fields()) session.requireFieldContent();
            else if (model()) session.requireModelContent();
            else if (rich()) session.requireRichContent();
            protectAssociatedFile(destination, current);
            protectAssociatedFile(destination, latest);
            // Once admitted, the host-owned atomic write completes independently of subsequent editor disposal.
            if (model() || rich()) writeBinary(destination, text);
            else new de.richmarkdown.io.MarkdownFileHandler().write(destination.toFile(), new String(text, StandardCharsets.UTF_8));
            return (Void) null;
        }))).whenComplete((value, failure) -> {
            if (failure == null) result.complete(null); else result.completeExceptionally(failure);
        });
        return result;
    }

    private static void writeBinary(Path target, byte[] bytes) throws IOException {
        if (Files.isSymbolicLink(target)) target = target.toRealPath();
        if (Files.exists(target) && !Files.isWritable(target)) throw new IOException("Export target is not writable");
        Path parent = target.getParent();
        if (parent == null) throw new IOException("Export target requires a parent directory");
        Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".mardexas-export-", ".tmp");
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static void protectAssociatedFile(Path destination, Path current) throws IOException {
        if (current != null && (destination.equals(current)
                || (Files.exists(destination) && Files.exists(current) && Files.isSameFile(destination, current)))) {
            throw new IOException("Use the host save action for the current document");
        }
    }

    private static <T> CompletionStage<T> onFx(java.util.function.Supplier<T> action) {
        var result = new CompletableFuture<T>();
        Runnable task = () -> {
            try { result.complete(action.get()); }
            catch (RuntimeException failure) { result.completeExceptionally(failure); }
        };
        if (javafx.application.Platform.isFxApplicationThread()) task.run();
        else {
            try { javafx.application.Platform.runLater(task); }
            catch (IllegalStateException shutdown) { result.completeExceptionally(shutdown); }
        }
        return result;
    }

    private static <T> CompletionStage<T> background(java.util.concurrent.Callable<T> action) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try { return action.call(); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            }, IO);
        } catch (java.util.concurrent.RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }
}
