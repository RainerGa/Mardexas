/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
import java.util.concurrent.*;

/** Bounded host registrations and asynchronous contextual callbacks. */
public final class EditorHooks {
    private EditorHooks() { }
    public enum Key { ENTER, TAB, SHIFT_TAB, BACKSPACE }
    public enum Lifecycle { WILL_SAVE, WILL_CLOSE, PASTE_TRANSFORM }
    public enum TimeoutPolicy { ALLOW, BLOCK }
    public record Pattern(String value, boolean regex, boolean lineStartOnly) {
        public Pattern {
            value = V2Checks.text(value, 64); if (value.isEmpty()) throw new IllegalArgumentException("Empty pattern");
            // Deliberately linear grammar: literals plus bounded runs of digits, spaces or word characters.
            if (regex && !value.matches("(?:[a-zA-Z0-9 _.,:;!/#=<>\\-]|\\\\[dws]\\{[1-9][0-9]?\\})+")) throw new IllegalArgumentException("Unsupported bounded pattern");
            if (regex) java.util.regex.Pattern.compile(value);
        }
    }
    public record Action(String replacePrefix, DocumentParagraphFormatting.Style paragraphStyle,
            DocumentFormatting.Style textStyle, EditorWidgetContribution.Widget widget) {
        public Action { replacePrefix = V2Checks.text(replacePrefix, 256); }
    }
    public record InputRule(String id, Pattern pattern, Action action) {
        public InputRule { id = V2Checks.id(id); Objects.requireNonNull(pattern); Objects.requireNonNull(action); }
    }
    public record Registration(String documentId, List<InputRule> rules, List<Pattern> contexts, Set<Key> keys,
            boolean interactions, Set<Lifecycle> lifecycle, int timeoutMillis, TimeoutPolicy timeoutPolicy) {
        public Registration {
            documentId = V2Checks.id(documentId); rules = List.copyOf(rules); contexts = List.copyOf(contexts); keys = Set.copyOf(keys); lifecycle = Set.copyOf(lifecycle); Objects.requireNonNull(timeoutPolicy);
            if (rules.size() > 32 || contexts.size() > 16 || timeoutMillis < 10 || timeoutMillis > 2000 || rules.stream().map(InputRule::id).distinct().count() != rules.size()) throw new IllegalArgumentException("Hook budget");
        }
    }
    public record Request(String documentId, long revision, String id, String kind, int position, String text) {
        public Request { new DocumentModelV2.Query(documentId, revision); id = V2Checks.id(id); kind = V2Checks.text(kind, 64); text = V2Checks.text(text, 16384); if (position < 0) throw new IllegalArgumentException("Position"); }
    }
    public record Result(boolean handled, boolean allow, String reason, String text) {
        public Result { reason = V2Checks.text(reason, 1024); text = V2Checks.text(text, 16384); }
        public static Result declined() { return new Result(false, true, "", ""); }
    }
    public interface Host {
        default CompletionStage<Void> registerHooks(Registration registration) { return CompletableFuture.failedFuture(new UnsupportedOperationException("Host hooks unavailable")); }
    }
}
