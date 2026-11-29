/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.api.EditorPane;
import de.richmarkdown.features.editing.EditingCommands;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Native external consumer: no host resources or copied editor registration metadata. */
public final class NativeConsumerSmoke {
    private NativeConsumerSmoke() { }
    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("mardexas-consumer-");
        var source = directory.resolve("chapter.md");
        var target = directory.resolve("copy.md");
        Files.writeString(source, "# Consumer\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n");
        var done = new CompletableFuture<Void>();
        Platform.startup(() -> {
            try {
                I18n.setSettingsStore(ApplicationSettings.inMemory());
                var pane = new EditorPane(EditorPane.Presentation.RIBBON);
                var stage = new Stage(); stage.setScene(new Scene(pane, 1100, 750)); stage.show();
                pane.applyCss(); pane.layout();
                var editor = pane.getEditor();
                for (String id : List.of("menu.new", "menu.open", "menu.newFromTemplate", "menu.openReadOnly"))
                    pane.getCommands().setVisible(id, false);
                editor.openAsync(source.toFile()).thenCompose(ignored -> {
                    new EditingCommands(editor).appendMarkdown("## Added\n\n**Unicode ä 😀**");
                    if (!editor.isModified() || !editor.getMarkdownSource().contains("## Added"))
                        throw new IllegalStateException("Append did not update document");
                    return editor.exportMarkdownAsync(target.toFile());
                }).whenComplete((ignored, failure) -> {
                    try {
                        if (failure != null) throw new IllegalStateException(failure);
                        if (!editor.isModified() || !Files.readString(target).contains("**Unicode ä 😀**"))
                            throw new IllegalStateException("Export changed saved state or lost content");
                        pane.close(); stage.close(); done.complete(null);
                    } catch (Exception error) { done.completeExceptionally(error); }
                    finally { Platform.exit(); }
                });
            } catch (Exception error) { done.completeExceptionally(error); Platform.exit(); }
        });
        done.get(60, TimeUnit.SECONDS);
        System.out.println("NATIVE_CONSUMER_OK");
    }
}
