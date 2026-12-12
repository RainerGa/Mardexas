/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.plugins.InputRule;
import de.richmarkdown.plugins.InputRules;
import java.util.BitSet;
import java.util.List;
import javafx.beans.value.ChangeListener;
import javafx.event.EventHandler;
import javafx.scene.input.KeyEvent;

/** Host-only literal expansion after event filters and before the builtin atomic text insertion. */
final class EditorInputRules implements AutoCloseable {
    private final RichTextArea control;
    private InputRules rules;
    private BitSet endings;
    private EventHandler<? super KeyEvent> original;
    private final EventHandler<KeyEvent> wrapper = this::typed;
    private final ChangeListener<EventHandler<? super KeyEvent>> changed = this::handlerChanged;

    private void handlerChanged(javafx.beans.value.ObservableValue<? extends EventHandler<? super KeyEvent>> observable,
            EventHandler<? super KeyEvent> previous, EventHandler<? super KeyEvent> current) {
        if (current != wrapper) { original = current; control.setOnKeyTyped(wrapper); }
    }

    EditorInputRules(RichTextArea control, List<InputRule> rules) {
        this.control = control;
        setRules(rules);
        original = control.getOnKeyTyped();
        control.setOnKeyTyped(wrapper);
        control.onKeyTypedProperty().addListener(changed);
    }

    void setRules(List<InputRule> value) {
        var index = new InputRules(value);
        var terminals = new BitSet();
        for (var rule : value) {
            String trigger = rule.trigger();
            terminals.set(trigger.charAt(trigger.length() - 1));
        }
        rules = index;
        endings = terminals;
    }

    private void typed(KeyEvent event) {
        if (original == null) return;
        String text = event.getCharacter();
        // A literal trigger must end with the last typed UTF-16 unit. Reject impossible
        // endings before fetching selection, caret or document text on the FX thread.
        if (text.isEmpty() || !endings.get(text.charAt(text.length() - 1))) {
            original.handle(event);
            return;
        }
        var selection = control.getSelection();
        if (!event.isConsumed() && control.isEditable() && !event.isControlDown() && !event.isMetaDown()
                && !text.isEmpty() && text.length() <= 32 && text.codePoints().noneMatch(Character::isISOControl)
                && (selection == null || !selection.isDefined() || selection.getStart() == selection.getEnd())
                && control.getSkin() instanceof RichTextAreaSkin skin) {
            int caret = skin.getViewModel().getCaretPosition();
            var buffer = skin.getViewModel().getTextBuffer();
            if (caret >= 0 && caret <= buffer.getTextLength()) {
                String candidate = buffer.getText(Math.max(0, caret - 32), caret) + text;
                var match = rules.match(candidate, candidate.length());
                if (match.isPresent()) {
                    var expanded = new KeyEvent(event.getSource(), event.getTarget(), KeyEvent.KEY_TYPED,
                            text + match.get().suffix(), event.getText(), event.getCode(), event.isShiftDown(),
                            event.isControlDown(), event.isAltDown(), event.isMetaDown());
                    original.handle(expanded);
                    if (expanded.isConsumed()) event.consume();
                    return;
                }
            }
        }
        original.handle(event);
    }

    @Override public void close() {
        control.onKeyTypedProperty().removeListener(changed);
        if (control.getOnKeyTyped() == wrapper) control.setOnKeyTyped(original);
        original = null;
    }
}
