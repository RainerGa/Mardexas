/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

/** Validates the small MPX ZIP envelope before any decompression; never extracts paths. */
final class PluginArchive {
    static final int MAX_PUBLIC_KEY_BYTES = 4096;
    private static final long LOCAL = 0x04034b50L;
    private static final long CENTRAL = 0x02014b50L;
    private static final long END = 0x06054b50L;
    private static final long DESCRIPTOR = 0x08074b50L;

    record Entry(String name, int offset, int flags, int method, long crc, int compressed, int size) { }

    private PluginArchive() { }

    static int limit(String name) throws IOException {
        return switch (name) {
            case "manifest.json" -> 65536;
            case "plugin.jar" -> 16 * 1024 * 1024;
            case "signature.ed25519" -> 64;
            case "publisher-public.der" -> MAX_PUBLIC_KEY_BYTES;
            default -> throw invalid();
        };
    }

    static Map<String, Entry> inspect(byte[] bytes) throws IOException {
        // Comments are permitted, but there must be exactly one possible terminal EOCD.
        int end = -1;
        for (int p = bytes.length - 22; p >= Math.max(0, bytes.length - 65557); p--) {
            if (u32(bytes, p) == END && p + 22 + u16(bytes, p + 20) == bytes.length) {
                if (end != -1) throw invalid();
                end = p;
            }
        }
        if (end < 0 || u16(bytes, end + 4) != 0 || u16(bytes, end + 6) != 0) throw invalid();
        int count = u16(bytes, end + 10);
        if ((count != 3 && count != 4) || u16(bytes, end + 8) != count) throw invalid();
        long directorySize = u32(bytes, end + 12);
        long directoryOffset = u32(bytes, end + 16);
        if (directoryOffset + directorySize != end) throw invalid();
        int directory = (int) directoryOffset; // bounded by end above
        int p = directory;
        var entries = new HashMap<String, Entry>();
        var ordered = new ArrayList<Entry>();
        for (int i = 0; i < count; i++) {
            require(bytes, p, 46, end);
            if (u32(bytes, p) != CENTRAL) throw invalid();
            int version = u16(bytes, p + 6);
            int flags = u16(bytes, p + 8);
            int method = u16(bytes, p + 10);
            if (version < 10 || version > 20 || (method != 0 && method != 8)
                    || (flags & ~0x080e) != 0 || (method == 0 && (flags & 14) != 0)
                    || u16(bytes, p + 34) != 0) throw invalid();
            long attributes = u32(bytes, p + 38);
            int fileType = (int) (attributes >>> 16) & 0170000;
            if ((attributes & 0x10) != 0 || (fileType != 0 && fileType != 0100000)) throw invalid();
            int nameLength = u16(bytes, p + 28);
            int extraLength = u16(bytes, p + 30);
            int commentLength = u16(bytes, p + 32);
            require(bytes, p + 46, nameLength + extraLength + commentLength, end);
            String name = new String(bytes, p + 46, nameLength, StandardCharsets.US_ASCII);
            int maximum = limit(name); // exact ASCII allowlist, including length
            long size = u32(bytes, p + 24);
            long compressed = u32(bytes, p + 20);
            long offset = u32(bytes, p + 42);
            if (size > maximum || compressed > directory || offset >= directory
                    || (method == 0 && compressed != size)
                    || (name.equals("signature.ed25519") && size != 64)) throw invalid();
            extras(bytes, p + 46 + nameLength, extraLength);
            var entry = new Entry(name, (int) offset, flags, method, u32(bytes, p + 16),
                    (int) compressed, (int) size);
            if (entries.putIfAbsent(name, entry) != null) throw invalid();
            ordered.add(entry);
            validateLocal(bytes, entry, version, u32(bytes, p + 12), directory);
            p += 46 + nameLength + extraLength + commentLength;
        }
        if (p != end) throw invalid();
        ordered.sort(Comparator.comparingInt(Entry::offset));
        if (ordered.getFirst().offset() != 0) throw invalid(); // no executable prefix / self-extractor
        for (int i = 0; i < ordered.size(); i++) {
            Entry entry = ordered.get(i);
            int data = entry.offset() + 30 + u16(bytes, entry.offset() + 26) + u16(bytes, entry.offset() + 28);
            int next = i + 1 < ordered.size() ? ordered.get(i + 1).offset() : directory;
            long dataEnd = (long) data + entry.compressed();
            if (dataEnd > next) throw invalid(); // overlap, including aliased local records
            int gap = (int) (next - dataEnd);
            if ((entry.flags() & 8) == 0) {
                if (gap != 0) throw invalid();
            } else {
                int descriptor = (int) dataEnd;
                if (gap == 16) {
                    if (u32(bytes, descriptor) != DESCRIPTOR) throw invalid();
                    descriptor += 4;
                } else if (gap != 12) throw invalid();
                if (u32(bytes, descriptor) != entry.crc() || u32(bytes, descriptor + 4) != entry.compressed()
                        || u32(bytes, descriptor + 8) != entry.size()) throw invalid();
            }
        }
        return Map.copyOf(entries);
    }

    private static void validateLocal(byte[] bytes, Entry entry, int version, long timestamp, int directory)
            throws IOException {
        int p = entry.offset();
        require(bytes, p, 30, directory);
        if (u32(bytes, p) != LOCAL || u16(bytes, p + 4) != version || u16(bytes, p + 6) != entry.flags()
                || u16(bytes, p + 8) != entry.method() || u32(bytes, p + 10) != timestamp) throw invalid();
        int nameLength = u16(bytes, p + 26);
        int extraLength = u16(bytes, p + 28);
        require(bytes, p + 30, nameLength + extraLength, directory);
        if (!entry.name().equals(new String(bytes, p + 30, nameLength, StandardCharsets.US_ASCII))) throw invalid();
        extras(bytes, p + 30 + nameLength, extraLength);
        boolean descriptor = (entry.flags() & 8) != 0;
        long[] actual = {u32(bytes, p + 14), u32(bytes, p + 18), u32(bytes, p + 22)};
        long[] expected = {entry.crc(), entry.compressed(), entry.size()};
        for (int i = 0; i < actual.length; i++) {
            if (actual[i] != expected[i] && !(descriptor && actual[i] == 0)) throw invalid();
        }
    }

    private static void extras(byte[] bytes, int p, int length) throws IOException {
        int end = p + length;
        while (p < end) {
            require(bytes, p, 4, end);
            int tag = u16(bytes, p);
            int size = u16(bytes, p + 2);
            require(bytes, p + 4, size, end);
            // ZIP64, alternative Unicode names/comments and encryption metadata are outside MPX.
            if (tag == 1 || tag == 0x7075 || tag == 0x6375 || tag == 0x0017 || tag == 0x9901) throw invalid();
            p += 4 + size;
        }
    }

    private static int u16(byte[] bytes, int p) throws IOException {
        require(bytes, p, 2, bytes.length);
        return (bytes[p] & 255) | (bytes[p + 1] & 255) << 8;
    }

    private static long u32(byte[] bytes, int p) throws IOException {
        return Integer.toUnsignedLong(u16(bytes, p) | u16(bytes, p + 2) << 16);
    }

    private static void require(byte[] bytes, int p, int length, int end) throws IOException {
        if (p < 0 || length < 0 || end > bytes.length || p > end - length) throw invalid();
    }

    private static IOException invalid() { return new IOException("Invalid or unsupported MPX ZIP envelope"); }
}
