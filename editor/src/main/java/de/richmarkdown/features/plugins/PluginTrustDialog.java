/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.ui.AccessibilityOptions;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/** Consent for a signature-verified package. Optional capabilities require an explicit choice. */
final class PluginTrustDialog {
    private PluginTrustDialog() { }

    static Dialog<Set<String>> create(Window owner, PluginPackages.Inspection inspection, String fingerprint) {
        var metadata = inspection.metadata();
        var manifest = metadata.manifest();
        var consent = new Dialog<Set<String>>();
        consent.initOwner(owner);
        AccessibilityOptions.applyDialogFont(consent);
        consent.setTitle(I18n.text("plugins.trust.title"));
        consent.setHeaderText(I18n.text("plugins.trust.verify"));
        var approve = new ButtonType(I18n.text("plugins.trust.approve"), ButtonBar.ButtonData.OK_DONE);
        consent.getDialogPane().getButtonTypes().addAll(approve, DialogButtons.CANCEL);
        var details = new VBox(8);
        details.getChildren().addAll(wrapped(I18n.text("plugins.trust.plugin") + " " + manifest.id() + " (" + manifest.version() + ")"),
                wrapped(I18n.text("plugins.trust.publisher") + " " + manifest.publisher()),
                wrapped("SHA-256: " + fingerprint), wrapped(I18n.text("plugins.trust.required")),
                wrapped(manifest.permissions().isEmpty() ? "—" : String.join("\n", new TreeSet<>(manifest.permissions()))));
        var choices = new ArrayList<CheckBox>();
        if (!metadata.optionalPermissions().isEmpty()) {
            details.getChildren().add(wrapped(I18n.text("plugins.trust.optional")));
            for (String permission : new TreeSet<>(metadata.optionalPermissions())) {
                var check = new CheckBox(permission);
                choices.add(check);
                details.getChildren().add(check);
            }
        }
        var scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(550);
        scroll.setPrefViewportHeight(360);
        consent.getDialogPane().setContent(scroll);
        consent.setResizable(true);
        ((Button) consent.getDialogPane().lookupButton(approve)).setDefaultButton(false);
        consent.setResultConverter(button -> {
            if (button != approve) return null;
            Set<String> selected = new LinkedHashSet<>();
            choices.stream().filter(CheckBox::isSelected).map(CheckBox::getText).forEach(selected::add);
            return Set.copyOf(selected);
        });
        return consent;
    }

    private static Label wrapped(String value) {
        var label = new Label(value);
        label.setWrapText(true);
        return label;
    }
}
