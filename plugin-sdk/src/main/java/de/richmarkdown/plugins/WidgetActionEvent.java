/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** A host-confirmed click, bound to the exact document revision of the published widget. */
public record WidgetActionEvent(String documentId, long revision, String widgetId, boolean selected) {
    public WidgetActionEvent {
        documentId = V2Checks.id(documentId); widgetId = V2Checks.id(widgetId);
        if (revision < 0) throw new IllegalArgumentException("Invalid revision");
    }
}
