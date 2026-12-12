/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Executed only in the adversarial integration-test sandbox. */
public final class FixturePlugin implements Plugin {
    private PluginContext context;
    @Override public CompletionStage<Void> activate(PluginContext supplied) {
        context = supplied;
        return CompletableFuture.completedFuture(null);
    }
    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of("probe", "host-file-probe", "loopback-probe", "caret", "append", "builtin", "content", "format", "paragraphs", "structure", "tables", "view", "settings", "loop", "crash", "memory", "threads", "temporary").stream().map(id ->
                new PluginContributions.Command(id, id, Set.of(PluginContributions.Location.MENU))).toList(), List.of(), new PluginSettings.Schema(List.of(
                        new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER, "2", 1L, 10L, List.of()))));
    }
    @Override public PluginFileFormats.Catalog fileFormats() {
        return new PluginFileFormats.Catalog(List.of(new PluginFileFormats.Format("literal", "Literal text", "txt",
                Set.of(PluginFileFormats.Direction.IMPORT, PluginFileFormats.Direction.EXPORT))));
    }
    @Override public CompletionStage<PluginFileFormats.Content> convertFile(PluginFileFormats.Request request) {
        return CompletableFuture.completedFuture(new PluginFileFormats.Content(
                (request.direction() == PluginFileFormats.Direction.IMPORT ? "I:" : "E:") + request.text()));
    }
    @Override public PluginRenderers.Catalog renderers() {
        return new PluginRenderers.Catalog(java.util.Arrays.stream(PluginRenderers.Kind.values()).map(kind ->
                new PluginRenderers.Provider(kind.name().toLowerCase(java.util.Locale.ROOT), kind.name(), kind, 0)).toList());
    }
    @Override public CompletionStage<PluginRenderers.Result> render(PluginRenderers.Request request) {
        return CompletableFuture.completedFuture(new PluginRenderers.Result(true, List.of(new PluginRenderers.Block(1,
                List.of(new PluginRenderers.Run(request.source(), true, false, false, false))))));
    }
    @Override public CompletionStage<PluginDocument.Result> renderDocument(PluginRenderers.Request request) {
        return CompletableFuture.completedFuture(new PluginDocument.Result(true, richDocument(request.source())));
    }
    @Override public CompletionStage<PluginBinaryFiles.Content> convertBinaryFile(PluginBinaryFiles.Request request) {
        if (request.direction() == PluginFileFormats.Direction.IMPORT) {
            if (!java.util.Arrays.equals(new byte[]{(byte) 0xff, 0}, java.util.Base64.getDecoder().decode(request.data()))) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Binary import changed"));
            }
            return CompletableFuture.completedFuture(new PluginBinaryFiles.Content(richDocument("Imported 😀"), ""));
        }
        return CompletableFuture.completedFuture(new PluginBinaryFiles.Content(null, java.util.Base64.getEncoder().encodeToString(
                ("BIN:" + request.source()).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }
    @Override public CompletionStage<PluginStreamExport.Result> exportSource(PluginSourceExport.Export request) {
        var source = new java.io.ByteArrayOutputStream();
        CompletionStage<Void> pending = context.readDocument(request.documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Source callbacks must remain data-only");
            return null;
        });
        for (int offset = 0; offset < request.length(); offset += 65537) {
            var read = new PluginSourceExport.Read(request.documentId(), request.revision(), request.exportId(), offset, Math.min(65537, request.length() - offset));
            pending = pending.thenCompose(ignored -> context.readExportSource(read).thenAccept(chunk ->
                    source.writeBytes(java.util.Base64.getDecoder().decode(chunk.data()))));
        }
        var hashes = new java.util.ArrayList<String>();
        for (var resource : request.resources()) {
            final java.security.MessageDigest digest;
            try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
            catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
            for (int offset = 0; offset < resource.length(); offset += PluginResources.MAX_CHUNK_BYTES) {
                var read = new PluginResources.Read(request.documentId(), request.revision(), request.exportId(), resource.id(), offset,
                        Math.min(PluginResources.MAX_CHUNK_BYTES, resource.length() - offset));
                pending = pending.thenCompose(ignored -> context.readExportResource(read).thenAccept(chunk ->
                        digest.update(java.util.Base64.getDecoder().decode(chunk.data()))));
            }
            pending = pending.thenRun(() -> hashes.add(java.util.HexFormat.of().formatHex(digest.digest())));
        }
        return pending.thenCompose(ignored -> {
            byte[] captured = source.toByteArray();
            try {
                if (!request.sha256().equals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(captured)))) {
                    throw new AssertionError("Source digest changed");
                }
            } catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
            var json = new com.google.gson.GsonBuilder().serializeNulls().disableHtmlEscaping().create();
            var model = json.fromJson(new String(captured, java.nio.charset.StandardCharsets.UTF_8), PluginSourceExport.Model.class);
            var result = json.toJsonTree(model).getAsJsonObject(); result.add("assetHashes", json.toJsonTree(hashes));
            byte[] output = json.toJson(result).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            CompletionStage<Integer> written = CompletableFuture.completedFuture(0);
            for (int offset = 0; offset < output.length; offset += PluginStreamExport.MAX_CHUNK_BYTES) {
                var write = new PluginStreamExport.Write(request.documentId(), request.revision(), request.exportId(), offset,
                        java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(output, offset, Math.min(output.length, offset + PluginStreamExport.MAX_CHUNK_BYTES))));
                written = written.thenCompose(nothing -> context.writeExportChunk(write));
            }
            return written.thenApply(length -> {
                try { return new PluginStreamExport.Result(length, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(output))); }
                catch (java.security.NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
            });
        });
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
        }).exceptionally(failure -> {
            var trace = new java.io.StringWriter(); failure.printStackTrace(new java.io.PrintWriter(trace));
            return new PluginModelExport.Content(java.util.Base64.getEncoder().encodeToString(("TEST_FAILURE:"+trace).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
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
        // Even this read grant must not expose implicit context services during a
        // data-only export. The operation must consume its supplied snapshot.
        return context.readDocument(request.documentId()).handle((snapshot, failure) -> {
            if (failure == null) throw new AssertionError("Implicit model export read permitted");
            byte[] bytes = new com.google.gson.GsonBuilder().serializeNulls().create().toJson(request.model())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return new PluginModelExport.Content(java.util.Base64.getEncoder().encodeToString(bytes));
        });
    }
    private static PluginDocument richDocument(String source) {
        return new PluginDocument(List.of(
                new PluginDocument.Block(new PluginRenderers.Block(1, List.of(new PluginRenderers.Run(source, true, false, false, false))), null, null),
                new PluginDocument.Block(null, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), null),
                new PluginDocument.Block(null, null, new DocumentTable(List.of(List.of(new DocumentTable.Cell("cell 日本語", DocumentTable.Alignment.CENTER)))))));
    }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        return switch (command.id()) {
            case "caret" -> context.readDocumentCaret(command.documentId()).thenApply(caret -> {
                if (!caret.documentId().equals(command.documentId()) || caret.revision() < 1 || caret.position() != 2) {
                    throw new AssertionError("Caret round trip failed");
                }
                return null;
            });
            case "builtin" -> context.readDocumentRange(command.documentId(), 0, 0).thenCompose(snapshot ->
                    context.executeDocumentCommand(new DocumentCommand(snapshot.documentId(), snapshot.revision(),
                            DocumentCommand.Kind.SELECT_ALL, 0, 0)).thenApply(result -> {
                                if (!result.documentId().equals(snapshot.documentId()) || result.revision() != snapshot.revision()
                                        || !result.performed()) throw new AssertionError("Built-in command round trip failed");
                                return null;
                            }));
            case "content" -> context.readDocumentRange(command.documentId(), 0, 0).thenCompose(snapshot ->
                    context.applyLinks(new DocumentLinks(snapshot.documentId(), snapshot.revision(), List.of(new DocumentLinks.Span(0, 1, "https://example.org"))))
                    .thenCompose(revision -> context.applyBlockEdit(new DocumentBlockEdit(snapshot.documentId(), revision, 0, 0, "@Name")))
                    .thenCompose(revision -> context.applyImageEdit(new DocumentImageEdit(snapshot.documentId(), revision, 0, 0,
                            new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="))))).thenApply(value -> null);
            case "append" -> context.readDocumentRange(command.documentId(), 0, 0).thenCompose(snapshot -> context.applyEdit(
                    new DocumentEdit(snapshot.documentId(), snapshot.revision(), List.of(
                            new TextEdit(snapshot.totalLength(), snapshot.totalLength(), "!"))))).thenApply(v -> null);
            case "format" -> context.readDocument(command.documentId()).thenCompose(snapshot -> context.applyFormatting(
                    new DocumentFormatting(snapshot.documentId(), snapshot.revision(),
                            List.of(new DocumentFormatting.Span(0, 1, true, null, null, null,
                                    new DocumentFormatting.Style("Noto Sans", 20.0, null, "#123456", null, "java")))))).thenApply(value -> null);
            case "paragraphs" -> context.readDocument(command.documentId()).thenCompose(snapshot -> context.applyParagraphFormatting(
                    new DocumentParagraphFormatting(snapshot.documentId(), snapshot.revision(), List.of(
                            new DocumentParagraphFormatting.Span(0, snapshot.text().length(), new DocumentParagraphFormatting.Style(
                                    2, DocumentParagraphFormatting.Alignment.CENTER, null, null, null, 4.0, null, true, null)))))).thenApply(value -> null);
            case "structure" -> context.readDocumentRange(command.documentId(), 0, 0).thenCompose(snapshot ->
                    context.readStructure(new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), 0, 1))).thenCompose(page -> {
                        if (page.paragraphs().size() != 1) throw new AssertionError("Structure round trip failed");
                        return context.readTable(new DocumentPosition(page.documentId(), page.revision(), 0));
                    }).thenApply(table -> {
                        if (table.table() != null) throw new AssertionError("Unexpected table");
                        return new DocumentPosition(table.documentId(), table.revision(), table.position());
                    }).thenCompose(context::readRichTable).thenCompose(table ->
                            context.readObjects(new DocumentObjects.Query(table.documentId(), table.revision(), 0, 64)))
                    .thenApply(objects -> { if (!objects.entries().isEmpty()) throw new AssertionError("Unexpected object metadata"); return null; });
            case "tables" -> context.readDocumentRange(command.documentId(), 0, 0).thenCompose(snapshot -> context.applyTableEdit(
                    new DocumentTableEdit(snapshot.documentId(), snapshot.revision(), 0, DocumentTableEdit.Operation.INSERT,
                            new DocumentTable(List.of(List.of(new DocumentTable.Cell("literal😀", DocumentTable.Alignment.CENTER,
                                    List.of(new DocumentFormatting.Span(0, 7, true, null, null, null)),
                                    List.of(new DocumentLinks.Span(0, 7, "https://example.org"))))))))).thenApply(value -> null);
            case "settings" -> context.readSettings().thenCompose(snapshot -> context.writeSettings(
                    new PluginSettings.Update(snapshot.revision(), java.util.Map.of("count", "3")))).thenApply(value -> {
                        if (value.revision() < 1 || !value.values().get("count").equals("3")) throw new AssertionError("Settings round trip failed");
                        return null;
                    });
            case "view" -> context.readDocument(command.documentId()).thenCompose(snapshot -> context.publishView(
                    new PluginView(snapshot.documentId(), snapshot.revision(),
                            List.of(new PluginView.Diagnostic(0, 1, PluginView.Severity.INFORMATION, "Example diagnostic")),
                            List.of(new PluginView.Panel("Example", "<b>plain text</b>")))));
            case "probe" -> {
                if (!System.getProperty("os.name").startsWith("Windows")) checkBackgroundScheduling();
                if (java.nio.file.Files.exists(java.nio.file.Path.of("/home"))) throw new AssertionError("Host home visible");
                if (java.nio.file.Files.exists(java.nio.file.Path.of("/run/user"))) throw new AssertionError("Host bus visible");
                if (System.getenv("DBUS_SESSION_BUS_ADDRESS") != null) throw new AssertionError("Host environment visible");
                try {
                    if (System.getProperty("os.name").startsWith("Windows")) {
                        try (var socket = new java.net.Socket()) { socket.connect(new java.net.InetSocketAddress("127.0.0.1", 9), 1000); }
                    } else java.nio.channels.SocketChannel.open().close();
                    throw new AssertionError("Network permitted");
                }
                catch (java.io.IOException | ExceptionInInitializerError expected) { }
                try { new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString(), "-version").start(); throw new AssertionError("Child process permitted"); }
                catch (java.io.IOException expected) { }
                try { java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("mardexas.runner.stage", "/plugin"), "forbidden"), "x");
                    throw new AssertionError("Package write permitted"); }
                catch (java.io.IOException expected) { }
                yield CompletableFuture.completedFuture(null);
            }
            case "host-file-probe" -> context.readDocument(command.documentId()).thenApply(snapshot -> {
                try { java.nio.file.Files.readString(java.nio.file.Path.of(snapshot.text())); throw new AssertionError("Host file readable"); }
                catch (java.io.IOException expected) { }
                try { java.nio.file.Files.writeString(java.nio.file.Path.of(snapshot.text()), "forbidden"); throw new AssertionError("Host file writable"); }
                catch (java.io.IOException expected) { }
                return null;
            });
            case "loopback-probe" -> context.readDocument(command.documentId()).thenApply(snapshot -> {
                try (var socket = new java.net.Socket()) {
                    socket.connect(new java.net.InetSocketAddress("127.0.0.1", Integer.parseInt(snapshot.text())), 1000);
                    throw new AssertionError("Host loopback accessible");
                } catch (java.io.IOException expected) { }
                return null;
            });
            case "temporary" -> {
                try { java.nio.file.Files.write(java.nio.file.Path.of("/tmp/exhaust"), new byte[16 * 1024 * 1024]);
                    throw new AssertionError("Temporary filesystem limit missing"); }
                catch (java.io.IOException expected) { }
                yield CompletableFuture.completedFuture(null);
            }
            case "memory" -> {
                var retained = new java.util.ArrayList<byte[]>();
                for (int index = 0; index < 1024; index++) retained.add(new byte[1024 * 1024]);
                throw new AssertionError("Heap limit missing: " + retained.size());
            }
            case "threads" -> {
                var release = new java.util.concurrent.CountDownLatch(1);
                int created = 0;
                try {
                    for (; created < 128; created++) {
                        var thread = new Thread(() -> {
                            try { release.await(); }
                            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                        });
                        thread.setDaemon(true); thread.start();
                    }
                    if (System.getProperty("os.name").startsWith("Windows")) {
                        // Hold the excess live threads beyond the supervisor sampling interval.
                        java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.TimeUnit.SECONDS.toNanos(60));
                        throw new AssertionError("Windows thread supervisor did not terminate the job");
                    }
                    throw new AssertionError("Kernel task limit missing");
                } catch (OutOfMemoryError expected) {
                    if (created >= 64) throw new AssertionError("Kernel task limit exceeded");
                } finally { release.countDown(); }
                yield CompletableFuture.completedFuture(null);
            }
            case "loop" -> { while (true) Thread.onSpinWait(); }
            case "crash" -> { Runtime.getRuntime().halt(7); yield CompletableFuture.completedFuture(null); }
            default -> CompletableFuture.failedFuture(new IllegalArgumentException());
        };
    }

    private static void checkBackgroundScheduling() {
        // A no-op priority update normally succeeds without privilege. Its rejection
        // demonstrates the seccomp restriction, beyond the inherited RLIMIT_NICE.
        try (var arena = java.lang.foreign.Arena.ofConfined()) {
            var linker = java.lang.foreign.Linker.nativeLinker();
            var symbols = java.lang.foreign.SymbolLookup.libraryLookup("libc.so.6", arena);
            var integer = java.lang.foreign.ValueLayout.JAVA_INT;
            var get = linker.downcallHandle(symbols.find("getpriority").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(integer, integer, integer));
            if ((int) get.invokeExact(0, 0) != 19) throw new AssertionError("Background priority missing");
            var set = linker.downcallHandle(symbols.find("setpriority").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(integer, integer, integer, integer));
            if ((int) set.invokeExact(0, 0, 19) != -1) throw new AssertionError("Priority mutation permitted");
            var parameter = arena.allocate(integer); parameter.set(integer, 0, 0);
            var scheduler = linker.downcallHandle(symbols.find("sched_setscheduler").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(integer, integer, integer, java.lang.foreign.ValueLayout.ADDRESS));
            if ((int) scheduler.invokeExact(0, 0, parameter) != -1) throw new AssertionError("Scheduler mutation permitted");
            var schedulingParameter = linker.downcallHandle(symbols.find("sched_setparam").orElseThrow(),
                    java.lang.foreign.FunctionDescriptor.of(integer, integer, java.lang.foreign.ValueLayout.ADDRESS));
            if ((int) schedulingParameter.invokeExact(0, parameter) != -1) throw new AssertionError("Scheduling parameter mutation permitted");
        } catch (Throwable failure) { throw new AssertionError("Sandbox scheduling probe failed", failure); }
    }
    @Override public CompletionStage<Void> onDocumentEvent(DocumentEvent event) {
        return context.readDocument(event.documentId()).thenCompose(snapshot -> context.publishView(
                new PluginView(snapshot.documentId(), snapshot.revision(), List.of(),
                        List.of(new PluginView.Panel("Lifecycle", event.kind().name())))));
    }
    @Override public void close() { }
}
