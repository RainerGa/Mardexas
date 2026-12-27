/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javafx.scene.control.Menu;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Full external-host GUI -> broker -> actual isolated JVM -> GUI acceptance. */
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PluginHostDemoTest {
    private static final String ID = "example.hosts";
    private static final Set<String> GRANTS = Set.of("commands", "document.read", "document.edit", "preview.render", "file.import", "file.export");
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    private static <T> T await(CompletionStage<T> pending) throws Exception { return pending.toCompletableFuture().get(30, TimeUnit.SECONDS); }

    @Test void threeCompositionsShareOneSandboxWithIndependentConsentProvidersAndDisposal() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] jar;
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            String name = HostPluginFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(name));
            try (var input = HostPluginFixture.class.getResourceAsStream("/" + name)) {
                assertNotNull(input); input.transferTo(output);
            }
            output.closeEntry(); output.finish(); jar = bytes.toByteArray();
        }
        String manifest = """
                {"id":"example.hosts","version":"1","apiVersion":1,"minimumApiRevision":3,
                 "publisher":"fixture","entryPoint":"de.richmarkdown.demo.HostPluginFixture",
                 "permissions":["commands","document.read","document.edit","preview.render","file.import","file.export"]}
                """;
        var policy = new PluginPolicy(Map.of("fixture", keys.getPublic()), Set.of(ID), Set.of(), GRANTS);
        Path archive = temporary.resolve("fixture.mpx");
        Files.write(archive, PluginPackager.sign(manifest.getBytes(StandardCharsets.UTF_8), jar, keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("packages")); store.install(archive, policy);
        var isolated = SandboxLaunchers.fromInstallation(temporary.resolve("runtime"));
        var launches = new AtomicInteger();
        try (var registry = new PluginRegistry(store, policy, verified -> {
            launches.incrementAndGet(); return isolated.launch(verified);
        }, event -> { }, Duration.ofSeconds(25))) {
            var stage = FxTestUtil.callAndWait(Stage::new);
            var hosts = FxTestUtil.callAndWait(() -> new PluginHostDemo.Hosts(stage, registry, GRANTS));
            try {
                FxTestUtil.runAndWait(() -> {
                    stage.show();
                    hosts.bare.replaceDocument(new Document("Bare 😀"));
                    hosts.pane.getEditor().setMarkdown("Read-only 日本語");
                    hosts.window.getEditor().replaceDocument(new Document("Window Grüße"));
                });
                GuiTestSupport.pulses();
                var a = hosts.registrations.getFirst(); var b = hosts.registrations.get(1); var c = hosts.registrations.getLast();
                var handles = await(FxTestUtil.callAndWait(() -> hosts.enable(ID)));
                var handle = handles.getFirst();
                assertSame(handle, handles.get(1)); assertSame(handle, handles.getLast());
                assertEquals(1, launches.get());
                var errors = new AtomicInteger();
                FxTestUtil.runAndWait(() -> hosts.registrations.forEach(registration -> registration.setErrorHandler(failure -> errors.incrementAndGet())));
                FxTestUtil.runAndWait(() -> fire(a, "Append"));
                until(() -> hosts.bare.getDocumentSnapshot().getText().equals("Bare 😀!") && !handle.isBusy());
                FxTestUtil.runAndWait(() -> fire(b, "Denied write"));
                until(() -> !handle.isBusy());
                assertFalse(handle.isStopped()); assertEquals(0, errors.get());
                assertEquals("Read-only 日本語", FxTestUtil.callAndWait(() -> hosts.pane.getEditor().getDocumentSnapshot().getText()));
                var preview = await(FxTestUtil.callAndWait(() -> b.rendering().render(PluginRenderers.Kind.PREVIEW)));
                assertEquals(ID, preview.pluginId());
                assertEquals("Preview 😀 <script>literal</script>", preview.document().getText());
                await(FxTestUtil.callAndWait(() -> c.files(ID).importText("literal", " ä😀")));
                assertEquals("EXPORT:Window GrüßeIMPORT: ä😀", await(FxTestUtil.callAndWait(() -> c.files(ID).exportText("literal"))));
                assertTrue(FxTestUtil.callAndWait(() -> b.files(ID).formats(PluginFileFormats.Direction.IMPORT).isEmpty()));

                // A full read must remain bounded; explicit ranges still permit useful work on large documents.
                String large = ("abcd" + "x".repeat(995) + "\n").repeat(70) + "😀";
                FxTestUtil.runAndWait(() -> { hosts.bare.replaceDocument(new Document(large)); fire(a, "Bounded read"); });
                until(() -> !handle.isBusy());
                assertFalse(handle.isStopped()); assertEquals(0, errors.get());
                assertEquals(large, FxTestUtil.callAndWait(() -> hosts.bare.getDocumentSnapshot().getText()));
                FxTestUtil.runAndWait(() -> fire(a, "Range"));
                until(() -> hosts.bare.getDocumentSnapshot().getText().equals(large + "!") && !handle.isBusy());

                FxTestUtil.runAndWait(stage::hide); // Revoke embedded scopes, keep the independent window live.
                assertFalse(handle.isStopped());
                assertEquals("EXPORT:Window GrüßeIMPORT: ä😀", await(FxTestUtil.callAndWait(() -> c.files(ID).exportText("literal"))));
                FxTestUtil.runAndWait(hosts.window::hide);
                await(handle.termination());
                assertTrue(handle.isStopped());
            } finally { FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); }
        }
    }

    @Test void richProvidersUseTheActualSandboxAndHostTransactions() throws Exception {
        var grants = new java.util.HashSet<>(GRANTS);
        grants.addAll(Set.of("content.rich", "document.format", "document.paragraphs", "document.images", "document.tables"));
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("demo-tests", keys.getPublic()), Set.of(ID), Set.of(), grants);
        var manifest = new PluginManifest(ID, "1.0", PluginApi.VERSION, "demo-tests", HostPluginFixture.class.getName(), grants);
        var metadata = new com.google.gson.Gson().toJsonTree(manifest).getAsJsonObject(); metadata.addProperty("minimumApiRevision", 4);
        Path archive = temporary.resolve("rich.mpx");
        Files.write(archive, PluginPackager.sign(metadata.toString().getBytes(StandardCharsets.UTF_8), fixtureJar(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("rich-packages")); store.install(archive, policy);
        try (var registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(temporary.resolve("rich-runtime")), event -> { }, Duration.ofSeconds(25))) {
            var stage = FxTestUtil.callAndWait(Stage::new);
            var hosts = FxTestUtil.callAndWait(() -> new PluginHostDemo.Hosts(stage, registry, grants));
            try {
                FxTestUtil.runAndWait(() -> { stage.show(); hosts.window.getEditor().replaceDocument(new Document("Before")); });
                GuiTestSupport.pulses();
                var handles = await(FxTestUtil.callAndWait(() -> hosts.enable(ID)));
                var registration = hosts.registrations.getLast();
                var rendered = await(FxTestUtil.callAndWait(() -> registration.rendering().render(PluginRenderers.Kind.PREVIEW)));
                assertEquals(ID, rendered.pluginId());
                assertTrue(rendered.document().getText().contains("Rich 😀 <script>literal</script>"));
                assertTrue(rendered.document().getDecorations().stream().anyMatch(run -> run.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration));
                assertTrue(rendered.document().getDecorations().stream().anyMatch(run -> run.getParagraphDecoration().hasTableDecoration()));
                var files = FxTestUtil.callAndWait(() -> registration.files(ID));
                Path source = temporary.resolve("source.bin"); java.nio.file.Files.write(source, new byte[]{(byte) 0xff, 0});
                await(FxTestUtil.callAndWait(() -> files.importFile("literal", source)));
                assertTrue(FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText().startsWith("Before\nRich 😀")));
                FxTestUtil.runAndWait(() -> hosts.window.getEditor().getControl().getActionFactory().undo().execute(null));
                assertEquals("Before", FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText()));
                assertEquals("BIN:Before", new String(await(FxTestUtil.callAndWait(() -> files.exportBytes("literal"))), java.nio.charset.StandardCharsets.UTF_8));
                Path target = temporary.resolve("export.bin"); await(FxTestUtil.callAndWait(() -> files.exportFile("literal", target)));
                assertEquals("BIN:Before", java.nio.file.Files.readString(target));
                assertTrue(FxTestUtil.callAndWait(() -> hosts.registrations.get(1).files(ID).formats(PluginFileFormats.Direction.IMPORT).isEmpty()));
                FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); });
                await(handles.getFirst().termination());
            } finally { FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = {5, 6, 7, 8})
    void storedModelExportCrossesTheActualSandboxWithoutMarkdownLossOrImplicitReads(int contract) throws Exception {
        var grants = new java.util.HashSet<>(GRANTS);
        boolean fields = contract >= 6; boolean resources = contract >= 7; boolean stream = contract >= 8;
        if (stream) grants.add("file.stream");
        grants.addAll(Set.of("content.model", "content.rich")); if (resources) grants.add("content.resources"); if (fields) grants.add("content.fields");
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("demo-tests", keys.getPublic()), Set.of(ID), Set.of(), grants);
        var manifest = new PluginManifest(ID, "1.0", PluginApi.VERSION, "demo-tests", HostPluginFixture.class.getName(), grants);
        var metadata = new com.google.gson.Gson().toJsonTree(manifest).getAsJsonObject(); metadata.addProperty("minimumApiRevision", contract);
        Path archive = temporary.resolve("model.mpx");
        Files.write(archive, PluginPackager.sign(metadata.toString().getBytes(StandardCharsets.UTF_8), fixtureJar(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("model-packages")); store.install(archive, policy);
        try (var registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(temporary.resolve("model-runtime")), event -> { }, Duration.ofSeconds(25))) {
            var stage = FxTestUtil.callAndWait(Stage::new);
            var hosts = FxTestUtil.callAndWait(() -> new PluginHostDemo.Hosts(stage, registry, grants));
            try {
                FxTestUtil.runAndWait(stage::show); GuiTestSupport.pulses();
                var handles = await(FxTestUtil.callAndWait(() -> hosts.enable(ID)));
                var registration = hosts.registrations.getLast();
                var rendered = await(FxTestUtil.callAndWait(() -> registration.rendering().render(PluginRenderers.Kind.PREVIEW)));
                FxTestUtil.runAndWait(() -> {
                    var document = rendered.document();
                    var runs = document.getDecorations().stream().map(run -> {
                        var decoration = run.getDecoration();
                        if (decoration instanceof com.gluonhq.richtextarea.model.TextDecoration text) {
                            decoration = com.gluonhq.richtextarea.model.TextDecoration.builder().fromDecoration(text)
                                    .fontSize(19.25).fontWeight(javafx.scene.text.FontWeight.THIN).fontPosture(javafx.scene.text.FontPosture.ITALIC)
                                    .foreground("#12345678").underline(true).strikethrough(true).codeLanguage("java").build();
                        }
                        return new com.gluonhq.richtextarea.model.DecorationModel(run.getStart(), run.getLength(), decoration, run.getParagraphDecoration());
                    }).toList();
                    if (fields) {
                        var first = runs.getFirst();
                        var style = new com.gluonhq.richtextarea.model.FieldDecoration(
                                new com.gluonhq.richtextarea.model.Fields.DateField("date 日本語", "yyyy-MM-dd 'literal'"));
                        style.setFontSize(19.25); style.setFontWeight(javafx.scene.text.FontWeight.THIN);
                        style.setFontPosture(javafx.scene.text.FontPosture.ITALIC); style.setForeground("#12345678");
                        style.setUnderline(true); style.setStrikethrough(true);
                        var withFields = new java.util.ArrayList<>(runs);
                        withFields.set(0, new com.gluonhq.richtextarea.model.DecorationModel(first.getStart(), first.getLength(), style, first.getParagraphDecoration()));
                        runs = withFields;
                    }
                    var page = com.gluonhq.richtextarea.model.PageFormat.builder().pageSize(com.gluonhq.richtextarea.model.PageFormat.PageSize.LETTER)
                            .orientation(com.gluonhq.richtextarea.model.PageFormat.Orientation.LANDSCAPE).margins(new javafx.geometry.Insets(11, 22, 33, 44)).build();
                    var header = com.gluonhq.richtextarea.model.HeaderFooter.builder().content("Header 日本語 {page}").height(24).distanceFromEdge(12).build();
                    hosts.window.getEditor().replaceDocument(new Document(document.getText(), runs, 0, page, java.util.List.of(header)));
                    // replaceDocument is a content transaction; layout belongs to
                    // the host control and is configured independently.
                    var control = hosts.window.getEditor().getControl();
                    control.setPageFormat(page); control.setHeadersFooters(java.util.List.of(header));
                    var viewModel = ((com.gluonhq.richtextarea.RichTextAreaSkin) control.getSkin()).getViewModel();
                    viewModel.setCaretPosition(viewModel.getTextLength());
                    hosts.window.getEditor().getControl().setEditable(false);
                });
                byte[] asset = new byte[300_001];
                Path assetFile = temporary.resolve("asset.png");
                if (resources) {
                    String inline = FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getDecorations().stream()
                            .filter(run -> run.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration)
                            .map(run -> ((com.gluonhq.richtextarea.model.ImageDecoration)run.getDecoration()).getUrl()).findFirst().orElseThrow());
                    byte[] png = java.util.Base64.getDecoder().decode(inline.substring(inline.indexOf(',')+1));
                    System.arraycopy(png,0,asset,0,png.length); Files.write(assetFile,asset);
                }
                if (resources) FxTestUtil.runAndWait(() -> {
                    // Rendered images are inline and use their own bytes. Replace their references with
                    // a host-owned opaque identifier so this acceptance also proves explicit asset routing.
                    hosts.window.getEditor().getControl().setEditable(true);
                    var current = hosts.window.getEditor().getDocumentSnapshot();
                    var supplied = current.getDecorations().stream().map(run -> new com.gluonhq.richtextarea.model.DecorationModel(
                            run.getStart(),run.getLength(),run.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration image
                            ? new com.gluonhq.richtextarea.model.ImageDecoration(assetFile.toUri().toString(),image.getWidth(),image.getHeight()) : run.getDecoration(),run.getParagraphDecoration())).toList();
                    hosts.window.getEditor().replaceDocument(new Document(current.getText(),supplied,current.getCaretPosition(),current.getPageFormat(),current.getHeadersFooters()));
                    registration.setExportResources(Map.of(assetFile.toUri().toString(),asset));
                    var vm = ((com.gluonhq.richtextarea.RichTextAreaSkin) hosts.window.getEditor().getControl().getSkin()).getViewModel();
                    vm.setCaretPosition(vm.getTextLength());
                    hosts.window.getEditor().getControl().setEditable(false);
                });
                var files = FxTestUtil.callAndWait(() -> registration.files(ID));
                String before = FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText());
                var bytes = await(FxTestUtil.callAndWait(() -> stream ? files.exportStreamBytes("literal") : resources ? files.exportResourceBytes("literal") : fields ? files.exportFieldModelBytes("literal") : files.exportModelBytes("literal")));
                if (stream) assertTrue(bytes.length > 300_001);
                var exported = com.google.gson.JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                var exportedFields = resources ? exported.getAsJsonObject("source") : exported;
                var model = fields ? exportedFields.getAsJsonObject("source").getAsJsonObject("model") : exported;
                if (resources) {
                    assertEquals(300_001,exported.getAsJsonArray("resources").get(0).getAsJsonObject().get("length").getAsInt());
                    assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(asset)),exported.getAsJsonArray("sha256").get(0).getAsString());
                }
                if (fields) {
                    var stored = exportedFields.getAsJsonArray("fields"); assertEquals(1, stored.size());
                    var field = stored.get(0).getAsJsonObject(); assertEquals(0, field.get("runIndex").getAsInt());
                    assertEquals("DATE", field.get("type").getAsString()); assertEquals("date 日本語", field.get("name").getAsString());
                    assertEquals("yyyy-MM-dd 'literal'", field.get("pattern").getAsString()); assertEquals(java.util.Locale.getDefault(java.util.Locale.Category.FORMAT).toLanguageTag(), field.get("locale").getAsString());
                    assertTrue(field.get("value").isJsonNull());
                }
                assertEquals(before, model.get("rawText").getAsString());
                assertEquals(before.length(), model.get("caretPosition").getAsInt());
                assertEquals("LETTER", model.getAsJsonObject("page").get("size").getAsString());
                assertEquals(22, model.getAsJsonObject("page").get("right").getAsDouble());
                assertEquals("Header 日本語 {page}", model.getAsJsonArray("headersFooters").get(0).getAsJsonObject().get("content").getAsString());
                boolean image = false, table = false, text = false;
                for (var item : model.getAsJsonArray("runs")) {
                    var run = item.getAsJsonObject();
                    if (!run.get("image").isJsonNull()) { image = true; assertEquals(1, run.getAsJsonObject("image").get("width").getAsInt()); }
                    if (!run.get("text").isJsonNull()) {
                        var style = run.getAsJsonObject("text"); text = true;
                        assertEquals(19.25, style.get("fontSize").getAsDouble()); assertEquals("THIN", style.get("fontWeight").getAsString());
                        assertEquals("ITALIC", style.get("fontPosture").getAsString()); assertTrue(style.get("strikethrough").getAsBoolean());
                        assertEquals("#12345678", style.get("foreground").getAsString()); assertEquals(fields && run.get("start").getAsInt() == 0 ? "" : "java", style.get("codeLanguage").getAsString());
                    }
                    if (!run.get("paragraph").isJsonNull() && !run.getAsJsonObject("paragraph").get("table").isJsonNull()) table = true;
                }
                assertTrue(image && table && text);
                if (stream) {
                    // The bare editor and read-only pane share the process but retain independent output scopes.
                    for (int index : new int[]{0, 1}) {
                        var sibling = FxTestUtil.callAndWait(() -> hosts.registrations.get(index).files(ID));
                        assertTrue(await(FxTestUtil.callAndWait(() -> sibling.exportStreamBytes("literal"))).length > 300_001);
                    }
                }
                Path target = temporary.resolve("model-export.json"); await(FxTestUtil.callAndWait(() -> files.exportFile("literal", target)));
                assertEquals(exported, com.google.gson.JsonParser.parseString(Files.readString(target)));
                assertEquals(before, FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText()));
                FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); await(handles.getFirst().termination());
            } finally { FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); }
        }
    }

    @Test void cursorServiceTraversesTheSandboxAndPreservesUnicodeAndUndo() throws Exception {
        var grants = Set.of("commands", "document.caret.read", "document.edit");
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("demo-tests", keys.getPublic()), Set.of(ID), Set.of(), grants);
        var manifest = new PluginManifest(ID, "1.0", PluginApi.VERSION, "demo-tests", HostPluginFixture.class.getName(), grants);
        var metadata = new com.google.gson.Gson().toJsonTree(manifest).getAsJsonObject();
        metadata.addProperty("minimumApiRevision", 9);
        var archive = temporary.resolve("caret.mpx");
        Files.write(archive, PluginPackager.sign(metadata.toString().getBytes(StandardCharsets.UTF_8), fixtureJar(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("caret-store")); store.install(archive, policy);
        try (var registry = new PluginRegistry(store, policy,
                SandboxLaunchers.fromInstallation(temporary.resolve("caret-runtime")), event -> { }, Duration.ofSeconds(25))) {
            var stage = FxTestUtil.callAndWait(Stage::new);
            var editor = FxTestUtil.callAndWait(de.richmarkdown.editor.MarkdownEditor::new);
            var host = FxTestUtil.callAndWait(() -> new EditorPlugins(editor, registry, grants));
            try {
                FxTestUtil.runAndWait(() -> {
                    stage.setScene(new javafx.scene.Scene(editor.getControl(), 800, 600)); stage.show();
                    editor.replaceDocument(new Document("😀日本語"));
                });
                GuiTestSupport.pulses();
                var handle = await(FxTestUtil.callAndWait(() -> host.enable(ID)));
                FxTestUtil.runAndWait(() -> {
                    var skin = (com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin();
                    skin.getViewModel().setCaretPosition(1);
                    fire(host, "Insert at caret");
                });
                until(() -> !handle.isBusy() && editor.getDocumentSnapshot().getText().equals("😀#日本語"));
                FxTestUtil.runAndWait(() -> {
                    var skin = (com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin();
                    assertTrue(skin.getViewModel().undoImmediately());
                    assertEquals("😀日本語", editor.getDocumentSnapshot().getText());
                    host.close(); stage.hide();
                });
                await(handle.termination());
            } finally { FxTestUtil.runAndWait(() -> { host.close(); stage.hide(); }); }
        }
    }

    private static byte[] fixtureJar() throws Exception {
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            String name = HostPluginFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(name));
            try (var input = HostPluginFixture.class.getResourceAsStream("/" + name)) {
                assertNotNull(input); input.transferTo(output);
            }
            output.closeEntry(); output.finish(); return bytes.toByteArray();
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "mardexas.test.external.tasks.jar", matches = ".+")
    void externalTaskPluginNavigatesEditsAndUndoesInSandbox() throws Exception {
        var jar = Path.of(System.getProperty("mardexas.test.external.tasks.jar"));
        var manifest = Files.readAllBytes(Path.of(System.getProperty("mardexas.test.external.tasks.manifest")));
        var metadata = PluginPackages.readManifest(manifest);
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of(metadata.publisher(), keys.getPublic()),
                Set.of(metadata.id()), Set.of(), metadata.permissions());
        var archive = temporary.resolve("tasks.mpx");
        Files.write(archive, PluginPackager.sign(manifest, Files.readAllBytes(jar), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("tasks-store"));
        store.install(archive, policy);
        var root = Files.createDirectories(temporary.resolve("project/team"));
        Path project = Files.writeString(root.resolve("plan.md"), "# Projekt\n\n- [ ] Projektaufgabe @2026-12-17 #wichtig\n");
        try (var registry = new PluginRegistry(store, policy,
                SandboxLaunchers.fromInstallation(temporary.resolve("tasks-runtime")), event -> { },
                Duration.ofSeconds(10))) {
            var stage = FxTestUtil.callAndWait(() -> new de.richmarkdown.ui.WorkspaceWindow(
                    new de.richmarkdown.io.WorkspaceSession(temporary.resolve("workspace.properties"))));
            var window = FxTestUtil.callAndWait(stage::newDocument);
            var editor = window.getEditor();
            var host = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, metadata.permissions()));
            try {
                FxTestUtil.runAndWait(() -> {
                    host.setWorkspaceRoots(Map.of("workspace", root.getParent()));
                    stage.show();
                    editor.setMarkdown("😀 Einleitung\n\n- [ ] **Erste Aufgabe**\n- [x] Zweite Aufgabe");
                });
                GuiTestSupport.pulses();
                var handle = await(FxTestUtil.callAndWait(() -> host.enable(metadata.id())));
                until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-search") != null);
                if (!metadata.version().equals("2.0.0")) {
                    var date = java.time.LocalDate.of(2028, 2, 29);
                    until(() -> !handle.isBusy() && host.getSidePanel().lookup(".date-picker") != null);
                    FxTestUtil.runAndWait(() -> ((javafx.scene.control.DatePicker)
                            host.getSidePanel().lookup(".date-picker")).setValue(date));
                    until(() -> !handle.isBusy() && editor.getDocumentSnapshot().getText().contains("Erste Aufgabe @" + date));
                    FxTestUtil.runAndWait(() -> {
                        var writer = new de.richmarkdown.markdown.MarkdownWriter();
                        String markdown = writer.write(editor.getDocumentSnapshot());
                        assertTrue(markdown.contains("- [ ] **Erste Aufgabe** @" + date), markdown);
                        var skin = (com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin();
                        assertTrue(skin.getViewModel().undoImmediately());
                        assertFalse(writer.write(editor.getDocumentSnapshot()).contains("@" + date));
                    });
                    until(() -> !handle.isBusy() && host.getSidePanel().lookup(".date-picker")
                            instanceof javafx.scene.control.DatePicker picker && picker.getValue() == null);
                }
                FxTestUtil.runAndWait(() -> {
                    var jump = (javafx.scene.control.Button) host.getSidePanel().lookupAll(".button").stream()
                            .filter(node -> node.getId() != null && node.getId().startsWith("plugin-ui-jump"))
                            .findFirst().orElseThrow();
                    jump.fire();
                });
                until(() -> !handle.isBusy() && editor.getControl().getCaretPosition() > 0);
                until(() -> editor.getControl().lookupAll(".rme-plugin-widget").stream()
                        .anyMatch(node -> node instanceof javafx.scene.control.CheckBox check && !check.isSelected()));
                FxTestUtil.runAndWait(() -> {
                    var check = editor.getControl().lookupAll(".rme-plugin-widget").stream()
                            .filter(javafx.scene.control.CheckBox.class::isInstance)
                            .map(javafx.scene.control.CheckBox.class::cast).filter(node -> !node.isSelected())
                            .findFirst().orElseThrow();
                    check.fire();
                });
                until(() -> !handle.isBusy() && editor.getDocumentSnapshot().getText().contains("[x] Erste Aufgabe"));
                FxTestUtil.runAndWait(() -> {
                    var writer = new de.richmarkdown.markdown.MarkdownWriter();
                    assertTrue(writer.write(editor.getDocumentSnapshot()).contains("- [x] **Erste Aufgabe**"));
                    var skin = (com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin();
                    assertTrue(skin.getViewModel().undoImmediately());
                    assertTrue(writer.write(editor.getDocumentSnapshot()).contains("- [ ] **Erste Aufgabe**"));
                });
                until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-new") != null);
                FxTestUtil.runAndWait(() -> {
                    var model = ((com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
                    model.setCaretPosition(0);
                    editor.getControl().requestFocus();
                });
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-new")).fire());
                until(() -> !handle.isBusy() && editor.getDocumentSnapshot().getText().startsWith("[ ] "));
                var openMarker = java.util.regex.Pattern.compile("(?:^|\\n)\\[ \\] ");
                long openBeforeEnter = FxTestUtil.callAndWait(() ->
                        openMarker.matcher(editor.getDocumentSnapshot().getText()).results().count());
                FxTestUtil.runAndWait(() -> {
                    var model = ((com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
                    model.setCaretPosition(model.getTextBuffer().getInternalPosition(editor.getDocumentSnapshot().getText().indexOf('\n')));
                    editor.getControl().fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                            "", "", javafx.scene.input.KeyCode.ENTER, false, false, false, false));
                });
                until(() -> !handle.isBusy()
                        && openMarker.matcher(editor.getDocumentSnapshot().getText()).results().count() == openBeforeEnter + 1);
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-project")).fire());
                until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-open0") != null);
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-open0")).fire());
                until(() -> !handle.isBusy() && stage.activeDocument() != window
                        && project.toFile().equals(stage.activeDocument().getCurrentFile()));
                FxTestUtil.runAndWait(() -> {
                    var target = stage.activeDocument().getEditor();
                    assertTrue(target.getDocumentSnapshot().getText().contains("[ ] Projektaufgabe"));
                    assertFalse(target.isModified());
                    assertEquals(target.getDocumentSnapshot().getText().indexOf("[ ] Projektaufgabe"), target.getInternalCaretPosition());
                });
            } finally {
                FxTestUtil.runAndWait(() -> { host.close(); stage.dispose(); stage.hide(); });
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "mardexas.test.external.tasks.jar", matches = ".+")
    @EnabledIfSystemProperty(named = "mardexas.test.external.automation.jar", matches = ".+")
    void externalPluginsShareResizableSidebarWithIndependentTabs() throws Exception {
        var taskManifest = Files.readAllBytes(Path.of(System.getProperty("mardexas.test.external.tasks.manifest")));
        var assistantManifest = Files.readAllBytes(Path.of(System.getProperty("mardexas.test.external.automation.manifest")));
        var tasks = PluginPackages.readManifest(taskManifest);
        var assistant = PluginPackages.readManifest(assistantManifest);
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var publishers = new java.util.HashMap<String, java.security.PublicKey>();
        publishers.put(tasks.publisher(), keys.getPublic());
        publishers.put(assistant.publisher(), keys.getPublic());
        var permissions = new java.util.HashSet<>(tasks.permissions());
        permissions.addAll(assistant.permissions());
        var policy = new PluginPolicy(publishers, Set.of(tasks.id(), assistant.id()), Set.of(), permissions);
        var store = new PluginStore(temporary.resolve("sidebar-store"));
        var taskArchive = temporary.resolve("sidebar-tasks.mpx");
        var assistantArchive = temporary.resolve("sidebar-assistant.mpx");
        Files.write(taskArchive, PluginPackager.sign(taskManifest, Files.readAllBytes(
                Path.of(System.getProperty("mardexas.test.external.tasks.jar"))), keys.getPrivate()));
        Files.write(assistantArchive, PluginPackager.sign(assistantManifest, Files.readAllBytes(
                Path.of(System.getProperty("mardexas.test.external.automation.jar"))), keys.getPrivate()));
        store.install(taskArchive, policy);
        store.install(assistantArchive, policy);
        try (var registry = new PluginRegistry(store, policy,
                SandboxLaunchers.fromInstallation(temporary.resolve("sidebar-runtime")), event -> { },
                Duration.ofSeconds(10))) {
            var stage = FxTestUtil.callAndWait(() -> new de.richmarkdown.ui.WorkspaceWindow(
                    new de.richmarkdown.io.WorkspaceSession(temporary.resolve("sidebar-workspace.properties"))));
            var window = FxTestUtil.callAndWait(stage::newDocument);
            var host = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, permissions));
            try {
                FxTestUtil.runAndWait(() -> {
                    stage.show();
                    window.getEditor().setMarkdown("# Plan\n\n- [ ] First task");
                });
                GuiTestSupport.pulses();
                var taskHandle = await(FxTestUtil.callAndWait(() -> host.enable(tasks.id())));
                until(() -> !taskHandle.isBusy() && host.getSidePanel().lookup("#plugin-ui-search") != null);
                assertFalse(FxTestUtil.callAndWait(() -> host.isEnabled(assistant.id())));
                var assistantHandle = await(FxTestUtil.callAndWait(() -> host.enable(assistant.id())));
                assertTrue(FxTestUtil.callAndWait(() -> host.isEnabled(assistant.id())));
                assertSame(assistantHandle, await(FxTestUtil.callAndWait(() -> host.enable(assistant.id()))));
                await(FxTestUtil.callAndWait(() -> host.execute(assistant.id(),
                        assistantHandle.contributions().commands().getFirst().id())));
                until(() -> !assistantHandle.isBusy() && host.getSidePanel().lookup("#plugin-sidebar-tabs")
                        instanceof javafx.scene.control.TabPane tabs && tabs.getTabs().size() == 2);
                FxTestUtil.runAndWait(() -> {
                    var tabs = (javafx.scene.control.TabPane) host.getSidePanel().lookup("#plugin-sidebar-tabs");
                    assertEquals(java.util.List.of("Aufgaben", "KI-Editor"),
                            tabs.getTabs().stream().map(javafx.scene.control.Tab::getText).toList());
                    assertEquals("Aufgaben", tabs.getSelectionModel().getSelectedItem().getText());
                    tabs.getSelectionModel().select(1);
                });
                until(() -> host.getSidePanel().lookup("#plugin-ui-input") != null);
                FxTestUtil.runAndWait(() -> {
                    var input = (javafx.scene.control.TextArea) host.getSidePanel().lookup("#plugin-ui-input");
                    input.setText("Draft instruction");
                    var tabs = (javafx.scene.control.TabPane) host.getSidePanel().lookup("#plugin-sidebar-tabs");
                    tabs.getSelectionModel().select(0);
                });
                until(() -> host.getSidePanel().lookup("#plugin-ui-search") != null);
                FxTestUtil.runAndWait(() -> {
                    var tabs = (javafx.scene.control.TabPane) host.getSidePanel().lookup("#plugin-sidebar-tabs");
                    tabs.getSelectionModel().select(1);
                });
                until(() -> host.getSidePanel().lookup("#plugin-ui-input") instanceof javafx.scene.control.TextArea input
                        && input.getText().equals("Draft instruction"));
                FxTestUtil.runAndWait(() -> {
                    var input = (javafx.scene.control.TextArea) host.getSidePanel().lookup("#plugin-ui-input");
                    input.appendText(" immediately");
                    var tabs = (javafx.scene.control.TabPane) host.getSidePanel().lookup("#plugin-sidebar-tabs");
                    tabs.getSelectionModel().select(0);
                    window.getEditorControl().requestFocus();
                    window.getEditorControl().fireEvent(new javafx.scene.input.KeyEvent(
                            javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.DIGIT2,
                            true, true, false, false));
                });
                until(() -> host.getSidePanel().lookup("#plugin-ui-input") instanceof javafx.scene.control.TextArea input
                        && input.isFocused() && input.getText().equals("Draft instruction immediately")
                        && host.getSidePanel().lookup("#plugin-ui-scope") instanceof javafx.scene.control.ComboBox<?> scope
                        && "Aktuelles Dokument".equals(scope.getValue()));
                FxTestUtil.runAndWait(() -> {
                    var divider = window.getEditorRoot().lookup("#plugin-sidebar-divider");
                    assertNotNull(divider);
                    double before = host.getSidePanel().getPrefWidth();
                    divider.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                            "", "", javafx.scene.input.KeyCode.LEFT, false, false, false, false));
                    assertTrue(host.getSidePanel().getPrefWidth() > before);
                    host.disable(tasks.id());
                    assertFalse(host.isEnabled(tasks.id()));
                    assertTrue(host.isEnabled(assistant.id()));
                    var tabs = (javafx.scene.control.TabPane) host.getSidePanel().lookup("#plugin-sidebar-tabs");
                    assertEquals("KI-Editor", tabs.getSelectionModel().getSelectedItem().getText());
                    assertEquals(1, tabs.getTabs().size());
                });
            } finally {
                FxTestUtil.runAndWait(() -> { host.close(); stage.dispose(); stage.hide(); });
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "mardexas.test.external.automation.jar", matches = ".+")
    void externalAutomationPluginUsesBrokerAndChangesOpenDocumentsTogether() throws Exception {
        var jar = Path.of(System.getProperty("mardexas.test.external.automation.jar"));
        var manifest = Files.readAllBytes(Path.of(System.getProperty("mardexas.test.external.automation.manifest")));
        var metadata = PluginPackages.readManifest(manifest);
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var permissions = new java.util.HashSet<>(metadata.permissions());
        permissions.add("settings");
        var policy = new PluginPolicy(Map.of(metadata.publisher(), keys.getPublic()),
                Set.of(metadata.id()), Set.of(), permissions);
        var archive = temporary.resolve("automation.mpx");
        Files.write(archive, PluginPackager.sign(manifest, Files.readAllBytes(jar), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("automation-store"));
        store.install(archive, policy);
        var server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(60000);
        var bodies = new java.util.concurrent.LinkedBlockingQueue<String>();
        var serverExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var serverTask = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                for (int step = 0; step < 6; step++) {
                    serveAutomationResponse(server, bodies, step);
                }
            } catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            catch (java.io.IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
        }, serverExecutor);
        String origin = "http://127.0.0.1:" + server.getLocalPort();
        try {
            try {
                verifyExternalAutomation(metadata, store, policy, origin + "/completion", "mock",
                        "Convert H2 to H1 in both open documents", 60, bodies);
            } catch (AssertionError failure) {
                if (serverTask.isCompletedExceptionally()) serverTask.get();
                throw failure;
            }
            serverTask.get(5, TimeUnit.SECONDS);
        } finally {
            server.close();
            serverTask.cancel(true);
            serverExecutor.close();
        }
    }

    private static void serveAutomationResponse(java.net.ServerSocket server,
            java.util.concurrent.BlockingQueue<String> bodies, int step) throws java.io.IOException, InterruptedException {
        try (var socket = server.accept()) {
            socket.setSoTimeout(5000);
            var input = new java.io.BufferedInputStream(socket.getInputStream());
            var header = new ByteArrayOutputStream();
            while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
                int next = input.read();
                if (next < 0 || header.size() >= 8192) throw new java.io.IOException("Invalid HTTP header");
                header.write(next);
            }
            int length = header.toString(StandardCharsets.US_ASCII).lines()
                    .filter(line -> line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:"))
                    .mapToInt(line -> Integer.parseInt(line.substring(line.indexOf(':') + 1).strip())).findFirst().orElseThrow();
            String body = new String(input.readNBytes(length), StandardCharsets.UTF_8);
            bodies.add(body);
            System.out.println("Mock model request " + step);
            var messages = com.google.gson.JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages");
            String action;
            if (step == 0) {
                assertTrue(com.google.gson.JsonParser.parseString(body).getAsJsonObject().has("response_format"));
                byte[] data = "{\"error\":\"response_format unsupported\"}".getBytes(StandardCharsets.UTF_8);
                sendModelResponse(socket, "400 Bad Request", data);
                return;
            } else if (step == 1) {
                assertFalse(com.google.gson.JsonParser.parseString(body).getAsJsonObject().has("response_format"));
                action = "{invalid JSON";
            } else if (step == 2) {
                assertTrue(body.contains("preceding reply was invalid JSON"));
                action = """
                        {"action":"apply","changes":[{"doc":"D1","heading":{"from":2,"to":1}},
                        {"doc":"D2","heading":{"from":2,"to":1}}],"message":"Converted"}
                        """;
                Thread.sleep(2500); // exceeds the normal UI callback budget
            } else if (step == 3) {
                var context = com.google.gson.JsonParser.parseString(messages.get(1).getAsJsonObject()
                        .get("content").getAsString()).getAsJsonObject();
                var ranges = new com.google.gson.JsonArray();
                for (var item : context.getAsJsonArray("openDocuments")) {
                    var doc = item.getAsJsonObject();
                    var range = new com.google.gson.JsonObject();
                    range.add("doc", doc.get("doc"));
                    range.addProperty("start", 0);
                    range.add("end", doc.get("length"));
                    ranges.add(range);
                }
                action = "{\"action\":\"read\",\"ranges\":" + ranges + "}";
            } else if (step == 4) {
                String tool = messages.get(messages.size() - 1).getAsJsonObject().get("content").getAsString();
                var ranges = com.google.gson.JsonParser.parseString(tool.substring(tool.indexOf('{')))
                        .getAsJsonObject().getAsJsonArray("ranges");
                assertTrue(tool.contains("42 euros"));
                var target = java.util.stream.StreamSupport.stream(ranges.spliterator(), false)
                        .map(com.google.gson.JsonElement::getAsJsonObject)
                        .filter(range -> range.get("text").getAsString().contains("15 euros")).findFirst().orElseThrow();
                int offset = target.get("text").getAsString().indexOf("15 euros");
                action = """
                        {"action":"apply","changes":[{"doc":"%s","edits":[{"start":%d,"end":%d,"text":"42"}]}],"message":"Corrected"}
                        """.formatted(target.get("doc").getAsString(), offset, offset + 2);
            } else {
                action = """
                        {"action":"apply","changes":[{"doc":"D1","native":{"kind":"FORMAT","payload":{"spans":[{"start":0,"end":4,"italic":true}]}}}],"message":"Formatted"}
                        """;
            }
            var chat = new com.google.gson.JsonObject(); chat.addProperty("content", action);
            var choice = new com.google.gson.JsonObject(); choice.add("message", chat);
            var choices = new com.google.gson.JsonArray(); choices.add(choice);
            var reply = new com.google.gson.JsonObject(); reply.add("choices", choices);
            byte[] data = reply.toString().getBytes(StandardCharsets.UTF_8);
            sendModelResponse(socket, "200 OK", data);
        }
    }

    private static void sendModelResponse(java.net.Socket socket, String status, byte[] data) throws java.io.IOException {
        var response = new ByteArrayOutputStream();
        response.write(("HTTP/1.1 " + status + "\r\nContent-Length: " + data.length
                + "\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        response.write(data);
        response.writeTo(socket.getOutputStream());
        socket.getOutputStream().flush();
        socket.shutdownOutput();
    }

    @Test
    @EnabledIfSystemProperty(named = "mardexas.test.real.endpoint", matches = ".+")
    void externalAutomationPluginUsesRealModelForLocalAndSemanticEdits() throws Exception {
        var jar = Path.of(System.getProperty("mardexas.test.external.automation.jar"));
        var manifest = Files.readAllBytes(Path.of(System.getProperty("mardexas.test.external.automation.manifest")));
        var metadata = PluginPackages.readManifest(manifest);
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of(metadata.publisher(), keys.getPublic()),
                Set.of(metadata.id()), Set.of(), metadata.permissions());
        var archive = temporary.resolve("real-automation.mpx");
        Files.write(archive, PluginPackager.sign(manifest, Files.readAllBytes(jar), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("real-automation-store"));
        store.install(archive, policy);
        verifyExternalAutomation(metadata, store, policy, System.getProperty("mardexas.test.real.endpoint"),
                System.getProperty("mardexas.test.real.model"),
                "Convert all H2 headings to H1 in both open documents. Use the local heading conversion directly, " +
                        "action apply with heading from 2 to 1 for each document. No content or structure reads are required.",
                360, null);
    }

    private void verifyExternalAutomation(PluginManifest metadata, PluginStore store, PluginPolicy policy,
            String endpoint, String model, String instruction, int timeout, java.util.concurrent.BlockingQueue<String> bodies) throws Exception {
        var uri = java.net.URI.create(endpoint);
        String origin = uri.getScheme() + "://" + uri.getRawAuthority();
        try (var registry = new PluginRegistry(store, policy.withExternalServices(Map.of(metadata.id(),
                Set.of(new PluginServicePolicy.Endpoint(origin, uri.getRawPath())))),
                SandboxLaunchers.fromInstallation(temporary.resolve("automation-runtime")),
                event -> System.out.println("Automation sandbox: " + event.kind()), Duration.ofSeconds(10))) {
            registry.configureHttpEndpoint(metadata.id(), endpoint, "", false, model);
            var first = FxTestUtil.callAndWait(() -> new de.richmarkdown.ui.WorkspaceWindow(
                    new de.richmarkdown.io.WorkspaceSession(temporary.resolve("automation-first.properties"))));
            var second = FxTestUtil.callAndWait(() -> new de.richmarkdown.ui.WorkspaceWindow(
                    new de.richmarkdown.io.WorkspaceSession(temporary.resolve("automation-second.properties"))));
            var a = FxTestUtil.callAndWait(first::newDocument);
            var b = FxTestUtil.callAndWait(second::newDocument);
            var host = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(a, registry, policy.permissions()));
            try {
                FxTestUtil.runAndWait(() -> {
                    host.setErrorHandler(failure -> System.out.println("Automation callback: " + failure.getClass().getSimpleName()));
                    first.show(); second.show();
                    a.getEditor().setMarkdown("## AlphaHeading\n\nConfidentialAlphaBody");
                    b.getEditor().setMarkdown("## BetaHeading\n\nConfidentialBetaBody");
                });
                GuiTestSupport.pulses();
                var handle = await(FxTestUtil.callAndWait(() -> host.enable(metadata.id())));
                FxTestUtil.runAndWait(() -> fire(host, handle.contributions().commands().getFirst().title()));
                until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-model") != null);
                FxTestUtil.runAndWait(() -> {
                    assertTrue(((javafx.scene.control.Label) host.getSidePanel().lookup("#plugin-ui-model")).getText().contains(model));
                    @SuppressWarnings("unchecked")
                    var scope = (javafx.scene.control.ComboBox<String>) host.getSidePanel().lookup("#plugin-ui-scope");
                    scope.setValue("Alle geöffneten Dokumente");
                    ((javafx.scene.control.TextArea) host.getSidePanel().lookup("#plugin-ui-input")).setText(instruction);
                    ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-send")).fire();
                });
                awaitAssistantReview(host, handle, timeout);
                assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource().startsWith("## AlphaHeading")));
                assertTrue(FxTestUtil.callAndWait(() -> b.getEditor().getMarkdownSource().startsWith("## BetaHeading")));
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-approve")).fire());
                String headingStatus = awaitAssistantResult(host, handle, timeout);
                if (bodies != null) {
                    String body = bodies.poll(20, TimeUnit.SECONDS);
                    assertNotNull(body);
                    assertEquals(model, com.google.gson.JsonParser.parseString(body).getAsJsonObject().get("model").getAsString());
                    assertFalse(body.contains("ConfidentialAlphaBody"));
                    assertFalse(body.contains("ConfidentialBetaBody"));
                }
                assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource().startsWith("# AlphaHeading")), headingStatus);
                assertTrue(FxTestUtil.callAndWait(() -> b.getEditor().getMarkdownSource().startsWith("# BetaHeading")), headingStatus);
                assertTrue(headingStatus.contains("0 gelesene Textzeichen"), headingStatus);
                if (bodies == null) System.out.println("Real model heading conversion: " + headingStatus);
                assertFalse(handle.isStopped());
                until(() -> !handle.isBusy());
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-undo")).fire());
                until(() -> !handle.isBusy() && a.getEditor().getMarkdownSource().startsWith("## AlphaHeading")
                        && b.getEditor().getMarkdownSource().startsWith("## BetaHeading"));
                {
                    FxTestUtil.runAndWait(() -> {
                        a.getEditor().setMarkdown("## AlphaHeading\n\nThe approved amount is 42 euros.");
                        b.getEditor().setMarkdown("## BetaHeading\n\nThe approved amount is 15 euros.");
                    });
                    GuiTestSupport.pulses();
                    FxTestUtil.runAndWait(() -> {
                        ((javafx.scene.control.TextArea) host.getSidePanel().lookup("#plugin-ui-input")).setText(
                                "Read the relevant text in both open documents. AlphaHeading is authoritative. "
                                + "Find the conflicting approved amount in BetaHeading and correct only the wrong number "
                                + "in that document using one precise edit. Preserve all other text and formatting.");
                        ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-send")).fire();
                    });
                    awaitAssistantReview(host, handle, timeout);
                    FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-approve")).fire());
                    String analysisStatus = awaitAssistantResult(host, handle, timeout);
                    if (bodies == null) System.out.println("Real model cross-document revision: " + analysisStatus);
                    assertTrue(FxTestUtil.callAndWait(() -> b.getEditor().getMarkdownSource()).contains("The approved amount is 42 euros."), analysisStatus);
                    assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource()).contains("The approved amount is 42 euros."));
                    assertTrue(FxTestUtil.callAndWait(() -> b.getEditor().getMarkdownSource()).startsWith("## BetaHeading"));
                    until(() -> !handle.isBusy());
                    FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-undo")).fire());
                    until(() -> !handle.isBusy() && b.getEditor().getMarkdownSource().contains("The approved amount is 15 euros."));
                    if (bodies != null) {
                        FxTestUtil.runAndWait(() -> {
                            ((javafx.scene.control.TextArea) host.getSidePanel().lookup("#plugin-ui-input")).setText("Italicize the first four characters of the first document.");
                            ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-send")).fire();
                        });
                        awaitAssistantReview(host, handle, timeout);
                        FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-approve")).fire());
                        String formatStatus = awaitAssistantResult(host, handle, timeout);
                        assertTrue(formatStatus.contains("0 gelesene Textzeichen"), formatStatus);
                        assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource().contains("*Alph*")
                                || b.getEditor().getMarkdownSource().contains("*Beta*")), formatStatus);
                        until(() -> !handle.isBusy());
                        FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-undo")).fire());
                        until(() -> !handle.isBusy() && a.getEditor().getMarkdownSource().startsWith("## AlphaHeading")
                                && b.getEditor().getMarkdownSource().startsWith("## BetaHeading"));
                        var initialSettings = await(handle.readSettings());
                        assertTrue(initialSettings.values().values().stream().allMatch(String::isEmpty),
                                "Conversation storage must be opt-in");
                        FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-conversations")).fire());
                        until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-saveChat") instanceof javafx.scene.control.Button button
                                && !button.isDisabled());
                        FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-saveChat")).fire());
                        until(() -> !handle.isBusy());
                        var savedSettings = await(handle.readSettings());
                        assertTrue(savedSettings.revision() > initialSettings.revision());
                        var encoded = new StringBuilder();
                        for (int i = 0; i < savedSettings.values().size(); i++) encoded.append(savedSettings.values().get("data" + i));
                        var decoded = new String(java.util.Base64.getDecoder().decode(encoded.toString()), StandardCharsets.UTF_8);
                        assertTrue(decoded.contains("Italicize the first four characters"));

                    }
                }
            } finally {
                FxTestUtil.runAndWait(() -> { host.close(); first.dispose(); second.dispose(); first.hide(); second.hide(); });
            }
        }
    }

    private static void fire(EditorPlugins host, String label) {
        var menu = (Menu) host.getMenu().getItems().getFirst();
        menu.getItems().stream().filter(item -> item.getText().endsWith(" — " + label)).findFirst().orElseThrow().fire();
    }
    private static void awaitAssistantReview(EditorPlugins host, PluginRegistry.Handle handle, int timeout) throws Exception {
        until(() -> !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-confirm") != null, timeout);
        FxTestUtil.runAndWait(() -> ((javafx.scene.control.Button) host.getSidePanel().lookup("#plugin-ui-confirm")).fire());
        until(() -> handle.isStopped() || !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-approve") != null, timeout);
        assertFalse(handle.isStopped());
    }
    private static String awaitAssistantResult(EditorPlugins host, PluginRegistry.Handle handle, int timeout) throws Exception {
        until(() -> handle.isStopped() || !handle.isBusy() && host.getSidePanel().lookup("#plugin-ui-status") instanceof javafx.scene.control.Label label
                && label.getText().contains("Modellaufrufe")
                && host.getSidePanel().lookup("#plugin-ui-send") instanceof javafx.scene.control.Button, timeout);
        assertFalse(handle.isStopped(), "Automation plugin stopped before returning a result");
        return FxTestUtil.callAndWait(() -> {
            var status = (javafx.scene.control.Label) host.getSidePanel().lookup("#plugin-ui-status");
            assertFalse(status.getText().contains("Erneute Prüfung möglich"), status.getText());
            return status.getText();
        });
    }
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        until(condition, 25);
    }
    private static void until(java.util.function.BooleanSupplier condition, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (FxTestUtil.callAndWait(condition::getAsBoolean)) return;
            Thread.sleep(25);
        }
        fail("The isolated command did not produce the expected host outcome");
    }
}
