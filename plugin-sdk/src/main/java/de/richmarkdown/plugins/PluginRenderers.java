/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/** Bounded data-only Markdown, preview and print providers (API revision 3). */
public final class PluginRenderers {
    /** Maximum UTF-8 bytes of source or combined rendered text. */
    public static final int MAX_BYTES = 64 * 1024;

    /** Independently granted rendering services; none can initiate file I/O or printing. */
    public enum Kind {
        /** Replaces the document with host-rendered content after an explicit host action. */
        MARKDOWN,
        /** Produces a separate, read-only host preview. */
        PREVIEW,
        /** Produces a copy for a host-owned print action. */
        PRINT;
        /** Signed and document-specific permission required for this service. */
        public String permission() { return name().toLowerCase(java.util.Locale.ROOT) + ".render"; }
    }

    /** Priority is descending; hosts break ties by verified plugin ID then provider ID. */
    public record Provider(String id, String title, Kind kind, int priority) {
        /** Validates literal labels, provider identity and bounded priority. */
        public Provider {
            identifier(id); Objects.requireNonNull(kind); text(title);
            if (title.isBlank() || title.length() > 80 || priority < -100 || priority > 100
                    || title.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
                throw new IllegalArgumentException("Invalid renderer provider");
            }
        }
    }

    /** Immutable declarations obtained once during activation, separately from old contribution records. */
    public record Catalog(List<Provider> providers) {
        /** Limits each plugin to sixteen uniquely identified providers. */
        public Catalog {
            providers = List.copyOf(providers);
            if (providers.size() > 16 || providers.stream().map(Provider::id).distinct().count() != providers.size()) {
                throw new IllegalArgumentException("Invalid renderer catalog");
            }
        }
    }

    /** Source is Markdown serialized by the host; paths are never execution instructions. */
    public record Request(String documentId, long revision, String providerId, Kind kind, String source) {
        /** Binds a bounded request to an exact document revision. */
        public Request {
            Objects.requireNonNull(documentId); Objects.requireNonNull(kind); identifier(providerId); text(source);
            TextEdit.requireUnicode(documentId);
            if (documentId.isBlank() || documentId.length() > 128 || revision < 0) {
                throw new IllegalArgumentException("Invalid render scope");
            }
        }
    }

    /** Literal text with a fixed set of formatting flags, never markup or CSS. */
    public record Run(String text, boolean bold, boolean italic, boolean underline, boolean code) {
        /** Paragraph boundaries belong to blocks; atomic object markers are forbidden. */
        public Run {
            PluginRenderers.text(text);
            if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0
                    || text.indexOf('\ufeff') >= 0 || text.indexOf('\ufffc') >= 0
                    || text.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\t')) {
                throw new IllegalArgumentException("Invalid literal render run");
            }
        }
    }

    /** One paragraph with heading level zero (body) through six. Empty paragraphs are supported. */
    public record Block(int heading, List<Run> runs) {
        /** Copies up to 128 inline runs. */
        public Block {
            runs = List.copyOf(runs);
            if (heading < 0 || heading > 6 || runs.size() > 128) throw new IllegalArgumentException("Invalid render block");
        }
    }

    /** A declined result triggers the next provider. A handled empty result is a valid empty document. */
    public record Result(boolean handled, List<Block> blocks) {
        /** Limits aggregate paragraphs, runs and UTF-8 bytes before any host rendering. */
        public Result {
            blocks = List.copyOf(blocks);
            if (blocks.size() > 256 || (!handled && !blocks.isEmpty())) throw new IllegalArgumentException("Invalid render result");
            int bytes = Math.max(0, blocks.size() - 1), runs = 0;
            for (var block : blocks) {
                runs += block.runs().size();
                if (runs > 1024) throw new IllegalArgumentException("Render result exceeds run budget");
                for (var run : block.runs()) {
                    bytes += run.text().getBytes(StandardCharsets.UTF_8).length;
                    if (bytes > MAX_BYTES) throw new IllegalArgumentException("Render result exceeds text budget");
                }
            }
            if (runs > 1024 || bytes > MAX_BYTES) throw new IllegalArgumentException("Render result exceeds budget");
        }
    }

    private static void identifier(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9.-]{0,63}")) throw new IllegalArgumentException("Invalid renderer ID");
    }
    private static void text(String text) {
        Objects.requireNonNull(text);
        if (text.length() > MAX_BYTES) throw new IllegalArgumentException("Render text exceeds budget");
        TextEdit.requireUnicode(text);
        if (text.indexOf('\0') >= 0 || text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Invalid render text");
        }
    }
    private PluginRenderers() { }
}
