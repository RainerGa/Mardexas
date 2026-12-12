/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChunkedJsonFramesTest {
    private static final int BUDGET = ChunkedJsonFrames.MAX_MESSAGE_BYTES;

    private static JsonObject message(String text) {
        var message = new JsonObject(); message.addProperty("text", text); return message;
    }

    @Test void physicalFramesStayBoundedAndUnicodeSurvivesSplitByteSequences() throws Exception {
        var message = message("a😀漢字\n".repeat(150_000));
        var output = new ByteArrayOutputStream();
        ChunkedJsonFrames.write(output, message, BUDGET);
        int frames = 0;
        var input = new ByteArrayInputStream(output.toByteArray());
        while (JsonFrames.read(input) != null) frames++;
        assertTrue(frames > 1);
        input = new ByteArrayInputStream(output.toByteArray());
        assertEquals(message, ChunkedJsonFrames.read(input, BUDGET));
        assertNull(ChunkedJsonFrames.read(input, BUDGET));
    }

    @Test void smallMessagesRetainPhysicalProtocolAndCleanEof() throws Exception {
        var output = new ByteArrayOutputStream();
        ChunkedJsonFrames.write(output, message("small"), BUDGET);
        assertEquals(message("small"), JsonFrames.read(new ByteArrayInputStream(output.toByteArray())));
        assertNull(ChunkedJsonFrames.read(new ByteArrayInputStream(new byte[0]), BUDGET));
    }

    @Test void rejectsOversizeBeforeWritingAndRejectsTruncationOrWrongBudget() throws Exception {
        var output = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> ChunkedJsonFrames.write(output, message("x".repeat(BUDGET)), BUDGET));
        assertEquals(0, output.size());
        ChunkedJsonFrames.write(output, message("x".repeat(JsonFrames.MAX_BYTES + 1)), BUDGET);
        byte[] bytes = output.toByteArray();
        assertThrows(IOException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(Arrays.copyOf(bytes, bytes.length - 1)), BUDGET));
        assertThrows(IOException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(bytes), JsonFrames.MAX_BYTES));
    }

    @Test void rejectsEnvelopeAttacksAndPreservesStrictJsonValidation() throws Exception {
        for (String attack : new String[]{
                "{\"$mardexasChunk\":0,\"length\":2147483647,\"data\":\"\"}",
                "{\"$mardexasChunk\":1,\"length\":1048577,\"data\":\"\"}",
                "{\"$mardexasChunk\":0,\"length\":1048577,\"data\":\"\",\"extra\":true}",
                "{\"$mardexasChunk\":0,\"length\":\"1048577\",\"data\":\"\"}"}) {
            var output = new ByteArrayOutputStream();
            var object = com.google.gson.JsonParser.parseString(attack);
            JsonFrames.write(output, object);
            assertThrows(IOException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(output.toByteArray()), BUDGET));
            assertThrows(IOException.class, () -> ChunkedJsonFrames.write(new ByteArrayOutputStream(), object, BUDGET));
        }
    }
}
