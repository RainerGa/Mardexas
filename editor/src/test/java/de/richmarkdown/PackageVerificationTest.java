package de.richmarkdown;

import java.util.List;
import java.util.Locale;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.WorkspaceWindow;
import de.richmarkdown.ui.dialogs.CreditsDialog;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PackageVerificationTest {
    @org.junit.jupiter.api.BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void renderingReportRecordsActualBoundsAndRejectsUnreadablyNarrowSamples() {
        FxTestUtil.runAndWait(() -> {
            var sample = new Text("Grüße aus Köln");
            sample.setFont(Font.font(18));
            var properties = PackageVerification.capture(List.of(sample));
            assertEquals("1", properties.getProperty("sampleCount"));
            assertEquals(18.0, Double.parseDouble(properties.getProperty("sample.0.size")));
            assertEquals(sample.getLayoutBounds().getWidth(), Double.parseDouble(properties.getProperty("sample.0.width")));
            assertEquals(sample.getLayoutBounds().getHeight(), Double.parseDouble(properties.getProperty("sample.0.height")));
            var narrow = new Text("i");
            narrow.setFont(Font.font(14));
            var error = assertThrows(IllegalStateException.class, () -> PackageVerification.capture(List.of(narrow)));
            assertTrue(error.getMessage().contains("Invalid font metrics"));
        });
    }

    @Test void rgbReportSurfacesAnUnwritableDestination(@org.junit.jupiter.api.io.TempDir Path directory) {
        var image = new javafx.scene.image.WritableImage(1, 1);
        assertThrows(java.io.IOException.class, () -> PackageVerification.writePpm(image, directory));
    }

    @Test void startupRequiresAVisibleWelcomeWorkspaceAndGermanFormat(
            @org.junit.jupiter.api.io.TempDir Path directory) {
        var original = Locale.getDefault(Locale.Category.FORMAT);
        try {
            FxTestUtil.runAndWait(() -> {
                var window = new WorkspaceWindow(new WorkspaceSession(directory.resolve("session.properties")));
                var thread = Thread.currentThread();
                var previous = thread.getUncaughtExceptionHandler();
                try {
                    window.show();
                    var missing = assertThrows(IllegalStateException.class, () -> StartupVerification.check(window, null));
                    assertEquals("First-start dialog missing", missing.getMessage());
                    var welcome = new CreditsDialog(window, true);
                    welcome.show();
                    var empty = assertThrows(IllegalStateException.class, () -> StartupVerification.check(window, welcome));
                    assertEquals("Workspace missing", empty.getMessage());
                    assertFalse(welcome.isShowing());
                    window.newDocument();
                    Locale.setDefault(Locale.Category.FORMAT, Locale.US);
                    welcome.show();
                    var locale = assertThrows(IllegalStateException.class, () -> StartupVerification.check(window, welcome));
                    assertEquals("Expected German regional settings", locale.getMessage());
                    assertFalse(welcome.isShowing());
                } finally {
                    thread.setUncaughtExceptionHandler(previous);
                    window.dispose();
                    window.hide();
                }
            });
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
    }

    @Test void startupRejectsIncompleteRestoredMarkdownAndDetectsBlockedEditing(
            @org.junit.jupiter.api.io.TempDir Path directory) throws Exception {
        var format = Locale.getDefault(Locale.Category.FORMAT);
        var language = I18n.currentLanguageCode();
        Locale.setDefault(Locale.Category.FORMAT, Locale.GERMANY);
        I18n.setCurrentLanguage("de");
        I18n.setSettingsStore(ApplicationSettings.inMemory());
        try {
            assertStartupFailure(directory, "# Start\n\nGrüße aus Köln", false, "Restored Markdown content missing");
            assertStartupFailure(directory, "# Start\n\nGrüße aus Köln\n\n**Fettdruck**", true, "Text insertion failed");
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, format);
            I18n.setCurrentLanguage(language);
            I18n.resetSettingsStore();
        }
    }

    private static void assertStartupFailure(Path directory, String markdown, boolean readOnly, String expected)
            throws Exception {
        var source = Files.writeString(directory.resolve("startup.md"), markdown);
        var session = new WorkspaceSession(directory.resolve("session.properties"));
        session.save(new WorkspaceSession.State(
                List.of(new WorkspaceSession.Entry(source.toString(), 0, 0, readOnly)), 0));
        var window = FxTestUtil.callAndWait(() -> {
            var workspace = new WorkspaceWindow(session);
            workspace.restoreSession();
            workspace.show();
            return workspace;
        });
        var previous = FxTestUtil.callAndWait(() -> Thread.currentThread().getUncaughtExceptionHandler());
        try {
            FxTestUtil.callAndWait(window::pendingFileOperations).get(30, TimeUnit.SECONDS);
            var failure = new CompletableFuture<Throwable>();
            FxTestUtil.runAndWait(() -> {
                var welcome = new CreditsDialog(window, true);
                welcome.show();
                StartupVerification.check(window, welcome);
                // Observe the deferred verification failure without shutting down the shared FX toolkit.
                Thread.currentThread().setUncaughtExceptionHandler((thread, problem) -> failure.complete(problem));
            });
            var error = assertInstanceOf(IllegalStateException.class, failure.get(10, TimeUnit.SECONDS));
            assertEquals(expected, error.getMessage());
            FxTestUtil.runAndWait(() -> {
                assertEquals(source.toFile(), window.activeDocument().getCurrentFile());
                assertEquals(readOnly, window.activeDocument().isReadOnly());
                assertFalse(window.activeDocument().getEditor().getDocumentSnapshot().getText().contains("Probe"));
            });
        } finally {
            FxTestUtil.runAndWait(() -> {
                Thread.currentThread().setUncaughtExceptionHandler(previous);
                window.dispose();
                window.hide();
            });
            FxTestUtil.hideAllWindows();
        }
    }
    @Test void capturesVisibleFontsAtThreeScalesInAShownWindow() throws Exception {
        FxTestUtil.runAndWait(() -> {
            Stage stage = new Stage();
            List<Text> samples = PackageVerification.samples();
            stage.setScene(new Scene(new VBox(samples.toArray(Text[]::new)), 800, 400));
            try {
                stage.show();
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                var report = PackageVerification.capture(samples);
                assertEquals("7", report.getProperty("sampleCount"));
                for (int index = 0; index < samples.size(); index++) {
                    String prefix = "sample." + index + ".";
                    assertEquals(samples.get(index).getFont().getName(), report.getProperty(prefix + "font"));
                    int previous = 0;
                    for (String scale : List.of("1.0", "1.5", "2.0")) {
                        int ink = Integer.parseInt(report.getProperty(prefix + "ink." + scale));
                        assertTrue(ink > previous, "Visible glyph pixels must grow with scale");
                        previous = ink;
                    }
                }
            } finally { stage.hide(); }
        });
    }

    @Test void rejectsTinyAndInvisibleTextInsteadOfReportingSuccess() throws Exception {
        FxTestUtil.runAndWait(() -> {
            Text tiny = new Text("This text must not be accepted as readable");
            tiny.setFont(Font.font(4));
            assertThrows(IllegalStateException.class, () -> PackageVerification.capture(List.of(tiny)));
            Text invisible = new Text("This text must not be accepted as readable");
            invisible.setFill(Color.WHITE);
            assertThrows(IllegalStateException.class, () -> PackageVerification.capture(List.of(invisible)));
        });
    }

    @Test
    void writesRgbPixelsInRowOrder(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory)
            throws java.io.IOException {
        var image = new javafx.scene.image.WritableImage(2, 2);
        var pixels = image.getPixelWriter();
        pixels.setColor(0, 0, Color.RED);
        pixels.setColor(1, 0, Color.LIME);
        pixels.setColor(0, 1, Color.BLUE);
        pixels.setColor(1, 1, Color.WHITE);
        var path = directory.resolve("window.ppm");
        PackageVerification.writePpm(image, path);
        var bytes = java.nio.file.Files.readAllBytes(path);
        var header = "P6\n2 2\n255\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertArrayEquals(header, java.util.Arrays.copyOf(bytes, header.length));
        assertArrayEquals(new byte[]{-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, -1},
                java.util.Arrays.copyOfRange(bytes, header.length, bytes.length));
    }

    @Test
    void applicationRestoresSavedDocumentAndShowsFirstStartDialog(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path profile) throws Exception {
        String previous = System.getProperty("rme.config.dir");
        System.setProperty("rme.config.dir", profile.toString());
        var file = java.nio.file.Files.writeString(profile.resolve("startup.md"), "# Start\n\nGrüße aus Köln");
        var session = new de.richmarkdown.io.WorkspaceSession(
                de.richmarkdown.ui.FeatureUi.profileDirectory().resolve("workspace.properties"));
        session.save(new de.richmarkdown.io.WorkspaceSession.State(
                List.of(new de.richmarkdown.io.WorkspaceSession.Entry(file.toString(), 0, 0, false)), 0));
        de.richmarkdown.i18n.I18n.setSettingsStore(new de.richmarkdown.settings.ApplicationSettings(profile));
        de.richmarkdown.i18n.I18n.setCurrentLanguage("de");
        try {
            FxTestUtil.runAndWait(() -> new RichMarkDownEditorApp().start(new Stage()));
            var window = FxTestUtil.callAndWait(() -> javafx.stage.Window.getWindows().stream()
                    .filter(de.richmarkdown.ui.WorkspaceWindow.class::isInstance)
                    .map(de.richmarkdown.ui.WorkspaceWindow.class::cast).findFirst().orElseThrow());
            FxTestUtil.callAndWait(window::pendingFileOperations).get(30, java.util.concurrent.TimeUnit.SECONDS);
            FxTestUtil.runAndWait(() -> {
                assertTrue(window.isShowing());
                assertEquals(file.toFile(), window.activeDocument().getCurrentFile());
                assertTrue(window.activeDocument().getEditor().getMarkdownSource().contains("Grüße aus Köln"));
                assertTrue(javafx.stage.Window.getWindows().stream()
                        .anyMatch(child -> child instanceof Stage stage && stage.getOwner() == window));
                assertNull(de.richmarkdown.ui.dialogs.CreditsDialog.showOnFirstStart(window));
            });
        } finally {
            FxTestUtil.runAndWait(() -> List.copyOf(javafx.stage.Window.getWindows()).stream()
                    .filter(de.richmarkdown.ui.WorkspaceWindow.class::isInstance)
                    .map(de.richmarkdown.ui.WorkspaceWindow.class::cast)
                    .forEach(de.richmarkdown.ui.WorkspaceWindow::dispose));
            FxTestUtil.hideAllWindows();
            if (previous == null) System.clearProperty("rme.config.dir");
            else System.setProperty("rme.config.dir", previous);
            de.richmarkdown.i18n.I18n.resetSettingsStore();
        }
    }
}
