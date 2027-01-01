package de.richmarkdown.features.editing;

import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import de.richmarkdown.features.tables.TableDocuments;
import de.richmarkdown.features.editing.DocumentEdits.Range;
import java.util.List;
import java.util.function.IntUnaryOperator;

import static de.richmarkdown.features.editing.DocumentEdits.*;

/** A local replacement in exported coordinates, including the active end of the selection. */
record BlockMove(Range range, Document replacement, Selection selection) {
    private record Item(Range range, ParagraphDecoration style) {
        int level() {
            return style == null ? 0 : style.getIndentationLevel();
        }

        boolean sibling(Item other) {
            return other != null && level() == other.level()
                    && (style == null || style.getGraphicType() == other.style.getGraphicType());
        }
    }

    private static Item item(Document source, int position) {
        String text = source.getText();
        if (position < 0 || position == text.length() && !text.endsWith("\n")) return null;
        Range range = paragraph(text, position);
        if (EditingContext.ordinaryParagraph(source, range)) return new Item(range, null);
        var style = style(source, range.start());
        return style == null || style.getGraphicType() == ParagraphDecoration.GraphicType.NONE
                || style.hasTableDecoration() ? null : new Item(range, style);
    }

    private static ParagraphDecoration style(Document source, int position) {
        for (var run : source.getDecorations()) {
            if (run.getStart() > position) break;
            if (position < run.getStart() + run.getLength()) return run.getParagraphDecoration();
        }
        return null;
    }

    private static Item previous(Document source, Item item) {
        return item(source, item.range.start() - 1);
    }

    private static Item next(Document source, Item item) {
        return item(source, item.range.end());
    }

    private static Item lastChild(Document source, Item parent) {
        Item last = parent;
        Item following = next(source, last);
        while (following != null && following.level() > parent.level()) {
            last = following;
            following = next(source, last);
        }
        return last;
    }

    static BlockMove plan(Document source, int caret, Selection selection, boolean columns, int direction) {
        if (Math.abs(direction) != 1) throw new IllegalArgumentException("Invalid direction");
        int start = selection.isDefined() ? selection.getStart() : caret;
        int end = selection.isDefined() ? selection.getEnd() : caret;
        var style = style(source, paragraph(source.getText(), start).start());
        if (style != null && style.hasTableDecoration())
            return table(source, caret, selection, columns, direction, start, end, style);
        if (columns) return null;
        Item first = item(source, start);
        if (first == null) return null;
        Item last = first;
        int level = first.level();
        while (last.range.end() < end) {
            last = next(source, last);
            if (last == null || (last.level() == 0) != (level == 0)) return null;
            level = Math.min(level, last.level());
        }
        while (first.level() > level) {
            first = previous(source, first);
            if (first == null || first.style == null) return null;
        }
        Item sibling = first;
        last = lastChild(source, first);
        while (last.range.end() < end) {
            sibling = next(source, last);
            if (!first.sibling(sibling)) return null;
            last = lastChild(source, sibling);
        }
        Item neighbor = direction < 0 ? previous(source, first) : next(source, last);
        while (direction < 0 && neighbor != null && neighbor.level() > level)
            neighbor = previous(source, neighbor);
        if (!first.sibling(neighbor)) return null;
        int left = direction < 0 ? neighbor.range.start() : first.range.start();
        int middle = direction < 0 ? first.range.start() : last.range.end();
        int right = direction < 0 ? last.range.end() : lastChild(source, neighbor).range.end();
        Document a = slice(source, left, middle);
        Document b = slice(source, middle, right);
        Document second = lineWithSeparator(source, b);
        Document swapped = join(source, List.of(second, lineBody(a),
                b.getText().endsWith("\n") ? lineSeparator(a) : new Document("")), 0);
        if (first.style != null && first.style.getGraphicType() == ParagraphDecoration.GraphicType.NUMBERED_LIST) {
            int firstLevel = first.level();
            var startStyle = direction < 0 ? neighbor.style : first.style;
            Item preceding = previous(source, direction < 0 ? neighbor : first);
            while (preceding != null && preceding.level() >= firstLevel) {
                if (preceding.level() == firstLevel) {
                    if (!first.sibling(preceding)) break;
                    startStyle = preceding.style;
                }
                preceding = previous(source, preceding);
            }
            int startNumber = startStyle.getStartNumber();
            var runs = swapped.getDecorations().stream().map(run -> {
                var current = run.getParagraphDecoration();
                if (current == null || current.getIndentationLevel() != firstLevel
                        || current.getGraphicType() != ParagraphDecoration.GraphicType.NUMBERED_LIST) return run;
                var numbered = ParagraphDecoration.builder().fromDecoration(current)
                        .startNumber(startNumber).build();
                return new com.gluonhq.richtextarea.model.DecorationModel(run.getStart(), run.getLength(),
                        run.getDecoration(), numbered);
            }).toList();
            swapped = new Document(swapped.getText(), runs, 0);
        }
        int delta = direction < 0 ? left - middle : second.getText().length();
        int limit = left + swapped.getText().length();
        return result(new Range(left, right), swapped, caret, selection, position -> Math.min(limit, position + delta));
    }

    private static BlockMove table(Document source, int caret, Selection selection, boolean columns,
                                   int direction, int start, int end, ParagraphDecoration style) {
        TableDocuments.Located table;
        try {
            table = TableDocuments.at(source, start).orElseThrow();
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        if (end > table.end() || caret < table.start() || caret > table.end()) return null;
        String text = source.getText().substring(table.start(), table.end());
        int width = table.data().width();
        int firstCell = cell(text, start - table.start());
        int lastCell = cell(text, end - table.start());
        // A selection ending at the start of the next row includes the preceding separator.
        int lastRow = lastCell / width;
        if (!columns && end > start && lastCell % width == 0)
            lastRow--;
        int first = columns ? Math.min(firstCell % width, lastCell % width) : firstCell / width;
        int last = columns ? Math.max(firstCell % width, lastCell % width) : lastRow;
        int minimum = columns ? 0 : 1;
        int size = columns ? width : table.data().rows().size();
        if (first < minimum || first + direction < minimum || last + direction >= size) return null;
        Document moved = TableDocuments.moved(table.data(), style.getTableDecoration(), columns, first, last, direction);
        int shift = direction * (columns ? 1 : width);
        IntUnaryOperator map = position -> {
            int offset = position - table.start();
            int current = cell(text, offset);
            boolean afterRow = !columns && current / width > last;
            int target = (afterRow ? current - 1 : current) + shift;
            int local = offset - text.lastIndexOf('\u200b', offset - 1) - 1;
            int base = 0;
            for (int index = 0; index < target; index++)
                base = moved.getText().indexOf('\u200b', base) + 1;
            if (afterRow) {
                int separator = moved.getText().indexOf('\u200b', base);
                return table.start() + (separator < 0 ? moved.getText().length() : separator + 1);
            }
            return table.start() + base + local;
        };
        if (columns && firstCell / width != lastCell / width) selection = Selection.UNDEFINED;
        return result(new Range(table.start(), table.end()), moved, caret, selection, map);
    }

    private static int cell(String text, int offset) {
        int index = 0;
        for (int i = 0; i < offset; i++) if (text.charAt(i) == '\u200b') index++;
        return index;
    }

    private static BlockMove result(Range range, Document moved, int caret, Selection selection,
                                    IntUnaryOperator map) {
        var positioned = new Document(moved.getText(), moved.getDecorations(), map.applyAsInt(caret));
        var selected = selection.isDefined() ? new Selection(map.applyAsInt(selection.getStart()),
                map.applyAsInt(selection.getEnd())) : Selection.UNDEFINED;
        return new BlockMove(range, positioned, selected);
    }
}
