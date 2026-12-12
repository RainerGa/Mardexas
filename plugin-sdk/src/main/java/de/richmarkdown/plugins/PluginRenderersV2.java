/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.net.URI;
import java.util.*;

/** Rich, data-only v2 renderer contract. No HTML, CSS, executable nodes or implicit image references. */
public final class PluginRenderersV2 {
    private PluginRenderersV2() { }
    public enum Kind { PARAGRAPH, HEADING, BULLET, NUMBERED, CHECKBOX, QUOTE, CODE, RULE, FOOTNOTE, TABLE }
    public record Run(String text, boolean bold, boolean italic, boolean underline, boolean strikethrough, boolean code, String link) {
        public Run {
            V2Checks.text(text, 524288); V2Checks.text(link, 2048);
            if (text.indexOf('\u200b') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('\ufeff') >= 0 || text.indexOf('\ufffc') >= 0
                    || text.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) throw new IllegalArgumentException("Invalid literal run");
            if (!link.isEmpty()) {
                var uri = URI.create(link);
                if (!Set.of("https", "http", "mailto").contains(uri.getScheme()) || link.chars().anyMatch(c -> c <= 32)
                        || uri.getUserInfo() != null) throw new IllegalArgumentException("Invalid literal link");
            }
        }
    }
    /** level is heading/list depth, start the first ordered number. checked applies to CHECKBOX. */
    public record Block(Kind kind, int level, int start, boolean checked, String language, String footnoteId,
            List<Run> runs, List<List<List<Run>>> rows) {
        public Block {
            Objects.requireNonNull(kind); V2Checks.text(language, 64); V2Checks.text(footnoteId, 128);
            runs = List.copyOf(runs); rows = List.copyOf(rows.stream().map(row -> List.copyOf(row.stream().map(List::copyOf).toList())).toList());
            int columns = rows.isEmpty() ? 0 : rows.getFirst().size();
            if (level < 0 || level > 8 || kind == Kind.HEADING && (level < 1 || level > 6) || start < 1 || start > 1000000
                    || !language.matches("[A-Za-z0-9_+.-]{0,64}") || !footnoteId.matches("[A-Za-z0-9_.-]{0,128}")
                    || runs.size() > 1024 || rows.size() > 64 || rows.stream().anyMatch(row -> row.isEmpty() || row.size() > 64)
                    || !rows.isEmpty() && rows.stream().anyMatch(row -> row.size() != columns)
                    || kind == Kind.TABLE && (rows.isEmpty() || !runs.isEmpty()) || kind != Kind.TABLE && !rows.isEmpty()
                    || kind == Kind.TABLE && rows.stream().flatMap(List::stream).flatMap(List::stream).anyMatch(run -> run.text().contains("\n"))
                    || kind == Kind.RULE && !runs.isEmpty() || kind == Kind.FOOTNOTE && footnoteId.isEmpty()
                    || kind != Kind.CODE && runs.stream().anyMatch(run -> run.text().contains("\n"))) throw new IllegalArgumentException("Invalid rich block");
        }
    }
    public record Request(String documentId, long revision, String providerId, PluginRenderers.Kind kind, String source) {
        public Request {
            new DocumentModelV2.Query(documentId, revision); V2Checks.id(providerId); Objects.requireNonNull(kind); V2Checks.text(source, 524288);
            if (kind == PluginRenderers.Kind.PRINT) throw new IllegalArgumentException("No v2 print renderer");
        }
        public String requiredPermission() { return kind.permission() + ".v2"; }
    }
    public record Result(boolean handled, List<Block> blocks) {
        public Result {
            blocks = List.copyOf(blocks);
            if (blocks.size() > 1024 || !handled && !blocks.isEmpty()) throw new IllegalArgumentException("Block budget");
            long bytes = blocks.size(), count = 0, cells = 0;
            for (var block : blocks) {
                var all = new ArrayList<>(block.runs());
                for (var row : block.rows()) for (var cell : row) { cells++; all.addAll(cell); }
                count += all.size();
                for (var run : all) bytes += run.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + run.link().length();
            }
            if (bytes > 524288 || count > 4096 || cells > 4096) throw new IllegalArgumentException("Aggregate render budget");
        }
    }
    public record Preview(String documentId, long revision, String id, String title, UiNode root) {
        public Preview { new DocumentModelV2.Query(documentId, revision); V2Checks.id(id); V2Checks.text(title, 256); Objects.requireNonNull(root); new UiView(documentId, id, title, UiView.Dock.RIGHT, true, root, List.of(), List.of()); }
    }
}
