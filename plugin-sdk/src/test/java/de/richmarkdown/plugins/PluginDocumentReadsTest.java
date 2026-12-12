/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentReadsTest {
    @Test void v2CanReadOverOneMiBWhileLegacySnapshotBudgetIsUnchanged() {
        var snapshot = new DocumentSnapshot("doc", 7, "界😀".repeat(150_000), false);
        assertTrue(snapshot.text().getBytes(StandardCharsets.UTF_8).length > JsonFrames.MAX_BYTES);
        assertDoesNotThrow(() -> PluginDocumentReads.validate(snapshot, 2));
        assertThrows(IllegalArgumentException.class, () -> PluginDocumentReads.validate(snapshot, 1));
        assertDoesNotThrow(() -> PluginDocumentReads.validate(new DocumentSnapshot("doc", 0,
                "x".repeat(DocumentSlice.MAX_TEXT_LENGTH), true), 1));
    }

    @Test void budgetsAndUnicodeAreCheckedBeforeSerialization() {
        String text = "\u0001".repeat(PluginDocumentReads.V2_MAX_TEXT_LENGTH);
        var maximum = new DocumentSnapshot("doc", 0, text, true);
        assertDoesNotThrow(() -> PluginDocumentReads.validate(maximum, 2));
        assertTrue(new com.google.gson.Gson().toJson(maximum).getBytes(StandardCharsets.UTF_8).length
                < ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        assertThrows(IllegalArgumentException.class, () -> PluginDocumentReads.validate(
                new DocumentSnapshot("doc", 0, text + "x", true), 2));
        assertThrows(IllegalArgumentException.class, () -> PluginDocumentReads.validate(
                new DocumentSnapshot("doc", 0, "\ud800", true), 2));
        assertThrows(IllegalArgumentException.class, () -> PluginDocumentReads.validate(
                new DocumentSnapshot("x".repeat(129), 0, "", true), 2));
        assertThrows(IllegalArgumentException.class, () -> PluginDocumentReads.validate(maximum, 3));
    }
}
