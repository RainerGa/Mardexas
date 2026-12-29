/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown;

import com.gluonhq.richtextarea.action.Action;
import de.richmarkdown.features.plugins.PluginManager;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.ui.WorkspaceWindow;
import de.richmarkdown.ui.dialogs.CreditsDialog;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

/** Opt-in checks on the actual application, after its normal startup in a disposable profile. */
final class StartupVerification {
    private StartupVerification() { }

    static void check(WorkspaceWindow window, CreditsDialog welcome) {
        Thread.currentThread().setUncaughtExceptionHandler((_, problem) -> {
            System.err.println("STARTUP_VERIFICATION_FAILED");
            problem.printStackTrace(System.err);
            Platform.exit();
        });
        if (welcome == null || !welcome.isShowing()) throw new IllegalStateException("First-start dialog missing");
        welcome.close();
        var document = window.activeDocument();
        if (!window.isShowing() || document == null) throw new IllegalStateException("Workspace missing");
        require(Locale.GERMANY.equals(Locale.getDefault(Locale.Category.FORMAT))
                && "Datei".equals(I18n.text("menu.file")), "Expected German regional settings");
        document.pendingFileOperation().whenComplete((_, failure) -> Platform.runLater(() -> {
            if (failure != null) throw new IllegalStateException("Session restore failed", failure);
            verifyDocument(window);
        }));
    }

    private static void verifyDocument(WorkspaceWindow window) {
        var document = window.activeDocument();
        var editor = document.getEditor();
        var control = editor.getControl();
        window.getScene().getRoot().applyCss();
        window.getScene().getRoot().layout();
        String original = editor.getDocumentSnapshot().getText();
        require(document.getCurrentFile() != null && document.getCurrentFile().getName().equals("startup.md")
                && original.contains("Grüße aus Köln") && editor.getMarkdownSource().contains("**Fettdruck**"),
                "Restored Markdown content missing");
        require(control.getWidth() > 0 && control.getHeight() > 0
                && document.getStatusBar().getPositionLabel().getText().startsWith("Zeichen "),
                "Editor or German status bar not ready");
        editor.goToPosition(0);
        var actions = control.getActionFactory();
        verifyEdits(window, List.of(
                new Edit(actions.insertText("Probe"), "Probe" + original, "Text insertion"),
                new Edit(actions.undo(), original, "Undo"),
                new Edit(actions.redo(), "Probe" + original, "Redo"),
                new Edit(actions.undo(), original, "Final undo")).iterator());
    }

    private record Edit(Action action, String expected, String name) { }

    private static void verifyEdits(WorkspaceWindow window, Iterator<Edit> edits) {
        if (!edits.hasNext()) {
            PluginManager.show(window.activeDocument());
            awaitManager(window);
            return;
        }
        var edit = edits.next();
        edit.action().execute(new ActionEvent());
        // RichTextArea queues the action on the FX thread. Check it before scheduling the next one.
        Platform.runLater(() -> {
            var actual = window.activeDocument().getEditor().getDocumentSnapshot().getText();
            require(edit.expected().equals(actual), edit.name() + " failed");
            verifyEdits(window, edits);
        });
    }

    private static void awaitManager(WorkspaceWindow window) {
        // The registry is initialized on a worker. Seeing the dialog alone is insufficient.
        var poll = new Timeline();
        poll.getKeyFrames().add(new KeyFrame(Duration.millis(100), _ -> {
            for (Window candidate : Window.getWindows()) {
                if (!(candidate instanceof Stage dialog) || dialog.getOwner() != window
                        || !I18n.text("plugins.manage").equals(dialog.getTitle())) continue;
                for (var node : dialog.getScene().getRoot().lookupAll(".label")) {
                    if (!(node instanceof Label label)) continue;
                    if (label.getText() != null && label.getText().startsWith(I18n.text("plugins.unavailable"))) {
                        poll.stop();
                        throw new IllegalStateException("Plugin manager unavailable");
                    }
                    if (I18n.text("plugins.ready").equals(label.getText())) {
                        poll.stop();
                        dialog.hide();
                        window.dispose();
                        window.hide();
                        System.out.println("MARDEXAS_STARTUP_OK");
                        Platform.exit();
                        return;
                    }
                }
            }
        }));
        poll.setCycleCount(300);
        poll.setOnFinished(_ -> { throw new IllegalStateException("Plugin manager did not become ready"); });
        poll.play();
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
