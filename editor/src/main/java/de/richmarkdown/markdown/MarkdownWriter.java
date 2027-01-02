/*
 * Copyright (C) 2026 Rainer Garbotz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.richmarkdown.markdown;

import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.TableDecoration;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import javafx.scene.text.FontWeight;

import java.util.ArrayList;
import java.util.List;
import java.nio.file.Path;
import java.net.URI;
import java.nio.file.Paths;

/**
 * Serialisiert ein Rich-Text-Document oder {@link MarkdownModel} in kanonischen
 * Markdown-Quelltext.
 *
 * <p>Die Blockerkennung im Rich-Text-Document beruht auf den zentralen
 * Konventionen aus {@link MarkdownStyles} und den Decoration-Merkmalen der
 * Rich-Text-Area-Bibliothek. Das erzeugte Markdown ist auf einen stabilen
 * Parse-/Write-Round-Trip mit {@link MarkdownParser} ausgelegt; nicht im
 * Modell verfügbare Informationen (beispielsweise Bild-Alt-Texte) können
 * naturgemäß nicht rekonstruiert werden.
 *
 * <p>Kanonische Erkennungsregeln:
 * <ul>
 *   <li>Überschrift: alignment LEFT, fontSize == Heading-Größe, bold</li>
 *   <li>Code-Block: Hintergrund-Marker (MarkdownStyles)</li>
 *   <li>Liste: graphicType + indentationLevel (Ebene)</li>
 *   <li>Zitat: indentationLevel &gt; 0, graphicType NONE</li>
 *   <li>HR: Absatz nur aus Leerzeichen, vollständig durchgestrichen</li>
 *   <li>Inline-Code: monospaced ohne Hintergrund-Marker</li>
 * </ul>
 */
public class MarkdownWriter {
    private static final java.util.regex.Pattern NUMBERED_PREFIX =
            java.util.regex.Pattern.compile("^(\\d+)([.)])");
    private static final java.util.regex.Pattern TASK_MARKER =
            java.util.regex.Pattern.compile("^[ \t]*\\[[ xX]\\](?=[ \t])");


    private static final String ZERO_WIDTH = "\u200b";
    private static final String ZERO_WIDTH_NO_BREAK = "\ufeff";

    /** Erstellt einen zustandslosen Markdown-Serializer. */
    public MarkdownWriter() {
    }

    /**
     * Konvertiert ein Rich-Text-Document in kanonischen Markdown-Quelltext.
     *
     * @param document Quelldokument einschließlich Text- und Absatzdekorationen
     * @return serialisierter Markdown-Text
     */
    public String write(Document document) {
        return write(document, null);
    }

    /**
     * Schreibt ein Document und wandelt lokale Bilddateien relativ zum
     * Zielverzeichnis um, einschließlich übergeordneter Verzeichnisse.
     *
     * @param document Quelldokument
     * @param imageBaseDirectory Verzeichnis, relativ zu dem lokale Bilder
     *                           serialisiert werden
     * @return serialisierter Markdown-Text
     */
    public String write(Document document, Path imageBaseDirectory) {
        MarkdownModel model = toModel(document);
        if (imageBaseDirectory == null) {
            return de.richmarkdown.api.PluginDocumentCodec.append(document, write(model));
        }
        Path baseDirectory = imageBaseDirectory.toAbsolutePath().normalize();
        List<Block> blocks = new ArrayList<>();
        for (Block block : model.getBlocks()) {
            if (block instanceof ImageBlock image) {
                blocks.add(new ImageBlock(relativeImageUrl(image, baseDirectory),
                        image.getWidth(), image.getHeight(), image.getLink()));
            } else {
                blocks.add(block);
            }
        }
        return de.richmarkdown.api.PluginDocumentCodec.append(document, write(MarkdownModel.of(blocks)));
    }

    private String relativeImageUrl(ImageBlock image, Path baseDirectory) {
        URI uri = URI.create(image.getUrl());
        if (!"file".equalsIgnoreCase(uri.getScheme())) {
            return image.getUrl();
        }
        Path imagePath = Paths.get(uri).toAbsolutePath().normalize();
        if (!java.util.Objects.equals(imagePath.getRoot(), baseDirectory.getRoot())) {
            return image.getUrl();
        }
        return baseDirectory.relativize(imagePath).toString().replace('\\', '/');
    }

    /**
     * Schreibt ein MarkdownModel als Markdown-Text.
     *
     * <p>Absatztrennung: direkt aufeinanderfolgende normale Absätze und
     * Listeneinträge werden durch einen Zeilenumbruch getrennt. Andere
     * Blockgrenzen sowie explizite leere Absatz-Blöcke verwenden eine
     * Leerzeile. Leere Absatz-Blöcke werden nicht selbst gerendert.
     *
     * @param model geordnete Modellblöcke
     * @return kanonischer Markdown-Text ohne zusätzliches abschließendes
     *         Newline, sofern dies nicht zur Repräsentation eines leeren
     *         Schlussabsatzes erforderlich ist
     */
    public String write(MarkdownModel model) {
        StringBuilder sb = new StringBuilder();
        int[] counters = new int[10];
        Block previousBlock = null;
        boolean forceBlankLine = false;

        for (Block block : model.getBlocks()) {
            if (isEmptyParagraphBlock(block)) {
                // Nur der erste leere Absatz nach einem nicht-leeren Block setzt forceBlankLine
                // Aufeinanderfolgende leere Absätze werden ignoriert, um doppelte Leerzeilen zu vermeiden
                if (previousBlock != null && !isEmptyParagraphBlock(previousBlock)) {
                    forceBlankLine = true;
                }
                continue;
            }
            if (sb.length() > 0) {
                boolean lineLike = (previousBlock instanceof ParagraphBlock && block instanceof ParagraphBlock)
                        || (previousBlock instanceof ListItemBlock && block instanceof ListItemBlock)
                        || (previousBlock instanceof QuoteBlock && block instanceof QuoteBlock);
                sb.append(lineLike && !forceBlankLine ? "\n" : "\n\n");
            }
            if (block instanceof ListItemBlock item) {
                renderListItem(item, sb, counters);
            } else {
                java.util.Arrays.fill(counters, 0);
                renderBlock(block, sb);
            }
            previousBlock = block;
            forceBlankLine = false;
        }
        // Ein einzelner trailing leerer Absatz wird als abschließendes Newline
        // erhalten (konventioneller Dateiabschluss); weitere werden normalisiert
        if (forceBlankLine && sb.length() > 0) {
            sb.append('\n');
        }
        return sb.toString();
    }

    // ---------- Document → MarkdownModel ----------

    /**
     * Überführt Text und Dekorationen eines Rich-Text-Documents in das interne
     * Blockmodell.
     *
     * @param source Rich-Text-Document als Quelle
     * @return geordnetes Markdown-Modell
     */
    public MarkdownModel toModel(Document source) {
        Source document = new Source(source);
        String text = document.getText();
        List<Block> blocks = new ArrayList<>();

        // A trailing separator represents a final empty paragraph with its own style.
        int start = 0;
        while (true) {
            int boundary = text.indexOf('\n', start);
            int end = boundary < 0 ? text.length() : boundary;
            var run = document.at(start);
            Block block = classify(text.substring(start, end),
                    run == null ? null : run.getParagraphDecoration(),
                    run == null ? null : run.getDecoration(), document, start, end);
            if (block != null) blocks.add(block);
            if (boundary < 0) break;
            start = end + 1;
        }

        // Hinweis: führende/trailing leere Absätze bleiben im Modell – write()
        // entscheidet über deren Wirkung (Leerzeile bzw. abschließendes Newline)
        return MarkdownModel.of(mergeCodeBlocks(blocks));
    }

    private List<Block> mergeCodeBlocks(List<Block> blocks) {
        List<Block> result = new ArrayList<>();
        for (int i = 0; i < blocks.size();) {
            Block first = blocks.get(i++);
            CodeBlockBlock code = codeAtDepth(first);
            if (code == null) { result.add(first); continue; }
            int depth = quoteDepth(first);
            List<String> lines = new ArrayList<>(code.getLines());
            while (i < blocks.size()) {
                Block next = blocks.get(i);
                CodeBlockBlock other = codeAtDepth(next);
                if (other == null || quoteDepth(next) != depth
                        || !code.getLanguage().equals(other.getLanguage())) break;
                lines.addAll(other.getLines());
                i++;
            }
            Block merged = new CodeBlockBlock(code.getLanguage(), lines);
            result.add(depth == 0 ? merged : nestedQuote(depth, merged));
        }
        return result;
    }

    private int quoteDepth(Block block) {
        int depth = 0;
        while (block instanceof QuoteBlock quote && quote.getChildren().size() == 1) {
            depth++; block = quote.getChildren().get(0);
        }
        return depth;
    }

    private CodeBlockBlock codeAtDepth(Block block) {
        while (block instanceof QuoteBlock quote && quote.getChildren().size() == 1)
            block = quote.getChildren().get(0);
        return block instanceof CodeBlockBlock code ? code : null;
    }

    private Block classify(String paragraphText, ParagraphDecoration pd,
                           com.gluonhq.richtextarea.model.Decoration decoration,
                           Source document, int start, int end) {
        // Bild: ImageDecoration (kein TextDecoration!)
        if (decoration instanceof com.gluonhq.richtextarea.model.ImageDecoration imageDecoration) {
            Block image = new ImageBlock(imageDecoration.getUrl(), imageDecoration.getWidth(),
                    imageDecoration.getHeight(), imageDecoration.getLink());
            return pd != null && pd.getIndentationLevel() > 0
                    ? nestedQuote(pd.getIndentationLevel(), image) : image;
        }
        TextDecoration td = decoration instanceof TextDecoration textDecoration ? textDecoration : null;

        // Tabelle: TableDecoration in der ParagraphDecoration, und zwar genau
        // dann, wenn der Absatz selbst die Tabellenzellen trägt (die
        // Dekoration MUSS bei diesem Absatz beginnen und er enthält exakt
        // rows*columns-1 Zellseparatoren). Sonst fällt ein leerer Folgeabsatz
        // über den Decoration-Fallback ebenfalls in die Tabelle.
        if (pd != null && pd.hasTableDecoration()
                && isTableParagraph(document, start, paragraphText, pd.getTableDecoration())) {
            return tableBlock(document, start, end, pd.getTableDecoration());
        }

        // HR: nur Leerzeichen, vollständig durchgestrichen
        if (isHorizontalRule(paragraphText, document, start, end)) {
            return new HorizontalRuleBlock();
        }

        // Überschrift: kanonische Größe + bold
        if (td != null && td.getFontWeight() == FontWeight.BOLD) {
            int level = MarkdownStyles.headingLevel(td.getFontSize());
            if (level > 0) {
                return new HeadingBlock(level, inlineRuns(document, start, end));
            }
        }

        // Code-Block: Hintergrund-Marker
        if (td != null && MarkdownStyles.isCodeBlockBackground(td.getBackground())) {
            List<String> lines = new ArrayList<>();
            for (String line : paragraphText.split("\n", -1)) {
                lines.add(stripZeroWidth(line));
            }
            Block code = new CodeBlockBlock(td.getCodeLanguage(), lines);
            return pd != null && pd.getIndentationLevel() > 0 ? nestedQuote(pd.getIndentationLevel(), code) : code;
        }

        // Liste
        if (pd != null && pd.getGraphicType() != ParagraphDecoration.GraphicType.NONE) {
            boolean numbered = pd.getGraphicType() == ParagraphDecoration.GraphicType.NUMBERED_LIST;
            int startNumber = numbered ? pd.getStartNumber() : 1;
            return new ListItemBlock(Math.max(1, pd.getIndentationLevel()), numbered, startNumber,
                    inlineRuns(document, start, end));
        }

        // Zitat (Verschachtelungstiefe = Einrückungs-Ebene)
        if (pd != null && pd.getIndentationLevel() > 0) {
            return nestedQuote(pd.getIndentationLevel(),
                    new ParagraphBlock(inlineRuns(document, start, end)));
        }

        // Normaler Absatz
        return new ParagraphBlock(inlineRuns(document, start, end));
    }

    /**
     * Prüft, ob der Absatz selbst die Tabelle trägt: Die Dekoration muss bei
     * diesem Absatz beginnen, und der Text muss exakt
     * {@code rows*columns-1} Zellseparatoren enthalten (so legt die Bibliothek
     * native Tabellen an: ein Absatz, Zellen durch {@code \u200b} getrennt).
     */
    private boolean isTableParagraph(Source document, int start, String paragraphText,
                                     TableDecoration tableDecoration) {
        int rows = tableDecoration.getRows();
        int columns = tableDecoration.getColumns();
        if (rows < 1 || columns < 1) {
            return false;
        }
        DecorationModel own = decorationModelAt(document, start);
        if (own == null || own.getStart() != start) {
            return false;
        }
        long separators = paragraphText.chars().filter(ch -> ch == '\u200b').count();
        return separators == (long) rows * columns - 1;
    }

    /**
     * Extrahiert die Zellen einer Tabelle. Die Bibliothek trennt Zellen durch
     * {@code \u200b} (ZERO_WIDTH_TABLE_SEPARATOR) in Zeilen-Hauptordnung; der
     * Absatz endet mit dem Zeilenende. Pro Zelle werden die Inline-Läufe aus
     * den Dekorationen extrahiert (Formatierung in Zellen bleibt erhalten).
     */
    private Block tableBlock(Source document, int start, int end, TableDecoration tableDecoration) {
        int rows = tableDecoration.getRows();
        int columns = tableDecoration.getColumns();
        String paragraphText = document.getText().substring(start, end);
        List<List<Inline>> cells = new ArrayList<>();
        int pos = start;
        for (int i = 0; i < rows * columns; i++) {
            int separator = paragraphText.indexOf('\u200b', pos - start);
            int cellEnd = separator < 0 ? end : start + separator;
            cells.add(inlineRuns(document, pos, cellEnd));
            pos = cellEnd + 1;
        }
        List<javafx.scene.text.TextAlignment> alignments = new ArrayList<>();
        for (int c = 0; c < columns; c++) alignments.add(tableDecoration.getCellAlignment()[0][c]);
        TableBlock table = new TableBlock(rows, columns, cells, alignments);
        if (tableDecoration instanceof CalculationDecoration calculation)
            table.setCalculation(calculation.data());
        return table;
    }

    private Block nestedQuote(int depth, Block child) {
        Block current = child;
        for (int i = 0; i < depth; i++) {
            current = new QuoteBlock(List.of(current));
        }
        return current;
    }

    private List<Inline> withoutBold(List<Inline> inlines) {
        List<Inline> result = new ArrayList<>();
        for (Inline inline : inlines) {
            result.add(Inline.builder(inline.getText())
                    .bold(false)
                    .italic(inline.isItalic())
                    .underline(inline.isUnderline())
                    .strikethrough(inline.isStrikethrough())
                    .code(inline.isCode())
                    .url(inline.getUrl())
                    .build());
        }
        return result;
    }

    private boolean isHorizontalRule(String paragraphText, Source document, int start, int end) {
        if (paragraphText.isEmpty() || !paragraphText.trim().isEmpty()) {
            return false;
        }
        // Alle Zeichen müssen durchgestrichen sein
        for (int i = start; i < end; i++) {
            TextDecoration td = textDecorationAt(document, i);
            if (td == null || !Boolean.TRUE.equals(td.isStrikethrough())) {
                return false;
            }
        }
        return true;
    }

    private boolean isEmptyParagraphBlock(Block block) {
        if (block instanceof ParagraphBlock paragraph) {
            return paragraph.getInlines().isEmpty()
                    || paragraph.getInlines().stream().allMatch(i -> i.getText().isEmpty());
        }
        return false;
    }

    // ---------- Inline-Extraktion ----------

    private List<Inline> inlineRuns(Source document, int start, int end) {
        List<Inline> inlines = new ArrayList<>();
        int pos = start;
        while (pos < end) {
            DecorationModel dm = decorationModelAt(document, pos);
            int runEnd = end;
            if (dm != null) {
                runEnd = Math.min(dm.getStart() + dm.getLength(), end);
            }
            if (runEnd <= pos) {
                runEnd = pos + 1;
            }
            String runText = stripZeroWidth(document.getText().substring(pos, runEnd));
            if (!runText.isEmpty()) {
                inlines.add(toInline(runText, dm != null ? dm.getDecoration() : null));
            }
            pos = runEnd;
        }
        return Inline.mergeAdjacent(inlines);
    }

    private Inline toInline(String text, com.gluonhq.richtextarea.model.Decoration decoration) {
        Inline.Builder builder = Inline.builder(text);
        if (decoration instanceof TextDecoration td) {
            builder.bold(td.getFontWeight() == FontWeight.BOLD)
                    .italic(td.getFontPosture() == javafx.scene.text.FontPosture.ITALIC)
                    .underline(td.getURL() == null && Boolean.TRUE.equals(td.isUnderline()))
                    .strikethrough(Boolean.TRUE.equals(td.isStrikethrough()))
                    .code(MarkdownStyles.MONOSPACED.equals(td.getFontFamily())
                            && !MarkdownStyles.isCodeBlockBackground(td.getBackground()));
            if (ImagePlaceholder.fromMarker(td.getBackground()).isPresent()) {
                builder.url(td.getBackground());
            } else if (td.getURL() != null && !td.getURL().isEmpty()) {
                builder.url(td.getURL());
            }
        }
        return builder.build();
    }


    /** Per-call index; malformed/overlapping inputs retain the public API's original lookup semantics. */
    private static final class Source {
        private final Document document;
        private final boolean indexed;
        private int current;
        Source(Document document) {
            this.document = document;
            long end = -1;
            boolean valid = true;
            for (DecorationModel run : document.getDecorations()) {
                if (run.getLength() <= 0 || run.getStart() < end) { valid = false; break; }
                end = (long) run.getStart() + run.getLength();
            }
            indexed = valid;
        }
        String getText() { return document.getText(); }
        DecorationModel at(int position) {
            List<DecorationModel> runs = document.getDecorations();
            if (indexed) {
                if (current < runs.size() && position >= runs.get(current).getStart()) {
                    if (current + 1 == runs.size() || position < runs.get(current + 1).getStart()) return runs.get(current);
                    if (current + 2 == runs.size() || position < runs.get(current + 2).getStart()) return runs.get(++current);
                }
                int lo = 0, hi = runs.size();
                while (lo < hi) {
                    int mid = (lo + hi) >>> 1;
                    if (runs.get(mid).getStart() <= position) lo = mid + 1;
                    else hi = mid;
                }
                current = Math.max(0, lo - 1);
                return lo == 0 ? null : runs.get(current);
            }
            DecorationModel fallback = null;
            for (DecorationModel dm : runs) {
                if (position >= dm.getStart() && position < (long) dm.getStart() + dm.getLength()) return dm;
                if (dm.getStart() == position) fallback = dm;
                else if (dm.getStart() < position && (fallback == null || fallback.getStart() < dm.getStart())) fallback = dm;
            }
            return fallback;
        }
    }

    // ---------- Document-Zugriffshilfen ----------

    private DecorationModel decorationModelAt(Source document, int position) {
        return document.at(position);
    }

    private TextDecoration textDecorationAt(Source document, int position) {
        DecorationModel dm = decorationModelAt(document, position);
        return dm != null && dm.getDecoration() instanceof TextDecoration td ? td : null;
    }

    private String stripZeroWidth(String text) {
        return text.replace(ZERO_WIDTH, "").replace(ZERO_WIDTH_NO_BREAK, "");
    }

    // ---------- Rendering ----------

    private void renderBlock(Block block, StringBuilder sb) {
        if (block instanceof ParagraphBlock paragraph) {
            renderTaskInlines(paragraph.getInlines(), sb, true);
        } else if (block instanceof HeadingBlock heading) {
            sb.append("#".repeat(heading.getLevel())).append(' ');
            // Überschriften sind implizit fett – das bold-Flag wird nicht erneut ausgegeben
            renderInlines(withoutBold(heading.getInlines()), sb, false);
        } else if (block instanceof QuoteBlock quote) {
            renderQuote(quote, sb, 1);
        } else if (block instanceof CodeBlockBlock codeBlock) {
            String fence = codeFence(codeBlock);
            sb.append(fence).append(codeBlock.getLanguage());
            for (String line : codeBlock.getLines()) {
                sb.append('\n').append(line);
            }
            sb.append('\n').append(fence);
        } else if (block instanceof HorizontalRuleBlock) {
            sb.append("---");
        } else if (block instanceof TableBlock table) {
            renderTable(table, sb);
        } else if (block instanceof ImageBlock image) {
            renderImage(image, sb);
        } else {
            throw new IllegalArgumentException("Unsupported block: " + block.getClass());
        }
    }

    /** Choose a fence longer than any matching delimiter inside the code. */
    private static String codeFence(CodeBlockBlock block) {
        char marker = block.getLanguage().indexOf('`') >= 0 ? '~' : '`';
        int longest = 2;
        for (String line : block.getLines()) {
            int run = 0;
            for (int i = 0; i < line.length(); i++) {
                if (line.charAt(i) == marker) longest = Math.max(longest, ++run);
                else run = 0;
            }
        }
        return String.valueOf(marker).repeat(longest + 1);
    }

    private void renderImage(ImageBlock image, StringBuilder sb) {
        if (image.getLink() == null && image.getWidth() < 0 && image.getHeight() < 0) {
            sb.append("![](").append(image.getUrl()).append(")");
            return;
        }
        if (image.getLink() != null) {
            sb.append("<a href=\"").append(escapeHtmlAttribute(image.getLink())).append("\">");
        }
        sb.append("<img src=\"").append(escapeHtmlAttribute(image.getUrl())).append('"');
        if (image.getWidth() >= 0) {
            sb.append(" width=\"").append(image.getWidth()).append("px\"");
        }
        if (image.getHeight() >= 0) {
            sb.append(" height=\"").append(image.getHeight()).append("px\"");
        }
        sb.append('>');
        if (image.getLink() != null) {
            sb.append("</a>");
        }
    }

    private String escapeHtmlAttribute(String value) {
        return value.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    /** Rendert eine GFM-Tabelle: Kopfzeile, Trennzeile, Datenzeilen. */
    private void renderTable(TableBlock table, StringBuilder sb) {
        StringBuilder cell = new StringBuilder();
        for (int row = 0; row < table.getRows(); row++) {
            if (row > 0) {
                sb.append('\n');
            }
            sb.append("| ");
            for (int column = 0; column < table.getColumns(); column++) {
                if (column > 0) {
                    sb.append(" | ");
                }
                cell.setLength(0);
                renderInlines(table.getCell(row, column), cell, false, true);
                // Escape only cell content, including code spans and links.
                sb.append(cell.toString().replace("|", "\\|"));
            }
            sb.append(" |");
            if (row == 0) {
                sb.append('\n').append("| ");
                for (int column = 0; column < table.getColumns(); column++) {
                    if (column > 0) {
                        sb.append(" | ");
                    }
                    sb.append(switch (table.getColumnAlignment(column)) {
                        case CENTER -> ":---:";
                        case RIGHT -> "---:";
                        default -> "---";
                    });
                }
                sb.append(" |");
            }
        }
        if (table.calculation() != null)
            sb.append('\n').append(CalculationDecoration.comment(table.calculation()));
    }

    private void renderListItem(ListItemBlock item, StringBuilder sb, int[] counters) {
        int indent = item.isNumbered() ? (item.getLevel() - 1) * 3 : (item.getLevel() - 1) * 2;
        sb.append(" ".repeat(Math.max(0, indent)));

        if (item.isNumbered()) {
            int level = item.getLevel();
            if (counters[level] == 0) {
                counters[level] = item.getStartNumber();
            } else {
                counters[level]++;
            }
            for (int i = level + 1; i < counters.length; i++) {
                counters[i] = 0;
            }
            sb.append(counters[level]).append(". ");
        } else {
            for (int i = item.getLevel(); i < counters.length; i++) {
                counters[i] = 0;
            }
            sb.append("- ");
        }
        renderTaskInlines(item.getInlines(), sb, false);
    }

    private void renderTaskInlines(List<Inline> inlines, StringBuilder sb, boolean lineStart) {
        if (!inlines.isEmpty()) {
            var first = inlines.getFirst();
            String text = first.getText();
            var marker = text.indexOf('[') < 0 ? null : TASK_MARKER.matcher(text);
            if (marker != null && !first.isCode() && first.getUrl() == null && !first.isBold() && !first.isItalic()
                    && !first.isUnderline() && !first.isStrikethrough() && marker.find()) {
                sb.append(text, 0, marker.end());
                var suffix = new java.util.ArrayList<>(inlines);
                suffix.set(0, Inline.text(text.substring(marker.end())));
                renderInlines(suffix, sb, false);
                return;
            }
        }
        renderInlines(inlines, sb, lineStart);
    }

    private void renderQuote(QuoteBlock quote, StringBuilder sb, int depth) {
        String prefix = "> ".repeat(depth);
        List<Block> children = quote.getChildren();
        for (int i = 0; i < children.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            StringBuilder child = new StringBuilder();
            Block childBlock = children.get(i);
            if (childBlock instanceof ParagraphBlock paragraph) {
                // Im Zitat ist der Zeilenanfang durch "> " bereits eindeutig –
                // kein Line-Start-Escaping nötig
                renderInlines(paragraph.getInlines(), child, false);
            } else {
                renderBlock(childBlock, child);
            }
            for (String line : child.toString().split("\n", -1)) {
                sb.append(prefix).append(line).append('\n');
            }
        }
        // letztes Newline entfernen (der Block-Joiner übernimmt die Trennung)
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
            sb.deleteCharAt(sb.length() - 1);
        }
    }

    /**
     * Rendert Inline-Läufe mit zustandsbehafteten Markern: Betonungs-Marker
     * bleiben über aufeinanderfolgende Läufe hinweg geöffnet, sodass
     * verschachtelte Formate (z. B. Fett mit kursivem Einschub) korrekt
     * round-trippen ({@code **a *b* c**} statt {@code **a ****b**** c**}).
     */
    private void renderInlines(List<Inline> inlines, StringBuilder sb, boolean lineStart) {
        renderInlines(inlines, sb, lineStart, false);
    }

    // Only double runs directly before a pipe. Backslashes elsewhere in code
    // and link destinations are literal, both inside and outside tables.
    private static final java.util.regex.Pattern BEFORE_PIPE =
            java.util.regex.Pattern.compile("(?<!\\\\)\\\\++(?=\\|)");

    private void renderInlines(List<Inline> inlines, StringBuilder sb, boolean lineStart, boolean tableCell) {
        MarkerState state = new MarkerState();
        boolean first = true;

        for (Inline inline : inlines) {
            String text = inline.isCode() ? inline.getText() : escape(inline.getText(), lineStart && first);
            if (text.isEmpty()) {
                continue;
            }
            first = false;

            if (inline.isCode()) {
                // Code-Span: Marker bleiben geöffnet (**a `code` b** ist valide)
                int longest = 0, run = 0;
                for (int i = 0; i < text.length(); i++) {
                    if (text.charAt(i) == '`') longest = Math.max(longest, ++run);
                    else run = 0;
                }
                String delimiter = "`".repeat(longest + 1);
                boolean pad = text.startsWith("`") || text.endsWith("`")
                        || text.startsWith(" ") && text.endsWith(" ") && !text.isBlank();
                sb.append(delimiter);
                if (pad) sb.append(' ');
                sb.append(tableCell ? BEFORE_PIPE.matcher(text).replaceAll("$0$0") : text);
                if (pad) sb.append(' ');
                sb.append(delimiter);
                continue;
            }

            ImagePlaceholder placeholder = ImagePlaceholder.fromMarker(inline.getUrl()).orElse(null);
            if (placeholder != null && placeholder.displayText().equals(inline.getText())) {
                state.closeAll(sb);
                renderImage(new ImageBlock(placeholder.url(), placeholder.width(),
                        placeholder.height(), placeholder.link()), sb);
                continue;
            }
            if (inline.getUrl() != null && placeholder == null) {
                String target = tableCell ? BEFORE_PIPE.matcher(inline.getUrl()).replaceAll("$0$0") : inline.getUrl();
                renderLink(inline, text, target, sb, state);
            } else if (placeholder != null) {
                Inline plainText = Inline.builder(inline.getText())
                        .bold(inline.isBold())
                        .italic(inline.isItalic())
                        .underline(inline.isUnderline())
                        .strikethrough(inline.isStrikethrough())
                        .code(inline.isCode())
                        .build();
                state.adjust(sb, plainText, text);
            } else {
                state.adjust(sb, inline, text);
            }
        }

        state.closeAll(sb);
    }

    private void renderLink(Inline inline, String text, String target, StringBuilder sb, MarkerState state) {
        if (inline.getText().equals(inline.getUrl())) {
            sb.append('<').append(target).append('>');
            return;
        }
        MarkerState saved = state.copy();
        sb.append('[');
        state.adjust(sb, inline, text);
        state.closeTo(sb, saved);
        sb.append("](").append(target).append(")");
        state.restore(saved);
    }

    /** Zustand der offenen Betonungs-Marker. */
    private static final class MarkerState {
        private boolean bold;
        private boolean italic;
        private boolean strike;
        private boolean underline;

        private void adjust(StringBuilder sb, Inline inline, String text) {
            // 1. Marker schließen, die für diesen Lauf nicht gelten
            //    (in umgekehrter Öffnungsreihenfolge)
            if (!inline.isUnderline() && underline) {
                sb.append("</u>");
                underline = false;
            }
            if (!inline.isStrikethrough() && strike) {
                sb.append("~~");
                strike = false;
            }
            if (!inline.isItalic() && italic) {
                sb.append('*');
                italic = false;
            }
            if (!inline.isBold() && bold) {
                sb.append("**");
                bold = false;
            }
            // 2. Marker öffnen, die für diesen Lauf gelten
            if (inline.isBold() && !bold) {
                sb.append("**");
                bold = true;
            }
            if (inline.isItalic() && !italic) {
                sb.append('*');
                italic = true;
            }
            if (inline.isStrikethrough() && !strike) {
                sb.append("~~");
                strike = true;
            }
            if (inline.isUnderline() && !underline) {
                sb.append("<u>");
                underline = true;
            }
            // 3. Text
            sb.append(text);
        }

        private void closeAll(StringBuilder sb) {
            if (underline) {
                sb.append("</u>");
                underline = false;
            }
            if (strike) {
                sb.append("~~");
                strike = false;
            }
            if (italic) {
                sb.append('*');
                italic = false;
            }
            if (bold) {
                sb.append("**");
                bold = false;
            }
        }

        /** Schließt Marker, die seit dem übergebenen Zustand geöffnet wurden. */
        private void closeTo(StringBuilder sb, MarkerState target) {
            if (underline && !target.underline) {
                sb.append("</u>");
                underline = false;
            }
            if (strike && !target.strike) {
                sb.append("~~");
                strike = false;
            }
            if (italic && !target.italic) {
                sb.append('*');
                italic = false;
            }
            if (bold && !target.bold) {
                sb.append("**");
                bold = false;
            }
        }

        private MarkerState copy() {
            MarkerState copy = new MarkerState();
            copy.bold = this.bold;
            copy.italic = this.italic;
            copy.strike = this.strike;
            copy.underline = this.underline;
            return copy;
        }

        private void restore(MarkerState saved) {
            this.bold = saved.bold;
            this.italic = saved.italic;
            this.strike = saved.strike;
            this.underline = saved.underline;
        }
    }

    // ---------- Escaping ----------

    /** Literal text must not acquire Markdown formatting after save/reload. */
    private String escape(String text, boolean lineStart) {
        StringBuilder escaped = null;
        int copied = 0;
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            boolean isolatedMarker = "*_~".indexOf(value) >= 0 && i > 0 && i + 1 < text.length()
                    && Character.isWhitespace(text.charAt(i - 1)) && Character.isWhitespace(text.charAt(i + 1));
            // Literal URLs must not acquire GFM autolink decoration on reload.
            // Escaping the colon is standard Markdown and keeps the displayed text identical.
            int protocolStart = value != ':' ? -1 : i >= 5 && text.regionMatches(i - 5, "https", 0, 5) ? i - 5
                    : i >= 4 && text.regionMatches(i - 4, "http", 0, 4) ? i - 4 : -1;
            boolean literalUrlColon = value == ':' && i + 2 < text.length()
                    && text.charAt(i + 1) == '/' && text.charAt(i + 2) == '/' && protocolStart >= 0
                    && (protocolStart == 0 || !Character.isLetterOrDigit(text.charAt(protocolStart - 1)));
            if ("\\`*_[]~!<".indexOf(value) >= 0 && !isolatedMarker || literalUrlColon) {
                if (escaped == null) escaped = new StringBuilder(text.length() + 8);
                escaped.append(text, copied, i).append('\\');
                copied = i;
            }
        }
        String result = escaped == null ? text : escaped.append(text, copied, text.length()).toString();
        return lineStart && !result.isEmpty() ? escapeLineStart(result) : result;
    }

    private String escapeLineStart(String text) {
        char first = text.charAt(0);
        // HR-ähnliche Zeilenfolgen und Block-Marker am Zeilenanfang
        if (first == '#' || first == '>' || first == '+' || first == '-') {
            return "\\" + text;
        }
        // "1. " oder "1) " am Zeilenanfang
        if (first < '0' || first > '9') return text;
        var matcher = NUMBERED_PREFIX.matcher(text);
        if (matcher.find()) {
            return matcher.group(1) + "\\" + matcher.group(2) + text.substring(matcher.end());
        }
        return text;
    }
}
