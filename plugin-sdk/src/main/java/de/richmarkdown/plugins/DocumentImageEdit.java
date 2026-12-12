/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * Inserts an image at an empty range, or replaces/removes exactly one existing image.
 * The editor places images in separate paragraphs, adding newlines around adjacent text as needed.
 * Image ranges cover the complete exported image URI, not its single internal editor position.
 * Removal deletes the image only, retaining paragraph separators. Image insertion inside tables
 * is unsupported. Requires an independent document.images grant.
 */
public record DocumentImageEdit(String documentId, long revision, int start, int end, Pixels image) {
    /** Null image removes a nonempty image range; positions are exported UTF-16 offsets. */
    public DocumentImageEdit {
        new TextEdit(start, end, "");
        Objects.requireNonNull(documentId);
        if (documentId.isBlank() || revision < 0 || image == null && start == end) {
            throw new IllegalArgumentException("Invalid image edit");
        }
    }
    /** Uncompressed RGBA bytes in canonical Base64: no file paths, network URLs or image decoders. */
    public record Pixels(int width, int height, String rgba) {
        /** Aggregate pixel bound keeps the encoded request below the broker frame limit. */
        public static final int MAX_PIXELS = 65536;
        /** Bounds dimensions and validates exact byte length before the host allocates an image. */
        public Pixels {
            Objects.requireNonNull(rgba);
            long count = (long) width * height;
            if (width < 1 || height < 1 || width > 4096 || height > 4096 || count > MAX_PIXELS
                    || rgba.length() != ((count * 4 + 2) / 3) * 4) throw new IllegalArgumentException("Invalid pixel dimensions");
            byte[] bytes = Base64.getDecoder().decode(rgba);
            if (bytes.length != count * 4 || !Base64.getEncoder().encodeToString(bytes).equals(rgba)) {
                throw new IllegalArgumentException("Invalid RGBA data");
            }
        }
    }
    /** Validated ranges for shared Unicode, revision and atomic-object checks. */
    public DocumentEdit boundaryEdit() { return new DocumentEdit(documentId, revision, List.of(new TextEdit(start, end, ""))); }
    /** Requires a current writable document; the host also checks the target object kind. */
    public void validateAgainst(DocumentSnapshot snapshot) { boundaryEdit().validateAgainst(snapshot); }
}
