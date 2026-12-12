/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Test-only bytecode packaged in an ephemeral signed archive, never a distribution. */
public final class HostPluginFixture implements Plugin {
    private PluginContext context;
    @Override public CompletionStage<Void> activate(PluginContext granted) {
        context = granted;
        return CompletableFuture.completedFuture(null);
    }
    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of(
                new PluginContributions.Command("append", "Append", Set.of(PluginContributions.Location.MENU)),
                new PluginContributions.Command("deny-write", "Denied write", Set.of(PluginContributions.Location.MENU)),
                new PluginContributions.Command("deny-read", "Bounded read", Set.of(PluginContributions.Location.MENU)),
                new PluginContributions.Command("caret", "Insert at caret", Set.of(PluginContributions.Location.MENU)),
                new PluginContributions.Command("range", "Range", Set.of(PluginContributions.Location.MENU))));
    }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        if (command.id().equals("caret")) return context.readDocumentCaret(command.documentId())
                .thenCompose(caret -> context.applyEdit(new DocumentEdit(caret.documentId(), caret.revision(),
                        List.of(new TextEdit(caret.position(), caret.position(), "#")))))
                .thenApply(revision -> null);
        if (command.id().equals("deny-read")) return context.readDocument(command.documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("An oversized snapshot must be denied");
            return null;
        });
        if (command.id().equals("range")) return context.readDocumentRange(command.documentId(), 0, 4)
                .thenCompose(slice -> context.applyEdit(new DocumentEdit(slice.documentId(), slice.revision(),
                        List.of(new TextEdit(slice.totalLength(), slice.totalLength(), "!")))))
                .thenApply(revision -> null);
        var edit = context.readDocument(command.documentId()).thenCompose(snapshot -> context.applyEdit(
                new DocumentEdit(snapshot.documentId(), snapshot.revision(),
                        List.of(new TextEdit(snapshot.text().length(), snapshot.text().length(), "!")))));
        if (command.id().equals("deny-write")) return edit.handle((revision, failure) -> {
            if (failure == null) throw new AssertionError("A read-only edit must be denied");
            return null;
        });
        return edit.thenApply(revision -> null);
    }
    @Override public PluginRenderers.Catalog renderers() {
        return new PluginRenderers.Catalog(List.of(new PluginRenderers.Provider("preview", "Literal preview", PluginRenderers.Kind.PREVIEW, 1)));
    }
    @Override public CompletionStage<PluginRenderers.Result> render(PluginRenderers.Request request) {
        return CompletableFuture.completedFuture(new PluginRenderers.Result(true, List.of(
                new PluginRenderers.Block(0, List.of(new PluginRenderers.Run("Preview 😀 <script>literal</script>", false, false, false, false))))));
    }
    @Override public CompletionStage<PluginDocument.Result> renderDocument(PluginRenderers.Request request) {
        return CompletableFuture.completedFuture(new PluginDocument.Result(true, richDocument()));
    }
    private static PluginDocument richDocument() {
        return new PluginDocument(List.of(
                new PluginDocument.Block(new PluginRenderers.Block(2, List.of(new PluginRenderers.Run("Rich 😀 <script>literal</script>", true, false, false, false))), null, null),
                new PluginDocument.Block(null, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), null),
                new PluginDocument.Block(null, null, new DocumentTable(List.of(List.of(new DocumentTable.Cell("Zelle 日本語", DocumentTable.Alignment.CENTER)))))));
    }
    @Override public CompletionStage<PluginBinaryFiles.Content> convertBinaryFile(PluginBinaryFiles.Request request) {
        if (request.direction() == PluginFileFormats.Direction.EXPORT) return CompletableFuture.completedFuture(
                new PluginBinaryFiles.Content(null, java.util.Base64.getEncoder().encodeToString(("BIN:" + request.source()).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        if (!request.data().equals("/wA=")) throw new IllegalArgumentException("Expected unmodified non-UTF-8 input bytes");
        // Binary imports cannot implicitly read existing document contents, even with a separate read grant.
        return context.readDocument(request.documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Binary callbacks must be data-only");
            return new PluginBinaryFiles.Content(richDocument(), "");
        });
    }
    @Override public PluginFileFormats.Catalog fileFormats() {
        return new PluginFileFormats.Catalog(List.of(new PluginFileFormats.Format("literal", "Literal", "txt",
                Set.of(PluginFileFormats.Direction.IMPORT, PluginFileFormats.Direction.EXPORT))));
    }
    @Override public CompletionStage<PluginStreamExport.Result> exportStream(PluginResources.Export request) {
        return exportResources(request).thenCompose(content -> {
            var object = com.google.gson.JsonParser.parseString(new String(java.util.Base64.getDecoder().decode(content.data()), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            object.addProperty("padding", "x".repeat(300_001));
            byte[] bytes = object.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            CompletionStage<Integer> pending = CompletableFuture.completedFuture(0);
            for (int offset = 0; offset < bytes.length; offset += PluginStreamExport.MAX_CHUNK_BYTES) {
                var write = new PluginStreamExport.Write(request.source().source().documentId(), request.source().source().revision(), request.exportId(), offset,
                        java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + PluginStreamExport.MAX_CHUNK_BYTES))));
                pending = pending.thenCompose(ignored -> context.writeExportChunk(write));
            }
            return pending.thenApply(length -> {
                try { return new PluginStreamExport.Result(length, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))); }
                catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
            });
        });
    }

    @Override public CompletionStage<PluginModelExport.Content> exportResources(PluginResources.Export request) {
        return context.readDocument(request.source().source().documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Resource callbacks cannot read document services");
            return (Void) null;
        }).thenCompose(ignored -> {
            var hashes = new java.util.ArrayList<String>();
            CompletionStage<Void> pending = CompletableFuture.completedFuture(null);
            for (var resource : request.resources()) {
                final java.security.MessageDigest digest;
                try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
                catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
                for (int offset = 0; offset < resource.length(); offset += PluginResources.MAX_CHUNK_BYTES) {
                    var read = new PluginResources.Read(request.source().source().documentId(), request.source().source().revision(),
                            request.exportId(), resource.id(), offset, Math.min(PluginResources.MAX_CHUNK_BYTES, resource.length() - offset));
                    pending = pending.thenCompose(nothing -> context.readExportResource(read).thenAccept(chunk ->
                            digest.update(java.util.Base64.getDecoder().decode(chunk.data()))));
                }
                pending = pending.thenRun(() -> hashes.add(java.util.HexFormat.of().formatHex(digest.digest())));
            }
            return pending.thenApply(nothing -> {
                var json = new com.google.gson.GsonBuilder().serializeNulls().create();
                var result = json.toJsonTree(request).getAsJsonObject(); result.remove("exportId");
                result.add("sha256", json.toJsonTree(hashes));
                return new PluginModelExport.Content(java.util.Base64.getEncoder().encodeToString(json.toJson(result).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            });
        });
    }

    @Override public CompletionStage<PluginModelExport.Content> exportFieldModel(PluginFieldModelExport.Request request) {
        return context.readDocument(request.source().documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Field export must remain data-only");
            String json = new com.google.gson.GsonBuilder().serializeNulls().create().toJson(request);
            return new PluginModelExport.Content(java.util.Base64.getEncoder().encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        });
    }
    @Override public CompletionStage<PluginModelExport.Content> exportModel(PluginModelExport.Request request) {
        return context.readDocument(request.documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Model callbacks must use only the supplied snapshot");
            String json = new com.google.gson.GsonBuilder().serializeNulls().create().toJson(request.model());
            return new PluginModelExport.Content(java.util.Base64.getEncoder().encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        });
    }
    @Override public CompletionStage<PluginFileFormats.Content> convertFile(PluginFileFormats.Request request) {
        return CompletableFuture.completedFuture(new PluginFileFormats.Content(request.direction().name() + ":" + request.text()));
    }
    @Override public void close() { }
}
