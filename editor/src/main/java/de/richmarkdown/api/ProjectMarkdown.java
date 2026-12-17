/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.io.MarkdownFileHandler;
import de.richmarkdown.markdown.MarkdownParser;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

record ProjectMarkdown(File file, Document document, String fingerprint, int position) {
    static ProjectMarkdown prepare(Path path, byte[] bytes, int line) throws java.io.IOException {
        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
                .replace("\r\n", "\n").replace('\r', '\n');
        var parser = new MarkdownParser();
        var parsed = parser.parseInto(source);
        int start = 0;
        for (int n = 1; n < line; n++) {
            int newline = source.indexOf('\n', start);
            if (newline < 0) return new ProjectMarkdown(path.toFile(), parsed, MarkdownFileHandler.fingerprint(bytes), -1);
            start = newline + 1;
        }
        String prefix = parser.parseInto(source.substring(0, start)).getText();
        int position = parsed.getText().startsWith(prefix) ? prefix.length() : -1;
        if (position >= 0 && position < parsed.getText().length() && parsed.getText().charAt(position) == '\n') position++;
        return new ProjectMarkdown(path.toFile(), parsed, MarkdownFileHandler.fingerprint(bytes), position);
    }
}
