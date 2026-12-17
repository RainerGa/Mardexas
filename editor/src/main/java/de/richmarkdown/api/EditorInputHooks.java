/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.*;
import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.event.EventHandler;
import javafx.scene.input.*;

/** Host evaluation inspects at most 256 preceding units. No IPC on an unmatched key. */
final class EditorInputHooks implements AutoCloseable {
    private final MarkdownEditor editor;
    private final RichTextArea control;
    private final EditorHooks.Registration registration;
    private final Function<EditorHooks.Key,CompletionStage<EditorHooks.Result>> dispatch;
    private final Consumer<EditorWidgetContribution.Widget> widget;
    private final EventHandler<KeyEvent> pressed = this::pressed;
    private final EventHandler<KeyEvent> typed = this::typed;
    private final List<java.util.regex.Pattern> patterns;
    private final List<java.util.regex.Pattern> contextPatterns;
    private boolean fullLine;
    private boolean closed;
    private static final Object HOST_REPLAY = new Object();
    static boolean isHostReplay(RichTextArea control) { return control.getProperties().containsKey(HOST_REPLAY); }
    static void hostReplay(RichTextArea control, Runnable action) {
        Object previous = control.getProperties().put(HOST_REPLAY, Boolean.TRUE);
        try { action.run(); }
        finally { if (previous == null) control.getProperties().remove(HOST_REPLAY); else control.getProperties().put(HOST_REPLAY, previous); }
    }
    EditorInputHooks(MarkdownEditor editor, EditorHooks.Registration registration,
            Function<EditorHooks.Key,CompletionStage<EditorHooks.Result>> dispatch, Consumer<EditorWidgetContribution.Widget> widget) {
        this.editor = editor; control = editor.getControl(); this.registration = registration; this.dispatch = dispatch; this.widget = widget;
        patterns = registration.rules().stream().map(rule -> compile(rule.pattern())).toList();
        contextPatterns = registration.contexts().stream().map(EditorInputHooks::compile).toList();
        control.addEventFilter(KeyEvent.KEY_PRESSED, pressed); control.addEventFilter(KeyEvent.KEY_TYPED, typed);
    }
    private static java.util.regex.Pattern compile(EditorHooks.Pattern pattern) {
        return java.util.regex.Pattern.compile(pattern.regex() ? pattern.value() : java.util.regex.Pattern.quote(pattern.value()));
    }
    private String prefix(RichTextAreaSkin skin, boolean context) {
        int caret = skin.getViewModel().getCaretPosition();
        if (caret < 0) return "";
        var buffer = skin.getViewModel().getTextBuffer();
        var paragraph = skin.getViewModel().getParagraphWithCaret();
        int begin = context && paragraph.isPresent() ? Math.min(caret, paragraph.get().getStart()) : Math.max(0, caret - 256);
        int end = Math.min(caret, begin + 256);
        // Atomic objects cannot expand this bounded look-behind into arbitrarily large URLs.
        var value = new StringBuilder(256);
        buffer.walkFragments((unit, decoration) -> {
            if (unit instanceof TextUnit) value.append(unit.getText()); else value.append('\ufffc');
        }, begin, end);
        int newline = value.lastIndexOf("\n");
        fullLine = paragraph.isPresent() && begin == paragraph.get().getStart() || begin == 0 || newline >= 0;
        return newline < 0 ? value.toString() : value.substring(newline + 1);
    }
    private boolean context(RichTextAreaSkin skin) {
        String prefix = prefix(skin, true);
        for (int i = 0; i < contextPatterns.size(); i++) {
            var pattern = registration.contexts().get(i);
            var matcher = contextPatterns.get(i).matcher(prefix);
            if (pattern.lineStartOnly() ? fullLine && matcher.lookingAt() : matcher.find()) return true;
        }
        return false;
    }
    private void pressed(KeyEvent event) {
        if (closed || isHostReplay(control) || event.isConsumed() || event.isControlDown() || event.isAltDown() || event.isMetaDown() || !control.isEditable() || !(control.getSkin() instanceof RichTextAreaSkin skin)) return;
        EditorHooks.Key key = switch (event.getCode()) {
            case ENTER -> EditorHooks.Key.ENTER; case TAB -> event.isShiftDown() ? EditorHooks.Key.SHIFT_TAB : EditorHooks.Key.TAB;
            case BACK_SPACE -> EditorHooks.Key.BACKSPACE; default -> null;
        };
        if (key == null || !registration.keys().contains(key) || !context(skin)) return;
        event.consume(); var buffer = skin.getViewModel().getTextBuffer(); long version = buffer.getRevision(); int caret = skin.getViewModel().getCaretPosition();
        CompletionStage<EditorHooks.Result> result;
        try { result = dispatch.apply(key); } catch (RuntimeException failed) { result = CompletableFuture.failedFuture(failed); }
        result.toCompletableFuture().completeOnTimeout(EditorHooks.Result.declined(), registration.timeoutMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((value, failure) -> Platform.runLater(() -> {
                    if (control.getSkin() != skin || skin.getViewModel().getTextBuffer() != buffer || buffer.getRevision() != version
                            || skin.getViewModel().getCaretPosition() != caret) return;
                    if (closed || failure != null || value == null || !value.handled()) {
                        hostReplay(control, () -> control.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, event.getCharacter(), event.getText(), event.getCode(), event.isShiftDown(), event.isControlDown(), event.isAltDown(), event.isMetaDown())));
                    }
                }));
    }
    private void typed(KeyEvent event) {
        if (closed || event.isConsumed() || !control.isEditable() || event.isControlDown() || event.isMetaDown() || event.getCharacter().isEmpty()
                || event.getCharacter().codePoints().anyMatch(Character::isISOControl) || !(control.getSkin() instanceof RichTextAreaSkin skin)) return;
        var selected = control.getSelection(); if (selected != null && selected.isDefined() && selected.getStart() != selected.getEnd()) return;
        String prefix = prefix(skin, false), candidate = prefix + event.getCharacter();
        for (int i = 0; i < patterns.size(); i++) {
            var rule = registration.rules().get(i); var matcher = patterns.get(i).matcher(candidate); int start = -1;
            while (matcher.find()) if (matcher.end() == candidate.length() && (!rule.pattern().lineStartOnly() || fullLine && matcher.start() == 0)) { start = matcher.start(); break; }
            if (start < 0) continue;
            if (prefix.substring(Math.min(start, prefix.length())).indexOf('\ufffc') >= 0) return;
            int caret = skin.getViewModel().getCaretPosition();
            // Prefix rules operate only on ordinary text, never partial images, blocks or emoji units.
            String nativePrefix = skin.getViewModel().getTextBuffer().getText(Math.max(0, caret - (prefix.length() - start)), caret);
            if (nativePrefix.length() != prefix.length() - start) return;
            int exportedCaret = skin.getViewModel().getTextBuffer().getExportedPosition(caret);
            String replacement = rule.action().replacePrefix();
            Document insertion = new Document(replacement);
            if (rule.action().textStyle() != null && !replacement.isEmpty()) insertion = EditorPluginSession.formatted(insertion,
                    new DocumentFormatting(registration.documentId(), 0, List.of(new DocumentFormatting.Span(0, replacement.length(), null, null, null, null, rule.action().textStyle()))));
            int replaceStart = exportedCaret - nativePrefix.length();
            if (rule.action().paragraphStyle() != null) {
                // Paragraph actions include the untouched suffix, including an empty
                // replacement. Commit text, paragraph style and shifted anchors together.
                var source = editor.getDocumentSnapshot();
                var result = de.richmarkdown.features.editing.DocumentEdits.replace(source, replaceStart, exportedCaret, insertion);
                int paragraphStart = result.getText().lastIndexOf('\n', Math.max(-1, replaceStart - 1)) + 1;
                int newline = result.getText().indexOf('\n', replaceStart + replacement.length());
                int paragraphEnd = newline < 0 ? result.getText().length() : newline + 1;
                result = PluginParagraphEdits.apply(result, new DocumentParagraphFormatting(registration.documentId(), 0,
                        List.of(new DocumentParagraphFormatting.Span(paragraphStart, paragraphEnd, rule.action().paragraphStyle()))));
                result = new Document(result.getText(), result.getDecorations(), replaceStart + replacement.length(), result.getPageFormat(), result.getHeadersFooters(),
                        source.getAttributes().edited(replaceStart, exportedCaret - replaceStart, replacement.length()));
                event.consume(); editor.replaceDocument(result);
            } else {
                event.consume(); editor.replaceRange(replaceStart, exportedCaret, insertion, Selection.UNDEFINED);
            }
            if (rule.action().widget() != null) widget.accept(rule.action().widget());
            return;
        }
    }
    @Override public void close() { closed = true; control.removeEventFilter(KeyEvent.KEY_PRESSED, pressed); control.removeEventFilter(KeyEvent.KEY_TYPED, typed); }
}
