/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** v2 fixture loaded exclusively by the isolated plugin class loader. */
public final class FixturePluginV2 implements PluginV2 {
    private PluginContextV2 context;

    @Override public CompletionStage<Void> activate(PluginContextV2 supplied, HostCapabilities capabilities) {
        if (!capabilities.equals(supplied.capabilities()) || !capabilities.supports("document.read")
                || capabilities.supports("settings")) {
            return CompletableFuture.failedFuture(new AssertionError("Invalid capability handshake"));
        }
        context = supplied;
        return CompletableFuture.completedFuture(null);
    }

    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of(new PluginContributions.Command("probe", "Probe v2",
                Set.of(PluginContributions.Location.MENU)), new PluginContributions.Command("again", "Probe again",
                Set.of(PluginContributions.Location.MENU))));
    }

    @Override public CompletionStage<Void> execute(PluginCommand command) {
        return context.readSession("probe").thenCompose(data -> {
            String next = data.value().isEmpty() ? "first" : "second";
            return context.writeSession(new PluginSessionData("probe", data.revision(), next));
        }).thenCompose(data -> {
            if (!data.value().equals(command.id().equals("probe") ? "first" : "second")) {
                throw new AssertionError("Session was lost during recycling");
            }
            return context.readDocument(command.documentId());
        }).thenAccept(snapshot -> {
            if (!snapshot.text().equals("界😀".repeat(150_000)) || snapshot.revision() != 7) {
                throw new AssertionError("Invalid large document");
            }
        });
    }

    @Override public void close() { }
}
