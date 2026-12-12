/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/** Revision 6 stored-model export with literal dynamic-field configuration, never evaluated values. */
public final class PluginFieldModelExport {
    /** Additional signed and document-specific consent, alongside content.model and file.export. */
    public static final String PERMISSION = "content.fields";
    private PluginFieldModelExport() { }

    /** Revision 5 source plus ordered field descriptors referencing its text-decoration runs. */
    public record Request(PluginModelExport.Request source, List<Field> fields) {
        /** Shares the model's total UTF-8 budget; duplicate, image and missing run references are rejected. */
        public Request {
            Objects.requireNonNull(source); fields = List.copyOf(fields);
            if (fields.size() > PluginModelExport.MAX_RUNS) throw new IllegalArgumentException("Too many fields");
            int previous = -1, bytes = PluginModelExport.byteSize(source.model());
            for (var field : fields) {
                if (field.runIndex() <= previous || field.runIndex() >= source.model().runs().size()
                        || source.model().runs().get(field.runIndex()).text() == null) {
                    throw new IllegalArgumentException("Invalid field run reference");
                }
                previous = field.runIndex();
                for (String value : new String[]{field.type(), field.name(), field.pattern(), field.locale(), field.value()}) {
                    if (value == null) continue;
                    if (value.length() > PluginModelExport.MAX_BYTES) throw new IllegalArgumentException("Field exceeds model budget");
                    TextEdit.requireUnicode(value); bytes += value.getBytes(StandardCharsets.UTF_8).length;
                    if (bytes > PluginModelExport.MAX_BYTES) throw new IllegalArgumentException("Fields exceed aggregate model budget");
                }
            }
        }
    }

    /** Stored field type/name, date/time format pattern or stored variable/document metadata value. */
    public record Field(int runIndex, String type, String name, String pattern, String locale, String value) {
        /** Patterns are literal data; no formatter, field factory or evaluation context is instantiated. */
        public Field {
            if (runIndex < 0 || !List.of("PAGE_NUMBER", "PAGE_COUNT", "DATE", "TIME", "DATE_TIME", "DOCUMENT_TITLE",
                    "DOCUMENT_AUTHOR", "DOCUMENT_SUBJECT", "FILENAME", "USER_NAME", "VARIABLE").contains(Objects.requireNonNull(type))) {
                throw new IllegalArgumentException("Invalid stored field type");
            }
            boolean formatted = List.of("DATE", "TIME", "DATE_TIME").contains(type);
            boolean storedValue = List.of("DOCUMENT_TITLE", "DOCUMENT_AUTHOR", "DOCUMENT_SUBJECT", "VARIABLE").contains(type);
            if (formatted != (pattern != null) || formatted != (locale != null) || !storedValue && value != null) throw new IllegalArgumentException("Invalid stored field configuration");
        }
    }
}
