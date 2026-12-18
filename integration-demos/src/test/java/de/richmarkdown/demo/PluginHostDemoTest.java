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

    private static void fire(EditorPlugins host, String label) {
        var menu = (Menu) host.getMenu().getItems().getFirst();
        menu.getItems().stream().filter(item -> item.getText().endsWith(" — " + label)).findFirst().orElseThrow().fire();
    }
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < deadline) {
            if (FxTestUtil.callAndWait(condition::getAsBoolean)) return;
            Thread.sleep(25);
        }
        fail("The isolated command did not produce the expected host outcome");
    }
}
