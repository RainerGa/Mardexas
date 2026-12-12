/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package example;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Small Java-only example with a brokered edit and a host-evaluated literal rule. */
public final class LiteralTools implements Plugin {
    private PluginContext context;

    @Override public CompletionStage<Void> activate(PluginContext granted) {
        context = granted;
        return CompletableFuture.completedFuture(null);
    }

    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of(new PluginContributions.Command("append", "Append greeting",
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.CONTEXT_MENU,
                        PluginContributions.Location.TOOLBAR, PluginContributions.Location.RIBBON,
                        PluginContributions.Location.PALETTE))),
                List.of(new InputRule("example.literal-tools", ":hello:", " Hello!")));
    }

    @Override public PluginFileFormats.Catalog fileFormats() {
        return new PluginFileFormats.Catalog(List.of(new PluginFileFormats.Format("literal", "Literal UTF-8", "txt",
                Set.of(PluginFileFormats.Direction.IMPORT, PluginFileFormats.Direction.EXPORT))));
    }

    @Override public CompletionStage<PluginFileFormats.Content> convertFile(PluginFileFormats.Request request) {
        // Identity conversion: text remains literal, including Markdown/HTML-looking content.
        return CompletableFuture.completedFuture(new PluginFileFormats.Content(request.text()));
    }

    @Override public PluginRenderers.Catalog renderers() {
        return new PluginRenderers.Catalog(List.of(
                new PluginRenderers.Provider("literal-preview", "Literal Markdown preview", PluginRenderers.Kind.PREVIEW, 0),
                new PluginRenderers.Provider("literal-print", "Literal Markdown print copy", PluginRenderers.Kind.PRINT, 0)));
    }

    @Override public CompletionStage<PluginRenderers.Result> render(PluginRenderers.Request request) {
        // A real provider can parse its own Markdown dialect. This example keeps all source literal.
        var lines = request.source().split("\\R", -1);
        if (lines.length > 256) return CompletableFuture.completedFuture(new PluginRenderers.Result(false, List.of()));
        var blocks = java.util.Arrays.stream(lines).map(line -> new PluginRenderers.Block(0,
                List.of(new PluginRenderers.Run(line, false, false, false, false)))).toList();
        return CompletableFuture.completedFuture(new PluginRenderers.Result(true, blocks));
    }

    @Override public CompletionStage<Void> execute(PluginCommand command) {
        if (!command.id().equals("append")) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown command"));
        return context.readDocumentRange(command.documentId(), 0, 0).thenCompose(document -> context.applyEdit(
                new DocumentEdit(document.documentId(), document.revision(),
                        List.of(new TextEdit(document.totalLength(), document.totalLength(), " Hello!")))))
                .thenApply(revision -> null);
    }

    @Override public void close() { context = null; }
}
