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

package de.richmarkdown.findreplace;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.event.ActionEvent;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Path;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Suchen & Ersetzen nach LO Writer (AddFeatures #11): Textsuche, Optionen,
 * Wrap-Rueckmeldung, Ersetzen und Alle-ersetzen als ein Undo-Schritt.
 */
class FindReplaceEngineTest {
    private MarkdownEditor editor;
    private RichTextArea rta;
    private Stage stage;
    private FindReplaceEngine engine;

    @BeforeAll
    static void initToolkit() throws Exception {
        FxTestUtil.startToolkit();
    }

    @BeforeEach
    void setUp() {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            rta = editor.getControl();
            stage = new Stage();
            stage.setScene(new Scene(new StackPane(rta), 600, 400));
            stage.show();
        });
        FxTestUtil.flushFxEvents();
    }

    @org.junit.jupiter.api.AfterEach void closeStage() { FxTestUtil.runAndWait(stage::close); }

    private void setText(String text) {
        FxTestUtil.runAndWait(() -> editor.setMarkdown(text));
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        engine = FxTestUtil.callAndWait(() -> new FindReplaceEngine(rta, ((RichTextAreaSkin) rta.getSkin()).getViewModel()));
    }

    private String text() {
        FxTestUtil.runAndWait(() -> rta.getActionFactory().save().execute(new ActionEvent()));
        FxTestUtil.flushFxEvents();
        return FxTestUtil.callAndWait(() -> rta.getDocument().getText());
    }

    private void flush() {
        FxTestUtil.flushFxEvents();
    }

    private FindReplaceEngine.FindOptions opts() {
        return new FindReplaceEngine.FindOptions();
    }

    @Test void normalSearchStartsAtExportedCaretAfterEmoji() {
        setText("😀 aaa aaa");
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            model.clearSelection();
            model.setCaretPosition(model.getTextBuffer().getInternalPosition(7));
            assertEquals(7, rta.getCaretPosition());
            var result = engine.findNext("aaa", opts());
            assertEquals(7, result.getMatch().getStart(), "Search must not skip text after an emoji");
            assertEquals(FindReplaceEngine.Wrap.FOUND, result.getWrap());
        });
    }

    @Test
    void findNext_findsFromCaret() {
        setText("eins zwei eins");
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("eins", opts(), 0));
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.FOUND, r.getWrap());
        assertEquals(0, r.getMatch().getStart());
        assertEquals(4, r.getMatch().getEnd());
    }

    @Test
    void findNext_reportsWrap() {
        setText("eins zwei eins");
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("eins", opts(), 5));
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.FOUND, r.getWrap());
        assertEquals(10, r.getMatch().getStart());
        FindReplaceEngine.SearchResult w = FxTestUtil.callAndWait(() -> engine.findNext("eins", opts(), 13));
        assertNotNull(w);
        assertEquals(FindReplaceEngine.Wrap.WRAPPED, w.getWrap());
        assertEquals(0, w.getMatch().getStart());
    }

    @Test
    void findNext_noMatchReturnsNull() {
        setText("hallo welt");
        assertNull(FxTestUtil.callAndWait(() -> engine.findNext("fehlt", opts(), 0)));
    }

    @Test
    void findNext_matchCaseOption() {
        setText("Hallo hallo");
        FindReplaceEngine.FindOptions o = opts();
        o.setMatchCase(true);
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("hallo", o, 0));
        assertNotNull(r);
        assertEquals(6, r.getMatch().getStart());
    }

    @Test
    void findNext_wholeWordsOption() {
        setText("heute heute");
        FindReplaceEngine.FindOptions o = opts();
        o.setWholeWords(true);
        assertNull(FxTestUtil.callAndWait(() -> engine.findNext("heu", o, 0)));
        assertNotNull(FxTestUtil.callAndWait(() -> engine.findNext("heute", o, 0)));
    }

    @Test
    void findNext_regexOption() {
        setText("abc 123 def");
        FindReplaceEngine.FindOptions o = opts();
        o.setRegex(true);
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("[0-9]+", o, 0));
        assertNotNull(r);
        assertEquals(4, r.getMatch().getStart());
        assertEquals(7, r.getMatch().getEnd());
    }

    @Test
    void findNext_wildcardsOption() {
        setText("hallo hallo");
        FindReplaceEngine.FindOptions o = opts();
        o.setWildcards(true);
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("ha?lo", o, 0));
        assertNotNull(r);
        assertEquals(0, r.getMatch().getStart());
    }

    @Test
    void findNext_backwardsFindsPrevious() {
        setText("eins zwei eins");
        FindReplaceEngine.FindOptions o = opts();
        o.setBackwards(true);
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("eins", o, 10));
        assertNotNull(r);
        assertEquals(0, r.getMatch().getStart());
    }

    @Test
    void findAll_listsAllMatches() {
        setText("eins zwei eins drei eins");
        List<FindReplaceEngine.Match> all = FxTestUtil.callAndWait(() -> engine.findAll("eins", opts()));
        assertEquals(3, all.size());
        assertEquals(0, all.get(0).getStart());
    }

    @Test
    void summaryUsesTheSameScopeFormatAndBoundariesAsTheFullList() {
        setText("eins **eins** einstein **eins**");
        FxTestUtil.runAndWait(() -> {
            var options = opts();
            options.setWholeWords(true);
            checkSummary("eins", options);
            options.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            checkSummary("eins", options);
            options.setFormatFilter(FindReplaceEngine.FormatFilter.ANY);
            options.setRegex(true);
            checkSummary("(?=eins)|einstein", options);
            checkSummary("fehlt", options);
            engine.selectMatch(new FindReplaceEngine.Match(0, 9));
            options.setSelectionOnly(true);
            checkSummary("eins", options);
        });
    }

    private void checkSummary(String query, FindReplaceEngine.FindOptions options) {
        var list = engine.findAll(query, options);
        var summary = engine.summarizeMatches(engine.compilePattern(query, options), options);
        assertEquals(list.size(), summary.count());
        if (list.isEmpty()) {
            assertNull(summary.first());
        } else {
            assertEquals(list.getFirst().getStart(), summary.first().getStart());
            assertEquals(list.getFirst().getEnd(), summary.first().getEnd());
        }
    }

    @Test
    void summaryRetainsTheMatchLimit() {
        setText("x".repeat(10_001));
        FxTestUtil.runAndWait(() -> {
            var options = opts();
            var pattern = engine.compilePattern("x", options);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> engine.summarizeMatches(pattern, options));
        });
    }

    @Test
    void searchAfterImageKeepsEditorSelectionOffsetsInSync() {
        setText("""
                # Heading One

                # Heading Two

                # Heading Three

                # Heading Four

                # Heading Five

                # Heading Six

                ![logo](https://example.com/logo.png)

                | Feature | Supported | Notes |
                |---------|-----------|-------|
                | Bold | Yes | Via toolbar or `**text**` |
                | Italic | Yes | Via toolbar or `*text*` |
                | Underline | Yes | Via toolbar |
                | Strikethrough | Yes | Via toolbar or `~~text~~` |
                | Inline Code | Yes | Via toolbar or `` `code` `` |
                | Headings | Yes | H1 through H6 |
                | Blockquote | Yes | Via `>` prefix |
                | Bulleted List | Yes | Via `-` or `*` |
                | Numbered List | Yes | Via `1.` |
                | Code Block | Yes | Via fenced blocks |
                | Horizontal Rule | Yes | Via `---` |
                | Links | Yes | Via `[text](url)` |
                | Images | Yes | Via `![alt](url)` |
                | Tables | Yes | Via pipe syntax |
                """);

        List<FindReplaceEngine.Match> matches = FxTestUtil.callAndWait(() -> engine.findAll("Heading", opts()));
        assertEquals(7, matches.size());

        FxTestUtil.runAndWait(() -> engine.selectMatch(matches.get(6)));
        flush();
        Selection selection = FxTestUtil.callAndWait(engine::getSelection);
        assertNotNull(selection);
        assertEquals("Heading".length(), selection.getLength());
        String selectedText = FxTestUtil.callAndWait(() ->
                ((RichTextAreaSkin) rta.getSkin()).getViewModel().getTextBuffer()
                        .getText(selection.getStart(), selection.getEnd()));
        assertEquals("Heading", selectedText);

        FxTestUtil.runAndWait(() -> engine.selectMatch(matches.get(0)));
        flush();
        for (int i = 1; i < matches.size(); i++) {
            FindReplaceEngine.SearchResult next = FxTestUtil.callAndWait(() -> engine.findNext("Heading", opts()));
            assertNotNull(next);
            assertEquals(matches.get(i).getStart(), next.getMatch().getStart());
            FxTestUtil.runAndWait(() -> engine.selectMatch(next.getMatch()));
        }
        flush();
        FindReplaceEngine.SearchResult wrapped = FxTestUtil.callAndWait(() -> engine.findNext("Heading", opts()));
        assertNotNull(wrapped);
        assertEquals(FindReplaceEngine.Wrap.WRAPPED, wrapped.getWrap());
        assertEquals(matches.get(0).getStart(), wrapped.getMatch().getStart());
    }

    @Test
    void findNextAfterInsertedImageMapsExportOffsetsToEditorOffsets() {
        setText("Heading\nHeading");
        FxTestUtil.runAndWait(() -> {
            ((RichTextAreaSkin) rta.getSkin()).getViewModel().setCaretPosition(7);
            editor.insertImage("pic.png");
        });
        flush();
        engine = FxTestUtil.callAndWait(() ->
                new FindReplaceEngine(rta, ((RichTextAreaSkin) rta.getSkin()).getViewModel()));

        List<FindReplaceEngine.Match> matches = FxTestUtil.callAndWait(() -> engine.findAll("Heading", opts()));
        assertEquals(2, matches.size());
        FxTestUtil.runAndWait(() -> engine.selectMatch(matches.get(1)));
        flush();
        Selection selection = FxTestUtil.callAndWait(engine::getSelection);
        assertNotNull(selection);
        String selectedText = FxTestUtil.callAndWait(() ->
                ((RichTextAreaSkin) rta.getSkin()).getViewModel().getTextBuffer()
                        .getText(selection.getStart(), selection.getEnd()));
        assertEquals("Heading", selectedText);

        FxTestUtil.runAndWait(() -> engine.selectMatch(matches.get(0)));
        FindReplaceEngine.SearchResult next = FxTestUtil.callAndWait(() -> engine.findNext("Heading", opts()));
        assertNotNull(next);
        assertEquals(matches.get(1).getStart(), next.getMatch().getStart());
        FxTestUtil.runAndWait(() -> engine.selectMatch(next.getMatch()));
        FindReplaceEngine.SearchResult wrapped = FxTestUtil.callAndWait(() -> engine.findNext("Heading", opts()));
        assertNotNull(wrapped);
        assertEquals(FindReplaceEngine.Wrap.WRAPPED, wrapped.getWrap());
        assertEquals(matches.get(0).getStart(), wrapped.getMatch().getStart());
    }

    @Test
    void selectingTableMatchHighlightsOnlyItsCell() {
        setText("""
                ```markdown
                This is a code block.
                ```

                ![logo](https://example.com/logo.png)
                ![screenshot](https://example.com/screenshot.png)

                | Feature | Supported |
                |---------|-----------|
                | Bold | Yes |
                | Italic | Yes |
                | Headings | Yes |
                | Tables | Yes |
                """);

        List<FindReplaceEngine.Match> matches = FxTestUtil.callAndWait(() -> engine.findAll("Heading", opts()));
        assertEquals(1, matches.size());

        FxTestUtil.runAndWait(() -> engine.selectMatch(matches.get(0), false));
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            rta.applyCss();
            rta.layout();
            List<Node> selectedLayers = rta.lookupAll(".table .layer").stream()
                    .filter(layer -> {
                        Path selection = (Path) layer.lookup(".selection");
                        return selection != null && !selection.getElements().isEmpty();
                    })
                    .toList();
            assertEquals(1, selectedLayers.size());
            Node selectedLayer = selectedLayers.get(0);
            TextFlow textFlow = (TextFlow) selectedLayer.lookup(".text-flow");
            String cellText = textFlow.getChildren().stream()
                    .filter(Text.class::isInstance)
                    .map(Text.class::cast)
                    .map(Text::getText)
                    .collect(Collectors.joining());
            assertTrue(cellText.startsWith("Headings"));

            Path expectedSelection = new Path(textFlow.getRangeShape(0, "Heading".length(), false));
            Bounds expectedBounds = expectedSelection.getBoundsInLocal();
            Bounds actualBounds = ((Path) selectedLayer.lookup(".selection")).getBoundsInLocal();
            assertEquals(expectedBounds.getMinX(), actualBounds.getMinX(), 0.01);
            assertEquals(expectedBounds.getMinY(), actualBounds.getMinY(), 0.01);
            assertEquals(expectedBounds.getWidth(), actualBounds.getWidth(), 0.01);
            assertEquals(expectedBounds.getHeight(), actualBounds.getHeight(), 0.01);
        });

        long selectedTableLayers = FxTestUtil.callAndWait(() -> rta.lookupAll(".table .selection").stream()
                .filter(Path.class::isInstance)
                .map(Path.class::cast)
                .filter(path -> !path.getElements().isEmpty())
                .count());
        assertEquals(1, selectedTableLayers);
    }

    @Test
    void findAll_selectionOnlyStaysInside() {
        setText("eins zwei eins");
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            vm.setCaretPosition(0);
            vm.setSelection(new Selection(0, 9));
        });
        FindReplaceEngine.FindOptions o = opts();
        o.setSelectionOnly(true);
        List<FindReplaceEngine.Match> all = FxTestUtil.callAndWait(() -> engine.findAll("eins", o));
        assertEquals(1, all.size());
        assertEquals(0, all.get(0).getStart());
    }

    @Test
    void invalidRegex_returnsNoMatch() {
        setText("hallo");
        FindReplaceEngine.FindOptions o = opts();
        o.setRegex(true);
        assertNull(FxTestUtil.callAndWait(() -> engine.compilePattern("(", o)));
        assertNull(FxTestUtil.callAndWait(() -> engine.findNext("(", o, 0)));
        assertTrue(FxTestUtil.callAndWait(() -> engine.findAll("(", o)).isEmpty());
    }

    @Test
    void replaceSelection_replacesMarkedMatch() {
        setText("eins zwei eins");
        FxTestUtil.callAndWait(() -> {
            FindReplaceEngine.SearchResult r = engine.findNext("zwei", opts(), 0);
            engine.selectMatch(r.getMatch());
            return null;
        });
        FxTestUtil.callAndWait(() -> engine.replaceSelection("zwei", "2", opts()));
        flush();
        assertEquals("eins 2 eins", text());
    }

    @Test
    void replaceAll_replacesEverything() {
        setText("eins zwei eins");
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("eins", "1", opts()));
        flush();
        assertEquals(2, count);
        assertEquals("1 zwei 1", text());
    }

    @Test
    void replaceAll_regexGroups() {
        setText("a1 b2");
        FindReplaceEngine.FindOptions o = opts();
        o.setRegex(true);
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("([a-z])([0-9])", "$2$1", o));
        flush();
        assertEquals(2, count);
        assertEquals("1a 2b", text());
    }

    @Test
    void wholeWords_filtersEmbeddedOccurrences() {
        setText("eins zwei einseins meins eins");
        FindReplaceEngine.FindOptions o = opts();
        o.setWholeWords(true);
        List<FindReplaceEngine.Match> all = FxTestUtil.callAndWait(() -> engine.findAll("eins", o));
        String full = FxTestUtil.callAndWait(engine::getText);
        assertEquals(2, all.size());
        for (FindReplaceEngine.Match m : all) {
            assertEquals("eins", full.substring(m.getStart(), m.getEnd()));
        }
        assertEquals(0, all.get(0).getStart());
        assertTrue(all.get(1).getStart() > all.get(0).getEnd());
    }

    @Test
    void wholeWords_worksWithUmlauts() {
        setText("Äpfel Apfel Äpfelchen");
        FindReplaceEngine.FindOptions o = opts();
        o.setWholeWords(true);
        List<FindReplaceEngine.Match> all = FxTestUtil.callAndWait(() -> engine.findAll("Apfel", o));
        assertEquals(1, all.size());
        assertEquals(6, all.get(0).getStart());
        assertEquals(11, all.get(0).getEnd());
    }

    @Test
    void wholeWords_wildcardReplacement() {
        setText("hallo Welt hallo Leute");
        FindReplaceEngine.FindOptions o = opts();
        o.setWildcards(true);
        o.setWholeWords(true);
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("hal?o", "hi", o));
        flush();
        assertEquals(2, count);
        assertEquals("hi Welt hi Leute", text());
    }

    @Test
    void replaceSelection_reportsReplacedWhenNoFurtherMatch() {
        setText("einmalig");
        FxTestUtil.callAndWait(() -> {
            FindReplaceEngine.SearchResult r = engine.findNext("einmalig", opts(), 0);
            engine.selectMatch(r.getMatch());
            return null;
        });
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.replaceSelection("einmalig", "X", opts()));
        flush();
        assertEquals("X", text());
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.NOT_FOUND, r.getWrap());
    }

    @Test
    void replaceSelection_withoutSelectionJumpsToNextMatch() {
        setText("eins zwei eins");
        FxTestUtil.callAndWait(() -> {
            var vm = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            vm.setCaretPosition(0);
            vm.clearSelection();
            return null;
        });
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.replaceSelection("eins", "1", opts()));
        flush();
        assertEquals("eins zwei eins", text());
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.FOUND, r.getWrap());
    }

    @Test
    void findNext_atDocumentEnd_stillWrapsToStart() {
        setText("eins zwei eins");
        FindReplaceEngine.FindOptions o = opts();
        int len = FxTestUtil.callAndWait(engine::getText).length();
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("eins", o, len));
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.WRAPPED, r.getWrap());
        assertEquals(0, r.getMatch().getStart());
    }

    @Test
    void findNext_backwardsAtDocumentStart_stillWrapsToEnd() {
        setText("eins zwei eins");
        FindReplaceEngine.FindOptions o = opts();
        o.setBackwards(true);
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() -> engine.findNext("eins", o, 0));
        assertNotNull(r);
        assertEquals(FindReplaceEngine.Wrap.WRAPPED, r.getWrap());
        String full = FxTestUtil.callAndWait(engine::getText);
        assertEquals("eins", full.substring(r.getMatch().getStart(), r.getMatch().getEnd()));
        assertEquals(full.lastIndexOf("eins"), r.getMatch().getStart());
    }

    @Test
    void replaceAll_emptyMatchesDoNotCorruptText() {
        setText("ab");
        FindReplaceEngine.FindOptions o = opts();
        o.setRegex(true);
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("x*", "-", o));
        flush();
        assertEquals(0, count);
        assertEquals("ab", text());
    }

    @Test
    void replaceAll_scopeSubstringMathIsExact() {
        setText("xx eins xx");
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("eins", "1", opts()));
        flush();
        assertEquals(1, count);
        assertEquals("xx 1 xx", text());
    }

    @Test
    void replaceSelection_preservesBoldDecoration() {
        setText("fett und normal");
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            vm.setSelection(new Selection(0, 4));
            rta.getActionFactory().decorate(
                    TextDecoration.builder().presets().fontWeight(FontWeight.BOLD).build())
                    .execute(new ActionEvent());
        });
        flush();
        assertEquals(FontWeight.BOLD, textDecorationAt(0).getFontWeight());

        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() ->
                engine.replaceSelection("fett", "FETT", opts()));
        flush();
        assertNotNull(r);
        assertEquals("FETT und normal", text());
        assertEquals(FontWeight.BOLD, textDecorationAt(0).getFontWeight());
    }

    @Test
    void replaceSelection_rejectsParagraphBoundary() {
        setText("abc\ndef");
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            vm.setSelection(new Selection(0, 7));
        });
        flush();
        FindReplaceEngine.SearchResult r = FxTestUtil.callAndWait(() ->
                engine.replaceSelection("abc\ndef", "XYZ", opts()));
        flush();
        assertNull(r);
        assertEquals("abc\ndef", text());
    }

    @Test
    void replaceAll_preservesBoldDecoration() {
        setText("**fett** und **fett** nochmals");
        assertEquals(FontWeight.BOLD, textDecorationAt(0).getFontWeight());
        assertEquals(FontWeight.BOLD, textDecorationAt(9).getFontWeight());

        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("fett", "FETT", opts()));
        flush();
        assertEquals(2, count);
        assertEquals("FETT und FETT nochmals", text());
        assertEquals(FontWeight.BOLD, textDecorationAt(0).getFontWeight());
        assertEquals(FontWeight.BOLD, textDecorationAt(9).getFontWeight());
    }

    @Test
    void replaceAll_skipsParagraphBoundary() {
        setText("abc\ndef abc\ndef");
        int count = FxTestUtil.callAndWait(() -> engine.replaceAll("abc\ndef", "XYZ", opts()));
        flush();
        assertEquals(0, count);
        assertEquals("abc\ndef abc\ndef", text());
    }

    private Document document() {
        FxTestUtil.runAndWait(() -> rta.getActionFactory().save().execute(new ActionEvent()));
        flush();
        return rta.getDocument();
    }

    private TextDecoration textDecorationAt(int index) {
        Document doc = document();
        for (var dm : doc.getDecorations()) {
            if (index >= dm.getStart() && index < dm.getStart() + dm.getLength()) {
                return (TextDecoration) dm.getDecoration();
            }
        }
        for (var dm : doc.getDecorations()) {
            if (dm.getStart() == index) {
                return (TextDecoration) dm.getDecoration();
            }
        }
        throw new AssertionError("no decoration at index " + index + " in " + doc);
    }

    @Test
    void formatFiltersRequireWholeCandidateAndFindAcrossDecorationRuns() {
        setText("**bold** normal *italic* [linked](https://example.org) `code`\n\n# Heading");
        FxTestUtil.runAndWait(() -> {
            var options = opts();
            options.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(1, engine.findAll("bold", options).size());
            assertEquals(0, engine.findAll("bold normal", options).size());
            options.setFormatFilter(FindReplaceEngine.FormatFilter.ITALIC);
            assertEquals(1, engine.findAll("italic", options).size());
            options.setFormatFilter(FindReplaceEngine.FormatFilter.LINK);
            assertEquals(1, engine.findAll("linked", options).size());
            options.setFormatFilter(FindReplaceEngine.FormatFilter.CODE);
            assertEquals(1, engine.findAll("code", options).size());
            options.setFormatFilter(FindReplaceEngine.FormatFilter.HEADING);
            assertEquals(1, engine.findAll("Heading", options).size());
        });
    }

    @Test
    void selectivePreviewPreservesFormattingAndIsOneUndoStep() {
        setText("**one** two **one**");
        String original = FxTestUtil.callAndWait(engine::getText);
        FxTestUtil.runAndWait(() -> {
            var previews = engine.previewReplacements("one", "changed", opts());
            assertEquals(2, previews.size());
            assertEquals(1, engine.applyPreview(original, List.of(previews.get(1))));
        });
        flush();
        assertTrue(text().startsWith("one two changed"));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().undo().execute(new ActionEvent())); flush();
        assertEquals(original, FxTestUtil.callAndWait(engine::getText));
    }

    @Test
    void previewRejectsStaleOverlappingAndReadonlyInput() {
        setText("one one");
        FxTestUtil.runAndWait(() -> {
            var previews = engine.previewReplacements("one", "two", opts());
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> engine.applyPreview("stale", previews));
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> engine.applyPreview(engine.getText(), List.of(previews.get(0), previews.get(0))));
            rta.setEditable(false);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                    () -> engine.applyPreview(engine.getText(), previews));
        });
    }

    @Test
    void indexedMatchSelectionIncludesPartialEmojiAndPreservesAdjacentBoundaries() {
        setText("a😀b😀c");
        FxTestUtil.runAndWait(() -> {
            int[] revealed = {-1};
            engine.setRevealHandler(position -> revealed[0] = position);
            for (int[] range : new int[][] {
                    {-5, 1, 0, 1}, {1, 2, 1, 2}, {2, 3, 1, 2}, {3, 4, 2, 3},
                    {2, 5, 1, 4}, {6, 7, 4, 5}, {0, Integer.MAX_VALUE, 0, 5}}) {
                engine.selectMatch(new FindReplaceEngine.Match(range[0], range[1]), false);
                assertEquals(range[2], engine.getSelection().getStart());
                assertEquals(range[3], engine.getSelection().getEnd());
                assertEquals(range[3], revealed[0]);
            }
        });
    }

    @Test
    void repeatedSearchTracksSameLengthReplacementsAndUndoRedo() {
        setText("one two");
        FxTestUtil.runAndWait(() -> {
            assertEquals(1, engine.findAll("one", opts()).size());
            assertEquals(1, engine.applyPreview(engine.getText(), engine.previewReplacements("one", "two", opts())));
        });
        flush();
        assertEquals(2, FxTestUtil.callAndWait(() -> engine.findAll("two", opts()).size()));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().undo().execute(new ActionEvent()));
        flush();
        assertEquals(1, FxTestUtil.callAndWait(() -> engine.findAll("one", opts()).size()));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().redo().execute(new ActionEvent()));
        flush();
        assertEquals(2, FxTestUtil.callAndWait(() -> engine.findAll("two", opts()).size()));
        FxTestUtil.runAndWait(() -> {
            engine.selectMatch(engine.findAll("two", opts()).getFirst());
            assertNotNull(engine.replaceSelection("two", "one", opts()));
        });
        flush();
        assertEquals(1, FxTestUtil.callAndWait(() -> engine.findAll("one", opts()).size()));
    }

    @Test
    void previewRegexExpansionAndEmojiOffsetsAreCorrect() {
        setText("😀 **one1** one2");
        FxTestUtil.runAndWait(() -> {
            var options = opts(); options.setRegex(true);
            var previews = engine.previewReplacements("one([0-9])", "$1one", options);
            assertEquals("1one", previews.get(0).replacement());
            assertEquals(2, engine.applyPreview(engine.getText(), previews));
        }); flush();
        assertTrue(text().contains("😀 1one 2one"));
    }
    @Test void formatFilterUsesLiveUnsavedDecorations() {
        setText("one two");
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            model.getTextBuffer().decorate(0, 3, TextDecoration.builder().presets().fontWeight(FontWeight.BOLD).build());
            var options = opts(); options.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(1, engine.findAll("one", options).size());
            assertEquals(0, engine.findAll("two", options).size());
            model.getTextBuffer().decorate(0, 3, TextDecoration.builder().presets().build());
            assertEquals(0, engine.findAll("one", options).size());
        });
    }
    @Test void selectivePreviewRetainsCaretAndBackwardSelectionWithUndoRedo() {
        setText("😀 one prefix one suffix");
        final int[] expected = new int[3];
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            String original = engine.getText();
            int start = original.indexOf("suffix"), end = start + 4;
            model.setCaretPosition(model.getTextBuffer().getInternalPosition(start));
            model.setSelection(model.getTextBuffer().getInternalSelection(new Selection(start, end)));
            var previews = engine.previewReplacements("one", "changed", opts());
            expected[0] = start + 8; expected[1] = end + 8; expected[2] = start;
            assertEquals(2, engine.applyPreview(original, previews));
            assertEquals(expected[0], rta.getCaretPosition());
            assertEquals(new Selection(expected[0], expected[1]),
                    new Selection(model.getTextBuffer().getText(0, model.getSelection().getStart()).length(),
                            model.getTextBuffer().getText(0, model.getSelection().getEnd()).length()));
        }); flush();
        FxTestUtil.runAndWait(() -> rta.getActionFactory().undo().execute(new ActionEvent())); flush();
        assertEquals(expected[2], FxTestUtil.callAndWait(rta::getCaretPosition));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().redo().execute(new ActionEvent())); flush();
        assertEquals(expected[0], FxTestUtil.callAndWait(rta::getCaretPosition));
    }


    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> listsAroundTable() {
        var lists = List.of("- rot 😀", "3. rot", "- [x] rot", "1. Oben\n  - rot");
        return lists.stream().flatMap(before -> lists.stream()
                .map(after -> org.junit.jupiter.params.provider.Arguments.of(before, after)));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{index} {0} → Ersetzung in Tabelle → {1}")
    @org.junit.jupiter.params.provider.MethodSource("listsAroundTable")
    void previewReplacesOnlySelectedTableCellsBetweenMatchingLists(String before, String after) {
        String grid = "| Name | Wert |\n| --- | ---: |\n| 😀 **rot** | rot |";
        String markdown = before + "\n\n" + grid + "\n\n" + after;
        setText(markdown);
        var writer = new de.richmarkdown.markdown.MarkdownWriter();
        String original = FxTestUtil.callAndWait(engine::getText);
        String expected = markdown.replace("**rot**", "**blau**");
        FxTestUtil.runAndWait(() -> {
            var previews = engine.previewReplacements("rot", "blau", opts());
            assertEquals(4, previews.size());
            assertEquals(1, engine.applyPreview(original, List.of(previews.get(1))));
            assertEquals(3, engine.findAll("rot", opts()).size());
            var bold = opts();
            bold.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(1, engine.findAll("blau", bold).size());
        });
        flush();
        text();
        assertEquals(expected, FxTestUtil.callAndWait(() -> writer.write(rta.getDocument())));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().undo().execute(new ActionEvent()));
        flush();
        assertEquals(original, FxTestUtil.callAndWait(engine::getText));
        text();
        assertEquals(markdown, FxTestUtil.callAndWait(() -> writer.write(rta.getDocument())));
        FxTestUtil.runAndWait(() -> rta.getActionFactory().redo().execute(new ActionEvent()));
        flush();
        text();
        assertEquals(expected, FxTestUtil.callAndWait(() -> writer.write(rta.getDocument())));
    }

    @Test void replacingTableCellsAfterEmojiKeepsSeparatorsAndFormatting() {
        setText("| Spalte | Wert |\n| --- | --- |\n| 😀 **rot** | rot |");
        FxTestUtil.runAndWait(() -> {
            var original = engine.getText();
            assertEquals(2, engine.replaceAll("rot", "blau", opts()));
            assertEquals(original.replace("rot", "blau"), engine.getText());
            assertEquals(2, engine.getLastReplacedCount());
            assertEquals(0, engine.getLastSkippedCount());
            var bold = opts();
            bold.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(1, engine.findAll("blau", bold).size());
            assertEquals(0, engine.replaceAll("blau", "a\nb", opts()));
            assertEquals(2, engine.getLastSkippedCount());
            assertEquals(0, engine.replaceAll("blau", "a\rb", opts()));
            assertEquals(2, engine.getLastSkippedCount());
            var previews = engine.previewReplacements("blau", "a\rb", opts());
            assertEquals(0, engine.applyPreview(engine.getText(), previews));
            assertEquals(2, engine.getLastSkippedCount());
            assertEquals(0, engine.replaceAll("blau", "a\u200bb", opts()));
            assertEquals(2, engine.getLastSkippedCount());
            assertEquals(0, engine.replaceAll("blau\u200bblau", "x", opts()));
            assertEquals(1, engine.getLastSkippedCount());
            assertEquals(original.replace("rot", "blau"), engine.getText());
        });
    }

    @Test void replacementRejectsPartialEmojiAndResetsCountersForTheNextSearch() {
        setText("a😀b");
        FxTestUtil.runAndWait(() -> {
            String original = engine.getText();
            var previews = engine.previewReplacements("😀", "x", opts());
            var partial = new FindReplaceEngine.ReplacementPreview(original.substring(1, 2), "x",
                    new FindReplaceEngine.Match(1, 2));
            assertEquals(0, engine.applyPreview(original, List.of(partial)));
            assertEquals(1, engine.getLastSkippedCount());
            assertEquals(original, engine.getText());
            assertEquals(1, engine.applyPreview(original, previews));
            assertEquals("axb", engine.getText());
            assertEquals(0, engine.replaceAll("missing", "x", opts()));
            assertEquals(0, engine.getLastReplacedCount());
            assertEquals(0, engine.getLastSkippedCount());
        });
    }

    @Test void replacingFormattedCellTextWithEmojiIsOneUndoableEdit() {
        setText("| A | B |\n| --- | --- |\n| 😀 **rot** | Zielwert |");
        FxTestUtil.runAndWait(() -> {
            String original = engine.getText();
            assertEquals(1, engine.replaceAll("rot", "🙂", opts()));
            assertEquals(original.replace("rot", "🙂"), engine.getText());
            var model = ((RichTextAreaSkin) rta.getSkin()).getViewModel();
            var actions = new com.gluonhq.richtextarea.viewmodel.ActionCmdFactory();
            actions.undo().apply(model);
            assertEquals(original, engine.getText());
            var bold = opts();
            bold.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(1, engine.findAll("rot", bold).size());
            actions.redo().apply(model);
            assertEquals(original.replace("rot", "🙂"), engine.getText());
            assertEquals(1, engine.findAll("🙂", bold).size());
        });
    }

    @Test void selectionReplacementUsesTheLiveCellAfterAnEmoji() {
        setText("| A | B |\n| --- | --- |\n| 😀 | Zahl |");
        FxTestUtil.runAndWait(() -> {
            String before = engine.getText();
            var match = engine.findAll("Zahl", opts()).getFirst();
            engine.selectMatch(match);
            assertEquals(FindReplaceEngine.Wrap.NOT_FOUND, engine.replaceSelection("Zahl", "12", opts()).getWrap());
            assertEquals(before.replace("Zahl", "12"), engine.getText());
            assertEquals(match.getStart() + 2, engine.getCaretPosition());
            assertNull(engine.getSelection());
        });
    }

    @Test void navigationSkipsZeroWidthAndIneligibleOccurrencesInBothDirections() {
        setText("ab abc **ab** ab");
        FxTestUtil.runAndWait(() -> {
            var options = opts();
            options.setRegex(true);
            options.setWholeWords(true);
            options.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            assertEquals(7, engine.findNext("ab|(?=c)|$", options, 0).getMatch().getStart());
            options.setBackwards(true);
            assertEquals(7, engine.findNext("ab|$", options, 13).getMatch().getStart());
            assertEquals(FindReplaceEngine.Wrap.WRAPPED, engine.findNext("ab|$", options, 0).getWrap());
            assertNull(engine.findNext("(?=a)|$", options, 3));
            options.setBackwards(false);
            assertNull(engine.findNext("(?=a)|$", options, 1));
            assertEquals(1, engine.replaceAll("ab|$", "x", options));
            assertEquals("ab abc x ab", engine.getText());
        });
    }

    @Test void selectionScopeCanBeResetAndRevealHandlerReceivesInternalEnd() {
        setText("😀 a a a");
        FxTestUtil.runAndWait(() -> {
            var search = new FindReplaceEngine(rta);
            var options = opts();
            options.setSelectionOnly(true);
            search.lockSelectionScope(2, 5, 6);
            assertEquals(3, search.selectionAnchor()[0]);
            var position = new java.util.concurrent.atomic.AtomicInteger(-1);
            search.setRevealHandler(position::set);
            search.selectMatch(new FindReplaceEngine.Match(3, 4));
            assertEquals(3, position.get());
            assertEquals(2, search.findAll("a", options).size());
            search.clearMatchSelection();
            search.lockSelectionScope(5, 2, 6);
            assertNull(search.selectionAnchor());
            assertTrue(search.findAll("a", options).isEmpty());
            assertNull(search.findNext("a", options));
            assertEquals(0, search.replaceAll("a", "b", options));
            search.setRevealHandler(null);
            search.selectMatch(null);
            assertEquals(3, position.get());
        });
    }

    @Test void copiedOptionsAreIndependentAndNullPatternsDoNotChangeTheSelection() {
        setText("Alpha alpha");
        FxTestUtil.runAndWait(() -> {
            var options = opts();
            options.setMatchCase(true);
            options.setWholeWords(true);
            options.setBackwards(true);
            options.setFormatFilter(FindReplaceEngine.FormatFilter.BOLD);
            var copy = options.copy();
            options.setMatchCase(false);
            options.setWholeWords(false);
            options.setBackwards(false);
            options.setFormatFilter(FindReplaceEngine.FormatFilter.ANY);
            assertTrue(copy.isMatchCase());
            assertTrue(copy.isWholeWords());
            assertTrue(copy.isBackwards());
            assertEquals(FindReplaceEngine.FormatFilter.BOLD, copy.getFormatFilter());
            assertNull(engine.compilePattern(null, copy));
            assertNull(engine.compilePattern("", copy));
            assertTrue(engine.compilePattern("ALPHA", null).matcher("alpha").matches());
            engine.selectMatch(new FindReplaceEngine.Match(6, 11), false);
            engine.selectMatch(null);
            engine.moveCaretToSelectionEnd();
            assertEquals(11, engine.getCaretPosition());
            engine.clearMatchSelection();
            engine.moveCaretToSelectionEnd();
            assertEquals(11, engine.getCaretPosition());
            assertNull(engine.getSelection());
        });
    }

    @Test void invalidGroupReferencesRemainLiteralAndWildcardsEscapePunctuation() {
        setText("a+b. x [3] x [5]");
        FxTestUtil.runAndWait(() -> {
            var regex = opts();
            regex.setRegex(true);
            assertEquals("$3", engine.previewReplacements("x \\[([0-9])\\]", "$3", regex).getFirst().replacement());
            assertEquals(0, engine.replaceAll("[", "ignored", regex));
            var wildcard = opts();
            wildcard.setWildcards(true);
            assertEquals("a+b.", engine.previewReplacements("a+b?", "$0", wildcard).getFirst().replacement());
            assertEquals(2, engine.findAll("x [?]", wildcard).size());
            assertEquals(0, engine.replaceAll("?", "x", opts()));
            assertEquals("a+b. x [3] x [5]", engine.getText());
        });
    }

    @Test void zeroWidthMatchesAtEndAreIgnoredAndNullReplacementDeletesWholeWordsOnly() {
        setText("a ab a");
        FxTestUtil.runAndWait(() -> {
            var regex = opts();
            regex.setRegex(true);
            assertTrue(engine.findAll("$", regex).isEmpty());
            assertEquals(0, engine.replaceAll("$", "ignored", regex));
            assertEquals("Match[0,1]", engine.findAll("a", null).getFirst().toString());
            assertEquals("", engine.previewReplacements("a", null, null).getFirst().replacement());
            var words = opts();
            words.setWholeWords(true);
            assertEquals(2, engine.replaceAll("a", null, words));
            assertEquals(" ab ", engine.getText());
        });
    }

    @Test void previewRejectsInvalidOffsetsAndMismatchedTextBeforeAnyEdit() {
        setText("abc");
        FxTestUtil.runAndWait(() -> {
            for (var match : java.util.List.of(new FindReplaceEngine.Match(-1, 1),
                    new FindReplaceEngine.Match(0, 4), new FindReplaceEngine.Match(0, 0),
                    new FindReplaceEngine.Match(1, 2))) {
                var preview = new FindReplaceEngine.ReplacementPreview("a", "x", match);
                org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                        () -> engine.applyPreview("abc", java.util.List.of(preview)));
                assertEquals("abc", engine.getText());
            }
        });
    }
}
