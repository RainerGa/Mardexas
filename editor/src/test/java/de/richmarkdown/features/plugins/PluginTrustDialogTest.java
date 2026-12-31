/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.api.PluginPerformanceFixture;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.plugins.HostCapabilities;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginPackager;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.WorkspaceWindow;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class PluginTrustDialogTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void catalogUpdatesRequireANewerNumericVersionWithoutIntegerOverflow() {
        assertTrue(PluginManager.newer("1.0.10", "1.0.9"));
        assertTrue(PluginManager.newer("2.0.0", "1.99.99"));
        assertTrue(PluginManager.newer("1.100000000000000000000.0", "1.2.0"));
        assertFalse(PluginManager.newer("1.0.0", "1.0.0"));
        assertFalse(PluginManager.newer("1.1.0", "1.2.0"));
        assertFalse(PluginManager.newer("2.0.0", "1.0.0-dev"));
    }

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

    @Nested
    class ManagerLifecycle {
        private static final String ID = "example.managed";
        @TempDir Path directory;
        private Path profile;
        private WorkspaceWindow workspace;
        private EditorWindow first;
        private PluginManager manager;
        private KeyPair keys;
        private final List<Set<String>> activations = new CopyOnWriteArrayList<>();
        private final List<File> files = new ArrayList<>();
        private boolean failLaunch;
        private boolean unavailable;
        private List<GitHubCatalog.Entry> entries = List.of();
        private byte[] downloadedArchive;
        private final List<GitHubCatalog.Entry> downloads = new CopyOnWriteArrayList<>();
        private final DesktopTrustFixture policySource = new DesktopTrustFixture();

        private final PluginManager.Environment environment = new PluginManager.Environment() {
            @Override Path profile() { return profile; }

            @Override DesktopPluginTrust trust(Path profile) throws IOException {
                return policySource.trust(profile);
            }

            @Override SandboxLauncher launcher(Path runtime) throws IOException {
                if (unavailable) throw new IOException("Sandbox missing");
                return verified -> {
                    if (failLaunch) throw new IOException("Process failed to start");
                    return new Transport(activations);
                };
            }

            @Override File chooseFile(FileChooser chooser, Window owner) {
                assertSame(workspace, owner);
                return files.isEmpty() ? null : files.removeFirst();
            }

            @Override File chooseDirectory(javafx.stage.DirectoryChooser chooser, Window owner) {
                return directory.toFile();
            }

            @Override List<GitHubCatalog.Entry> list(GitHubCatalog catalog) {
                return entries;
            }

            @Override byte[] download(GitHubCatalog catalog, GitHubCatalog.Entry entry) {
                downloads.add(entry);
                return downloadedArchive;
            }
        };

        @BeforeEach void setUp() throws Exception {
            profile = directory.resolve("plugins");
            keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            I18n.setSettingsStore(new ApplicationSettings(directory.resolve("settings")));
            FxTestUtil.runAndWait(() -> {
                workspace = new WorkspaceWindow(new WorkspaceSession(directory.resolve("session.properties")));
                first = workspace.newDocument();
                workspace.show();
            });
        }

        @AfterEach void tearDown() {
            FxTestUtil.hideAllWindows();
            FxTestUtil.runAndWait(() -> {
                if (manager != null) manager.close();
                workspace.dispose();
            });
            I18n.resetSettingsStore();
        }

        private byte[] archive(boolean includeKey) throws Exception {
            var manifest = """
                    {"id":"example.managed","version":"1.0.0","apiVersion":2,"publisher":"example",
                    "entryPoint":"de.richmarkdown.api.PluginPerformanceFixture","permissions":["document.read"],
                    "optionalPermissions":["commands","workspace.files.read"]}
                    """.getBytes(StandardCharsets.UTF_8);
            var jar = new ByteArrayOutputStream();
            try (var output = new JarOutputStream(jar)) {
                String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
                output.putNextEntry(new JarEntry(name));
                try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) {
                    java.util.Objects.requireNonNull(input).transferTo(output);
                }
                output.closeEntry();
            }
            return PluginPackager.sign(manifest, jar.toByteArray(), keys.getPrivate(),
                    includeKey ? keys.getPublic() : null);
        }

        private void open() {
            FxTestUtil.runAndWait(() -> {
                manager = PluginManager.manager(first, environment);
                PluginManager.show(first);
            });
        }

        private DialogPane pane(String header) {
            return pane(header, false);
        }

        private DialogPane pane(String header, boolean confirmation) {
            return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().getRoot())
                    .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                    .filter(dialog -> !confirmation || dialog.getButtonTypes().contains(DialogButtons.CANCEL))
                    .filter(dialog -> header.equals(dialog.getHeaderText())).findFirst().orElse(null);
        }

        private DialogPane management() { return pane(I18n.text("plugins.header")); }

        private ListView<?> packages() {
            return (ListView<?>) ((VBox) management().getContent()).getChildren().get(1);
        }

        private Button action(DialogPane dialog, String key) {
            return dialog.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(button -> key.equals(button.getId())).findFirst().orElseThrow();
        }

        private Button button(String key) { return action(management(), key); }

        private void fire(String key) {
            FxTestUtil.runAndWait(() -> {
                var button = button(key);
                assertFalse(button.isDisabled(), key);
                Platform.runLater(button::fire);
            });
        }

        private void respond(String header, boolean accept) throws Exception {
            GuiTestSupport.awaitCondition(() -> pane(header, true) != null, header);
            FxTestUtil.runAndWait(() -> {
                var dialog = pane(header, true);
                var choice = accept ? dialog.getButtonTypes().stream().filter(type -> type != DialogButtons.CANCEL)
                        .findFirst().orElseThrow() : DialogButtons.CANCEL;
                ((Button) dialog.lookupButton(choice)).fire();
            });
            FxTestUtil.flushFxEvents();
        }

        private void ready() throws Exception {
            GuiTestSupport.awaitCondition(() -> management() != null && !button("plugins.install").isDisabled(),
                    "Plugin manager must finish loading");
        }

        private void select(String expected) throws Exception {
            GuiTestSupport.awaitCondition(() -> packages().getItems().size() == 1
                    && packages().getItems().getFirst().equals(ID + "\t" + expected), "Expected package " + expected);
            FxTestUtil.runAndWait(() -> packages().getSelectionModel().selectFirst());
        }

        private void configure() {
            FxTestUtil.runAndWait(() -> {
                packages().getContextMenu().getItems().getFirst().fire();
                assertNotNull(pane(ID));
            });
        }

        private boolean active(EditorWindow editor) {
            return editor.getCommandSurface().getMenuBar().getMenus().stream()
                    .anyMatch(menu -> "menu.pluginContributions".equals(menu.getId()) && menu.isVisible());
        }

        private void confirmInstallation() throws Exception {
            GuiTestSupport.awaitCondition(() -> pane(I18n.text("plugins.trust.verify")) != null,
                    "Trust dialog for signed archive");
            FxTestUtil.runAndWait(() -> {
                var dialog = pane(I18n.text("plugins.trust.verify"));
                var content = (VBox) ((ScrollPane) dialog.getContent()).getContent();
                content.getChildren().stream().filter(CheckBox.class::isInstance).map(CheckBox.class::cast)
                        .filter(check -> "commands".equals(check.getText())).findFirst().orElseThrow().fire();
            });
            respond(I18n.text("plugins.trust.verify"), true);
            ready();
            select("1.0.0\texample");
        }

        @Test void installsWithConsentActivatesEachTabAndAppliesPermissionChanges() throws Exception {
            var archive = Files.write(directory.resolve("example.mpx"), archive(true)).toFile();
            open();
            ready();
            FxTestUtil.runAndWait(() -> {
                assertTrue(button("plugins.enable").isDisabled());
                assertTrue(button("plugins.disable").isDisabled());
                assertTrue(button("plugins.remove").isDisabled());
                assertTrue(packages().getContextMenu().getItems().getFirst().isDisable());
                assertTrue(packages().getItems().isEmpty());
            });
            fire("plugins.install");
            ready();
            files.add(archive);
            fire("plugins.install");
            respond(I18n.text("plugins.trust.verify"), false);
            ready();
            assertTrue(new PluginStore(profile.resolve("packages")).installedIds().isEmpty());
            files.add(archive);
            fire("plugins.install");
            confirmInstallation();
            fire("plugins.enable");
            GuiTestSupport.awaitCondition(() -> active(first) && !button("plugins.disable").isDisabled(),
                    "First registration");
            assertEquals(List.of(Set.of("commands", "document.read")), activations);
            assertTrue(PluginActivationPreferences.read().containsKey(ID));
            var second = FxTestUtil.callAndWait(workspace::newDocument);
            GuiTestSupport.awaitCondition(() -> active(second), "New tab must inherit the active plugin");
            assertEquals(1, activations.size());
            FxTestUtil.runAndWait(() -> {
                workspace.focusDocument(first);
                assertTrue(workspace.closeActive());
                assertSame(second, workspace.activeDocument());
                assertFalse(active(first));
                assertTrue(active(second));
            });

            configure();
            FxTestUtil.runAndWait(() -> {
                var dialog = pane(ID);
                var choice = (CheckBox) dialog.lookupAll(".check-box").stream()
                        .filter(node -> "workspace.files.read".equals(((CheckBox) node).getText()))
                        .findFirst().orElseThrow();
                assertFalse(choice.isSelected());
                choice.fire();
                Platform.runLater(action(dialog, "plugins.permissions.apply")::fire);
            });
            respond(ID, false);
            assertEquals(1, activations.size());
            FxTestUtil.runAndWait(() -> Platform.runLater(action(pane(ID), "plugins.permissions.apply")::fire));
            respond(ID, true);
            GuiTestSupport.awaitCondition(() -> activations.size() == 2 && active(second)
                    && !button("plugins.disable").isDisabled(), "Reactivation after permission change");
            assertEquals(Set.of("commands", "document.read", "workspace.files.read"), activations.getLast());
            configure();
            FxTestUtil.runAndWait(() -> {
                assertNotNull(action(pane(ID), "plugins.workspaceRoot"));
                action(pane(ID), "plugins.workspaceRoot").fire();
            });
            configure();
            FxTestUtil.runAndWait(() -> action(pane(ID), "plugins.workspaceRevoke").fire());
            fire("plugins.disable");
            GuiTestSupport.awaitCondition(() -> !active(second) && !button("plugins.enable").isDisabled(),
                    "Disable removes contributions");
            assertTrue(PluginActivationPreferences.read().isEmpty());
            fire("plugins.remove");
            respond(ID, false);
            ready();
            select("1.0.0\texample");
            fire("plugins.remove");
            respond(ID, true);
            select(I18n.text("plugins.trust.notInstalled"));
            configure();
            FxTestUtil.runAndWait(() -> Platform.runLater(action(pane(ID), "plugins.trust.revoke")::fire));
            respond(ID, true);
            GuiTestSupport.awaitCondition(() -> packages().getItems().isEmpty(), "Revocation removes remaining grant");
            assertTrue(policySource.trust(profile).load().grantedIds().isEmpty());
        }

        @Test void catalogRequiresBothPackageSelectionAndPersonalApprovalBeforeInstallation() throws Exception {
            open();
            ready();
            var incompatible = new GitHubCatalog.Entry("v1.0.0", ID, "1.0.0", "Example",
                    "Description", "document.read", Integer.MAX_VALUE, "0".repeat(64));
            String picker = I18n.text("plugins.github.choose");
            String confirmation = "Example 1.0.0 · mardexas";
            fire("plugins.github");
            ready();
            entries = List.of(incompatible);
            fire("plugins.github");
            respond(picker, false);
            ready();
            fire("plugins.github");
            respond(picker, true);
            GuiTestSupport.awaitCondition(() -> pane(confirmation) != null, "Catalog details");
            FxTestUtil.runAndWait(() -> {
                var details = pane(confirmation);
                assertTrue(details.getContentText().contains(I18n.text("plugins.github.unavailable")));
                assertTrue(details.lookupButton(details.getButtonTypes().getLast()).isDisabled());
            });
            respond(confirmation, false);
            ready();
            assertTrue(downloads.isEmpty());

            var compatible = new GitHubCatalog.Entry("v1.0.0", ID, "1.0.0", "Example",
                    "Description", "document.read", 1, "0".repeat(64));
            entries = List.of(compatible);
            downloadedArchive = archive(true);
            fire("plugins.github");
            respond(picker, true);
            respond(confirmation, true);
            respond(I18n.text("plugins.trust.verify"), false);
            ready();
            assertEquals(List.of(compatible), downloads);
            assertTrue(new PluginStore(profile.resolve("packages")).installedIds().isEmpty());
            fire("plugins.github");
            respond(picker, true);
            respond(confirmation, true);
            confirmInstallation();
            assertEquals(List.of(compatible, compatible), downloads);
            assertEquals(List.of(ID), new PluginStore(profile.resolve("packages")).installedIds());
            fire("plugins.github");
            respond(picker, true);
            GuiTestSupport.awaitCondition(() -> pane(confirmation) != null, "Installed version selected");
            FxTestUtil.runAndWait(() -> {
                var details = pane(confirmation);
                assertTrue(details.lookupButton(details.getButtonTypes().getLast()).isDisabled());
            });
            respond(confirmation, false);
            ready();
            assertEquals(2, downloads.size());
        }

        @Test void malformedPackageOrPublisherKeyCannotCreateTrustOrStartupEntries() throws Exception {
            open();
            ready();
            var malformed = Files.writeString(directory.resolve("broken.mpx"), "invalid content").toFile();
            var signed = Files.write(directory.resolve("example.mpx"), archive(false)).toFile();
            var invalidKey = Files.writeString(directory.resolve("bad.der"), "invalid key").toFile();
            for (var choices : List.of(List.of(malformed), List.of(signed, invalidKey))) {
                files.addAll(choices);
                fire("plugins.install");
                GuiTestSupport.awaitCondition(() -> installationError() != null, "Installation must show an error");
                FxTestUtil.runAndWait(() -> {
                    var error = installationError();
                    assertFalse(error.getContentText().isBlank());
                    assertTrue(packages().getItems().isEmpty());
                    ((Button) error.lookupButton(error.getButtonTypes().getFirst())).fire();
                });
                ready();
                assertTrue(new PluginStore(profile.resolve("packages")).installedIds().isEmpty());
                assertTrue(policySource.trust(profile).load().grantedIds().isEmpty());
                assertTrue(PluginActivationPreferences.read().isEmpty());
            }
        }

        private DialogPane installationError() {
            return Window.getWindows().stream().filter(Window::isShowing)
                    .filter(window -> window instanceof javafx.stage.Stage stage
                            && I18n.text("plugins.install").equals(stage.getTitle()))
                    .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                    .map(DialogPane.class::cast).findFirst().orElse(null);
        }

        @Test void changingInactivePermissionsDoesNotStartThePlugin() throws Exception {
            files.add(Files.write(directory.resolve("example.mpx"), archive(true)).toFile());
            open();
            ready();
            fire("plugins.install");
            confirmInstallation();
            configure();
            FxTestUtil.runAndWait(() -> {
                var dialog = pane(ID);
                var apply = action(dialog, "plugins.permissions.apply");
                var choice = (CheckBox) dialog.lookupAll(".check-box").stream()
                        .filter(node -> "commands".equals(((CheckBox) node).getText()))
                        .findFirst().orElseThrow();
                assertTrue(choice.isSelected());
                assertTrue(apply.isDisabled());
                choice.fire();
                assertFalse(apply.isDisabled());
                choice.fire();
                assertTrue(apply.isDisabled());
                choice.fire();
                Platform.runLater(apply::fire);
            });
            respond(ID, true);
            ready();
            assertEquals(Set.of("document.read"), policySource.trust(profile).load().policy(ID).permissions());
            assertTrue(activations.isEmpty());
            assertTrue(PluginActivationPreferences.read().isEmpty());
            assertFalse(FxTestUtil.callAndWait(() -> active(first)));
        }

        @Test void externalPublisherKeyAndFailedActivationNeverPersistAnUnverifiedStartup() throws Exception {
            var archive = Files.write(directory.resolve("external.mpx"), archive(false)).toFile();
            files.add(archive);
            open();
            ready();
            fire("plugins.install");
            ready();
            assertTrue(new PluginStore(profile.resolve("packages")).installedIds().isEmpty());
            files.add(archive);
            files.add(Files.write(directory.resolve("publisher.der"), keys.getPublic().getEncoded()).toFile());
            fire("plugins.install");
            confirmInstallation();
            failLaunch = true;
            fire("plugins.enable");
            GuiTestSupport.awaitCondition(() -> Window.getWindows().stream().anyMatch(window ->
                    window instanceof javafx.stage.Stage stage && I18n.text("plugins.activationFailed").equals(stage.getTitle())),
                    "Activation error must be shown");
            assertTrue(PluginActivationPreferences.read().isEmpty());
            assertFalse(FxTestUtil.callAndWait(() -> active(first)));
        }

        @Test void startupRestoresExactApprovalAndExternalRevocationClosesConfiguration() throws Exception {
            byte[] archive = archive(true);
            var trust = policySource.trust(profile);
            var grant = trust.approve(archive, keys.getPublic(), Set.of("commands"));
            var store = new PluginStore(profile.resolve("packages"));
            store.install(archive, ID, grant.policy(ID));
            var identity = PluginActivationPreferences.identity(store.load(ID, grant), keys.getPublic());
            PluginActivationPreferences.rememberAfterSuccess(ID, identity, java.util.concurrent.CompletableFuture.completedFuture(null));
            FxTestUtil.runAndWait(() -> {
                manager = PluginManager.manager(first, environment);
                PluginManager.restoreAtStartup(first);
            });
            GuiTestSupport.awaitCondition(() -> active(first), "Startup restoration");
            assertEquals(1, activations.size());
            FxTestUtil.runAndWait(() -> PluginManager.show(first));
            ready();
            select("1.0.0\texample");
            configure();
            trust.revoke(ID);
            GuiTestSupport.awaitCondition(() -> pane(ID) == null && !active(first), "Policy refresh revokes stale session");
            select(I18n.text("plugins.denied"));
            FxTestUtil.runAndWait(() -> {
                assertTrue(button("plugins.enable").isDisabled());
                assertFalse(button("plugins.remove").isDisabled());
            });
        }

        @Test void managedPolicyControlsBothInstallRoutesAndExcludesPersonalApproval() throws Exception {
            var managed = new PluginPolicy(Map.of("example", keys.getPublic()), Set.of(ID),
                    Set.of(), Set.of("document.read", "commands"));
            policySource.manage(managed, false, false);
            open();
            GuiTestSupport.awaitCondition(() -> management() != null
                    && trustMessage().contains(I18n.text("plugins.trust.installBlocked")), "Installation forbidden");
            FxTestUtil.runAndWait(() -> {
                assertTrue(button("plugins.install").isDisabled());
                assertTrue(button("plugins.github").isDisabled());
            });
            policySource.manage(managed, true, false);
            ready();
            FxTestUtil.runAndWait(() -> {
                assertTrue(trustMessage().contains(I18n.text("plugins.github.blocked")));
                assertTrue(button("plugins.github").isDisabled());
            });
            files.add(Files.write(directory.resolve("managed.mpx"), archive(true)).toFile());
            fire("plugins.install");
            select("1.0.0\texample");
            ready();
            configure();
            FxTestUtil.runAndWait(() -> {
                var details = pane(ID);
                assertTrue(details.lookupAll(".check-box").isEmpty());
                assertTrue(details.lookupAll(".button").stream().noneMatch(node ->
                        "plugins.trust.revoke".equals(node.getId())));
                ((Button) details.lookupButton(DialogButtons.CLOSE)).fire();
            });
            fire("plugins.enable");
            GuiTestSupport.awaitCondition(() -> active(first) && !button("plugins.disable").isDisabled(),
                    "Managed plugin activates with granted commands");
            assertEquals(List.of(Set.of("document.read", "commands")), activations);
            policySource.setUnavailable(true);
            GuiTestSupport.awaitCondition(() -> !active(first) && button("plugins.install").isDisabled()
                    && trustMessage().contains(I18n.text("plugins.trust.unavailable")), "Trust read failure");
            assertTrue(FxTestUtil.callAndWait(() -> button("plugins.github").isDisabled()));
        }

        private String trustMessage() {
            return ((Label) ((VBox) management().getContent()).getChildren().getFirst()).getText();
        }

        @Test void missingSandboxDisablesActionsAndReopeningRetriesInitialization() throws Exception {
            unavailable = true;
            open();
            GuiTestSupport.awaitCondition(() -> management() != null
                    && ((VBox) management().getContent()).getChildren().stream().filter(Label.class::isInstance)
                    .map(Label.class::cast).anyMatch(label -> label.getText().startsWith(I18n.text("plugins.unavailable"))),
                    "Missing sandbox");
            FxTestUtil.runAndWait(() -> {
                assertTrue(button("plugins.install").isDisabled());
                assertTrue(button("plugins.github").isDisabled());
                unavailable = false;
                PluginManager.show(first);
            });
            ready();
        }
    }

    /** The runtime's test policy source is package-private in a separate module. Keep access
     * local to the test process so these cases never depend on the machine's installed policy. */
    private static final class DesktopTrustFixture {
        private volatile Object policy;
        private volatile boolean unavailable;

        DesktopPluginTrust trust(Path profile) throws IOException {
            try {
                var source = Class.forName(DesktopPluginTrust.class.getName() + "$SystemPolicySource");
                var constructor = DesktopPluginTrust.class.getDeclaredConstructor(Path.class, source);
                constructor.setAccessible(true);
                var reader = java.lang.reflect.Proxy.newProxyInstance(source.getClassLoader(), new Class<?>[]{source},
                        (proxy, method, args) -> {
                            if (unavailable) throw new IOException("Policy read failed");
                            return policy;
                        });
                return constructor.newInstance(profile, reader);
            } catch (ReflectiveOperationException failure) {
                throw new IOException("Could not initialize isolated test policy", failure);
            }
        }

        void manage(PluginPolicy trust, boolean installation, boolean github) throws ReflectiveOperationException {
            var type = Class.forName(PluginPolicyFiles.class.getName() + "$DesktopPolicy");
            var constructor = type.getDeclaredConstructor(de.richmarkdown.plugins.PluginServicePolicy.class,
                    boolean.class, boolean.class);
            constructor.setAccessible(true);
            policy = constructor.newInstance(trust.withExternalServices(Map.of()), installation, github);
        }

        void setUnavailable(boolean unavailable) {
            this.unavailable = unavailable;
        }
    }

    /** In-memory runner implements the activation exchange and captures the granted capabilities. */
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream();
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream();
        private final PipedOutputStream runnerOutput = new PipedOutputStream();

        Transport(List<Set<String>> activations) throws IOException {
            hostInput.connect(runnerOutput);
            runnerInput.connect(hostOutput);
            Thread.ofPlatform().daemon().name("manager-activation-fixture").start(() -> {
                try {
                    var json = new GsonBuilder().serializeNulls().create();
                    var request = JsonFrames.read(runnerInput).getAsJsonObject();
                    activations.add(json.fromJson(request.get("argument"), HostCapabilities.class).permissions());
                    var response = new JsonObject();
                    response.add("id", request.get("id"));
                    response.add("result", json.toJsonTree(new PluginContributions(List.of(
                            new PluginContributions.Command("example", "Example", Set.of(PluginContributions.Location.MENU))))));
                    JsonFrames.write(runnerOutput, response);
                    while (JsonFrames.read(runnerInput) != null) {
                        // Keep the connection live until the host detaches the last document.
                    }
                } catch (IOException closed) {
                    // Host cleanup closes both pipes.
                }
            });
        }

        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() {
            for (var stream : List.<Closeable>of(hostInput, hostOutput, runnerInput, runnerOutput)) {
                try { stream.close(); } catch (IOException ignored) { }
            }
        }
    }
}
