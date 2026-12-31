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

    @Test void physicalFramesPreserveJsonTypesAndRejectInvalidTopLevelValues() throws Exception {
        var original = com.google.gson.JsonParser.parseString("{\"values\":[null,true,false,42.5,\"text\"]}");
        var output = new ByteArrayOutputStream();
        JsonFrames.write(output, original);
        assertEquals(original, JsonFrames.read(new ByteArrayInputStream(output.toByteArray())));
        assertThrows(IOException.class, () -> JsonFrames.write(output, null));
        assertThrows(IOException.class, () -> JsonFrames.write(output, original.getAsJsonObject().get("values")));
        assertThrows(IOException.class, () -> JsonFrames.write(output, message("x".repeat(JsonFrames.MAX_BYTES))));
        for (String invalid : java.util.List.of("[]", "{}{}", "{\"nested\":{\"x\":1,\"x\":2}}")) {
            assertThrows(IOException.class, () -> JsonFrames.decode(invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
    }

    @Test void logicalMessagesRejectTruncationAtTheFrameBoundaryAndNestedEnvelopes() throws Exception {
        var output = new ByteArrayOutputStream();
        ChunkedJsonFrames.write(output, message("x".repeat(JsonFrames.MAX_BYTES)), BUDGET);
        var input = new ByteArrayInputStream(output.toByteArray());
        var first = JsonFrames.read(input).getAsJsonObject();
        var single = new ByteArrayOutputStream();
        JsonFrames.write(single, first);
        assertThrows(java.io.EOFException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(single.toByteArray()), BUDGET));
        first.addProperty("data", "!" + first.get("data").getAsString().substring(1));
        single.reset();
        JsonFrames.write(single, first);
        assertThrows(IOException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(single.toByteArray()), BUDGET));
        var nested = new ByteArrayOutputStream();
        input = new ByteArrayInputStream(output.toByteArray());
        for (var frame = JsonFrames.read(input); frame != null; frame = JsonFrames.read(input)) {
            var chunk = frame.getAsJsonObject();
            if (chunk.get("$mardexasChunk").getAsInt() == 0) {
                var bytes = java.util.Base64.getDecoder().decode(chunk.get("data").getAsString());
                byte[] prefix = "{\"$mardexasChunk\":0,\"text\":\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                System.arraycopy(prefix, 0, bytes, 0, prefix.length);
                chunk.addProperty("data", java.util.Base64.getEncoder().encodeToString(bytes));
            }
            JsonFrames.write(nested, chunk);
        }
        assertThrows(IOException.class, () -> ChunkedJsonFrames.read(new ByteArrayInputStream(nested.toByteArray()), BUDGET));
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
