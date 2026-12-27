package de.richmarkdown.features.editing;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.markdown.MarkdownStyles;
import javafx.scene.text.FontWeight;
import java.util.*;

/** Chapter boundaries in exported document coordinates; descendants belong to their parent. */
public final class ChapterModel {
    private ChapterModel() { }
    public record Chapter(int level, String title, int start, int bodyStart, int end, int words) { }
    public static List<Chapter> chapters(Document document) {
        String text = document.getText();
        record Heading(int level, String title, int start, int bodyStart) { }
        var headings = new ArrayList<Heading>();
        int index = 0, start = 0;
        var decorations = document.getDecorations();
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            while (index < decorations.size() && decorations.get(index).getStart() + decorations.get(index).getLength() <= start) index++;
            if (index < decorations.size() && end > start) {
                var d = decorations.get(index);
                if (d.getStart() <= start && d.getDecoration() instanceof TextDecoration td
                        && td.getFontWeight() == FontWeight.BOLD && MarkdownStyles.headingLevel(td.getFontSize()) > 0) {
                    headings.add(new Heading(MarkdownStyles.headingLevel(td.getFontSize()),
                            text.substring(start, end).trim(), start, Math.min(end + 1, text.length())));
                }
            }
            start = end + 1;
        }
        int size = headings.size();
        if (size == 0) return List.of();
        // Store heading indices as section boundaries, including the end of the document.
        int[] ends = new int[size];
        Arrays.fill(ends, size);
        int[] stack = new int[size];
        int depth = 0;
        for (int i = 0; i < size; i++) {
            while (depth > 0 && headings.get(stack[depth - 1]).level() >= headings.get(i).level()) {
                ends[stack[--depth]] = i;
            }
            stack[depth++] = i;
        }
        // Heading offsets are line starts, so words cannot cross these boundaries.
        // Count each segment once and omit the preamble before the first chapter.
        int[] counts = new int[size + 1];
        for (int i = 0; i < size; i++) {
            int end = i + 1 == size ? text.length() : headings.get(i + 1).start();
            int count = counts[i];
            boolean inWord = false;
            for (int position = headings.get(i).start(); position < end;) {
                int codePoint = text.codePointAt(position);
                boolean word = Character.isLetterOrDigit(codePoint);
                if (word && !inWord) count++;
                inWord = word;
                position += Character.charCount(codePoint);
            }
            counts[i + 1] = count;
        }
        var result = new ArrayList<Chapter>(size);
        for (int i = 0; i < size; i++) {
            var h = headings.get(i);
            int endIndex = ends[i];
            int end = endIndex == size ? text.length() : headings.get(endIndex).start();
            result.add(new Chapter(h.level(), h.title(), h.start(), h.bodyStart(), end,
                    counts[endIndex] - counts[i]));
        }
        return List.copyOf(result);
    }
    public static List<Chapter> filter(List<Chapter> chapters, String query, int maximumLevel) {
        String needle = Objects.requireNonNullElse(query, "").toLowerCase(Locale.ROOT);
        return chapters.stream().filter(c -> c.level() <= maximumLevel
                && c.title().toLowerCase(Locale.ROOT).contains(needle)).toList();
    }
    public static Document moveSibling(Document document, int chapterStart, int direction) {
        if (direction == 0) return document;
        var chapters = chapters(document);
        int index = -1;
        for (int i = 0; i < chapters.size(); i++) if (chapters.get(i).start() == chapterStart) { index = i; break; }
        if (index < 0) return document;
        var selected = chapters.get(index);
        for (int i = index + Integer.signum(direction); i >= 0 && i < chapters.size(); i += Integer.signum(direction)) {
            var candidate = chapters.get(i);
            if (candidate.level() < selected.level()) break;
            if (candidate.level() == selected.level()) return DocumentEdits.moveRange(document, selected.start(), selected.end(),
                    direction < 0 ? candidate.start() : candidate.end());
        }
        return document;
    }
    /** Eligibility uses the same parent boundary as the actual move, without copying document text. */
    public static boolean canMoveSibling(List<Chapter> chapters, int chapterStart, int direction) {
        if (direction == 0) return false;
        int index = -1;
        for (int i = 0; i < chapters.size(); i++) if (chapters.get(i).start() == chapterStart) { index = i; break; }
        if (index < 0) return false;
        int level = chapters.get(index).level();
        for (int i = index + Integer.signum(direction); i >= 0 && i < chapters.size(); i += Integer.signum(direction)) {
            if (chapters.get(i).level() < level) break;
            if (chapters.get(i).level() == level) return true;
        }
        return false;
    }
}
