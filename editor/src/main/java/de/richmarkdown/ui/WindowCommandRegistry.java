package de.richmarkdown.ui;

import java.util.*;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.event.ActionEvent;
import javafx.event.EventHandler;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyCode;
import de.richmarkdown.i18n.I18n;

/** One dispatcher per document; presentations share state, never JavaFX nodes. */
public final class WindowCommandRegistry implements AutoCloseable {
    private static final Set<String> FORMAT_TOGGLES = Set.of("menu.bold", "menu.italic", "menu.underline",
            "menu.strikethrough", "menu.inlineCode", "menu.bulletList", "menu.numberedList");
    private record Entry(MenuItem item, EventHandler<ActionEvent> action, EditorCommand command) { }
    private final Set<String> paletteExcluded = new HashSet<>();
    private final EditorWindow window;
    private final MenuBar menuBar;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Runnable> handlers = new HashMap<>();
    private final Set<String> blocked = new HashSet<>();
    private record HiddenState(boolean visible, javafx.scene.input.KeyCombination shortcut) { }
    private final Map<String, HiddenState> hidden = new HashMap<>();
    private final Map<SeparatorMenuItem, Boolean> separators = new LinkedHashMap<>();
    private java.util.function.Consumer<RuntimeException> errorHandler;
    private final List<Runnable> removers = new ArrayList<>();
    private final InvalidationListener listener = observable -> schedule();
    private final Runnable documentListener = this::schedule;
    private final EventHandler<KeyEvent> keys = this::keyPressed;
    private boolean pending, refreshing, closed;
    private static final Set<WindowCommandRegistry> live = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<String, String> proposals = new LinkedHashMap<>();
    private final Set<KeyCode> pressed = new HashSet<>();
    private final EventHandler<KeyEvent> pluginKeys = this::pluginKey;

    private void pluginKey(KeyEvent event) {
        if (event.getEventType() == KeyEvent.KEY_RELEASED) {
            pressed.remove(event.getCode());
            return;
        }
        var workspace = window.getWorkspace();
        if (closed || (workspace != null && workspace.pluginTargetProperty().get() != window)) return;
        if (pressed.contains(event.getCode())) {
            event.consume();
            return;
        }
        if (!event.isShortcutDown() || event.isAltDown()) return;
        for (String id : proposals.keySet()) {
            var command = get(id);
            if (command.isEnabled() && command.shortcut() != null && command.shortcut().match(event)) {
                event.consume();
                pressed.add(event.getCode());
                execute(id);
                return;
            }
        }
    }

    static void updateShortcuts() {
        var preferences = I18n.preferences();
        for (var registry : List.copyOf(live)) registry.resolveShortcuts(preferences);
    }

    private void resolveShortcuts(Map<String, String> preferences) {
        preferences = new HashMap<>(preferences);
        preferences.values().removeIf("@default"::equals);
        Map<String, KeyCombination> candidates = new LinkedHashMap<>();
        Map<KeyCombination, List<String>> owners = new HashMap<>();
        for (var entry : entries.values()) {
            String id = entry.command().id();
            if (!proposals.containsKey(id)) {
                var key = entry.item().getAccelerator();
                if (key != null) owners.computeIfAbsent(CommandCenter.effective(key), k -> new ArrayList<>()).add(id);
                continue;
            }
            String value = preferences.getOrDefault("shortcut." + id, proposals.get(id));
            if (value.isBlank() || hidden.containsKey(id) || !entry.item().isVisible()) continue;
            try {
                var key = KeyCombination.valueOf(value);
                if (!validPluginKey(key)) continue;
                candidates.put(id, key);
                owners.computeIfAbsent(CommandCenter.effective(key), k -> new ArrayList<>()).add(id);
            } catch (IllegalArgumentException invalid) {
                // Ignore stale or malformed profile values.
            }
        }
        for (String id : proposals.keySet()) {
            var item = item(id);
            var key = candidates.get(id);
            String conflict = null;
            if (key != null) {
                var effective = CommandCenter.effective(key);
                conflict = CommandCenter.reservedOwner(key);
                boolean personal = preferences.containsKey("shortcut." + id);
                for (String other : owners.get(effective)) {
                    if (other.equals(id)) continue;
                    if (!personal || !proposals.containsKey(other) || preferences.containsKey("shortcut." + other)) {
                        conflict = item(other).getText();
                        break;
                    }
                }
                var scene = window.getDialogOwner().getScene();
                if (conflict == null && scene != null && scene.getAccelerators().keySet().stream()
                        .anyMatch(existing -> effective.equals(CommandCenter.effective(existing))))
                    conflict = FeatureUi.text("Fensterbefehl", "Window command");
            }
            item.getProperties().put("plugin.shortcut", conflict == null ? key : null);
            item.getProperties().put("plugin.conflict", conflict);
        }
        refresh();
    }

    static boolean validPluginKey(KeyCombination key) {
        return key instanceof javafx.scene.input.KeyCodeCombination code
                && (code.getCode().isLetterKey() || code.getCode().isDigitKey())
                && key.getAlt() == KeyCombination.ModifierValue.UP
                && key.getName().matches("((Shift[+])?(Shortcut|Ctrl|Meta)|(Shortcut|Ctrl|Meta)[+]Shift)[+][A-Z0-9]")
                && CommandCenter.effective(key).getName().contains(
                        System.getProperty("os.name", "").startsWith("Mac") ? "Meta+" : "Ctrl+");
    }

    static KeyCombination shortcut(MenuItem item) {
        return item.getId() != null && item.getId().startsWith("plugin.")
                ? (KeyCombination) item.getProperties().get("plugin.shortcut") : item.getAccelerator();
    }

    static String conflict(MenuItem item) {
        return Objects.toString(item.getProperties().get("plugin.conflict"), "");
    }

    public WindowCommandRegistry(EditorWindow window, MenuBar menuBar) {
        this.window = window; this.menuBar = menuBar;
        CommandIdentity.assign(menuBar);
        for (Menu menu : menuBar.getMenus()) collect(menu);
        var control = window.getEditorControl();
        for (var property : List.of(control.caretPositionProperty(), control.selectionProperty(),
                control.editableProperty(), control.decorationAtCaretProperty(), control.decorationAtParagraphProperty())) {
            property.addListener(listener); removers.add(() -> property.removeListener(listener));
        }
        window.getEditor().addChangeListener(documentListener);
        live.add(this);
        var owner = window.getWorkspace() == null ? window : window.getWorkspace();
        owner.addEventFilter(KeyEvent.ANY, pluginKeys);
        removers.add(() -> owner.removeEventFilter(KeyEvent.ANY, pluginKeys));
        var clearKeys = (InvalidationListener) observable -> pressed.clear();
        owner.focusedProperty().addListener(clearKeys);
        removers.add(() -> owner.focusedProperty().removeListener(clearKeys));
        window.getEditorRoot().addEventFilter(KeyEvent.KEY_PRESSED, keys);
        refresh();
    }

    private void collect(MenuItem item) {
        item.setGraphic(CommandIcons.create(item.getId(), 18));
        for (var property : List.of(item.disableProperty(), item.visibleProperty(), item.acceleratorProperty(), item.textProperty())) {
            property.addListener(listener); removers.add(() -> property.removeListener(listener));
        }
        javafx.collections.MapChangeListener<Object, Object> descriptionChanged = change -> {
            if ("command.description".equals(change.getKey())) schedule();
        };
        item.getProperties().addListener(descriptionChanged);
        removers.add(() -> item.getProperties().removeListener(descriptionChanged));
        if (item instanceof Menu menu) {
            var explanation = javafx.beans.binding.Bindings.createStringBinding(() -> menu.getText().replace("_", ""), menu.textProperty());
            installTooltip(menu, explanation);
            for (MenuItem child : menu.getItems()) {
                if (child instanceof SeparatorMenuItem separator) separators.put(separator, separator.isVisible());
                else collect(child);
            }
            return;
        }
        EditorCommand command = new EditorCommand(item.getId(), item.getText().replace("_", ""),
                item.getText().replace("_", ""), item instanceof CheckMenuItem || item instanceof RadioMenuItem || FORMAT_TOGGLES.contains(item.getId()));
        if (mutatesDocument(item.getId()) && !item.getId().startsWith("edit.move") && !item.disableProperty().isBound())
            item.disableProperty().bind(window.getEditorControl().editableProperty().not());
        var explanation = javafx.beans.binding.Bindings.createStringBinding(command::explanation,
                command.descriptionProperty(), command.labelProperty(), command.enabledProperty(), command.shortcutProperty(), command.selectedProperty());
        installTooltip(item, explanation);
        Entry entry = new Entry(item, item.getOnAction(), command);
        entries.putIfAbsent(item.getId(), entry);
        item.setOnAction(event -> dispatch(item.getId(), false));
        if (item instanceof CheckMenuItem check) { check.selectedProperty().addListener(listener);
            removers.add(() -> check.selectedProperty().removeListener(listener)); }
        if (item instanceof RadioMenuItem radio) { radio.selectedProperty().addListener(listener);
            removers.add(() -> radio.selectedProperty().removeListener(listener)); }
    }

    private void installTooltip(MenuItem item, javafx.beans.binding.StringBinding explanation) {
        Tooltip tooltip = new Tooltip(); tooltip.textProperty().bind(explanation);
        // JavaFX MenuItem is not a Node; its owned graphic is the supported hover target.
        Tooltip.install(item.getGraphic(), tooltip);
        item.getProperties().put("command.tooltip", tooltip);
        removers.add(() -> {
            Tooltip.uninstall(item.getGraphic(), tooltip); tooltip.textProperty().unbind(); explanation.dispose();
            item.getProperties().remove("command.tooltip");
        });
    }

    private void schedule() {
        if (pending || refreshing || closed) return;
        pending = true;
        Platform.runLater(() -> { pending = false; if (!closed) refresh(); });
    }

    public void refresh() {
        if (closed || refreshing) return;
        refreshing = true;
        try {
            separators.forEach(MenuItem::setVisible);
            // Restore source state before contextual refresh; host suppression is applied afterwards.
            hidden.forEach((id, state) -> {
                var item = require(id).item(); item.setVisible(state.visible()); item.setAccelerator(state.shortcut());
            });
            for (Menu menu : menuBar.getMenus()) refreshContext(menu);
            var selectionStyles = selectionStyles();
            for (Entry entry : entries.values()) {
                boolean available = true, visible = true;
                for (MenuItem item = entry.item(); item != null; item = item.getParentMenu()) {
                    available &= !item.isDisable(); visible &= item.isVisible();
                }
                boolean selected = entry.item() instanceof CheckMenuItem check ? check.isSelected()
                        : entry.item() instanceof RadioMenuItem radio && radio.isSelected();
                if (FORMAT_TOGGLES.contains(entry.command().id())) selected = formatSelected(entry.command().id(), selectionStyles);
                entry.command().presentation(entry.item().getText().replace("_", ""),
                        Objects.toString(entry.item().getProperties().get("command.description"), entry.item().getText().replace("_", "")));
                String id = entry.command().id();
                if (hidden.containsKey(id)) {
                    hidden.put(id, new HiddenState(entry.item().isVisible(), entry.item().getAccelerator()));
                    entry.item().setVisible(false); entry.item().setAccelerator(null); visible = false;
                }
                entry.command().update(available && visible && !blocked.contains(id), visible, selected, shortcut(entry.item()));
            }
            for (Menu menu : menuBar.getMenus()) pruneSeparators(menu);
        } finally { refreshing = false; }
    }
    private static void pruneSeparators(Menu menu) {
        SeparatorMenuItem last = null; boolean content = false;
        for (MenuItem item : menu.getItems()) {
            if (item instanceof Menu nested) pruneSeparators(nested);
            if (!item.isVisible()) continue;
            if (item instanceof SeparatorMenuItem separator) {
                if (!content) separator.setVisible(false);
                else { last = separator; content = false; }
            } else { content = true; last = null; }
        }
        if (last != null) last.setVisible(false);
    }

    private static boolean mutatesDocument(String id) {
        return id.startsWith("edit.move") || FORMAT_TOGGLES.contains(id) || Set.of("menu.heading1", "menu.heading2", "menu.heading3", "menu.heading4",
                "menu.heading5", "menu.heading6", "menu.body", "menu.quote", "menu.indent", "menu.outdent",
                "menu.listStartNumber", "menu.horizontalRule", "menu.link", "menu.image", "menu.codeBlock", "menu.insertTable").contains(id);
    }
    private List<com.gluonhq.richtextarea.model.DecorationModel> selectionStyles() {
        var selection = window.getEditorControl().getSelection();
        if (selection == null || !selection.isDefined()
                || !(window.getEditorControl().getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin)) return null;
        var buffer = skin.getViewModel().getTextBuffer();
        if (selection.getStart() == selection.getEnd()) return List.of();
        // Context menus have already captured the revision. Reuse its runs for
        // select-all and keep partial selections in native buffer coordinates.
        var runs = selection.getStart() == 0 && selection.getEnd() == buffer.getTextLength()
                ? window.getEditor().getDocumentSnapshot().getDecorations()
                : buffer.getDecorationModelList(selection.getStart(), selection.getEnd());
        return runs.stream().filter(run -> run.getLength() > 0).toList();
    }
    private boolean formatSelected(String id, List<com.gluonhq.richtextarea.model.DecorationModel> selectionStyles) {
        if (selectionStyles != null) return !selectionStyles.isEmpty() && selectionStyles.stream()
                .allMatch(run -> formatMatches(id, run.getDecoration(), run.getParagraphDecoration()));
        return formatMatches(id, window.getEditorControl().getDecorationAtCaret(),
                window.getEditorControl().getDecorationAtParagraph());
    }
    private boolean formatMatches(String id, com.gluonhq.richtextarea.model.Decoration decoration,
                                  com.gluonhq.richtextarea.model.ParagraphDecoration pd) {
        var td = decoration instanceof com.gluonhq.richtextarea.model.TextDecoration text ? text : null;
        return switch (id) {
            case "menu.bold" -> td != null && td.getFontWeight() == javafx.scene.text.FontWeight.BOLD;
            case "menu.italic" -> td != null && td.getFontPosture() == javafx.scene.text.FontPosture.ITALIC;
            case "menu.underline" -> td != null && td.isUnderline();
            case "menu.strikethrough" -> td != null && td.isStrikethrough();
            case "menu.inlineCode" -> td != null && de.richmarkdown.markdown.MarkdownStyles.MONOSPACED.equals(td.getFontFamily());
            case "menu.bulletList" -> pd != null && pd.getGraphicType() == com.gluonhq.richtextarea.model.ParagraphDecoration.GraphicType.BULLETED_LIST;
            case "menu.numberedList" -> pd != null && pd.getGraphicType() == com.gluonhq.richtextarea.model.ParagraphDecoration.GraphicType.NUMBERED_LIST;
            default -> false;
        };
    }
    private void refreshContext(Menu menu) {
        Object action = menu.getProperties().get(CommandIdentity.REFRESH);
        if (action instanceof Runnable runnable) runnable.run();
        for (MenuItem child : menu.getItems()) if (child instanceof Menu nested) refreshContext(nested);
    }

    public Collection<EditorCommand> commands() { return entries.values().stream().map(Entry::command).toList(); }
    public Set<String> ids() { return Set.copyOf(entries.keySet()); }
    public EditorCommand get(String id) { return require(id).command(); }
    MenuItem item(String id) { return require(id).item(); }
    MenuBar menuBar() { return menuBar; }
    private Entry require(String id) {
        Entry result = entries.get(id);
        if (result == null) throw new IllegalArgumentException("Unknown command: " + id);
        return result;
    }
    public boolean execute(String id) { checkThread(); return dispatch(id, true); }

    /** Registers a host-rendered plugin command. Closing the registration removes dispatch and palette state. */
    public AutoCloseable registerPluginCommand(String id, MenuItem item, Runnable action) {
        return registerPluginCommand(id, item, action, true);
    }

    /** Registers a plugin command while respecting its explicit palette presentation choice. */
    public AutoCloseable registerPluginCommand(String id, MenuItem item, Runnable action, boolean showInPalette) {
        return registerPluginCommand(id, item, action, showInPalette, "");
    }

    public AutoCloseable registerPluginCommand(String id, MenuItem item, Runnable action, boolean showInPalette,
            String preferredShortcut) {
        checkThread();
        if (closed || !id.startsWith("plugin.") || entries.containsKey(id)) {
            throw new IllegalArgumentException("Invalid or duplicate plugin command");
        }
        Objects.requireNonNull(item); Objects.requireNonNull(action);
        item.setId(id);
        proposals.put(id, preferredShortcut);
        item.setAccelerator(null);
        var command = new EditorCommand(id, item.getText(), item.getText(), false);
        var entry = new Entry(item, event -> action.run(), command);
        entries.put(id, entry);
        if (!showInPalette) paletteExcluded.add(id);
        item.setOnAction(event -> dispatch(id, false));
        item.disableProperty().addListener(listener); item.visibleProperty().addListener(listener); item.textProperty().addListener(listener);
        item.acceleratorProperty().addListener(listener);
        if (item instanceof CheckMenuItem check) check.selectedProperty().addListener(listener);
        if (item instanceof RadioMenuItem radio) radio.selectedProperty().addListener(listener);
        updateShortcuts();
        boolean[] disposed = { false };
        return () -> {
            checkThread();
            if (disposed[0]) return;
            disposed[0] = true;
            if (!entries.remove(id, entry)) return;
            proposals.remove(id);
            handlers.remove(id); blocked.remove(id); hidden.remove(id); paletteExcluded.remove(id);
            item.disableProperty().removeListener(listener); item.visibleProperty().removeListener(listener); item.textProperty().removeListener(listener);
            item.acceleratorProperty().removeListener(listener);
            if (item instanceof CheckMenuItem check) check.selectedProperty().removeListener(listener);
            if (item instanceof RadioMenuItem radio) radio.selectedProperty().removeListener(listener);
            item.setOnAction(null);
            command.update(false, false, false, null);
            updateShortcuts();
        };
    }

    /** Commands opted into the palette, including dynamically registered plugin contributions. */
    public java.util.List<EditorCommand> paletteCommands() {
        checkThread();
        return commands().stream().filter(command -> !paletteExcluded.contains(command.id())).toList();
    }

    private static void checkThread() {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Use the JavaFX application thread");
    }

    /** Overrides a command for host file/window policy. Null restores its default handler. */
    public void setHandler(String id, Runnable handler) {
        checkThread();
        require(id);
        if (closed) throw new IllegalStateException("Command registry is closed");
        if (handler == null) handlers.remove(id); else handlers.put(id, handler);
    }
    /** Additional host capability gate; document context/read-only checks still apply. */
    public void setAllowed(String id, boolean allowed) {
        checkThread();
        require(id);
        if (closed) throw new IllegalStateException("Command registry is closed");
        if (allowed) blocked.remove(id); else blocked.add(id);
        refresh();
    }
    /**
     * Sets a host presentation filter, independent of contextual visibility and capability
     * gates. A hidden command cannot execute and does not reserve its keyboard shortcut.
     * Restoring visibility still respects the command's original contextual visibility.
     * The filter is local to this registry and applies to every command presentation.
     *
     * @param id registered command identifier
     * @param visible whether the host permits displaying the command
     * @throws IllegalArgumentException if the identifier is unknown
     * @throws IllegalStateException if called off the JavaFX thread or after disposal
     */
    public void setVisible(String id, boolean visible) {
        checkThread();
        var entry = require(id);
        if (closed) throw new IllegalStateException("Command registry is closed");
        if (visible) {
            var state = hidden.remove(id);
            if (state != null) {
                refreshing = true;
                try { entry.item().setVisible(state.visible()); entry.item().setAccelerator(state.shortcut()); }
                finally { refreshing = false; }
            }
        } else hidden.putIfAbsent(id, new HiddenState(entry.item().isVisible(), entry.item().getAccelerator()));
        updateShortcuts();
    }

    /** Receives failed commands instead of displaying the default error dialog. */
    public void setErrorHandler(java.util.function.Consumer<RuntimeException> handler) {
        checkThread(); errorHandler = handler;
    }
    private boolean dispatch(String id, boolean toggle) {
        refresh(); Entry entry = require(id);
        if (closed || !entry.command().isEnabled()) return false;
        if (toggle && entry.item() instanceof CheckMenuItem check) check.setSelected(!check.isSelected());
        if (toggle && entry.item() instanceof RadioMenuItem radio) radio.setSelected(true);
        try {
            Runnable handler = handlers.get(id);
            if (handler != null) handler.run();
            else if (entry.action() != null) entry.action().handle(new ActionEvent(entry.item(), entry.item()));
        } catch (RuntimeException failure) {
            refresh();
            if (errorHandler != null) errorHandler.accept(failure); else FeatureUi.error(window.getDialogOwner(), failure);
            return false;
        }
        refresh(); return true;
    }
    private void keyPressed(KeyEvent event) {
        if (event.getTarget() instanceof TextInputControl) {
            // Native text-field editing must keep its own clipboard/undo behavior.
            // Document format accelerators must be consumed here: the Scene's
            // MenuBar accelerator would otherwise still format the document.
            for (Entry entry : entries.values()) {
                var key = entry.item().getAccelerator();
                if (key != null && key.match(event)
                        && mutatesDocument(entry.command().id())) {
                    event.consume(); break;
                }
            }
            return;
        }
        for (Entry entry : entries.values()) {
            var key = entry.item().getAccelerator();
            if (entry.command().isVisible() && key != null && key.match(event)) { execute(entry.command().id()); event.consume(); return; }
        }
    }
    @Override public void close() {
        if (closed) return;
        live.remove(this); proposals.clear(); pressed.clear();
        closed = true; removers.forEach(Runnable::run); removers.clear();
        handlers.clear(); blocked.clear(); hidden.clear(); separators.clear(); errorHandler = null;
        window.getEditor().removeChangeListener(documentListener);
        CommandDocumentSnapshot.clear(window.getEditor());
        window.getEditorRoot().removeEventFilter(KeyEvent.KEY_PRESSED, keys);
    }
}
