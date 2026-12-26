/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises publication through the real broker, host-owned widgets and native selection. */
class EditorPluginDiagnosticsTest {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Set<String> PERMISSIONS = Set.of("commands", "document.read", "views");
    private static final Set<String> EVENT_PERMISSIONS = Set.of("commands", "document.read", "document.events", "views");
    @TempDir Path temporary;
    private PluginRegistry registry;
    private MarkdownEditor editor;
    private EditorPlugins plugins;
    private Stage stage;
    private final List<PluginView.Diagnostic> diagnostics = new ArrayList<>();
    private final BlockingQueue<DocumentEvent> events = new LinkedBlockingQueue<>();
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("publisher", keys.getPublic()), Set.of("example.first", "example.second"), Set.of(), EVENT_PERMISSIONS);
        var store = new PluginStore(temporary.resolve("store"));
        byte[] jar;
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(name));
            try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) { Objects.requireNonNull(input).transferTo(output); }
            output.closeEntry(); output.finish(); jar = bytes.toByteArray();
        }
        for (String id : policy.allowedIds()) {
            var manifest = new PluginManifest(id, "1", 1, "publisher", PluginPerformanceFixture.class.getName(), EVENT_PERMISSIONS);
            Path archive = temporary.resolve(id + ".mpx");
            Files.write(archive, PluginPackager.sign(JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8), jar, keys.getPrivate()));
            store.install(archive, policy);
        }
        registry = new PluginRegistry(store, policy, verified -> new Transport(diagnostics, events), event -> { }, Duration.ofSeconds(3));
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            var row = attachPlugins(PERMISSIONS);
            stage = new Stage(); stage.setScene(new Scene(row, 900, 500)); stage.show();
            editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("first\ntarget\nlast"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() {
        FxTestUtil.runAndWait(() -> { plugins.close(); stage.hide(); }); registry.close();
    }
    private HBox attachPlugins(Set<String> permissions) {
        plugins = new EditorPlugins(editor, registry, permissions);
        var row = new HBox(plugins.getDiagnosticGutter(), editor.getControl(), plugins.getSidePanel());
        HBox.setHgrow(editor.getControl(), Priority.ALWAYS);
        return row;
    }
    private static PluginView.Diagnostic diagnostic(int start, int end, PluginView.Severity severity, String message) {
        return new PluginView.Diagnostic(start, end, severity, message);
    }
    private void enable(String id) throws Exception { FxTestUtil.callAndWait(() -> plugins.enable(id)).toCompletableFuture().get(5, TimeUnit.SECONDS); }
    private void publish(String id, String command) throws Exception {
        // Layout pulses do not necessarily consume the host's 100 ms publication window.
        TimeUnit.MILLISECONDS.sleep(110);
        FxTestUtil.callAndWait(() -> plugins.execute(id, command)).toCompletableFuture().get(5, TimeUnit.SECONDS); GuiTestSupport.pulses();
    }
    private List<Button> markers() {
        return FxTestUtil.callAndWait(() -> plugins.getDiagnosticGutter().lookupAll(".plugin-diagnostic-marker").stream()
                .filter(Button.class::isInstance).map(Button.class::cast).filter(javafx.scene.Node::isVisible).toList());
    }
    private ListView<?> rows() {
        return FxTestUtil.callAndWait(() -> (ListView<?>) plugins.getSidePanel().lookupAll(".list-view").stream().findFirst().orElseThrow());
    }
    private void navigate(ListView<?> rows, int index) {
        FxTestUtil.runAndWait(() -> {
            rows.getSelectionModel().select(index);
            rows.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        });
    }
    private com.gluonhq.richtextarea.Selection selection() {
        return FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getSelection());
    }

    @Test void aggregatesSeverityAndNavigatesByKeyboardAndMarkerWithoutPluginSelectionGrant() throws Exception {
        diagnostics.add(diagnostic(6, 12, PluginView.Severity.WARNING, "<script>literal</script>"));
        diagnostics.add(diagnostic(7, 8, PluginView.Severity.ERROR, "Specific"));
        int history = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        enable("example.first"); publish("example.first", "diagnose");
        assertEquals(1, markers().size());
        Button marker = markers().getFirst();
        FxTestUtil.runAndWait(() -> {
            assertEquals("! 2", marker.getText()); assertTrue(marker.getAccessibleText().contains("example.first"));
            assertTrue(marker.getTooltip().getText().contains("Specific")); marker.fire();
        });
        assertEquals(new com.gluonhq.richtextarea.Selection(7, 8), selection());
        navigate(rows(), 0);
        assertEquals(new com.gluonhq.richtextarea.Selection(6, 12), selection());
        FxTestUtil.runAndWait(() -> {
            assertEquals("first\ntarget\nlast", editor.getDocumentSnapshot().getText());
            assertEquals(history, ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        });
    }

    @Test void replacesAndRevokesOnlyTheOwningPluginAndInvalidatesSavedCallbacksOnEdit() throws Exception {
        diagnostics.add(diagnostic(6, 12, PluginView.Severity.WARNING, "Example"));
        enable("example.first"); enable("example.second");
        publish("example.first", "diagnose"); publish("example.second", "diagnose");
        assertEquals(1, markers().size());
        assertEquals("△ 2", FxTestUtil.callAndWait(() -> markers().getFirst().getText()));
        publish("example.first", "empty");
        assertEquals("△", FxTestUtil.callAndWait(() -> markers().getFirst().getText()));
        ListView<?> oldRows = rows(); Button oldMarker = markers().getFirst();
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("changed")));
        GuiTestSupport.pulses();
        assertTrue(markers().isEmpty());
        assertFalse(FxTestUtil.callAndWait(() -> plugins.getSidePanel().isVisible()));
        var before = selection(); navigate(oldRows, 0); FxTestUtil.runAndWait(oldMarker::fire);
        assertEquals(before, selection());
        FxTestUtil.runAndWait(() -> { plugins.disable("example.second"); assertFalse(plugins.getDiagnosticGutter().isVisible()); });
    }

    @Test void revealsOffscreenLocationAndKeepsOnlyVisibleMarkers() throws Exception {
        String text = "line\n".repeat(80) + "target";
        diagnostics.add(diagnostic(400, 406, PluginView.Severity.INFORMATION, "Last paragraph"));
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document(text)));
        enable("example.first"); publish("example.first", "diagnose");
        assertTrue(markers().isEmpty());
        navigate(rows(), 0);
        GuiTestSupport.awaitCondition(() -> plugins.getDiagnosticGutter().lookupAll(".plugin-diagnostic-marker").stream()
                .anyMatch(javafx.scene.Node::isVisible), "Navigation must reveal the offscreen diagnostic marker");
        assertEquals(new com.gluonhq.richtextarea.Selection(400, 406), selection());
        assertEquals(1, markers().size());
        assertTrue(FxTestUtil.callAndWait(() -> markers().getFirst().getBoundsInParent().getMinY() >= -2));
    }

    @Test void clearedMarginResumesTrackingTheCurrentViewportAfterRepublishing() throws Exception {
        diagnostics.add(diagnostic(0, 1, PluginView.Severity.WARNING, "First"));
        enable("example.first"); publish("example.first", "diagnose");
        Button previous = markers().getFirst();
        publish("example.first", "empty");
        FxTestUtil.runAndWait(() -> {
            assertFalse(plugins.getDiagnosticGutter().isManaged());
            editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("line\n".repeat(80) + "target"));
            stage.setWidth(700); stage.setHeight(350);
        });
        GuiTestSupport.pulses();
        assertTrue(markers().isEmpty());
        var before = selection(); FxTestUtil.runAndWait(previous::fire);
        assertEquals(before, selection(), "A cleared marker must be inert while observation is suspended");
        diagnostics.clear(); diagnostics.add(diagnostic(400, 406, PluginView.Severity.ERROR, "Last"));
        publish("example.first", "diagnose");
        navigate(rows(), 0);
        GuiTestSupport.awaitCondition(() -> plugins.getDiagnosticGutter().lookupAll(".plugin-diagnostic-marker").stream()
                .anyMatch(javafx.scene.Node::isVisible), "Republished diagnostics must follow the new viewport");
        assertEquals(new com.gluonhq.richtextarea.Selection(400, 406), selection());
        assertEquals(1, markers().size());
    }

    @Test void nativeTypingFormattingUndoRedoAndReplacementNotifyAndInvalidateViews() throws Exception {
        FxTestUtil.runAndWait(() -> {
            plugins.close(); ((HBox) stage.getScene().getRoot()).getChildren().clear();
            stage.getScene().setRoot(attachPlugins(EVENT_PERMISSIONS));
        });
        diagnostics.add(diagnostic(0, 1, PluginView.Severity.WARNING, "Current"));
        enable("example.first");
        DocumentEvent opened = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(opened, "Activation must deliver lifecycle metadata through the broker");
        long revision = opened.revision();
        List<Runnable> mutations = List.of(
                () -> typeOverFirstCharacter("F"), // Same length; a text-length observer would miss this.
                () -> editor.getControl().getActionFactory().selectAndDecorate(
                        new com.gluonhq.richtextarea.Selection(0, 1),
                        com.gluonhq.richtextarea.model.TextDecoration.builder().presets()
                                .fontWeight(javafx.scene.text.FontWeight.BOLD).build()).execute(new javafx.event.ActionEvent()),
                () -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()),
                () -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()),
                () -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("other document")),
                () -> typeOverFirstCharacter("O")); // The observer must follow the replacement buffer.
        for (Runnable mutation : mutations) {
            publish("example.first", "diagnose");
            assertFalse(markers().isEmpty());
            var oldMarker = markers().getFirst();
            var oldRows = rows();
            FxTestUtil.runAndWait(mutation);
            GuiTestSupport.awaitCondition(() -> !plugins.getSidePanel().isVisible()
                    && !plugins.getDiagnosticGutter().isVisible(), "Native edits must remove stale diagnostics");
            var currentSelection = selection();
            navigate(oldRows, 0); FxTestUtil.runAndWait(oldMarker::fire);
            assertEquals(currentSelection, selection(), "Saved diagnostic callbacks must be inert after native edits");
            DocumentEvent changed;
            do {
                changed = events.poll(5, TimeUnit.SECONDS);
                assertNotNull(changed, "Each committed native change must reach the plugin through the broker");
            } while (changed.kind() != DocumentEvent.Kind.CHANGED || changed.revision() <= revision);
            assertEquals(opened.documentId(), changed.documentId());
            revision = changed.revision();
        }
        assertEquals("Other document", FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
    }

    private void typeOverFirstCharacter(String text) {
        var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
        model.setCaretPosition(1); model.setSelection(new com.gluonhq.richtextarea.Selection(0, 1));
        editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, text, "", KeyCode.UNDEFINED,
                false, false, false, false));
    }

    @Test void pluginMenuAppearsOnlyWhilePluginsAreLoaded() throws Exception {
        FxTestUtil.runAndWait(() -> { plugins.close(); stage.hide(); });
        var pane = FxTestUtil.callAndWait(EditorPane::new);
        try {
            FxTestUtil.runAndWait(() -> {
                editor = pane.getEditor(); plugins = new EditorPlugins(pane, registry, PERMISSIONS);
                stage.setScene(new Scene(pane, 900, 500)); stage.show();
            });
            assertPluginMenuVisible(pane, false);

            var missing = FxTestUtil.callAndWait(() -> plugins.enable("example.missing"));
            assertThrows(ExecutionException.class, () -> missing.toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertPluginMenuVisible(pane, false);

            var activation = FxTestUtil.callAndWait(() -> {
                var pending = plugins.enable("example.first");
                assertFalse(plugins.getMenu().isVisible());
                return pending;
            });
            var first = activation.toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertPluginMenuVisible(pane, true);
            FxTestUtil.runAndWait(() -> plugins.disable("example.first"));
            assertPluginMenuVisible(pane, false);
            first.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);

            enable("example.first"); enable("example.second");
            assertPluginMenuVisible(pane, true);
            FxTestUtil.runAndWait(() -> plugins.disable("example.first"));
            assertPluginMenuVisible(pane, true);
            registry.updatePolicy(new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of()));
            GuiTestSupport.awaitCondition(() -> !plugins.getMenu().isVisible(), "Revocation must hide the last plugin menu");
            assertPluginMenuVisible(pane, false);
        } finally { FxTestUtil.runAndWait(() -> { plugins.close(); pane.close(); stage.hide(); }); }
    }

    private void assertPluginMenuVisible(EditorPane pane, boolean visible) throws InterruptedException {
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            assertEquals(visible, plugins.getMenu().isVisible());
            var menuBar = pane.menuSource();
            assertEquals(visible, menuBar.lookupAll(".menu-button").stream()
                    .filter(MenuButton.class::isInstance).map(MenuButton.class::cast)
                    .anyMatch(button -> button.isVisible() && plugins.getMenu().getText().equals(button.getText())));
        });
    }

    @Test void paneAttachesMarginAndRestoresItsOriginalEditorContainerOnDisposal() throws Exception {
        diagnostics.add(diagnostic(0, 1, PluginView.Severity.ERROR, "Example"));
        FxTestUtil.runAndWait(() -> { plugins.close(); stage.hide(); });
        var pane = FxTestUtil.callAndWait(EditorPane::new);
        var original = FxTestUtil.callAndWait(() -> pane.pluginContext().getEditorRoot().getCenter());
        try {
            FxTestUtil.runAndWait(() -> {
                editor = pane.getEditor(); plugins = new EditorPlugins(pane, registry, PERMISSIONS);
                var roots = pane.menuSource().getMenus().stream().map(javafx.scene.control.Menu::getId).toList();
                assertEquals(List.of("menu.pluginContributions", "menu.window", "menu.help"),
                        roots.subList(roots.size() - 3, roots.size()));
                stage.setScene(new Scene(pane, 900, 500)); stage.show();
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("target " + "wrapped text ".repeat(80)));
                pane.pluginContext().getZoomController().setZoom(200);
            });
            GuiTestSupport.pulses(); enable("example.first"); publish("example.first", "diagnose");
            assertEquals(1, markers().size());
            FxTestUtil.runAndWait(() -> {
                Button marker = markers().getFirst();
                var cells = editor.getControl().lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                        .map(ListCell.class::cast).filter(cell -> cell.getIndex() == 0 && cell.getItem() instanceof com.gluonhq.richtextarea.model.Paragraph)
                        .toList();
                double markerTop = marker.localToScene(0, 0).getY();
                assertTrue(cells.stream().anyMatch(cell -> Math.abs(cell.localToScene(0, 0).getY() - markerTop) < 2),
                        "A wrapped, zoomed paragraph and its marker must share the same scene origin");
            });
            FxTestUtil.runAndWait(() -> {
                plugins.close(); assertSame(original, pane.pluginContext().getEditorRoot().getCenter());
            });
        } finally { FxTestUtil.runAndWait(pane::close); }
    }

    @Test void scopesDiagnosticNavigationAcrossEditorsSharingOneProcess() throws Exception {
        diagnostics.add(diagnostic(0, 3, PluginView.Severity.INFORMATION, "Scoped"));
        var otherEditor = FxTestUtil.callAndWait(MarkdownEditor::new);
        var other = FxTestUtil.callAndWait(() -> new EditorPlugins(otherEditor, registry, PERMISSIONS));
        var otherStage = FxTestUtil.callAndWait(() -> {
            var window = new Stage();
            var row = new HBox(other.getDiagnosticGutter(), otherEditor.getControl(), other.getSidePanel());
            window.setScene(new Scene(row, 800, 400)); window.show();
            otherEditor.replaceDocument(new com.gluonhq.richtextarea.model.Document("other")); return window;
        });
        try {
            GuiTestSupport.pulses();
            var firstHandle = FxTestUtil.callAndWait(() -> plugins.enable("example.first")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertSame(firstHandle, FxTestUtil.callAndWait(() -> other.enable("example.first")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            publish("example.first", "diagnose");
            assertFalse(FxTestUtil.callAndWait(() -> other.getDiagnosticGutter().isVisible()));
            FxTestUtil.callAndWait(() -> other.execute("example.first", "diagnose")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            var otherBefore = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) otherEditor.getControl().getSkin()).getViewModel().getSelection());
            FxTestUtil.runAndWait(() -> markers().getFirst().fire());
            assertEquals(new com.gluonhq.richtextarea.Selection(0, 3), selection());
            assertEquals(otherBefore, FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) otherEditor.getControl().getSkin()).getViewModel().getSelection()));
            FxTestUtil.runAndWait(plugins::close);
            assertFalse(firstHandle.isStopped());
            FxTestUtil.runAndWait(() -> {
                var marker = other.getDiagnosticGutter().lookupAll(".plugin-diagnostic-marker").stream()
                        .filter(javafx.scene.Node::isVisible).map(Button.class::cast).findFirst().orElseThrow();
                marker.fire();
                assertEquals(new com.gluonhq.richtextarea.Selection(0, 3),
                        ((RichTextAreaSkin) otherEditor.getControl().getSkin()).getViewModel().getSelection());
            });
        } finally { FxTestUtil.runAndWait(() -> { other.close(); otherStage.hide(); }); }
    }

    @Test void sessionRejectsForeignStaleReplacedAndRevokedNavigationAndExpandsAtomicObjects() throws Exception {
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("a👨‍👩‍👧‍👦b")));
        var session = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("views", "document.read"), view -> { }));
        try {
            var snapshot = session.readDocument(session.documentId()).toCompletableFuture().get(3, TimeUnit.SECONDS);
            var view = new PluginView(snapshot.documentId(), snapshot.revision(),
                    List.of(diagnostic(3, 6, PluginView.Severity.WARNING, "Partial family")), List.of());
            session.publishView(view).toCompletableFuture().get(3, TimeUnit.SECONDS);
            session.navigateDiagnostic(view, 0).toCompletableFuture().get(3, TimeUnit.SECONDS);
            assertEquals(new com.gluonhq.richtextarea.Selection(1, 2), selection());
            var forged = new PluginView(view.documentId(), view.revision(), view.diagnostics(), view.panels());
            assertThrows(Exception.class, () -> session.navigateDiagnostic(forged, 0).toCompletableFuture().join());
            assertThrows(Exception.class, () -> session.navigateDiagnostic(new PluginView("foreign", view.revision(),
                    view.diagnostics(), view.panels()), 0).toCompletableFuture().join());
            FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("changed")));
            assertThrows(Exception.class, () -> session.navigateDiagnostic(view, 0).toCompletableFuture().join());
            session.revoke();
            assertThrows(Exception.class, () -> session.navigateDiagnostic(view, 0).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(session::close); }
    }

    @Test void emptyDocumentSupportsMaximumPointDiagnosticsAndTheMarginEnforcesItsCombinedBudget() throws Exception {
        diagnostics.addAll(Collections.nCopies(256, diagnostic(0, 0, PluginView.Severity.ERROR, "Point")));
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("")));
        enable("example.first"); publish("example.first", "diagnose");
        assertEquals(1, markers().size());
        FxTestUtil.runAndWait(() -> {
            assertEquals("! 256", markers().getFirst().getText()); markers().getFirst().fire();
            assertFalse(selection().isDefined());
            try (var margin = new EditorPluginDiagnosticGutter(editor.getControl())) {
                var view = new PluginView("doc", 1, diagnostics, List.of());
                var ranges = Collections.nCopies(256, new PluginDiagnosticRanges.Range(0, 0));
                for (int i = 0; i < 4; i++) margin.replace("example." + i, view, ranges, ignored -> { });
                assertThrows(IllegalArgumentException.class, () -> margin.replace("example.fifth", view, ranges, ignored -> { }));
                margin.remove("example.0");
                assertDoesNotThrow(() -> margin.replace("example.fifth", view, ranges, ignored -> { }));
                margin.clear(); assertFalse(margin.isVisible()); assertFalse(margin.isManaged());
            }
        });
    }

    private static JsonObject message(long id, String name, Object value) {
        var frame = new JsonObject(); frame.addProperty("id", id);
        if (name.equals("result")) frame.add("result", JSON.toJsonTree(value));
        else { frame.addProperty("method", name); frame.add("argument", JSON.toJsonTree(value)); }
        return frame;
    }
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream runnerOutput = new PipedOutputStream();
        private final Thread runner;
        Transport(List<PluginView.Diagnostic> diagnostics, BlockingQueue<DocumentEvent> events) throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    long activation = JsonFrames.read(runnerInput).getAsJsonObject().get("id").getAsLong();
                    var commands = List.of("diagnose", "empty").stream().map(id -> new PluginContributions.Command(id, id, Set.of())).toList();
                    JsonFrames.write(runnerOutput, message(activation, "result", new PluginContributions(commands)));
                    long service = 0;
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject();
                        if (request.get("method").getAsString().equals("document.event")) {
                            events.add(JSON.fromJson(request.get("argument"), DocumentEvent.class));
                            JsonFrames.write(runnerOutput, message(request.get("id").getAsLong(), "result", true));
                            continue;
                        }
                        var command = JSON.fromJson(request.get("argument"), PluginCommand.class);
                        JsonFrames.write(runnerOutput, message(++service, "document.read", command.documentId()));
                        var snapshot = JSON.fromJson(JsonFrames.read(runnerInput).getAsJsonObject().get("result"), DocumentSnapshot.class);
                        JsonFrames.write(runnerOutput, message(++service, "views", new PluginView(snapshot.documentId(), snapshot.revision(),
                                command.id().equals("empty") ? List.of() : List.copyOf(diagnostics), List.of())));
                        var acknowledgement = JsonFrames.read(runnerInput).getAsJsonObject();
                        if (acknowledgement.has("failed")) throw new IOException("View rejected");
                        JsonFrames.write(runnerOutput, message(request.get("id").getAsLong(), "result", true));
                    }
                } catch (Exception ignored) { /* Host assertions and deadlines verify every expected result. */ }
            }, "diagnostic-test-transport");
            runner.setDaemon(true); runner.start();
        }
        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() {
            for (var stream : List.<Closeable>of(hostInput, hostOutput, runnerInput, runnerOutput)) {
                try { stream.close(); } catch (IOException ignored) { }
            }
            runner.interrupt();
        }
    }
}
