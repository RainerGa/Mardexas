/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginV2ContractTest {
    @Test void legacyCommandContributionsRespectIdentityAndDefaultSettings() {
        var command = new PluginContributions.Command("open", "Open", Set.of(PluginContributions.Location.MENU));
        var contributions = new PluginContributions(List.of(command), List.of(), null);
        assertEquals(new PluginContributions(List.of(command)), contributions);
        assertThrows(IllegalArgumentException.class, () -> new PluginContributions(List.of(command, command)));
        assertThrows(IllegalArgumentException.class, () -> new PluginContributions(java.util.Collections.nCopies(33, command)));
        for (String title : List.of(" ", "title\n", "title\u202e", "x".repeat(129))) {
            assertThrows(IllegalArgumentException.class, () -> new PluginContributions.Command("open", title, Set.of()));
        }
        assertEquals("doc", new PluginCommand("open", "doc").documentId());
        assertThrows(IllegalArgumentException.class, () -> new PluginCommand("1open", "doc"));
        assertThrows(IllegalArgumentException.class, () -> new PluginCommand("open", " "));
        assertTrue(new DocumentEvent("doc", 0, DocumentEvent.Kind.OPENED, true).readOnly());
        assertThrows(IllegalArgumentException.class, () -> new DocumentEvent("doc\n", 0, DocumentEvent.Kind.CHANGED, false));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEvent("doc", -1, DocumentEvent.Kind.CHANGED, false));
    }

    @Test void sessionValuesAreRevisionBoundAndPreserveUnicode() {
        var data = new PluginSessionData("chat.1", 4, "Grüße 😀");
        var gson = new com.google.gson.Gson();
        assertEquals(data, gson.fromJson(gson.toJson(data), PluginSessionData.class));
        assertThrows(IllegalArgumentException.class, () -> new PluginSessionData("bad key", 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginSessionData("key", -1, ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginSessionData("key", 0, null));
        assertThrows(IllegalArgumentException.class, () -> new PluginSessionData("key", 0, "x".repeat(2000001)));
        assertThrows(IllegalArgumentException.class, () -> new PluginSessionData("key", 0, "\ud800"));
    }

    @Test void unimplementedHostServicesFailAsynchronouslyAndRangeReadsUseTheSnapshot() {
        var host = new PluginContextV2() {
            @Override public HostCapabilities capabilities() {
                return new HostCapabilities(2, 1, Set.of("document.read"), JsonFrames.MAX_BYTES);
            }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.completedFuture(new DocumentSnapshot(id, 4, "a😀b", true));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                return CompletableFuture.failedFuture(new UnsupportedOperationException());
            }
        };
        var slice = host.readDocumentRange("doc", 1, 3).toCompletableFuture().join();
        assertEquals("😀", slice.text());
        assertEquals(4, slice.revision());
        assertTrue(slice.readOnly());
        for (int end : List.of(0, 2, DocumentSlice.MAX_TEXT_LENGTH + 2)) {
            var failure = assertThrows(CompletionException.class, () -> host.readDocumentRange("doc", 1, end).toCompletableFuture().join());
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        }
        var query = new DocumentModelV2.Query("doc", 4);
        var http = new PluginExternalServices.AsyncHttpRequest("doc", "req", "AQ==");
        assertUnavailable(host.readExportSource(null), host.writeExportChunk(null), host.readExportResource(null),
                host.readSettings(), host.writeSettings(null), host.readDocumentCaret("doc"), host.publishView(null),
                host.applyFormatting(null), host.applyParagraphFormatting(null), host.readTable(null), host.readRichTable(null),
                host.readObjects(null), host.readStructure(null), host.applyTableEdit(null), host.applyLinks(null),
                host.applyImageEdit(null), host.applyBlockEdit(null), host.executeDocumentCommand(null));
        assertUnavailable(host.readDocumentModel(query), host.importDocumentModel(null), host.readFields(query),
                host.editField(null), host.readLayout(query), host.editLayout(null), host.readMetadata(query),
                host.editMetadata(null), host.readAnnotations(query), host.editAnnotations(null), host.uploadImage(null));
        assertUnavailable(host.showInteractivePreview(null), host.publishUiView(null), host.showDialog(null),
                host.replaceOverlays(null), host.replaceWidgets(null), host.replaceFoldRanges(null), host.registerHooks(null),
                host.readSession("key"), host.writeSession(new PluginSessionData("key", 0, "")));
        assertUnavailable(host.workspace(null), host.automateWorkspace(null), host.executeHostCommand(null),
                host.httpConfiguration("doc"), host.httpConfigurationDetails("doc"), host.submitHttp(http),
                host.submitConfiguredHttp(new PluginExternalServices.ConfiguredHttpRequest(http, "generation")),
                host.cancelHttp(new PluginExternalServices.HttpCancellation("doc", "req")), host.http(null),
                host.registerServices(null), host.callService(null));
    }

    private static void assertUnavailable(CompletionStage<?>... stages) {
        for (var stage : stages) {
            var failure = assertThrows(CompletionException.class, () -> stage.toCompletableFuture().join());
            assertInstanceOf(UnsupportedOperationException.class, failure.getCause());
        }
    }

    @Test void pluginDefaultsRejectLegacyActivationAndDeclineUnsupportedCallbacks() {
        try (var plugin = new PluginV2() {
            @Override public CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities capabilities) {
                return CompletableFuture.completedFuture(null);
            }
            @Override public void close() { }
        }) {
            assertUnavailable(plugin.activate(null), plugin.execute(new PluginCommand("open", "doc")),
                    plugin.convertFile(null), plugin.convertBinaryFile(null), plugin.exportModel(null),
                    plugin.exportFieldModel(null), plugin.exportResources(null), plugin.exportStream(null),
                    plugin.exportSource(null), plugin.onServiceCall(null));
            assertTrue(plugin.contributions().commands().isEmpty());
            assertTrue(plugin.fileFormats().formats().isEmpty());
            assertTrue(plugin.renderers().providers().isEmpty());
            var render = new PluginRenderers.Request("doc", 1, "provider", PluginRenderers.Kind.PREVIEW, "text");
            assertEquals(new PluginRenderers.Result(false, List.of()), plugin.render(render).toCompletableFuture().join());
            assertEquals(new PluginDocument.Result(false, null), plugin.renderDocument(render).toCompletableFuture().join());
            var request = new PluginRenderersV2.Request("doc", 1, "provider", PluginRenderers.Kind.PREVIEW, "text");
            assertEquals(new PluginRenderersV2.Result(false, List.of()), plugin.renderV2(request).toCompletableFuture().join());
            var field = new DocumentModelV2.Field(0, "VARIABLE", "name", "", "", "value", "", "", "");
            assertEquals("value", plugin.onFieldRefresh(field).toCompletableFuture().join());
            var hook = new EditorHooks.Request("doc", 1, "key", "TAB", 1, "text");
            assertEquals(EditorHooks.Result.declined(), plugin.onEditorHook(hook).toCompletableFuture().join());
            assertNull(plugin.onDocumentEvent(new DocumentEvent("doc", 1, DocumentEvent.Kind.OPENED, false)).toCompletableFuture().join());
            assertNull(plugin.onDocumentEventV2(new DocumentEventV2("doc", 1, DocumentEventV2.Kind.OPENED, List.of(), 0, 0, 0)).toCompletableFuture().join());
            assertNull(plugin.onShowView("doc").toCompletableFuture().join());
            assertNull(plugin.onWidgetAction(new WidgetActionEvent("doc", 1, "widget", true)).toCompletableFuture().join());
            assertNull(plugin.onUiEvent(new UiEvent("doc", "view", "button", "click", Map.of())).toCompletableFuture().join());
            assertNull(plugin.onHttpResult(new PluginExternalServices.AsyncHttpResult("doc", "req", null, "error")).toCompletableFuture().join());
        }
    }

    @Test void datePickerAcceptsEmptyOrValidIsoDatesOnly() {
        assertTrue(PluginApi.supports(2, 4));
        for (String date : java.util.List.of("", "2028-02-29")) {
            assertEquals(date, UiNode.leaf("due", UiNode.Kind.DATE_PICKER, "Date", date).value());
        }
        for (String date : java.util.List.of("2027-02-29", "28.02.2027", "+12000-01-01")) {
            assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("due", UiNode.Kind.DATE_PICKER, "Date", date));
        }
    }

    private static final String METADATA = """
            {"id":"example.tools","version":"1","apiVersion":2,"publisher":"test",
             "entryPoint":"example.Tools","permissions":["document.read"],
             "optionalPermissions":["views","settings"]}
            """;

    private static PluginPackageMetadata parse(String json) throws IOException {
        return PluginPackages.readMetadata(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test void independentV2SurfaceBaselineFreezesRecordPatternsAndEntryPoint() throws Exception {
        try (var input = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/compatibility/api-v2-baseline.txt"));
                var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line : reader.lines().filter(value -> !value.isBlank() && !value.startsWith("#")).toList()) {
                String[] parts = line.split("\\|", -1);
                var type = Class.forName(parts[0]);
                assertTrue(type.isRecord());
                assertEquals(parts[1], java.util.Arrays.stream(type.getRecordComponents())
                        .map(component -> component.getType().getTypeName() + " " + component.getName())
                        .collect(java.util.stream.Collectors.joining(",")));
            }
        }
        assertEquals(java.util.concurrent.CompletionStage.class,
                PluginV2.class.getMethod("activate", PluginContextV2.class, HostCapabilities.class).getReturnType());
        assertTrue(java.lang.reflect.Modifier.isAbstract(
                PluginV2.class.getMethod("activate", PluginContextV2.class, HostCapabilities.class).getModifiers()));
        assertTrue(PluginV2.class.getMethod("activate", PluginContext.class).isDefault());
        assertEquals(HostCapabilities.class, PluginContextV2.class.getMethod("capabilities").getReturnType());
    }

    @Test void versionTwoHasIndependentRevisionsAndPreservesLegacyConstants() throws Exception {
        assertEquals(1, PluginApi.VERSION);
        assertEquals(10, PluginApi.REVISION);
        assertEquals(Set.of(1, 2), PluginApi.SUPPORTED_VERSIONS);
        assertTrue(PluginApi.supports(2, 1));
        assertFalse(PluginApi.supports(2, 0));
        assertFalse(PluginApi.supports(2, PluginApi.V2_REVISION + 1));
        assertEquals(2, parse(METADATA).manifest().apiVersion());
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":1")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":3")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":2,\"minimumApiRevision\":" + (PluginApi.V2_REVISION + 1) + "")));
    }

    @Test void acceptsTaskContractAndReportsUnsupportedRevision() throws IOException {
        String metadata = METADATA.replace("\"apiVersion\":2", "\"apiVersion\":2,\"minimumApiRevision\":3");
        assertEquals(2, parse(metadata).manifest().apiVersion());
        int future = PluginApi.V2_REVISION + 1;
        var failure = assertThrows(PluginPackages.UnsupportedApiException.class,
                () -> parse(metadata.replace("\"minimumApiRevision\":3", "\"minimumApiRevision\":" + future)));
        assertEquals(2, failure.version());
        assertEquals(future, failure.revision());
    }

    @Test void networkDescriptionRequiresSignedRevisionAndNetworkPermission() throws Exception {
        String metadata = """
                {"id":"example.tools","version":"1","apiVersion":2,"minimumApiRevision":7,"publisher":"test",
                "entryPoint":"example.Tools","permissions":["net.http.async"],
                "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/api",
                "parameterLabel":"Service ID","parameterExample":"example-service"}}
                """;
        assertEquals(Set.of("net.http.async"), parse(metadata).manifest().permissions());
        assertThrows(IOException.class, () -> parse(metadata.replace("\"minimumApiRevision\":7", "\"minimumApiRevision\":6")));
        assertThrows(IOException.class, () -> parse(metadata.replace("net.http.async", "commands")));
        assertThrows(IOException.class, () -> parse(metadata.replace("parameterExample", "unknown")));
        assertThrows(IOException.class, () -> parse(metadata.replace("https://example.org/api", "file:///example")));
    }

    @Test void optionalPermissionsNeedBothPolicyAndHostConsent() throws Exception {
        var metadata = parse(METADATA);
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        var policy = new PluginPolicy(Map.of("test", key), Set.of("example.tools"), Set.of(), Set.of("document.read", "views"));
        assertEquals(Set.of("document.read", "views"), metadata.authorize(policy, Set.of("document.read", "views", "settings")).permissions());
        assertEquals(Set.of("document.read"), metadata.authorize(policy, Set.of("document.read")).permissions());
        assertThrows(SecurityException.class, () -> metadata.authorize(policy, Set.of("views")));
        assertEquals(Set.of("document.read"), metadata.manifest().permissions());
        assertEquals(Set.of("views", "settings"), metadata.optionalPermissions());
        assertThrows(UnsupportedOperationException.class, () -> metadata.optionalPermissions().clear());
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"views\",\"views\"")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"document.read\"")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"filesystem.all\"")));
    }

    @Test void optionalExportGrantsDependOnEveryApprovedPrerequisite() throws Exception {
        var manifest = parse(METADATA).manifest();
        var optional = Set.of("content.model", "content.fields", "content.resources", "file.export", "file.stream", "content.source", "views");
        var metadata = new PluginPackageMetadata(manifest, optional);
        var all = new java.util.HashSet<>(optional);
        all.add("document.read");
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        var policy = new PluginPolicy(Map.of("test", key), Set.of("example.tools"), Set.of(), all);
        assertEquals(all, metadata.authorize(policy, all).permissions());
        for (String missing : Set.of("content.model", "content.fields", "content.resources", "file.export", "file.stream")) {
            var allowed = new java.util.HashSet<>(all);
            allowed.remove(missing);
            var restricted = new PluginPolicy(policy.publishers(), policy.allowedIds(), Set.of(), allowed);
            var granted = metadata.authorize(policy, allowed).permissions();
            assertEquals(granted, metadata.authorize(restricted, all).permissions());
            assertFalse(granted.contains(missing));
            assertFalse(granted.contains("file.stream"));
            assertFalse(granted.contains("content.source"));
            assertEquals(allowed.containsAll(Set.of("content.model", "content.fields")), granted.contains("content.fields"));
            assertEquals(allowed.containsAll(Set.of("content.model", "content.fields", "content.resources")), granted.contains("content.resources"));
            assertTrue(granted.containsAll(Set.of("views", "document.read")));
        }
        var denied = new PluginPolicy(policy.publishers(), policy.allowedIds(), Set.of(), optional);
        assertThrows(SecurityException.class, () -> metadata.authorize(denied, all));
        assertThrows(IllegalArgumentException.class, () -> new PluginPackageMetadata(manifest, Set.of("document.read")));
        var legacy = new PluginManifest("example.tools", "1", 1, "test", "example.Tools", Set.of("document.read"));
        assertThrows(IllegalArgumentException.class, () -> new PluginPackageMetadata(legacy, Set.of("views")));
        assertEquals(legacy, new PluginPackageMetadata(legacy, Set.of()).authorize(policy, Set.of()));
    }

    @Test void v2InheritsAllV1RevisionTenServices() throws Exception {
        assertEquals(Set.of("document.caret.read"), parse(METADATA.replace("\"document.read\"", "\"document.caret.read\"")).manifest().permissions());
        var capabilities = new HostCapabilities(2, 1, Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        assertTrue(capabilities.supports("views"));
        assertFalse(capabilities.supports("settings"));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(1, 1, Set.of(), JsonFrames.MAX_BYTES));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(2, 1, Set.of("unknown"), JsonFrames.MAX_BYTES));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(2, 1, Set.of(), Integer.MAX_VALUE));
    }
}
