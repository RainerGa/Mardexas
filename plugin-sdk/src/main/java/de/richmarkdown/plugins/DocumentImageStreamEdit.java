/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Base64;
/** Sequential upload; each chunk binds document/revision/range, total length and SHA-256. Commit is one native undo step. */
public record DocumentImageStreamEdit(String documentId, long revision, String uploadId, int start, int end,
        String mediaType, int length, String sha256, int offset, String data, boolean commit) {
    public DocumentImageStreamEdit {
        new DocumentModelV2.Query(documentId, revision); uploadId = V2Checks.id(uploadId);
        if (start < 0 || end < start || !java.util.Set.of("image/png", "image/jpeg").contains(mediaType)
                || length < 1 || length > 16 * 1024 * 1024 || !sha256.matches("[0-9a-f]{64}")
                || offset < 0 || offset > length || data.length() > 87384) throw new IllegalArgumentException("Invalid image stream");
        byte[] bytes = Base64.getDecoder().decode(data);
        if (bytes.length > 65536 || bytes.length > length - offset || !Base64.getEncoder().encodeToString(bytes).equals(data)
                || commit && offset + bytes.length != length) throw new IllegalArgumentException("Invalid image chunk");
    }
}
