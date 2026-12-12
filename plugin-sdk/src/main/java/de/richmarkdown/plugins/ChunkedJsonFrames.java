/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;

/** v2 logical messages carried by bounded v1 physical frames. One owner per direction. */
public final class ChunkedJsonFrames {
    /** Hard allocation ceiling independent of permissions and untrusted length fields. */
    public static final int MAX_MESSAGE_BYTES = 4 * 1024 * 1024;
    private static final int CHUNK_BYTES = 192 * 1024;
    private static final String MARKER = "$mardexasChunk";

    private ChunkedJsonFrames() { }

    /** Writes a logical message, transparently chunking above the physical frame limit. */
    public static void write(OutputStream output, JsonElement message, int budget) throws IOException {
        checkBudget(budget);
        if (message == null || !message.isJsonObject() || message.getAsJsonObject().has(MARKER)) {
            throw new IOException("Invalid logical message");
        }
        byte[] bytes = message.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > budget) throw new IOException("Logical message budget exceeded");
        if (bytes.length <= JsonFrames.MAX_BYTES) {
            JsonFrames.write(output, message);
            return;
        }
        for (int offset = 0; offset < bytes.length; offset += CHUNK_BYTES) {
            var chunk = new JsonObject();
            chunk.addProperty(MARKER, offset);
            chunk.addProperty("length", bytes.length);
            chunk.addProperty("data", Base64.getEncoder().encodeToString(
                    java.util.Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + CHUNK_BYTES))));
            JsonFrames.write(output, chunk);
        }
    }

    /** Reassembles contiguous chunks, rejecting truncation, reordering and allocation attacks. */
    public static JsonElement read(InputStream input, int budget) throws IOException {
        checkBudget(budget);
        JsonElement first = JsonFrames.read(input);
        if (first == null || !first.getAsJsonObject().has(MARKER)) return first;
        try {
            var chunk = first.getAsJsonObject();
            int length = integer(chunk.get("length"));
            if (length <= JsonFrames.MAX_BYTES || length > budget) throw new IOException("Invalid logical length");
            byte[] bytes = new byte[length];
            int offset = 0;
            while (true) {
                if (!chunk.keySet().equals(Set.of(MARKER, "length", "data"))
                        || integer(chunk.get(MARKER)) != offset || integer(chunk.get("length")) != length) {
                    throw new IOException("Invalid chunk sequence");
                }
                JsonElement encoded = chunk.get("data");
                int expected = Math.min(CHUNK_BYTES, length - offset);
                if (encoded == null || !encoded.isJsonPrimitive() || !encoded.getAsJsonPrimitive().isString()
                        || encoded.getAsString().length() != 4 * ((expected + 2) / 3)) {
                    throw new IOException("Invalid chunk data");
                }
                byte[] part = Base64.getDecoder().decode(encoded.getAsString());
                if (part.length != expected || !Base64.getEncoder().encodeToString(part).equals(encoded.getAsString())) {
                    throw new IOException("Invalid chunk encoding");
                }
                System.arraycopy(part, 0, bytes, offset, part.length);
                offset += part.length;
                if (offset == length) break;
                JsonElement next = JsonFrames.read(input);
                if (next == null) throw new EOFException("Truncated logical message");
                chunk = next.getAsJsonObject();
            }
            JsonElement message = JsonFrames.decode(bytes);
            if (message.getAsJsonObject().has(MARKER)) throw new IOException("Nested chunk envelope");
            return message;
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid chunk envelope", invalid);
        }
    }

    private static int integer(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("0|[1-9][0-9]{0,7}")) throw new IOException("Invalid chunk integer");
        return value.getAsInt();
    }

    private static void checkBudget(int budget) {
        if (budget < JsonFrames.MAX_BYTES || budget > MAX_MESSAGE_BYTES) throw new IllegalArgumentException("Invalid message budget");
    }
}
