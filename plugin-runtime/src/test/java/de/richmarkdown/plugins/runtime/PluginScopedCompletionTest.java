/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Async forwarding must check the same live lease when a host operation completes. */
class PluginScopedCompletionTest {
    @Test void removalAndReplacementBothDiscardAllKindsOfLateHostResults() {
        for (boolean replacement : List.of(false, true)) {
            var old = new DeferredHost();
            var contexts = new ConcurrentHashMap<String, Supplier<PluginContext>>();
            contexts.put("doc", () -> old);
            var scoped = new ScopedPluginContext(contexts);
            var pending = begin(scoped);
            var fresh = new DeferredHost();
            if (replacement) contexts.put("doc", () -> fresh); else contexts.remove("doc");
            old.complete();
            assertDenied(pending);
            if (replacement) {
                var accepted = begin(scoped); fresh.complete();
                accepted.forEach(future -> assertDoesNotThrow(future::join));
            }
        }
    }

    @Test void disposalIsCheckedEvenBeforeTheRoutingEntryHasBeenRemoved() {
        var host = new DeferredHost();
        var revoked = new AtomicBoolean();
        var scoped = new ScopedPluginContext(Map.of("doc", () -> {
            if (revoked.get()) throw new IllegalStateException("Disposed lease");
            return host;
        }));
        var pending = begin(scoped); revoked.set(true); host.complete();
        for (var future : pending) {
            assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, future::join).getCause());
        }
    }

    @Test void liveCompletionAndOriginalHostFailureKeepTheirMeaning() {
        var host = new DeferredHost();
        var scoped = new ScopedPluginContext(Map.of("doc", () -> host));
        var pending = begin(scoped); host.complete();
        assertSame(host.read.join(), pending.get(0).join());
        assertSame(host.range.join(), pending.get(1).join());
        assertEquals(2L, pending.get(2).join()); assertNull(pending.get(3).join());
        var failed = new DeferredHost();
        var fault = new IllegalArgumentException("Host validation");
        var result = new ScopedPluginContext(Map.of("doc", () -> failed)).readDocument("doc");
        failed.read.completeExceptionally(fault);
        assertSame(fault, assertThrows(CompletionException.class, () -> result.toCompletableFuture().join()).getCause());
    }

    private static List<CompletableFuture<?>> begin(PluginContext context) {
        return List.of(context.readDocument("doc").toCompletableFuture(),
                context.readDocumentRange("doc", 0, 1).toCompletableFuture(),
                context.applyEdit(new DocumentEdit("doc", 1, List.of(new TextEdit(0, 1, "x")))).toCompletableFuture(),
                context.publishView(new PluginView("doc", 1, List.of(), List.of())).toCompletableFuture());
    }

    private static void assertDenied(List<CompletableFuture<?>> pending) {
        for (var future : pending) {
            assertInstanceOf(SecurityException.class, assertThrows(CompletionException.class, future::join).getCause());
        }
    }

    private static final class DeferredHost implements PluginContext {
        private final CompletableFuture<DocumentSnapshot> read = new CompletableFuture<>();
        private final CompletableFuture<DocumentSlice> range = new CompletableFuture<>();
        private final CompletableFuture<Long> edit = new CompletableFuture<>();
        private final CompletableFuture<Void> view = new CompletableFuture<>();
        @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return read; }
        @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) { return range; }
        @Override public CompletionStage<Long> applyEdit(DocumentEdit change) { return edit; }
        @Override public CompletionStage<Void> publishView(PluginView replacement) { return view; }
        void complete() {
            read.complete(new DocumentSnapshot("doc", 1, "private", false));
            range.complete(new DocumentSlice("doc", 1, 7, 0, "p", false));
            edit.complete(2L); view.complete(null);
        }
    }
}
