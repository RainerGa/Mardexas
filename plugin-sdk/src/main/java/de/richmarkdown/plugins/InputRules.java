/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Immutable reverse trie with at most 32 character probes per input event. */
public final class InputRules {
    private static final class Node {
        final Map<Character, Node> children = new HashMap<>();
        InputRule rule;
    }

    private final Node root = new Node();

    /** Indexes at most 1,000 rules. Duplicate triggers from one plugin are rejected. */
    public InputRules(List<InputRule> rules) {
        if (rules.size() > 1000) throw new IllegalArgumentException("Too many input rules");
        var seen = new java.util.HashSet<List<String>>();
        for (InputRule rule : rules.stream().sorted(Comparator.comparing(InputRule::pluginId)).toList()) {
            if (!seen.add(List.of(rule.pluginId(), rule.trigger()))) {
                throw new IllegalArgumentException("Duplicate input trigger");
            }
            Node node = root;
            for (int index = rule.trigger().length() - 1; index >= 0; index--) {
                node = node.children.computeIfAbsent(rule.trigger().charAt(index), ignored -> new Node());
            }
            if (node.rule == null) node.rule = rule;
        }
    }

    /** Finds the longest trigger ending at the caret. Call only after built-in rules decline. */
    public Optional<InputRule> match(String text, int caret) {
        if (caret < 0 || caret > text.length()) throw new IllegalArgumentException("Invalid caret");
        InputRule match = null;
        Node node = root;
        for (int index = caret - 1; index >= Math.max(0, caret - 32); index--) {
            node = node.children.get(text.charAt(index));
            if (node == null) break;
            if (node.rule != null) match = node.rule;
        }
        return Optional.ofNullable(match);
    }
}
