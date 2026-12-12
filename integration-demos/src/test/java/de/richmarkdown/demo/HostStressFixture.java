/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.plugins.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Test-only plugin: complete bounded range reads, scoped writes and settings probes. */
public class HostStressFixture implements Plugin {
    private PluginContext context;
    @Override public CompletionStage<Void> activate(PluginContext granted) {
        context = granted; return CompletableFuture.completedFuture(null);
    }
    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of("hash", "append", "deny-write", "settings").stream()
                .map(id -> new PluginContributions.Command(id, id, Set.of(PluginContributions.Location.MENU))).toList(),
                List.of(), new PluginSettings.Schema(List.of(new PluginSettings.Field("count", "Count",
                        PluginSettings.Type.INTEGER, "2", 0L, 1000000L, List.of()))));
    }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        if (command.id().equals("settings")) return context.readSettings()
                .handle((value, failure) -> failure == null ? value.values().toString() : "SETTINGS_DENIED")
                .thenCompose(value -> context.readDocumentRange(command.documentId(), 0, 0)
                        .thenCompose(slice -> panel(slice, value)));
        return context.readDocumentRange(command.documentId(), 0, 0).thenCompose(source -> {
            if (command.id().equals("hash")) {
                try { return hash(source, 0, MessageDigest.getInstance("SHA-256")); }
                catch (java.security.NoSuchAlgorithmException unavailable) { return CompletableFuture.failedFuture(unavailable); }
            }
            var edit = context.applyEdit(new DocumentEdit(source.documentId(), source.revision(),
                    List.of(new TextEdit(source.totalLength(), source.totalLength(), "!"))));
            if (command.id().equals("deny-write")) return edit.handle((revision, failure) -> {
                if (failure == null) throw new AssertionError("Read-only document accepted a write");
                return null;
            });
            return edit.thenApply(revision -> null);
        });
    }
    private CompletionStage<Void> hash(DocumentSlice source, int start, MessageDigest digest) {
        if (start == source.totalLength()) return panel(source, "SHA256:" + HexFormat.of().formatHex(digest.digest()));
        int end = Math.min(source.totalLength(), start + DocumentSlice.MAX_TEXT_LENGTH);
        // A range boundary can coincide with a surrogate pair. Retry one code unit earlier.
        return context.readDocumentRange(source.documentId(), start, end).handle((slice, failure) -> failure == null
                ? CompletableFuture.completedFuture(slice) : context.readDocumentRange(source.documentId(), start, end - 1))
                .thenCompose(value -> value).thenCompose(slice -> {
                    if (slice.revision() != source.revision() || slice.totalLength() != source.totalLength()) {
                        return CompletableFuture.failedFuture(new IllegalStateException("Document changed during range read"));
                    }
                    digest.update(slice.text().getBytes(StandardCharsets.UTF_8));
                    return hash(source, start + slice.text().length(), digest);
                });
    }
    private CompletionStage<Void> panel(DocumentSlice source, String value) {
        return context.publishView(new PluginView(source.documentId(), source.revision(), List.of(),
                List.of(new PluginView.Panel("Probe", value))));
    }
    @Override public void close() { }
}
