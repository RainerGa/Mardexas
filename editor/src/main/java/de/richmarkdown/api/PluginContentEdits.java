/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentBlockEdit;
import de.richmarkdown.plugins.DocumentImageEdit;
import de.richmarkdown.plugins.DocumentLinks;
import de.richmarkdown.plugins.DocumentEdit;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

/** Pure bounded content preparation. No plugin-supplied resource URL is loaded or decoded. */
final class PluginContentEdits {
    private PluginContentEdits() { }

    static Document links(Document source, DocumentLinks request) {
        EditorPluginSession.validateAtomicBoundaries(source, request.boundaryEdit());
        var runs = new ArrayList<DecorationModel>();
        int index = 0;
        for (var run : source.getDecorations()) {
            int position = run.getStart(), end = position + run.getLength();
            if (position == end) { runs.add(run); continue; }
            while (position < end) {
                while (index < request.spans().size() && request.spans().get(index).end() <= position) index++;
                var span = index < request.spans().size() ? request.spans().get(index) : null;
                boolean selected = span != null && span.start() <= position;
                int next = span == null ? end : Math.min(end, selected ? span.end() : span.start());
                Decoration decoration = run.getDecoration();
                if (selected) {
                    if (decoration instanceof TextDecoration text) decoration = TextDecoration.builder().fromDecoration(text).url(span.target()).build();
                    else if (decoration instanceof ImageDecoration image) decoration = new ImageDecoration(image.getUrl(), image.getWidth(), image.getHeight(), span.target().isEmpty() ? null : span.target());
                    else throw new IllegalArgumentException("Unsupported link object");
                }
                runs.add(new DecorationModel(position, next - position, decoration, run.getParagraphDecoration()));
                position = next;
            }
        }
        return new Document(source.getText(), List.copyOf(runs), source.getCaretPosition(), source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }

    static Document image(Document source, DocumentImageEdit edit) {
        EditorPluginSession.validateAtomicBoundaries(source, edit.boundaryEdit());
        var target = source.getDecorations().stream().filter(run ->
                run.getStart() == edit.start() && run.getStart() + run.getLength() == edit.end()
                        && run.getLength() > 0 && run.getDecoration() instanceof ImageDecoration).findFirst().orElse(null);
        if (edit.start() != edit.end() && target == null) {
            throw new IllegalArgumentException("Range must identify exactly one image");
        }
        Document insertion;
        if (edit.image() == null) insertion = new Document("");
        else {
            var image = edit.image();
            String url = "data:image/png;base64," + Base64.getEncoder().encodeToString(png(image));
            var paragraph = PluginDocumentStructure.decorationAt(source, edit.start()).getParagraphDecoration();
            if (paragraph != null && paragraph.hasTableDecoration()) throw new IllegalArgumentException("Image insertion inside tables is unsupported");
            // Markdown represents images as paragraph blocks. Keep surrounding text in its own paragraphs.
            String prefix = edit.start() > 0 && source.getText().charAt(edit.start() - 1) != '\n' ? "\n" : "";
            String suffix = edit.end() < source.getText().length() && source.getText().charAt(edit.end()) != '\n' ? "\n" : "";
            var runs = new ArrayList<DecorationModel>();
            if (!prefix.isEmpty()) runs.add(new DecorationModel(0, 1, TextDecoration.builder().presets().build(), paragraph));
            String link = target == null ? null : ((ImageDecoration) target.getDecoration()).getLink();
            runs.add(new DecorationModel(prefix.length(), url.length(), new ImageDecoration(url, image.width(), image.height(), link), paragraph));
            if (!suffix.isEmpty()) runs.add(new DecorationModel(prefix.length() + url.length(), 1, TextDecoration.builder().presets().build(), paragraph));
            insertion = new Document(prefix + url + suffix, List.copyOf(runs), 0);
        }
        Document result = PluginTableEdits.splice(source, edit.start(), edit.end(), insertion);
        if (edit.image() != null) {
            int count = 0; long locations = 0;
            for (var run : result.getDecorations()) if (run.getDecoration() instanceof ImageDecoration image) {
                count++; locations += image.getUrl().length();
            }
            if (count > 64 || locations > 8 * 1024 * 1024) throw new IllegalArgumentException("Document image budget exceeded");
        }
        return result;
    }

    static Document block(Document source, DocumentBlockEdit edit) {
        EditorPluginSession.validateAtomicBoundaries(source, edit.boundaryEdit());
        if (edit.start() != edit.end() && !blockAt(source, edit.start(), edit.end())) {
            throw new IllegalArgumentException("Range must identify exactly one block");
        }
        String value = edit.content() == null ? "" : "\ufeff" + edit.content() + "\ufeff";
        var paragraph = PluginDocumentStructure.decorationAt(source, edit.start()).getParagraphDecoration();
        var insertion = new Document(value, List.of(new DecorationModel(0, value.length(), TextDecoration.builder().presets().build(), paragraph)), 0);
        Document result = PluginTableEdits.splice(source, edit.start(), edit.end(), insertion);
        if (edit.content() != null && blocks(result).values().stream().mapToInt(Integer::intValue).sum() > 1024) {
            throw new IllegalArgumentException("Document block budget exceeded");
        }
        return result;
    }

    /** Plain-text editing cannot bypass the independently granted object capabilities. */
    static Document text(Document source, DocumentEdit edit, Set<String> permissions) {
        return text(source, edit, permissions, false);
    }

    static Document textPreservingStyle(Document source, DocumentEdit edit, Set<String> permissions) {
        return text(source, edit, permissions, true);
    }

    private static Document text(Document source, DocumentEdit edit, Set<String> permissions, boolean preserveStyle) {
        int changeIndex = 0;
        for (var run : source.getDecorations()) {
            int position = run.getStart();
            var units = run.getDecoration() instanceof ImageDecoration
                    ? List.<Unit>of(new ImageUnit(source.getText().substring(position, position + run.getLength())))
                    : UnitBuffer.convertTextToUnits(source.getText().substring(position, position + run.getLength())).getUnitList();
            for (var unit : units) {
                int end = position + unit.getText().length();
                while (changeIndex < edit.changes().size() && edit.changes().get(changeIndex).end() <= position) changeIndex++;
                if (changeIndex < edit.changes().size() && edit.changes().get(changeIndex).start() < end
                        && edit.changes().get(changeIndex).end() > position) {
                    String permission = unit instanceof ImageUnit ? "document.images" : unit instanceof BlockUnit ? "document.blocks" : null;
                    if (permission != null && !permissions.contains(permission)) throw new SecurityException("Object editing requires " + permission);
                }
                position = end;
            }
        }
        Document result = EditorPluginSession.replacement(source, edit, preserveStyle);
        if (result.getText().indexOf('\ufeff') >= 0) {
            var available = blocks(source);
            for (var entry : blocks(result).entrySet()) {
                if (entry.getValue() > available.getOrDefault(entry.getKey(), 0)) throw new IllegalArgumentException("Use applyBlockEdit to create native blocks");
            }
        }
        return result;
    }

    private static java.util.Map<String, Integer> blocks(Document document) {
        var counts = new java.util.HashMap<String, Integer>();
        for (var run : document.getDecorations()) if (run.getDecoration() instanceof TextDecoration) {
            var units = UnitBuffer.convertTextToUnits(document.getText().substring(run.getStart(), run.getStart() + run.getLength()));
            for (var unit : units.getUnitList()) if (unit instanceof BlockUnit) counts.merge(unit.getText(), 1, Integer::sum);
        }
        return counts;
    }

    private static boolean blockAt(Document source, int start, int end) {
        for (var run : source.getDecorations()) {
            if (run.getStart() > start) break;
            if (run.getStart() + run.getLength() <= start || !(run.getDecoration() instanceof TextDecoration)) continue;
            int position = run.getStart();
            for (var unit : UnitBuffer.convertTextToUnits(source.getText().substring(position, position + run.getLength())).getUnitList()) {
                int next = position + unit.getText().length();
                if (position == start && next == end) return unit instanceof BlockUnit;
                position = next;
            }
        }
        return false;
    }

    // Encode validated raw pixels ourselves: no untrusted compressed image parser or filesystem cache.
    private static byte[] png(DocumentImageEdit.Pixels image) {
        byte[] rgba = Base64.getDecoder().decode(image.rgba());
        try {
            var compressed = new ByteArrayOutputStream();
            try (var deflate = new DeflaterOutputStream(compressed)) {
                int stride = image.width() * 4;
                for (int row = 0; row < image.height(); row++) { deflate.write(0); deflate.write(rgba, row * stride, stride); }
            }
            var bytes = new ByteArrayOutputStream();
            try (var output = new DataOutputStream(bytes)) {
                output.writeLong(0x89504e470d0a1a0aL);
                var header = new ByteArrayOutputStream();
                try (var data = new DataOutputStream(header)) {
                    data.writeInt(image.width()); data.writeInt(image.height()); data.write(new byte[]{8, 6, 0, 0, 0});
                }
                chunk(output, "IHDR", header.toByteArray()); chunk(output, "IDAT", compressed.toByteArray()); chunk(output, "IEND", new byte[0]);
            }
            return bytes.toByteArray();
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void chunk(DataOutputStream output, String type, byte[] data) throws IOException {
        byte[] name = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var crc = new CRC32(); crc.update(name); crc.update(data);
        output.writeInt(data.length); output.write(name); output.write(data); output.writeInt((int) crc.getValue());
    }
}
