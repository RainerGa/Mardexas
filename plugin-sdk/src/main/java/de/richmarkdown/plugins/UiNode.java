/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;

/** Bounded native UI tree. Values are data; CSS, markup, reflection and executable expressions are absent. */
public record UiNode(String id, Kind kind, String label, String value, boolean enabled, boolean visible,
        boolean required, int min, int max, List<String> options, List<Column> columns,
        List<Row> rows, List<UiNode> children) {
    public enum Kind { VBOX, HBOX, GRID, SCROLL, TABS, LABEL, BADGE, PROGRESS, SEPARATOR, CODE_PREVIEW,
        TEXT_FIELD, TEXT_AREA, CHECK_BOX, COMBO_BOX, SPIN_INTEGER, BUTTON, LIST_VIEW, TABLE_VIEW, DATE_PICKER, FLOW, CHAT_MESSAGE, COMPOSER, PRIMARY_BUTTON, NETWORK_BUTTON, DETAILS, HEADING, ACTION_CARD, CARD_GRID, ICON_BUTTON, VERTICAL_SPLIT }
    public record Column(String id, String label, boolean sortable) {
        public Column { id = V2Checks.id(id); label = V2Checks.text(label, 128); }
    }
    public record Row(String id, Map<String,String> cells) {
        public Row {
            id = V2Checks.id(id); cells = Map.copyOf(cells);
            if (cells.size() > 16) throw new IllegalArgumentException("Column budget");
            cells.forEach((key, text) -> { V2Checks.id(key); V2Checks.text(text, 4096); });
        }
    }
    public UiNode {
        id = V2Checks.id(id); Objects.requireNonNull(kind); label = V2Checks.text(label, 1024); value = V2Checks.text(value, 16384);
        options = List.copyOf(options); columns = List.copyOf(columns); rows = List.copyOf(rows); children = List.copyOf(children);
        if (min > max || min < -1_000_000 || max > 1_000_000 || options.size() > 256 || rows.size() > 1024 || columns.size() > 16)
            throw new IllegalArgumentException("UI budget");
        options.forEach(text -> V2Checks.text(text, 1024));
        if (!Set.of(Kind.VBOX, Kind.HBOX, Kind.GRID, Kind.SCROLL, Kind.TABS, Kind.FLOW, Kind.DETAILS, Kind.CARD_GRID, Kind.VERTICAL_SPLIT).contains(kind) && !children.isEmpty())
            throw new IllegalArgumentException("Leaf with children");
        if ((kind == Kind.SCROLL || kind == Kind.DETAILS) && children.size() > 1) throw new IllegalArgumentException("Scroll content");
        if (columns.stream().map(Column::id).distinct().count() != columns.size()
                || rows.stream().map(Row::id).distinct().count() != rows.size()) throw new IllegalArgumentException("Duplicate UI key");
        if (kind == Kind.VERTICAL_SPLIT && (children.size() != 2 || min < 1 || min > 99))
            throw new IllegalArgumentException("Expected two regions and a lower percentage from 1 to 99");
        if (kind == Kind.ICON_BUTTON && (options.size() != 1 || options.getFirst().isBlank()))
            throw new IllegalArgumentException("Expected one command icon");
        if (kind == Kind.SCROLL && options.contains("limit") && (min < 1 || min > 99))
            throw new IllegalArgumentException("Invalid scroll height limit");
        if (kind == Kind.TABLE_VIEW) {
            var keys = columns.stream().map(Column::id).collect(java.util.stream.Collectors.toSet());
            if (rows.stream().anyMatch(row -> !keys.containsAll(row.cells().keySet()))) throw new IllegalArgumentException("Unknown table column");
        }
        if (kind == Kind.CHECK_BOX && !Set.of("true", "false").contains(value)) throw new IllegalArgumentException("Boolean value");
        if (kind == Kind.COMBO_BOX && !value.isEmpty() && !options.contains(value)) throw new IllegalArgumentException("Unknown option");
        if (kind == Kind.DATE_PICKER && !value.isEmpty()) {
            if (value.length() != 10) throw new IllegalArgumentException("Expected ISO date");
            try { java.time.LocalDate.parse(value); }
            catch (java.time.format.DateTimeParseException invalid) { throw new IllegalArgumentException("Invalid date", invalid); }
        }
        if (kind == Kind.SPIN_INTEGER) { int number = Integer.parseInt(value); if (number < min || number > max) throw new IllegalArgumentException("Integer value"); }
        if (kind == Kind.PROGRESS) { double number = Double.parseDouble(value); if (!Double.isFinite(number) || number < -1 || number > 1) throw new IllegalArgumentException("Progress value"); }
        int ownCharacters = characters(id, label, value, options, columns, rows);
        validateTree(id, children, ownCharacters);
    }
    private static void validateTree(String root, List<UiNode> children, int ownCharacters) {
        record Entry(UiNode node, int depth) { }
        var pending = new ArrayDeque<Entry>(); children.forEach(child -> pending.add(new Entry(child, 1)));
        var ids = new HashSet<String>(); ids.add(root); int characters = ownCharacters;
        if (characters > 262144) throw new IllegalArgumentException("UI text budget");
        while (!pending.isEmpty()) {
            var entry = pending.removeFirst(); var node = entry.node();
            characters += characters(node.id(), node.label(), node.value(), node.options(), node.columns(), node.rows());
            if (!ids.add(node.id()) || ids.size() > 256 || entry.depth() > 12 || characters > 262144) throw new IllegalArgumentException("UI tree budget");
            node.children().forEach(child -> pending.add(new Entry(child, entry.depth() + 1)));
        }
    }
    private static int characters(String id, String label, String value, List<String> options, List<Column> columns, List<Row> rows) {
        int total = id.length() + label.length() + value.length();
        for (var option : options) total += option.length();
        for (var column : columns) total += column.id().length() + column.label().length();
        for (var row : rows) {
            total += row.id().length();
            for (var cell : row.cells().entrySet()) total += cell.getKey().length() + cell.getValue().length();
        }
        return total;
    }
    public static UiNode leaf(String id, Kind kind, String label, String value) {
        return new UiNode(id, kind, label, value, true, true, false, 0, 100, List.of(), List.of(), List.of(), List.of());
    }
}
