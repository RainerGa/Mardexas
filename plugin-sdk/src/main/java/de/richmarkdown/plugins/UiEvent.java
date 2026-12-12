/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Map;
/** Throttled host event. A row action identifies its row by ID, never by a mutable index. */
public record UiEvent(String documentId, String viewId, String controlId, String action, Map<String,String> values) {
    public UiEvent {
        documentId = V2Checks.id(documentId); viewId = V2Checks.id(viewId); controlId = V2Checks.id(controlId); action = V2Checks.id(action);
        values = Map.copyOf(values);
        V2Checks.values(values);
    }
}
