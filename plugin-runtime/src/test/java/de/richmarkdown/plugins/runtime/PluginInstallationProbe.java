/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

/** Test-only entry point patched into a packaged runtime to exercise its actual installation discovery. */
public final class PluginInstallationProbe {
    private PluginInstallationProbe() { }
    /** Executes the signed test fixture through the installation's own runner and runtime. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1 && (args.length != 2 || !args[1].equals("--reject-incomplete-installation"))) {
            throw new IllegalArgumentException("Expected isolated temporary directory");
        }
        Path directory = Path.of(args[0]); Files.createDirectories(directory);
        if (args.length == 2) {
            try {
                SandboxLaunchers.fromInstallation(directory.resolve("runtime"));
                throw new AssertionError("Incomplete native installation accepted");
            } catch (java.io.IOException expected) {
                System.out.println("PLUGIN_INSTALLATION_REJECTED");
                return;
            }
        }
        var permissions = new java.util.HashSet<>(new TestPackages().manifest.permissions());
        permissions.addAll(Set.of("markdown.render", "preview.render", "print.render", "file.import", "file.export", "content.rich", "content.model", "content.fields", "content.resources", "file.stream", "document.caret.read", "content.source"));
        var fixture = new TestPackages(permissions);
        var store = new PluginStore(directory.resolve("packages")); store.install(fixture.write(directory), fixture.policy);
        var state = new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("doc", 1, "Hello", false));
        byte[] resourceBytes = new byte[300_001];
        for (int i = 0; i < resourceBytes.length; i++) resourceBytes[i] = (byte) (i % 251);
        var resourceReads = new java.util.concurrent.atomic.AtomicInteger();
        var caretReads = new java.util.concurrent.atomic.AtomicInteger();
        var outputBytes = new java.io.ByteArrayOutputStream();
        var sourceJson = new com.google.gson.GsonBuilder().serializeNulls().disableHtmlEscaping().create();
        var small = model();
        String largeText = "Stored Grüße 😀 日本語\n".repeat(10_000);
        var large = new PluginSourceExport.Model(largeText, java.util.List.of(
                new PluginModelExport.Run(0, largeText.length(), small.runs().getFirst().text(), null, null),
                new PluginModelExport.Run(largeText.length(), 0, null, new PluginModelExport.Image("resource:r1", 1, 1, null), null)),
                largeText.length(), small.page(), small.headersFooters(), java.util.List.of(
                        new PluginFieldModelExport.Field(0, "VARIABLE", "stored", null, null, "literal 😀")));
        byte[] sourceBytes = sourceJson.toJson(large).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sourceId = "source-probe";
        var sourceReads = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read read) {
                if (!read.documentId().equals("doc") || read.revision() != state.get().revision() || !read.exportId().equals(sourceId)) {
                    return CompletableFuture.failedFuture(new SecurityException("Foreign source request"));
                }
                sourceReads.incrementAndGet();
                int end = read.offset() + Math.min(read.length(), sourceBytes.length - read.offset());
                return CompletableFuture.completedFuture(new PluginSourceExport.Chunk(read, sourceBytes.length,
                        java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(sourceBytes, read.offset(), end))));
            }
            @Override public CompletionStage<DocumentCaret> readDocumentCaret(String id) {
                if (!id.equals(state.get().documentId())) return CompletableFuture.failedFuture(new SecurityException());
                caretReads.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentCaret(id, state.get().revision(), 2));
            }
            @Override public CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write write) {
                if (write.offset() != outputBytes.size()) return CompletableFuture.failedFuture(new SecurityException("Nonsequential probe output"));
                outputBytes.writeBytes(java.util.Base64.getDecoder().decode(write.data()));
                return CompletableFuture.completedFuture(outputBytes.size());
            }
            @Override public CompletionStage<PluginResources.Chunk> readExportResource(PluginResources.Read read) {
                resourceReads.incrementAndGet();
                int end = read.offset() + Math.min(read.length(), resourceBytes.length - read.offset());
                return CompletableFuture.completedFuture(new PluginResources.Chunk(read,resourceBytes.length,"image/png",
                        java.util.Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(resourceBytes,read.offset(),end))));
            }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.completedFuture(state.get()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                var before = state.get();
                state.set(new DocumentSnapshot("doc", before.revision() + 1, edit.applyTo(before), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
        };
        try (var registry = new PluginRegistry(store, fixture.policy, SandboxLaunchers.fromInstallation(directory.resolve("runtime")),
                event -> { }, Duration.ofSeconds(20))) {
            Thread shutdown = new Thread(registry::close, "installation-probe-cleanup");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                var handle = registry.start("test.plugin", Set.of("doc"), context, () -> { }, permissions).toCompletableFuture().get(25, TimeUnit.SECONDS);
                handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                handle.execute(new PluginCommand("append", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (!state.get().text().equals("Hello!")) throw new AssertionError("Packaged runner edit missing");
                handle.execute(new PluginCommand("caret", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (caretReads.get() != 1) throw new AssertionError("Packaged caret service missing");
                for (var kind : PluginRenderers.Kind.values()) {
                    String text = "Grüße 😀 日本語 <script>literal</script>";
                    var result = handle.render(new PluginRenderers.Request("doc", state.get().revision(),
                            kind.name().toLowerCase(java.util.Locale.ROOT), kind, text)).toCompletableFuture().get(25, TimeUnit.SECONDS);
                    if (!result.handled() || !text.equals(result.blocks().getFirst().runs().getFirst().text())) {
                        throw new AssertionError("Packaged renderer output missing");
                    }
                }
                for (var direction : PluginFileFormats.Direction.values()) {
                    var result = handle.convertFile(new PluginFileFormats.Request("doc", "literal", direction, "Grüße 😀"))
                            .toCompletableFuture().get(25, TimeUnit.SECONDS);
                    String expected = (direction == PluginFileFormats.Direction.IMPORT ? "I:" : "E:") + "Grüße 😀";
                    if (!expected.equals(result.text())) throw new AssertionError("Packaged file provider output missing");
                }
                for (var kind : PluginRenderers.Kind.values()) {
                    var result = handle.renderDocument(new PluginRenderers.Request("doc", state.get().revision(),
                            kind.name().toLowerCase(java.util.Locale.ROOT), kind, "Rich 😀"))
                            .toCompletableFuture().get(25, TimeUnit.SECONDS);
                    requireRich(result.document(), "Rich 😀");
                }
                var imported = handle.convertBinaryFile(new PluginBinaryFiles.Request("doc", "literal",
                        PluginFileFormats.Direction.IMPORT, "", "/wA=")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                requireRich(imported.document(), "Imported 😀");
                var exported = handle.convertBinaryFile(new PluginBinaryFiles.Request("doc", "literal",
                        PluginFileFormats.Direction.EXPORT, "Grüße 😀", "")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (!"BIN:Grüße 😀".equals(new String(java.util.Base64.getDecoder().decode(exported.data()), java.nio.charset.StandardCharsets.UTF_8))) {
                    throw new AssertionError("Packaged binary export changed");
                }
                var model = model();
                var encoded = handle.exportModel(new PluginModelExport.Request("doc", state.get().revision(), "literal", model))
                        .toCompletableFuture().get(25, TimeUnit.SECONDS);
                var json = new com.google.gson.GsonBuilder().serializeNulls().create();
                var returned = com.google.gson.JsonParser.parseString(new String(java.util.Base64.getDecoder().decode(encoded.data()), java.nio.charset.StandardCharsets.UTF_8));
                if (!json.toJsonTree(model).equals(returned)) throw new AssertionError("Packaged model export lost stored metadata");
                var fieldRequest = new PluginFieldModelExport.Request(new PluginModelExport.Request("doc", state.get().revision(), "literal", model),
                        java.util.List.of(new PluginFieldModelExport.Field(0, "VARIABLE", "日本語", null, null, "literal 😀")));
                var fieldExport = handle.exportFieldModel(fieldRequest).toCompletableFuture().get(25, TimeUnit.SECONDS);
                var returnedFields = com.google.gson.JsonParser.parseString(new String(java.util.Base64.getDecoder().decode(fieldExport.data()), java.nio.charset.StandardCharsets.UTF_8));
                if (!json.toJsonTree(fieldRequest).equals(returnedFields)) throw new AssertionError("Packaged field export lost configuration");
                var runs = new java.util.ArrayList<>(model.runs()); var image = runs.getLast();
                runs.set(runs.size()-1,new PluginModelExport.Run(image.start(),image.length(),null,new PluginModelExport.Image("resource:r1",1,1,null),image.paragraph()));
                var resourceSource = new PluginFieldModelExport.Request(new PluginModelExport.Request("doc",state.get().revision(),"literal",
                        new PluginModelExport.Model(model.rawText(),runs,model.caretPosition(),model.page(),model.headersFooters())),fieldRequest.fields());
                var resources = new PluginResources.Export(resourceSource,"installation-export",java.util.List.of(new PluginResources.Resource("r1",1,"image/png",resourceBytes.length,"literal.png")));
                var resourceResult = handle.exportResources(resources).toCompletableFuture().get(25,TimeUnit.SECONDS);
                String resourceJson = new String(java.util.Base64.getDecoder().decode(resourceResult.data()),java.nio.charset.StandardCharsets.UTF_8);
                if (resourceJson.startsWith("TEST_FAILURE:")) throw new AssertionError(resourceJson);
                var returnedResources = com.google.gson.JsonParser.parseString(resourceJson).getAsJsonObject();
                String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(resourceBytes));
                if (resourceReads.get() != 2 || !json.toJsonTree(resourceSource).equals(returnedResources.get("source"))
                        || !hash.equals(returnedResources.getAsJsonArray("sha256").get(0).getAsString())) throw new AssertionError("Packaged resource export changed");
                var streamResult = handle.exportStream(resources).toCompletableFuture().get(25, TimeUnit.SECONDS);
                byte[] streamed = outputBytes.toByteArray();
                if (streamed.length <= 300_001 || streamResult.length() != streamed.length
                        || !streamResult.sha256().equals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(streamed)))) {
                    throw new AssertionError("Packaged stream output mismatch");
                }
                var streamJson = com.google.gson.JsonParser.parseString(new String(streamed,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                streamJson.remove("padding");
                if (!streamJson.equals(returnedResources) || resourceReads.get() != 4) throw new AssertionError("Packaged stream source metadata changed");
                outputBytes.reset();
                var sourceRequest = new PluginSourceExport.Export("doc", state.get().revision(), "literal", sourceId, sourceBytes.length,
                        java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(sourceBytes)),
                        java.util.List.of(new PluginResources.Resource("r1", 1, "image/png", resourceBytes.length, null)));
                var sourceResult = handle.exportSource(sourceRequest).toCompletableFuture().get(25, TimeUnit.SECONDS);
                byte[] exportedSource = outputBytes.toByteArray();
                var exportedJson = com.google.gson.JsonParser.parseString(new String(exportedSource, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                var hashes = exportedJson.remove("assetHashes").getAsJsonArray();
                String expectedHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(resourceBytes));
                if (sourceResult.length() != exportedSource.length || !exportedJson.equals(sourceJson.toJsonTree(large))
                        || !expectedHash.equals(hashes.get(0).getAsString()) || sourceReads.get() < 2 || resourceReads.get() != 6) {
                    throw new AssertionError("Packaged large stored source changed");
                }
            } finally { Runtime.getRuntime().removeShutdownHook(shutdown); }
        }
        probeV2(directory.resolve("v2"));
        System.out.println("PLUGIN_INSTALLATION_OK");
    }

    private static void probeV2(Path directory) throws Exception {
        Files.createDirectories(directory);
        var keys = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var grants = Set.of("commands", "views", "document.read", "ipc.services", "net.http", "preview.render.v2");
        var policy = new PluginPolicy(java.util.Map.of("test", keys.getPublic()), Set.of("test.plugin"), Set.of(), grants);
        var manifest = new PluginManifest("test.plugin", "2", 2, "test", FixtureServicesPluginV2.class.getName(), grants);
        var bytes = new java.io.ByteArrayOutputStream();
        String resource = FixtureServicesPluginV2.class.getName().replace('.', '/') + ".class";
        try (var jar = new java.util.jar.JarOutputStream(bytes); var input = FixtureServicesPluginV2.class.getResourceAsStream("/" + resource)) {
            jar.putNextEntry(new java.util.jar.JarEntry(resource)); java.util.Objects.requireNonNull(input).transferTo(jar); jar.closeEntry();
        }
        Path archive = directory.resolve("v2.mpx");
        Files.write(archive, PluginPackager.sign(PluginWire.JSON.toJson(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8), bytes.toByteArray(), keys.getPrivate()));
        var store = new PluginStore(directory.resolve("store")); store.install(archive, policy);
        var reply = new java.util.concurrent.atomic.AtomicReference<String>();
        PluginContext host = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.completedFuture(new DocumentSnapshot(id, 1, "Text", false)); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Void> publishView(PluginView view) { reply.set(view.panels().getFirst().text()); return CompletableFuture.completedFuture(null); }
        };
        try (var registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(directory.resolve("runtime")), event -> { }, Duration.ofSeconds(20))) {
            var registration = registry.registerDocument("test.plugin", "doc", host, () -> { }, grants).toCompletableFuture().get(25, TimeUnit.SECONDS);
            try {
                var handle = registration.handle();
                handle.execute(new PluginCommand("register", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                handle.execute(new PluginCommand("http", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (!"denied".equals(reply.get())) throw new AssertionError("Packaged v2 network default must deny");
                String source = "Grüße 😀 ".repeat(10_000);
                var rendered = handle.renderV2(new PluginRenderersV2.Request("doc", 1, "preview", PluginRenderers.Kind.PREVIEW, source)).toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (!rendered.handled() || !source.equals(rendered.blocks().getFirst().runs().getFirst().text())
                        || !rendered.blocks().getFirst().runs().getFirst().strikethrough()) throw new AssertionError("Packaged chunked v2 renderer missing");
                handle.restart().toCompletableFuture().get(25, TimeUnit.SECONDS);
                if (handle.renderers().providers().size() != 1) throw new AssertionError("Packaged v2 catalog changed on restart");
            } finally { registration.close(); }
        }
        System.out.println("PLUGIN_INSTALLATION_V2_OK");
    }

    private static void requireRich(PluginDocument document, String text) {
        if (document == null || document.blocks().size() != 3
                || !text.equals(document.blocks().get(0).paragraph().runs().getFirst().text())
                || !new DocumentImageEdit.Pixels(1, 1, "/wAA/w==").equals(document.blocks().get(1).image())
                || !"cell 日本語".equals(document.blocks().get(2).table().rows().getFirst().getFirst().text())) {
            throw new AssertionError("Packaged rich document output changed");
        }
    }

    private static PluginModelExport.Model model() {
        var text = new PluginModelExport.Text("#12345678", "#ffffffff", "Noto Sans", 19.25, "ITALIC", "THIN", true, true, "https://example.org", "java");
        var table = new PluginModelExport.Table(1, 1, java.util.List.of(java.util.List.of("CENTER")));
        var paragraph = new PluginModelExport.Paragraph(1.5, "CENTER", 1, 2, 3, 4, 1, "NUMBERED_LIST", 2, true, false, table);
        return new PluginModelExport.Model("Stored 😀", java.util.List.of(new PluginModelExport.Run(0, 9, text, null, paragraph),
                new PluginModelExport.Run(9, 0, null, new PluginModelExport.Image("file:///never-resolve.png", 1, 1, null), null)), 9,
                new PluginModelExport.Page("LETTER", "LANDSCAPE", 11, 22, 33, 44),
                java.util.List.of(new PluginModelExport.HeaderFooter("HEADER", "FIRST_PAGE", "日本語 {page}", 24, 12)));
    }
}
