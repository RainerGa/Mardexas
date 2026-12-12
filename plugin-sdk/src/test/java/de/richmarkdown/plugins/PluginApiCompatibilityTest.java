/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginApiCompatibilityTest {
    private static final String ORIGINAL = """
            {"id":"example.tools","version":"1.0","apiVersion":1,
             "publisher":"example","entryPoint":"example.Tools","permissions":["commands"]}
            """.strip();

    @Test void originalConstructorAndSixFieldPackagesUseTheBaseline() throws Exception {
        var old = new PluginManifest("example.tools", "1.0", 1, "example", "example.Tools", Set.of("commands"));
        assertEquals(old, parse(ORIGINAL));
        assertEquals(old, parse(withRevision("1")));
        assertEquals(old, parse(withRevision(Integer.toString(PluginApi.REVISION))));
        assertEquals(PluginApi.VERSION, old.apiVersion());
        assertTrue(PluginApi.supports(old.apiVersion(), 1));
    }

    @Test void revisionsAreStrictRequiredCompatibilityRatherThanAdditionalGrants() throws Exception {
        for (String token : List.of("0", "-1", Integer.toString(PluginApi.REVISION + 1), "999999999", "1000000000", "1.0", "1e0", "\"1\"", "null", "true", "[]", "{}")) {
            assertThrows(IOException.class, () -> parse(withRevision(token)), token);
        }
        assertFalse(PluginApi.supports(PluginApi.VERSION, 0));
        assertFalse(PluginApi.supports(PluginApi.VERSION, PluginApi.REVISION + 1));
        assertFalse(PluginApi.supports(3, 1));
        assertThrows(IOException.class, () -> parse(withRevision("1").replace("\"commands\"", "\"host.unrestricted\"")));
        assertEquals(Set.of("commands"), parse(withRevision("1")).permissions());
    }

    @Test void optionalRevisionCannotMaskMissingDuplicateOrUnknownFields() {
        String current = withRevision("1");
        for (String required : List.of("\"id\":\"example.tools\",", "\"version\":\"1.0\",", "\"apiVersion\":1,",
                "\"publisher\":\"example\",", "\"entryPoint\":\"example.Tools\",", "\"permissions\":[\"commands\"],")) {
            assertNotEquals(current, current.replace(required, ""));
            assertThrows(IOException.class, () -> parse(current.replace(required, "")), required);
        }
        assertThrows(IOException.class, () -> parse(current.replace("\"minimumApiRevision\":1", "\"minimumApiRevision\":1,\"minimumApiRevision\":1")));
        assertThrows(IOException.class, () -> parse(current.replace("minimumApiRevision", "maximumApiRevision")));
        assertThrows(IOException.class, () -> parse(current.replace("\"apiVersion\":1", "\"apiVersion\":3")));
    }

    @Test void caretPermissionRequiresSignedRevisionNine() throws IOException {
        String revisionEight = withRevision("8").replace("commands", "document.caret.read");
        assertThrows(IOException.class, () -> parse(revisionEight));
        assertEquals(Set.of("document.caret.read"), parse(revisionEight.replace(":8}", ":9}")).permissions());
        assertThrows(IllegalArgumentException.class, () -> new DocumentCaret("doc", 0, -1));
    }

    @Test void sourcePermissionRequiresRevisionTenAndEveryExportGrant() throws IOException {
        var grants = List.of("file.export", "document.read", "content.model", "content.fields", "content.resources", "file.stream", "content.source");
        String permissions = new com.google.gson.Gson().toJson(grants);
        String current = withRevision("10").replace("[\"commands\"]", permissions);
        assertEquals(Set.copyOf(grants), parse(current).permissions());
        assertThrows(IOException.class, () -> parse(current.replace(":10}", ":9}")));
        for (String missing : grants.subList(0, grants.size() - 1)) {
            var reduced = new java.util.ArrayList<>(grants); reduced.remove(missing);
            assertThrows(IOException.class, () -> parse(current.replace(permissions, new com.google.gson.Gson().toJson(reduced))), missing);
        }
    }

    private static String withRevision(String token) {
        return ORIGINAL.substring(0, ORIGINAL.length() - 1) + ",\"minimumApiRevision\":" + token + "}";
    }

    private static PluginManifest parse(String json) throws IOException {
        return PluginPackages.readManifest(json.getBytes(StandardCharsets.UTF_8));
    }
}
