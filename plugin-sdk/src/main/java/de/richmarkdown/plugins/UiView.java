/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
/** Persistent host-rendered tool view, with optional command and status presentations. */
public record UiView(String documentId, String id, String title, Dock dock, boolean persistAcrossEdits,
        UiNode root, List<UiCommand> commands, List<StatusBarContribution> status) {
    public enum Dock { RIGHT, BOTTOM }
    public UiView {
        documentId = V2Checks.id(documentId); id = V2Checks.id(id); title = V2Checks.text(title, 128);
        java.util.Objects.requireNonNull(dock); java.util.Objects.requireNonNull(root);
        commands = List.copyOf(commands); status = List.copyOf(status);
        if (commands.size() > 32 || status.size() > 2 || commands.stream().map(UiCommand::id).distinct().count() != commands.size()
                || status.stream().map(StatusBarContribution::id).distinct().count() != status.size()) throw new IllegalArgumentException("UI contribution budget");
    }
}
