/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.WorkspaceAutomation;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.FeatureMenus;
import de.richmarkdown.ui.dialogs.WritingAssistActions;
import de.richmarkdown.features.editing.EditingCommands;
import de.richmarkdown.io.InsertionContent;
import de.richmarkdown.io.MarkdownLibraryStore;
import java.time.Clock;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

/** Explicitly exposed application commands. Their native handlers retain host UI and policy checks. */
final class WorkspaceCommands {
    private WorkspaceCommands() { }

    private static final Set<String> ALLOWED = Set.of(
            "menu.new", "menu.newFromTemplate", "menu.open", "menu.openReadOnly", "menu.save", "menu.saveAs",
            "menu.file.compareWith", "menu.print", "menu.quit", "file.printLayout",
            "menu.undo", "menu.redo", "menu.cut", "menu.copy", "menu.paste", "menu.selectAll", "menu.findReplace",
            "menu.findNext", "menu.link", "menu.horizontalRule", "menu.image", "menu.codeBlock", "menu.bold",
            "menu.italic", "menu.underline", "menu.strikethrough", "menu.inlineCode",
            "menu.heading1", "menu.heading2", "menu.heading3", "menu.heading4", "menu.heading5", "menu.heading6",
            "menu.body", "menu.quote", "menu.bulletList", "menu.numberedList", "menu.listStartNumber",
            "menu.indent", "menu.outdent", "menu.insertTable", "menu.statistics", "menu.tools.checkIssues",
            "menu.documentStructure", "menu.lineNumbers", "menu.maximize", "menu.minimize", "menu.closeAll",
            "menu.showHelp", "menu.about", "menu.licensing", "menu.thanks", "menu.recentFiles.clear",
            "edit.uppercase", "edit.lowercase", "edit.capitalizeSentences", "edit.sortLines", "edit.uniqueLines",
            "edit.moveParagraphUp", "edit.moveParagraphDown", "edit.moveColumnLeft", "edit.moveColumnRight", "edit.duplicateParagraph", "edit.selectParagraph",
            "edit.clearTextFormatting", "edit.removeLinks", "edit.ordinaryParagraph", "edit.pastePlainText",
            "edit.pasteMarkdown", "edit.pasteLiteralMarkdown", "links.inventory", "links.checkLocal",
            "links.checkWeb", "links.replaceDestination", "table.pasteTsv", "table.importDelimited",
            "table.exportDelimited", "table.copyRegion", "table.pasteRegion", "table.sortColumns", "table.transpose",
            "table.duplicateRow", "table.duplicateColumn", "table.moveRow", "table.moveColumn",
            "table.split", "table.joinNext", "table.calculateColumn", "table.openCalculation", "table.newCalculation", "view.distractionFree", "view.focusParagraph",
            "view.typewriter", "view.readingWidth", "ui.mode.classic", "ui.mode.ribbon", "tools.writingDashboard",
            "tools.accessibility", "tabs.new", "tabs.next", "tabs.previous", "tabs.sideBySide", "tabs.closeSideView",
            "tabs.reopenClosed", "tabs.close", "speech.read", "speech.stop", "search.folder", "insert.codeAssistant",
            "insert.manageSnippets", "insert.saveSnippet", "insert.insertShortcut", "insert.manageTemplates",
            "insert.saveTemplate", "insert.dateTime", "insert.specialCharacter", "commands.search");

    private static final Map<String, String> VIEW_COMMANDS = Map.of(
            "view.zoomIn", "Increase zoom", "view.zoomOut", "Decrease zoom", "view.zoomReset", "Reset zoom",
            "navigation.back", "Navigate back", "navigation.forward", "Navigate forward",
            "structure.fold", "Fold chapter at requested position", "structure.expandAll", "Expand all chapters",
            "structure.depth", "Limit heading levels (1–6)", "structure.filter", "Filter chapter titles",
            "view.zoom", "Set zoom percentage (25–400)");

    private static final Map<String, String> INSERT_COMMANDS = Map.of(
            "library.insertSnippet", "Insert stored snippet by exact name (argument)",
            "library.newFromTemplate", "Create document from stored template by exact name (argument)");

    static void execute(EditorWindow window, String id, int position, String argument, Runnable guard) {
        switch (id) {
            case "view.zoomIn" -> window.getZoomController().zoomIn();
            case "view.zoomOut" -> window.getZoomController().zoomOut();
            case "view.zoomReset" -> window.getZoomController().resetZoom();
            case "view.zoom" -> window.getZoomController().setZoom(Integer.parseInt(argument));
            case "navigation.back" -> window.navigateBack();
            case "navigation.forward" -> window.navigateForward();
            case "structure.fold" -> window.getStructureView().foldChapterAt(position);
            case "structure.expandAll" -> window.getStructureView().expandChapters();
            case "structure.depth" -> window.getStructureView().getMaximumLevel().setValue(Integer.parseInt(argument));
            case "structure.filter" -> window.getStructureView().getSearchField().setText(argument);
            case "insert.specialCharacter", "insert.dateTime", "insert.insertShortcut" -> {
                if (argument.isEmpty()) window.getCommandRegistry().execute(id);
                else insert(window, id, argument, guard);
            }
            case "library.insertSnippet", "library.newFromTemplate" -> insert(window, id, argument, guard);
            default -> window.getCommandRegistry().execute(id);
        }
    }

    private static void insert(EditorWindow window, String id, String argument, Runnable guard) {
        var commands = new EditingCommands(window.getEditor());
        var caret = window.getEditor().getInternalCaretPosition();
        var selection = window.getEditorControl().getSelection();
        Consumer<String> paste = value -> {
            guard.run();
            if (caret != window.getEditor().getInternalCaretPosition()
                    || !Objects.equals(selection, window.getEditorControl().getSelection()))
                throw new IllegalStateException("Insertion location changed");
            commands.paste(value, true);
        };
        switch (id) {
            case "insert.specialCharacter" -> commands.paste(InsertionContent.codePoint(argument), false);
            case "insert.dateTime" -> commands.paste(dateTime(argument), false);
            case "insert.insertShortcut" -> WritingAssistActions.insertShortcut(window.getDialogOwner(), argument, paste);
            case "library.insertSnippet" -> WritingAssistActions.useNamedEntry(window.getDialogOwner(),
                    MarkdownLibraryStore.Kind.SNIPPET, argument, paste);
            case "library.newFromTemplate" -> WritingAssistActions.useNamedEntry(window.getDialogOwner(),
                    MarkdownLibraryStore.Kind.TEMPLATE, argument, value -> {
                        guard.run();
                        FeatureMenus.newFromMarkdown(window, value);
                    });
            default -> throw new IllegalArgumentException("Unknown insertion command");
        }
    }

    private static String dateTime(String mode) {
        var clock = Clock.systemDefaultZone();
        var locale = Locale.getDefault();
        return switch (mode) {
            case "DATE" -> InsertionContent.date(clock, locale, false);
            case "ISO_DATE" -> InsertionContent.date(clock, locale, true);
            case "TIME" -> InsertionContent.time(clock, locale, false);
            case "TIME_SECONDS" -> InsertionContent.time(clock, locale, true);
            default -> throw new IllegalArgumentException("Unknown date/time format");
        };
    }

    static void validateArgument(String id, String argument) {
        switch (id) {
            case "view.zoom", "structure.depth" -> {
                int value = Integer.parseInt(argument);
                if (id.equals("view.zoom") ? value < 25 || value > 400 : value < 1 || value > 6)
                    throw new IllegalArgumentException("Invalid view setting");
            }
            case "structure.filter" -> { }
            case "insert.specialCharacter" -> { if (!argument.isEmpty()) InsertionContent.codePoint(argument); }
            case "insert.dateTime" -> { if (!argument.isEmpty()) dateTime(argument); }
            case "insert.insertShortcut" -> {
                if (!argument.isEmpty() && (argument.length() > 40 || argument.chars().anyMatch(Character::isWhitespace)))
                    throw new IllegalArgumentException("Invalid shortcut");
            }
            case "library.insertSnippet", "library.newFromTemplate" -> {
                if (argument.isBlank() || argument.length() > 120 || argument.chars().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid library name");
            }
            default -> {
                if (!argument.isEmpty()) throw new IllegalArgumentException("Unexpected command argument");
            }
        }
    }

    static boolean allowed(String id, String caller) {
        return ALLOWED.contains(id) || VIEW_COMMANDS.containsKey(id) || INSERT_COMMANDS.containsKey(id)
                || id.matches("menu\\.recentFiles\\.[1-9][0-9]?")
                || id.matches("menu\\.lineWrap\\.[A-Z_]+")
                || id.matches("menu\\.language\\.[A-Za-z_-]+")
                || id.startsWith("plugin.") && !id.startsWith("plugin." + caller + "/");
    }

    static List<WorkspaceAutomation.Command> catalog(EditorWindow window, String caller) {
        var registry = window.getCommandRegistry();
        registry.refresh();
        var result = new ArrayList<>(registry.commands().stream().filter(command -> allowed(command.id(), caller))
                .map(command -> new WorkspaceAutomation.Command(command.id(), command.label(), command.isEnabled())).toList());
        VIEW_COMMANDS.forEach((id, label) -> result.add(new WorkspaceAutomation.Command(id, label, available(window, caller, id))));
        INSERT_COMMANDS.forEach((id, label) -> result.add(new WorkspaceAutomation.Command(id, label, available(window, caller, id))));
        return List.copyOf(result);
    }

    static boolean available(EditorWindow window, String caller, String id) {
        var registry = window.getCommandRegistry();
        registry.refresh();
        if (INSERT_COMMANDS.containsKey(id)) return !window.isReadOnly();
        if (VIEW_COMMANDS.containsKey(id)) return switch (id) {
            case "navigation.back" -> window.getNavigationHistory().canGoBack();
            case "navigation.forward" -> window.getNavigationHistory().canGoForward();
            default -> true;
        };
        return allowed(id, caller) && registry.ids().contains(id) && registry.get(id).isEnabled();
    }
}
