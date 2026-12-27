/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentParagraphFormatting;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.DocumentStructure;
import de.richmarkdown.plugins.WorkspaceAutomation;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.WorkspaceWindow;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javafx.stage.Window;

/** FX-thread-owned identities, revision guards and prepared workspace edit batches. */
final class WorkspaceAutomationSession {
    private static final long MAX_BATCH_LENGTH = 16L * 1024 * 1024;
    private final Map<EditorWindow, Entry> entries = new LinkedHashMap<>();
    private Undo lastUndo;

    private static final class Entry {
        final EditorWindow window;
        final String id = UUID.randomUUID().toString();
        Document document;
        long revision;

        Entry(EditorWindow window) { this.window = window; }

        DocumentSnapshot snapshot() {
            var current = window.getEditor().getDocumentSnapshot();
            if (document != current) {
                revision++;
                document = current;
            }
            return new DocumentSnapshot(id, revision, current.getText(),
                    window.isReadOnly() || !window.getEditor().getControl().isEditable());
        }

        WorkspaceAutomation.OpenDocument metadata(EditorWindow origin) {
            var snapshot = snapshot();
            int start = -1, end = -1;
            if (window.getEditor().getControl().getSkin() instanceof RichTextAreaSkin skin) {
                var model = skin.getViewModel();
                var selection = model.getSelection();
                if (selection.isDefined()) {
                    start = model.getTextBuffer().getExportedPosition(selection.getStart());
                    end = model.getTextBuffer().getExportedPosition(selection.getEnd());
                }
            }
            return new WorkspaceAutomation.OpenDocument(
                    new WorkspaceAutomation.Reference(id, revision), window.getTitle(), snapshot.text().length(),
                    snapshot.readOnly(), window.getEditor().isModified(), window == origin, start, end);
        }
    }

    record Captured(Entry entry, Document original, DocumentSnapshot snapshot, WorkspaceAutomation.Change change) { }
    record Prepared(Entry entry, Document original, Document result) { }
    private record Undo(String id, List<Prepared> originals, List<WorkspaceAutomation.Reference> revisions) { }

    WorkspaceAutomation.Result execute(EditorWindow origin, WorkspaceAutomation.Request request, String pluginId, Runnable authorize) {
        refresh(origin);
        return switch (request.operation()) {
            case LIST -> result(origin, "", null, null);
            case READ_RANGE -> {
                var entry = require(request.target());
                yield new WorkspaceAutomation.Result(List.of(),
                        DocumentSlice.from(entry.snapshot(), request.start(), request.end()), null, "");
            }
            case STRUCTURE -> {
                var entry = require(request.target());
                var snapshot = entry.snapshot();
                var query = new DocumentStructure.Query(entry.id, entry.revision, request.start(), request.end());
                query.validateAgainst(snapshot);
                yield new WorkspaceAutomation.Result(List.of(), null,
                        PluginDocumentStructure.read(entry.document, query, snapshot.readOnly()), "");
            }
            case SEARCH -> {
                var snapshot = require(request.target()).snapshot();
                var matches = new ArrayList<WorkspaceAutomation.Match>();
                int offset = request.start();
                if (offset > snapshot.text().length()) throw new IllegalArgumentException("Search offset outside document");
                while (matches.size() < request.end()) {
                    int found = snapshot.text().indexOf(request.query(), offset);
                    if (found < 0) break;
                    offset = found + request.query().length();
                    matches.add(new WorkspaceAutomation.Match(found, offset));
                }
                yield new WorkspaceAutomation.Result(List.of(), null, null, "", matches);
            }
            case VERIFY -> {
                for (var source : request.sources()) require(source);
                yield new WorkspaceAutomation.Result(List.of(), null, null, "");
            }
            case FOCUS, REVEAL -> {
                var entry = require(request.target());
                var workspace = entry.window.getWorkspace();
                if (workspace != null) {
                    workspace.focusDocument(entry.window);
                    workspace.toFront();
                } else entry.window.toFront();
                if (request.operation() == WorkspaceAutomation.Operation.REVEAL) {
                    var snapshot = entry.snapshot();
                    new de.richmarkdown.plugins.DocumentPosition(entry.id, entry.revision, request.start()).validateAgainst(snapshot);
                    entry.window.getEditor().revealProjectPosition(request.start(), snapshot.text());
                }
                yield new WorkspaceAutomation.Result(List.of(), null, null, "");
            }
            case COMMANDS -> new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(),
                    WorkspaceCommands.catalog(require(request.target()).window, pluginId));
            case COMMAND -> {
                for (var source : request.sources()) require(source);
                var entry = require(request.target());
                if (request.end() != 0) {
                    var snapshot = entry.snapshot();
                    new de.richmarkdown.plugins.DocumentPosition(entry.id, entry.revision, request.start()).validateAgainst(snapshot);
                    new de.richmarkdown.plugins.DocumentPosition(entry.id, entry.revision, request.end()).validateAgainst(snapshot);
                }
                WorkspaceCommands.validateArgument(request.query(), request.argument());
                if (!WorkspaceCommands.available(entry.window, pluginId, request.query()))
                    throw new SecurityException("Host command unavailable");
                // Dialogs and normal confirmation flows remain responsive beyond the broker callback deadline.
                javafx.application.Platform.runLater(() -> {
                    try {
                        authorize.run();
                        refresh(origin);
                        require(request.target());
                        for (var source : request.sources()) require(source);
                        if (!WorkspaceCommands.available(entry.window, pluginId, request.query())) return;
                        var workspace = entry.window.getWorkspace();
                        if (workspace != null) {
                            workspace.focusDocument(entry.window);
                            workspace.toFront();
                        } else entry.window.toFront();
                        if (request.end() != 0) {
                            var model = ((RichTextAreaSkin) entry.window.getEditor().getControl().getSkin()).getViewModel();
                            var buffer = model.getTextBuffer();
                            int start = buffer.getInternalPosition(request.start());
                            int end = buffer.getInternalPosition(request.end());
                            if (buffer.getExportedPosition(start) != request.start() || buffer.getExportedPosition(end) != request.end()) return;
                            model.setCaretPosition(end);
                            model.setSelection(new com.gluonhq.richtextarea.Selection(start, end));
                        }
                        WorkspaceCommands.execute(entry.window, request.query(), request.start(), request.argument(), () -> {
                            authorize.run();
                            refresh(origin);
                            require(request.target());
                            for (var source : request.sources()) require(source);
                        });
                    } catch (RuntimeException failure) {
                        System.getLogger(WorkspaceAutomationSession.class.getName()).log(System.Logger.Level.WARNING,
                                "Deferred host command could not be dispatched");
                    }
                });
                yield new WorkspaceAutomation.Result(List.of(), null, null, "");
            }
            case INSPECT -> {
                var entry = require(request.target());
                var snapshot = entry.snapshot();
                yield new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(), List.of(),
                        WorkspaceNativeDocuments.inspect(entry.document, snapshot,
                                de.richmarkdown.plugins.WorkspaceNative.Inspection.valueOf(request.query()), request.start(), request.end()));
            }
            case APPLY, PREVIEW -> throw new IllegalStateException("Workspace edits require preparation");
            case UNDO -> undo(request.transactionId());
        };
    }

    private void refresh(EditorWindow origin) {
        if (origin == null) throw new UnsupportedOperationException("Host workspace unavailable");
        var windows = new LinkedHashSet<EditorWindow>();
        var ownWorkspace = origin.getWorkspace();
        if (ownWorkspace == null) windows.add(origin);
        else windows.addAll(ownWorkspace.openDocuments());
        if (!windows.contains(origin)) throw new ConcurrentModificationException("Origin document closed");
        for (var stage : List.copyOf(Window.getWindows())) {
            if (stage instanceof WorkspaceWindow workspace) windows.addAll(workspace.openDocuments());
            else if (stage instanceof EditorWindow window && window.getWorkspace() == null) windows.add(window);
        }
        if (windows.size() > 256) throw new IllegalStateException("Workspace document budget exceeded");
        entries.keySet().retainAll(windows);
        for (var window : windows) entries.computeIfAbsent(window, Entry::new);
        if (lastUndo != null && lastUndo.originals().stream().anyMatch(edit -> !entries.containsKey(edit.entry().window)))
            lastUndo = null;
    }

    private Entry require(WorkspaceAutomation.Reference reference) {
        var entry = entries.values().stream().filter(value -> value.id.equals(reference.id())).findFirst()
                .orElseThrow(() -> new ConcurrentModificationException("Workspace document closed or unknown"));
        if (entry.snapshot().revision() != reference.revision())
            throw new ConcurrentModificationException("Workspace document revision changed");
        return entry;
    }

    List<Captured> capture(EditorWindow origin, WorkspaceAutomation.Request request) {
        refresh(origin);
        for (var source : request.sources()) require(source);
        var captured = new ArrayList<Captured>();
        long length = 0;
        for (var change : request.changes()) {
            var entry = require(change.target());
            var snapshot = entry.snapshot();
            length += snapshot.text().length();
            if (length > MAX_BATCH_LENGTH) throw new IllegalArgumentException("Workspace edit preparation budget exceeded");
            if (snapshot.readOnly()) throw new IllegalStateException("Document is read-only");
            captured.add(new Captured(entry, entry.document, snapshot, change));
        }
        return List.copyOf(captured);
    }

    static List<Prepared> prepare(List<Captured> captured, Set<String> permissions, String pluginId) {
        var prepared = new ArrayList<Prepared>();
        for (var item : captured) {
            var entry = item.entry();
            var snapshot = item.snapshot();
            var original = item.original();
            var change = item.change();
            Document updated;
            if (change.nativeEdit() != null) {
                updated = WorkspaceNativeDocuments.edit(original, snapshot, change.nativeEdit(), pluginId);
            } else if (!change.text().isEmpty() || change.literal() != null) {
                var text = change.literal() == null ? change.text() : literalEdits(snapshot, change.literal());
                if (text.isEmpty()) continue;
                var edit = new DocumentEdit(snapshot.documentId(), snapshot.revision(), text);
                edit.validateAgainst(snapshot);
                updated = PluginContentEdits.textPreservingStyle(original, edit, permissions);
            } else {
                var spans = change.heading() == null ? change.paragraphs() : headingSpans(original, snapshot, change.heading());
                if (spans.isEmpty()) continue;
                var edit = new DocumentParagraphFormatting(snapshot.documentId(), snapshot.revision(), spans);
                edit.validateAgainst(snapshot);
                updated = PluginParagraphEdits.apply(original, edit);
            }
            prepared.add(new Prepared(entry, original, updated));
        }
        return List.copyOf(prepared);
    }

    WorkspaceAutomation.Result preview(EditorWindow origin, WorkspaceAutomation.Request request, List<Prepared> prepared) {
        refresh(origin);
        for (var source : request.sources()) require(source);
        for (var change : request.changes()) {
            if (require(change.target()).snapshot().readOnly()) throw new IllegalStateException("Document is read-only");
        }
        var changes = new com.google.gson.JsonArray();
        boolean individual = request.changes().stream().mapToInt(change -> Math.max(1, change.text().size())).sum() <= 32;
        var requested = request.changes().stream().collect(java.util.stream.Collectors.toMap(change -> change.target().id(), change -> change));
        for (var edit : prepared) {
            var before = edit.original();
            var after = edit.result();
            if (before.equals(after)) continue;
            var change = requested.get(edit.entry().id);
            if (individual && !change.text().isEmpty()) {
                for (int index = 0; index < change.text().size(); index++) {
                    var replacement = change.text().get(index);
                    String original = before.getText().substring(replacement.start(), replacement.end());
                    if (original.equals(replacement.text())) continue;
                    var part = new com.google.gson.JsonObject();
                    part.addProperty("id", edit.entry().id);
                    part.addProperty("title", edit.entry().window.getTitle());
                    part.addProperty("index", index);
                    part.addProperty("start", replacement.start());
                    part.addProperty("before", previewText(original));
                    part.addProperty("after", previewText(replacement.text()));
                    part.addProperty("formatChanged", false);
                    part.addProperty("attributesChanged", false);
                    changes.add(part);
                }
                continue;
            }
            var item = new com.google.gson.JsonObject();
            item.addProperty("id", edit.entry().id);
            item.addProperty("title", edit.entry().window.getTitle());
            boolean formatChanged = !before.getDecorations().equals(after.getDecorations());
            var oldText = before.getText();
            var newText = after.getText();
            if (formatChanged && oldText.equals(newText)) {
                var writer = new de.richmarkdown.markdown.MarkdownWriter();
                oldText = writer.write(before);
                newText = writer.write(after);
            }
            int prefix = 0;
            while (prefix < Math.min(oldText.length(), newText.length())
                    && oldText.charAt(prefix) == newText.charAt(prefix)) prefix++;
            if (prefix > 0 && prefix < oldText.length() && Character.isLowSurrogate(oldText.charAt(prefix))) prefix--;
            int suffix = 0;
            while (suffix < Math.min(oldText.length(), newText.length()) - prefix
                    && oldText.charAt(oldText.length() - suffix - 1) == newText.charAt(newText.length() - suffix - 1)) suffix++;
            if (suffix > 0 && (Character.isLowSurrogate(oldText.charAt(oldText.length() - suffix))
                    || Character.isLowSurrogate(newText.charAt(newText.length() - suffix)))) suffix--;
            item.addProperty("start", prefix);
            item.addProperty("before", previewText(oldText.substring(prefix, oldText.length() - suffix)));
            item.addProperty("after", previewText(newText.substring(prefix, newText.length() - suffix)));
            item.addProperty("formatChanged", formatChanged);
            item.addProperty("attributesChanged", !before.getAttributes().equals(after.getAttributes())
                    || !java.util.Objects.equals(before.getPageFormat(), after.getPageFormat())
                    || !before.getHeadersFooters().equals(after.getHeadersFooters()));
            changes.add(item);
        }
        return new WorkspaceAutomation.Result(List.of(), null, null, "", List.of(), List.of(), changes);
    }

    private static String previewText(String text) {
        if (text.length() <= 600) return text;
        int end = Character.isHighSurrogate(text.charAt(599)) ? 599 : 600;
        return text.substring(0, end) + "… (" + text.length() + " UTF-16)";
    }

    WorkspaceAutomation.Result apply(EditorWindow origin, WorkspaceAutomation.Request request, List<Prepared> prepared) {
        refresh(origin);
        for (var source : request.sources()) require(source);
        for (var change : request.changes()) {
            if (require(change.target()).snapshot().readOnly()) throw new IllegalStateException("Document is read-only");
        }
        // No editor has been changed until every source and every replacement has passed validation.
        if (prepared.isEmpty()) return new WorkspaceAutomation.Result(List.of(), null, null, "");
        commit(prepared);
        String id = UUID.randomUUID().toString();
        var revisions = prepared.stream().map(edit -> {
            var snapshot = edit.entry().snapshot();
            return new WorkspaceAutomation.Reference(snapshot.documentId(), snapshot.revision());
        }).toList();
        lastUndo = new Undo(id, List.copyOf(prepared), revisions);
        return new WorkspaceAutomation.Result(List.of(), null, null, id);
    }

    private static List<de.richmarkdown.plugins.TextEdit> literalEdits(DocumentSnapshot snapshot, WorkspaceAutomation.LiteralChange change) {
        if (change.end() > snapshot.text().length()) throw new IllegalArgumentException("Literal range outside document");
        var edits = new ArrayList<de.richmarkdown.plugins.TextEdit>();
        int offset = change.start();
        while (offset < change.end()) {
            int start = snapshot.text().indexOf(change.find(), offset);
            if (start < 0 || start + change.find().length() > change.end()) break;
            offset = start + change.find().length();
            if (edits.size() >= 1000 || (long) (edits.size() + 1) * change.replacement().length() > 262144)
                throw new IllegalArgumentException("Literal replacement budget exceeded");
            if (!change.find().equals(change.replacement())) edits.add(new de.richmarkdown.plugins.TextEdit(start, offset, change.replacement()));
        }
        return edits;
    }

    private static List<DocumentParagraphFormatting.Span> headingSpans(Document original, DocumentSnapshot snapshot,
            WorkspaceAutomation.HeadingChange heading) {
        if (snapshot.readOnly() || heading.end() > snapshot.text().length())
            throw new IllegalArgumentException("Heading target unavailable");
        var spans = new ArrayList<DocumentParagraphFormatting.Span>();
        var style = new DocumentParagraphFormatting.Style(heading.to(), null, null, null, null, null, null, null, null);
        int start = 0;
        boolean more;
        do {
            var page = PluginDocumentStructure.read(original,
                    new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), start, DocumentStructure.MAX_PARAGRAPHS), false);
            for (var paragraph : page.paragraphs()) {
                if (paragraph.headingLevel() == heading.from() && paragraph.start() >= heading.start()
                        && paragraph.end() <= heading.end() && paragraph.tableRows() == 0 && !paragraph.codeBlock()) {
                    if (spans.size() == 1000) throw new IllegalArgumentException("Heading change budget");
                    spans.add(new DocumentParagraphFormatting.Span(paragraph.start(), paragraph.end(), style));
                }
            }
            start = page.nextStart();
            more = page.hasMore();
        } while (more && start <= heading.end());
        return spans;
    }

    private WorkspaceAutomation.Result undo(String id) {
        if (lastUndo == null || !lastUndo.id().equals(id))
            throw new ConcurrentModificationException("Workspace transaction no longer available");
        for (var revision : lastUndo.revisions()) {
            if (require(revision).snapshot().readOnly()) throw new IllegalStateException("Document is read-only");
        }
        var reverse = lastUndo.originals().stream()
                .map(edit -> new Prepared(edit.entry(), edit.entry().document, edit.original())).toList();
        commit(reverse);
        lastUndo = null;
        return new WorkspaceAutomation.Result(List.of(), null, null, "");
    }

    private static void commit(List<Prepared> edits) {
        var applied = new ArrayList<Prepared>();
        try {
            for (var edit : edits) {
                applied.add(edit);
                edit.entry().window.getEditor().replaceDocument(edit.result());
            }
        } catch (RuntimeException failure) {
            for (var edit : applied.reversed()) {
                try { edit.entry().window.getEditor().replaceDocument(edit.original()); }
                catch (RuntimeException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
            }
            throw failure;
        }
    }

    private WorkspaceAutomation.Result result(EditorWindow origin, String id, DocumentSlice slice, DocumentStructure structure) {
        return new WorkspaceAutomation.Result(entries.values().stream().map(entry -> entry.metadata(origin)).toList(),
                slice, structure, id);
    }

    void clear() {
        entries.clear();
        lastUndo = null;
    }
}
