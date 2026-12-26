/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackager;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.PluginPolicyFiles;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import static org.junit.jupiter.api.Assertions.*;

class PluginTrustDialogTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void managedPolicyRejectionExplainsWhyInstallationFailed() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] manifest = """
                {"id":"example.trust","version":"1.0","apiVersion":2,"publisher":"example",
                "entryPoint":"example.Main","permissions":["document.read"]}
                """.getBytes(StandardCharsets.UTF_8);
        var archive = PluginPackager.sign(manifest, new byte[0], keys.getPrivate(), keys.getPublic());
        var policy = new PluginPolicy(Map.of("example", keys.getPublic()), Set.of("example.other"),
                Set.of(), Set.of("document.read"));
        var denied = assertThrows(PluginPolicy.DeniedException.class, () -> PluginPackages.verify(archive, policy));
        String message = PluginManager.failureMessage(new CompletionException(denied), true);
        assertEquals(I18n.text("plugins.policyDenied") + "\n" + PluginPolicyFiles.SYSTEM_POLICY, message);
        assertEquals(I18n.text("plugins.securityDenied"), PluginManager.failureMessage(denied, false));
    }

    @Test void waitCursorCoversBothManagementAndEditorAndRestoresPriorCursors() {
        FxTestUtil.runAndWait(() -> {
            var pane = new DialogPane();
            var scene = new javafx.scene.Scene(new VBox());
            pane.setCursor(javafx.scene.Cursor.HAND);
            scene.setCursor(javafx.scene.Cursor.CROSSHAIR);
            try (var _ = new PluginManager.WaitCursor(pane, scene)) {
                assertSame(javafx.scene.Cursor.WAIT, pane.getCursor());
                assertSame(javafx.scene.Cursor.WAIT, scene.getCursor());
            }
            assertSame(javafx.scene.Cursor.HAND, pane.getCursor());
            assertSame(javafx.scene.Cursor.CROSSHAIR, scene.getCursor());
            pane.setCursor(null);
            try (var _ = new PluginManager.WaitCursor(pane, null)) {
                assertSame(javafx.scene.Cursor.WAIT, pane.getCursor());
            }
            assertNull(pane.getCursor());
        });
    }

    @Test void activationFailureShowsTheCompleteCauseChainInSelectableText() {
        FxTestUtil.runAndWait(() -> {
            var failure = new CompletionException(new IllegalStateException("Activation rejected",
                    new java.io.IOException("Configuration file missing")));
            failure.addSuppressed(new IllegalArgumentException("Invalid capability"));
            var alert = PluginManager.activationFailureDialog("example.plugin", "Activation failed", failure);
            try {
                alert.show();
                assertEquals("example.plugin\nActivation failed", alert.getHeaderText());
                var details = (TextArea) alert.getDialogPane().getContent();
                assertFalse(details.isEditable());
                assertTrue(details.getText().contains("Activation rejected"));
                assertTrue(details.getText().contains("Configuration file missing"));
                assertTrue(details.getText().contains("Invalid capability"));
            } finally { alert.close(); }
        });
    }

    @Test void displaysVerifiedIdentityAndRequiresExplicitOptionalConsent() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] manifest = """
                {"id":"example.trust","version":"1.0","apiVersion":2,"publisher":"example",
                "entryPoint":"example.Main","permissions":["document.read"],
                "optionalPermissions":["document.edit","commands"]}
                """.getBytes(StandardCharsets.UTF_8);
        var archive = PluginPackager.sign(manifest, new byte[0], keys.getPrivate(), keys.getPublic());
        var inspection = PluginPackages.inspect(archive, null);
        FxTestUtil.runAndWait(() -> {
            var dialog = PluginTrustDialog.create(null, inspection, "AA:BB");
            try {
                dialog.show();
                var details = (VBox) ((ScrollPane) dialog.getDialogPane().getContent()).getContent();
                var labels = details.getChildren().stream().filter(Label.class::isInstance)
                        .map(Label.class::cast).map(Label::getText).toList();
                assertTrue(labels.stream().anyMatch(text -> text.contains("example.trust (1.0)")));
                assertTrue(labels.stream().anyMatch(text -> text.contains("SHA-256: AA:BB")));
                assertTrue(labels.contains("document.read"));
                var choices = details.getChildren().stream().filter(CheckBox.class::isInstance)
                        .map(CheckBox.class::cast).toList();
                assertEquals(2, choices.size());
                assertTrue(choices.stream().noneMatch(CheckBox::isSelected));
                choices.stream().filter(check -> check.getText().equals("commands")).findFirst().orElseThrow().setSelected(true);
                var approve = dialog.getDialogPane().getButtonTypes().getFirst();
                ((Button) dialog.getDialogPane().lookupButton(approve)).fire();
                assertEquals(Set.of("commands"), dialog.getResult());
            } finally { dialog.close(); }
            var cancelled = PluginTrustDialog.create(null, inspection, "AA:BB");
            try {
                cancelled.show();
                ((Button) cancelled.getDialogPane().lookupButton(DialogButtons.CANCEL)).fire();
                assertNull(cancelled.getResult());
            } finally { cancelled.close(); }
        });
    }
}
