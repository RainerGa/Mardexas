/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.concurrent.*;
/** Signed peer-service and v2 renderer fixture; also used by distribution probes. */
public final class FixtureServicesPluginV2 implements PluginV2 {
    private PluginContextV2 context;
    @Override public CompletionStage<Void> activate(PluginContextV2 value, HostCapabilities capabilities) { context = value; return CompletableFuture.completedFuture(null); }
    @Override public PluginContributions contributions() { return new PluginContributions(List.of(new PluginContributions.Command("register", "Register", Set.of(PluginContributions.Location.MENU)), new PluginContributions.Command("peer", "Peer", Set.of(PluginContributions.Location.MENU)), new PluginContributions.Command("cycle", "Cycle", Set.of(PluginContributions.Location.MENU)), new PluginContributions.Command("http", "HTTP", Set.of(PluginContributions.Location.MENU)), new PluginContributions.Command("httpAllowed", "Allowed HTTP", Set.of(PluginContributions.Location.MENU)))); }
    @Override public PluginRenderers.Catalog renderers() { return new PluginRenderers.Catalog(List.of(new PluginRenderers.Provider("preview", "Preview", PluginRenderers.Kind.PREVIEW, 1))); }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        if (command.id().equals("register")) return context.registerServices(new PluginExternalServices.Registration(command.documentId(), Set.of("echo", "cycle")));
        if (command.id().equals("httpAllowed")) return context.readDocument(command.documentId())
                .thenCompose(document -> context.http(new PluginExternalServices.HttpRequest(command.documentId(), document.text(), "GET", "", "")))
                .handle((value, failure) -> failure == null ? value.status() + ":" + value.data() : "denied")
                .thenCompose(value -> publish(command.documentId(), value));
        if (command.id().equals("http")) return context.http(new PluginExternalServices.HttpRequest(command.documentId(), "https://example.invalid/denied", "GET", "", ""))
                .handle((value, failure) -> failure == null ? "unexpected" : "denied").thenCompose(value -> publish(command.documentId(), value));
        return context.callService(new PluginExternalServices.Call(command.documentId(), "peer.plugin", command.id().equals("cycle") ? "cycle" : "echo", Map.of("key", "Value")))
                .thenCompose(reply -> publish(command.documentId(), reply.values().get("key")));
    }
    private CompletionStage<Void> publish(String id, String text) { return context.publishView(new PluginView(id, 1, List.of(), List.of(new PluginView.Panel("Reply", text)))); }
    @Override public CompletionStage<PluginExternalServices.Reply> onServiceCall(PluginExternalServices.Invocation request) {
        if (request.serviceId().equals("cycle")) return context.callService(new PluginExternalServices.Call(request.documentId(), request.callerPluginId(), "echo", request.values()))
                .handle((reply, failure) -> new PluginExternalServices.Reply(Map.of("key", failure == null ? "unexpected" : "cycle denied")));
        return CompletableFuture.completedFuture(new PluginExternalServices.Reply(Map.of("key", request.callerPluginId() + ":" + request.values().get("key"))));
    }
    @Override public CompletionStage<PluginRenderersV2.Result> renderV2(PluginRenderersV2.Request request) {
        var run = new PluginRenderersV2.Run(request.source(), false, false, false, true, false, "https://example.org");
        return CompletableFuture.completedFuture(new PluginRenderersV2.Result(true, List.of(new PluginRenderersV2.Block(PluginRenderersV2.Kind.QUOTE, 0, 1, false, "", "", List.of(run), List.of()))));
    }
    @Override public void close() { }
}
