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

package de.richmarkdown.editor;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TableDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import com.gluonhq.richtextarea.viewmodel.RichTextAreaViewModel;
import de.richmarkdown.io.MarkdownFileHandler;
import de.richmarkdown.markdown.MarkdownStyles;
import de.richmarkdown.ui.dialogs.LinkConfirmDialog;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.event.ActionEvent;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Fassade über {@link RichTextArea} – die einzige Stelle der Anwendung, die das
 * Control kennt (PROJEKTPLAN 5.2).
 *
 * <p>Kapselt:
 * <ul>
 *   <li>Selektions-basierte Textformatierung (F/K/U/S) wie in Word</li>
 *   <li>Absatzformate (Überschriften, Zitat, Listen, Einzug) über die ActionFactory</li>
 *   <li>das vollständige Enter-Regelwerk (4.5) über den {@code onAction}-Hook</li>
 *   <li>den eigenen Strg+U-Accelerator (in rich-text-area 1.2.6 nicht builtin)</li>
 * </ul>
 *
 * <p>Die Fassade ist zugleich der wiederverwendbare Kern für Integratoren: Ein
 * Integrator bettet {@link #getControl()} in die eigene Szene ein und nutzt
 * {@link #open(File)}, {@link #save(File)}, {@link #save()},
 * {@link #getCurrentFile()} und {@link #clear()} für Datei-I/O ohne
 * Anwendungsschale (kein {@code Application}, kein {@code EditorWindow}, keine
 * Dialoge). Dialoge, Dirty-Check und Fehler-UI bleiben Sache der optionalen
 * Default-Shell ({@code de.richmarkdown.ui.EditorWindow}) bzw. des Integrators.
 *
 * <p>Öffentliche Dokument- und Formatierungsoperationen sind für den JavaFX-
 * Application Thread vorgesehen. Sie laufen über die {@code ActionFactory} und sind damit
 * undo-fähige Einzel-Commands. Für die Absatz-Analyse im Enter-Handler wird der
 * {@link RichTextAreaViewModel} der Skin verwendet (Paket nicht exportiert →
 * {@code --add-exports} in pom.xml, siehe Kap. 0 des Projektplans).
 */
public class MarkdownEditor {

    private final RichTextArea control;
    private final MarkdownFileHandler fileHandler;
    private File currentFile;
    private String diskFingerprint;
    private CachedSnapshot cachedSnapshot;

    private record CachedSnapshot(com.gluonhq.richtextarea.model.TextBuffer buffer, long revision,
                                  int length, com.gluonhq.richtextarea.model.Document document) {
        boolean matches(com.gluonhq.richtextarea.model.TextBuffer candidate, long candidateRevision, int candidateLength) {
            return candidate == buffer && revision >= 0 && candidateRevision == revision && candidateLength == length;
        }
    }
    private com.gluonhq.richtextarea.model.Document headingsSnapshot, statisticsSnapshot;
    private List<DocumentHeading> cachedHeadings;
    private DocumentStatistics cachedStatistics;
    private final java.util.concurrent.atomic.AtomicLong ioGeneration = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.ThreadPoolExecutor IO = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(128), task -> {
                Thread thread = new Thread(task, "mardexas-document-io"); thread.setDaemon(true); return thread;
            });

    /**
     * Listener für Dokumentänderungen. Die Bibliothek bietet keine öffentliche
     * Beobachtung von Dekorationsänderungen – daher meldet die Fassade jede
     * eigene Operation. Das Feuern erfolgt über {@code Platform.runLater},
     * damit es **nach** der asynchronen Action läuft (für die Strukturansicht).
     */
    private final List<Runnable> changeListeners;
    /** Successful file lifecycle transitions, delivered on FX without exposing paths. */
    public enum Lifecycle { OPENED, SAVED }
    private final List<java.util.function.Consumer<Lifecycle>> lifecycleListeners = new java.util.ArrayList<>();

    /** Observes completed open/save operations. Observer failures do not change the file result. Call on FX. */
    public void addLifecycleListener(java.util.function.Consumer<Lifecycle> listener) {
        lifecycleListeners.add(Objects.requireNonNull(listener));
    }

    /** Removes a previously registered lifecycle observer. Call on FX. */
    public void removeLifecycleListener(java.util.function.Consumer<Lifecycle> listener) { lifecycleListeners.remove(listener); }

    private void notifyLifecycle(Lifecycle lifecycle) {
        for (var listener : List.copyOf(lifecycleListeners)) {
            try { listener.accept(lifecycle); }
            catch (RuntimeException ignored) {
                System.getLogger(MarkdownEditor.class.getName()).log(System.Logger.Level.WARNING,
                        "Document lifecycle observer failed");
            }
        }
    }

    /** Leerzeichenlauf für die HR-Abbildung (Writer erkennt „nur Leerzeichen + strikethrough"). */
    private static final String HR_SPACES = "          ";

    /**
     * Erlaubte URL-Schemata für Hyperlinks (RME-002). Dokument-URLs sind nicht
     * vertrauenswürdig: {@code file:}, {@code javascript:}, {@code data:} oder
     * registrierte Protokoll-Handler ({@code ms-msdt:}, {@code search-ms:}, …)
     * dürfen nicht aus einem Dokument heraus aufgerufen werden (CWE-88/CWE-829).
     */
    private static final Set<String> ALLOWED_LINK_SCHEMES = Set.of("http", "https", "mailto");

    /**
     * Erzeugt die Fassade inklusive eigenem {@link RichTextArea}.
     * Das Control erhält seinen Skin, sobald es in einer angezeigten Szene liegt.
     */
    public MarkdownEditor() {
        this(new RichTextArea());
    }

    /**
     * Erzeugt die Fassade für ein externes {@link RichTextArea} (AP-01).
     *
     * <p>Das übergebene Control wird vollständig übernommen: Link-Callback mit
     * Schema-Allowlist (RME-002), Enter-Regelwerk und Strg+U-Accelerator werden
     * wie beim parameterlosen Konstruktor installiert. Das Control darf noch
     * ohne Skin sein; der Skin entsteht erst in einer angezeigten Szene (vgl.
     * {@code createPrintCopy}/{@code loadPrintCopy}-Zweiphasigkeit). Alle
     * Operationen sind für den JavaFX Application Thread vorgesehen.
     *
     * @param control externes Control, wird von dieser Fassade verwaltet
     * @throws NullPointerException wenn {@code control} {@code null} ist
     */
    public MarkdownEditor(RichTextArea control) {
        Objects.requireNonNull(control, "control");
        this.control = control;
        this.fileHandler = new MarkdownFileHandler();
        this.changeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
        initControl();
    }

    private void initControl() {
        // RME-002: eigener Link-Callback mit Schema-Allowlist. Die
        // Default-Factory der Bibliothek übergibt jede Dokument-URL ungeprüft
        // an xdg-open/rundll32 (Runtime.exec).
        this.control.setLinkCallbackFactory(
                node -> node instanceof javafx.scene.text.Text || node instanceof javafx.scene.image.ImageView ? this::handleLinkClick : null);
        installEnterBehavior();
        installUnderlineAccelerator();
        de.richmarkdown.features.tables.TableTools.installCalculationButtons(this);
    }

    /**
     * Behandelt einen Klick auf einen Link: Zeigt einen Bestätigungsdialog
     * und öffnet den Link nur bei Bestätigung im Standardbrowser.
     */
    private void handleLinkClick(String url) {
        if (!isSafeLinkUrl(url)) {
            return;
        }
        javafx.scene.control.Dialog<javafx.scene.control.ButtonType> dialog =
                new LinkConfirmDialog(url);
        // Owner window for proper modality (window-modal)
        javafx.stage.Window owner = control.getScene() != null
                ? control.getScene().getWindow()
                : null;
        if (owner != null) {
            dialog.initOwner(owner);
        }
        dialog.showAndWait().ifPresent(buttonType -> {
            if (buttonType != null) {
                openExternalLink(url);
            }
        });
    }

    /**
     * Öffnet einen Link ausschließlich für erlaubte Schemata (http/https/mailto)
     * über die Desktop-API. Alles andere wird stillschweigend verworfen.
     */
    private void openExternalLink(String url) {
        if (!isSafeLinkUrl(url)) {
            return;
        }
        try {
            String trimmedUrl = url.trim();
            // Use xdg-open on Linux to avoid GTK/GDK warnings from Desktop.browse()
            if (isLinux()) {
                ProcessBuilder pb = new ProcessBuilder("xdg-open", trimmedUrl);
                pb.redirectErrorStream(true);
                pb.start();
            } else {
                Desktop.getDesktop().browse(URI.create(trimmedUrl));
            }
        } catch (Throwable t) {
            // Kein Handler verfügbar oder Öffnen fehlgeschlagen – ein Klick auf
            // einen Link ist keine Bestätigung für einen Systemdialog.
        }
    }

    private static boolean isLinux() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        return os.contains("linux");
    }

    /**
     * Prüft, ob eine URL für den Browser-Aufruf erlaubt ist. Bewusst
     * paketsichtbar, damit die Sicherheitsregel testbar ist.
     */
    static boolean isSafeLinkUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            // kein Schema (relative Verweise) – nicht browserfähig
            return false;
        }
        String scheme = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
        return ALLOWED_LINK_SCHEMES.contains(scheme);
    }

    /**
     * Liefert das Rich-Text-Area-Control, das diese Fassade verwaltet.
     *
     * <p>Einziger Einbettungspunkt für Integratoren: Das Control in den eigenen
     * Parent einhängen ({@code parent.getChildren().add(editor.getControl())}).
     * Muss auf dem FX-Thread geschehen; der Skin entsteht erst in einer
     * angezeigten Szene.
     *
     * <p><b>Wichtig:</b> Das zurückgegebenen Control sollte nicht modifiziert werden,
     * da es den internen Zustand dieser Fassade beeinflusst. Integratoren sollten
     * nur lesende Operationen durchführen oder die öffentlichen Methoden dieser
     * Klasse verwenden.
     *
     * @return eingebettetes JavaFX-Control (nicht modifizieren!)
     */
    public RichTextArea getControl() {
        return control;
    }

    // ---------- Datei-API für Integratoren (AP-02, ohne Dialoge) ----------

    /**
     * Öffnet die angegebene Markdown-Datei (UTF-8, {@code \n}-normalisiert).
     *
     * <p>Für den JavaFX Application Thread vorgesehen. Das Laden läuft wie
     * {@link #setMarkdown(String)} asynchron über die ActionFactory – der
     * Gespeichert-Status wird zurückgesetzt, sobald das Dokument übernommen
     * wurde (ein Puls später; Tests nutzen {@code flush()}). Fehler werden als
     * {@code IOException} propagiert – Dialoge/Fehler-UI bleiben Sache des
     * Integrators bzw. der Default-Shell ({@code EditorWindow}).
     *
     * @param file zu ladende Datei
     * @throws IOException wenn die Datei nicht gelesen werden kann
     */
    public void open(File file) throws IOException {
        Objects.requireNonNull(file, "file");
        var loaded = fileHandler.readSnapshot(file);
        setMarkdown(loaded.content(), file.toPath().toAbsolutePath().normalize().getParent());
        diskFingerprint = loaded.fingerprint();
        currentFile = file;
        // Das open() der Bibliothek läuft doppelt-asynchron (BasicAction +
        // ViewModel je ein runLater). markSaved() wird daher ebenfalls
        // gequet – es läuft nach dem Öffnen und markiert exakt dieses
        // Dokument als gespeichert (kein synchroner Save des alten Stands).
        Platform.runLater(() -> Platform.runLater(() -> { markSaved(); notifyLifecycle(Lifecycle.OPENED); }));
    }

    /**
     * Speichert das aktuelle Dokument als UTF-8-Markdown in die Zieldatei.
     *
     * <p>Serialisiert einen Snapshot und bestätigt den Gespeichert-Status erst
     * nach erfolgreichem Schreiben. Für UI-Aufrufe {@link #saveAsync(File)} verwenden.
     *
     * @param file Zieldatei
     * @throws IOException wenn die Datei nicht geschrieben werden kann
     */
    public void save(File file) throws IOException {
        Objects.requireNonNull(file, "file");
        if (!actionHooks.isEmpty()) throw new IOException("Asynchronous document hooks require saveAsync");
        Path targetDirectory = file.toPath().toAbsolutePath().normalize().getParent();
        String markdown = new de.richmarkdown.markdown.MarkdownWriter().write(getDocumentSnapshot(), targetDirectory);
        fileHandler.write(file, markdown);
        currentFile = file;
        diskFingerprint = MarkdownFileHandler.fingerprint(markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        markSaved();
        notifyLifecycle(Lifecycle.SAVED);
    }

    /**
     * Speichert in die zugeordnete Datei.
     *
     * @throws IOException wenn die Datei nicht geschrieben werden kann
     * @throws IllegalStateException wenn keine Datei zugeordnet ist
     *         (Integrator ruft dann {@link #save(File)} – „Speichern unter“
     *         ist nur diese Methode mit neuer Datei, kein separates
     *         {@code saveAs})
     */
    public void save() throws IOException {
        File target = currentFile;
        if (target == null) {
            throw new IllegalStateException("No file associated – use save(File)");
        }
        save(target);
    }

    /**
     * Liefert die zugeordnete Datei.
     *
     * @return zugeordnete Datei, niemals {@code null} im Optional-Sinn;
     *         leeres Optional, wenn noch keine Datei zugeordnet ist
     */
    public Optional<File> getCurrentFile() {
        return Optional.ofNullable(currentFile);
    }

    /** SHA-256 of the exact bytes last read/written successfully for the associated file. */
    public Optional<String> getDiskFingerprint() { return currentFile == null ? Optional.empty() : Optional.ofNullable(diskFingerprint); }

    /**
     * Liefert den Datei-Dienst (stateless UTF-8-I/O-Engine, teilt sich kein
     * Zustand mit dem Editor).
     *
     * <p>Diese Instanz ist stateless und kann sicher an andere Komponenten
     * weitergegeben werden. Änderungen an der zurückgegebenen Instanz haben
     * keine Auswirkungen auf den Editor.
     *
     * @return Datei-Dienst für Markdown-Dokumente
     */
    public MarkdownFileHandler getFileHandler() {
        return fileHandler;
    }

    /**
     * Leert das Dokument und löst die Dateizuordnung (ohne Dialog/Confirm –
     * das bleibt in {@code EditorWindow}). Wie {@link #open(File)} doppelt
     * gequet, damit der Status exakt das geleerte Dokument markiert.
     */
    public void clear() {
        setMarkdown("");
        currentFile = null;
        Platform.runLater(() -> Platform.runLater(() -> { markSaved(); notifyLifecycle(Lifecycle.OPENED); }));
    }

    /**
     * Löscht die aktuelle Dateizuordnung, ohne den Dokumentinhalt zu ändern.
     * Wird verwendet, wenn ein Dokument aus einer Vorlage erstellt wurde und
     * noch keine eigene Datei zugeordnet ist.
     */
    public void clearCurrentFile() {
        cancelPendingIo();
        currentFile = null;
    }

    /**
     * Setzt den Gespeichert-Status zurück, ohne Undo-Historie zu verwerfen:
     * Synchronisiert das ViewModel (wie {@link #getMarkdown()}) und markiert
     * den aktuellen Undo-Stand als gespeichert. Ohne Skin (kein ViewModel)
     * ist nichts zu tun – ein frisches Control ist unmodifiziert.
     */
    private void markSaved() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return;
        }
        // synchroner Save wie in getMarkdown(): setzt undoStackSizeWhenSaved
        // auf den aktuellen Stand und savedProperty auf true.
        new com.gluonhq.richtextarea.viewmodel.ActionCmdFactory().save().apply(viewModel);
    }

    // ---------- Textformatierung (Selektion → Decoration) ----------

    /** Fett ein/aus (wie Strg+B). */
    public void toggleBold() {
        toggleTextDecoration(
                td -> td.getFontWeight() == FontWeight.BOLD ? FontWeight.NORMAL : FontWeight.BOLD,
                (builder, value) -> builder.fontWeight(value).build());
    }

    /** Kursiv ein/aus (wie Strg+I). */
    public void toggleItalic() {
        toggleTextDecoration(
                td -> td.getFontPosture() == FontPosture.ITALIC ? FontPosture.REGULAR : FontPosture.ITALIC,
                (builder, value) -> builder.fontPosture(value).build());
    }

    /**
     * Unterstrichen ein/aus. Eigener Accelerator (Strg+U) – in rich-text-area
     * 1.2.6 sind nur Strg+B und Strg+I builtin (PROJEKTPLAN 3.3).
     */
    public void toggleUnderline() {
        toggleTextDecoration(
                td -> !Boolean.TRUE.equals(td.isUnderline()),
                (builder, value) -> builder.underline(value).build());
    }

    /** Durchgestrichen ein/aus. */
    public void toggleStrikethrough() {
        toggleTextDecoration(
                td -> !Boolean.TRUE.equals(td.isStrikethrough()),
                (builder, value) -> builder.strikethrough(value).build());
    }

    /**
     * Inline-Code ein/aus (monospaced ohne Hintergrund-Marker – Abgrenzung zum
     * Code-Block, PROJEKTPLAN 5.3).
     */
    public void toggleInlineCode() {
        String defaultFontFamily = TextDecoration.builder().presets().build().getFontFamily();
        toggleTextDecoration(
                td -> !MarkdownStyles.MONOSPACED.equals(td.getFontFamily()),
                (builder, value) -> builder.fontFamily(
                        value ? MarkdownStyles.MONOSPACED : defaultFontFamily).build());
    }

    /**
     * Link auf die aktuelle Selektion anwenden (PROJEKTPLAN 7.1).
     * Ohne Selektion wird die URL als decorationAtCaret gesetzt (Tipp-Modus).
     *
     * @param url Zieladresse, die der aktuellen Auswahl beziehungsweise
     *            zukünftiger Eingabe zugeordnet wird
     */
    public void applyLink(String url) {
        TextDecoration current = control.getDecorationAtCaret() instanceof TextDecoration td
                ? td
                : TextDecoration.builder().presets().build();
        TextDecoration.Builder builder = TextDecoration.builder().fromDecoration(current);
        decorate(builder.url(url).build());
    }

    // ---------- Absatzformate ----------

    /**
     * Überschrift der Ebene 1..6 anwenden (kanonisches Mapping über MarkdownStyles).
     *
     * @param level Überschriftenebene zwischen 1 und 6
     * @throws IllegalArgumentException wenn die Ebene ungültig ist
     */
    public void applyHeading(int level) {
        double size = MarkdownStyles.headingSize(level);
        if (size < 0) {
            throw new IllegalArgumentException("Invalid heading level: " + level);
        }
        decorate(
                ParagraphDecoration.builder().presets().build(),
                TextDecoration.builder().presets().fontSize(size).fontWeight(FontWeight.BOLD).build());
    }

    /** Absatzformat „Absatz" (Default) – setzt Überschriften/Listen/Zitate zurück. */
    public void applyParagraphStyle() {
        decorate(
                ParagraphDecoration.builder().presets().build(),
                TextDecoration.builder().presets().build());
    }

    /** Zitat anwenden (Einrückungs-Ebene 1, graphicType NONE). */
    public void applyQuote() {
        decorate(ParagraphDecoration.builder().presets().indentationLevel(1).build());
    }

    /** Aufzählungsliste ein/aus. */
    public void toggleBulletList() {
        toggleList(ParagraphDecoration.GraphicType.BULLETED_LIST);
    }

    /** Nummerierte Liste ein/aus. */
    public void toggleNumberedList() {
        toggleList(ParagraphDecoration.GraphicType.NUMBERED_LIST);
    }

    /**
     * Setzt die Startnummer für die aktuelle nummerierte Liste.
     * Wenn eine Auswahl besteht, wird die Startnummer auf alle ausgewählten
     * nummerierten Listenabsätze angewendet (wie LO Writer "Erste Nummer").
     *
     * @param startNumber die Startnummer (>= 1)
     */
    public void setListStartNumber(int startNumber) {
        int effectiveStartNumber = Math.max(1, startNumber);
        Selection selection = control.getSelection();

        if (selection.isDefined()) {
            // Auswahl vorhanden: Auf alle ausgewählten nummerierten Listenabsätze anwenden
            RichTextAreaViewModel viewModel = viewModel();
            if (viewModel != null) {
                int selStart = selection.getStart();
                int selEnd = selection.getEnd();
                
                // Sammle alle nummerierten Listenabsätze in der Auswahl
                List<com.gluonhq.richtextarea.model.Paragraph> paragraphsToUpdate = new ArrayList<>();
                for (com.gluonhq.richtextarea.model.Paragraph paragraph : viewModel.getParagraphList()) {
                    if (paragraph.getEnd() >= selStart && paragraph.getStart() <= selEnd) {
                        ParagraphDecoration pd = paragraph.getDecoration();
                        if (pd != null && pd.getGraphicType() == ParagraphDecoration.GraphicType.NUMBERED_LIST) {
                            paragraphsToUpdate.add(paragraph);
                        }
                    }
                }
                
                if (!paragraphsToUpdate.isEmpty()) {
                    // Erstelle eine Auswahl, die alle betroffenen Absätze abdeckt
                    int start = paragraphsToUpdate.get(0).getStart();
                    int end = paragraphsToUpdate.get(paragraphsToUpdate.size() - 1).getEnd();
                    Selection paragraphSelection = new Selection(start, end);
                    
                    // Wende die Startnummer auf alle betroffenen Absätze an
                    // Verwende selectAndDecorate, das die Selektion intern setzt und dann dekoriert
                    ParagraphDecoration baseDecoration = paragraphsToUpdate.get(0).getDecoration();
                    ParagraphDecoration updated = ParagraphDecoration.builder()
                            .fromDecoration(baseDecoration)
                            .startNumber(effectiveStartNumber)
                            .build();
                    
                    control.getActionFactory().selectAndDecorate(paragraphSelection, updated).execute(new ActionEvent());
                }
            }
        } else {
            // Keine Auswahl: Nur aktuellen Absatz
            ParagraphDecoration current = control.getDecorationAtParagraph();
            if (current == null || current.getGraphicType() != ParagraphDecoration.GraphicType.NUMBERED_LIST) {
                return; // Keine nummerierte Liste an der aktuellen Position
            }
            ParagraphDecoration updated = ParagraphDecoration.builder()
                    .fromDecoration(current)
                    .startNumber(effectiveStartNumber)
                    .build();
            decorate(updated);
        }
    }

    /** Einzug erhöhen (verschachtelte Listen, Zitate). */
    public void indent() {
        ParagraphDecoration current = control.getDecorationAtParagraph();
        int level = current == null ? 0 : current.getIndentationLevel();
        decorate(paragraphWithLevel(current, level + 1));
    }

    /** Einzug verringern. */
    public void outdent() {
        ParagraphDecoration current = control.getDecorationAtParagraph();
        int level = current == null ? 0 : current.getIndentationLevel();
        if (level <= 0) {
            return;
        }
        decorate(paragraphWithLevel(current, level - 1));
    }

    /**
     * Lädt Markdown-Text in den Editor (PROJEKTPLAN 5.2). Ersetzt den gesamten
     * Inhalt. Die Aktion läuft asynchron über die ActionFactory (wie alle
     * Editor-Operationen).
     *
     * @param markdown einzulesender Markdown-Quelltext
     */
    public void setMarkdown(String markdown) {
        Path imageBaseDirectory = currentFile == null ? null
                : currentFile.toPath().toAbsolutePath().normalize().getParent();
        setMarkdown(markdown, imageBaseDirectory);
    }

    private void setMarkdown(String markdown, Path imageBaseDirectory) {
        cancelPendingIo();
        com.gluonhq.richtextarea.model.Document document =
                new de.richmarkdown.markdown.MarkdownParser().parseInto(markdown, imageBaseDirectory);
        // Kein notifyChanged(): die Bibliothek lädt asynchron (verschachteltes
        // runLater) und meldet über documentProperty – das ist der spätere,
        // konsistente Zeitpunkt. Die Strukturansicht hört darauf.
        control.getActionFactory().open(document).execute(new ActionEvent());
    }

    /** Replaces the document as an undoable edit, preserving the current file. */
    public void replaceDocument(com.gluonhq.richtextarea.model.Document document) {
        replaceDocument(document, com.gluonhq.richtextarea.Selection.UNDEFINED);
    }

    /** Replaces contents with an exported result selection, retained by redo. */
    public void replaceDocument(com.gluonhq.richtextarea.model.Document document,
                                com.gluonhq.richtextarea.Selection selection) {
        RichTextAreaViewModel model = viewModel();
        if (model == null || !control.isEditable()) {
            throw new IllegalStateException("Editor is not ready or is read-only");
        }
        cancelPendingIo();
        model.replaceDocument(document, selection);
        notifyChanged();
    }

    /** Replaces an exported range without discarding the surrounding document or undo context. */
    public void replaceRange(int start, int end, com.gluonhq.richtextarea.model.Document replacement,
                             com.gluonhq.richtextarea.Selection selection) {
        RichTextAreaViewModel model = viewModel();
        if (model == null || !control.isEditable()) {
            throw new IllegalStateException("Editor is not ready or is read-only");
        }
        model.replaceRange(start, end, replacement, selection);
        notifyChanged();
    }

    /** Installs a result that was already written to the associated file. */
    public void replaceWithSavedDocument(com.gluonhq.richtextarea.model.Document document) {
        replaceDocument(document);
        markSaved();
    }

    // ---------- Einfüge-Operationen ----------

    /**
     * Fügt eine Horizontal Rule ein (PROJEKTPLAN 7.1). Abbildung im Document:
     * ein Absatz nur aus Leerzeichen, vollständig durchgestrichen – die einzige
     * darstellbare Form (die Bibliothek kennt keine Rahmen/Border).
     *
     * <p>Strategie: Die Striketrough-Dekoration wird als decorationAtCaret
     * gesetzt („Tipp-Modus"), sodass die eingefügten Leerzeichen sie erben.
     * Danach wird der Tipp-Modus zurückgesetzt, damit Folgeeingaben normal sind.
     */
    public void insertHorizontalRule() {
        int start = control.getCaretPosition();
        control.getActionFactory().insertText("\n" + HR_SPACES + "\n").execute(new ActionEvent());
        notifyChanged();
        // Nur die Leerzeichen dekoriertieren (die umgebenden Newlines nicht)
        control.getActionFactory().selectAndDecorate(
                new com.gluonhq.richtextarea.Selection(start + 1, start + 1 + HR_SPACES.length()),
                TextDecoration.builder().presets().strikethrough(true).build())
                .execute(new ActionEvent());
    }

    /**
     * Fügt ein Bild ein (PROJEKTPLAN 7.2). Die Bibliothek fügt über
     * {@code decorate(ImageDecoration)} ein ImageUnit an der Caret-Position ein.
     * Ein vorangestellter Absatzumbruch stellt sicher, dass das Bild ein
     * eigener Block ist (Markdown: {@code ![alt](url)} allein auf der Zeile).
     *
     * @param url Zieladresse des Bildes
     */
    public void insertImage(String url) {
        control.getActionFactory().insertText("\n").execute(new ActionEvent());
        decorate(new com.gluonhq.richtextarea.model.ImageDecoration(url));
    }

    /**
     * Fügt einen Code-Block ein (PROJEKTPLAN 7.2): eigener Absatz, monospaced
     * mit Hintergrund-Marker. Mehrzeilige Blöcke werden über den Tipp-Modus
     * komplett dekoriert (jede Zeile erbt die Dekoration).
     *
     * @param code Codeinhalt einschließlich möglicher Zeilenumbrüche
     */
    public void insertCodeBlock(String code) {
        int start = control.getCaretPosition();
        control.getActionFactory().insertText("\n" + code + "\n").execute(new ActionEvent());
        // Nur den Code-Inhalt dekorieren (die umgebenden Newlines nicht)
        control.getActionFactory().selectAndDecorate(
                new com.gluonhq.richtextarea.Selection(start + 1, start + 1 + code.length()),
                TextDecoration.builder().presets()
                        .fontFamily(MarkdownStyles.MONOSPACED)
                        .background(MarkdownStyles.CODE_BLOCK_BACKGROUND)
                        .build())
                .execute(new ActionEvent());
    }

    /**
     * Fügt eine Tabelle mit der angegebenen Zeilen- und Spaltenzahl ein
     * (PROJEKTPLAN 7.1). Nutzt die native Tabellen-Darstellung der Bibliothek:
     * Ein Absatz mit {@link TableDecoration} in der ParagraphDecoration, Zellen
     * getrennt durch {@code \u200b} (ZERO_WIDTH_TABLE_SEPARATOR) in
     * Zeilen-Hauptordnung. Die Tabelle wird damit wie in Word/LibreOffice
     * Writer als echte Tabelle bearbeitet (Zellen beschreiben, Zeilen/Spalten
     * über das Kontextmenü des Controls ergänzen); Markdown entsteht erst beim
     * Speichern (GFM-Tabelle über
     * {@link de.richmarkdown.markdown.MarkdownWriter}).
     *
     * @param rows Anzahl der Tabellenzeilen einschließlich Kopfzeile
     * @param columns Anzahl der Tabellenspalten
     */
    public void insertTable(int rows, int columns) {
        control.getActionFactory()
                .insertTable(new TableDecoration(rows, columns))
                .execute(new ActionEvent());
        notifyChanged();
    }

    /**
     * Erzeugt eine Druckfassung des Dokuments als eigenständiges Control
     * (PROJEKTPLAN 14): eigenes Control mit eigener Breite (der bedruckbaren
     * Seitenbreite) und eigener Höhe. Das angezeigte Dokument bleibt
     * unberührt – Zoom und Fenstergröße gehen nicht in den Ausdruck ein.
     *
     * <p>Zweiphasig: Das Control braucht zum Laden einen Skin, also eine
     * Szene. Nach dem Einbau in eine (angezeigte) Szene folgt
     * {@link #loadPrintCopy(RichTextArea)}; das Laden selbst läuft
     * asynchron (ein Puls der Bibliothek).
     *
     * @return neues, zunächst nicht geladenes Rich-Text-Area-Control
     */
    public RichTextArea createPrintCopy() {
        return new RichTextArea();
    }

    /**
     * Lädt das aktuelle Dokument in eine per {@link #createPrintCopy()}
     * erzeugte Druckfassung. Muss auf dem FX-Thread aufgerufen werden,
     * nachdem das Control in einer Szene liegt (Skin).
     *
     * @param copy zuvor erstelltes und in eine Szene eingebautes Druck-Control
     */
    public void loadPrintCopy(RichTextArea copy) {
        com.gluonhq.richtextarea.model.Document document =
                new de.richmarkdown.markdown.MarkdownParser().parseInto(getMarkdown(),
                        currentFileDirectory());
        if (copy.getSkin() instanceof RichTextAreaSkin skin) {
            // synchron in den ViewModel der Kopie (nur open() ist package-private
            // erreichbar – wie save() in getMarkdown)
            new com.gluonhq.richtextarea.viewmodel.ActionCmdFactory()
                    .open(document).apply(skin.getViewModel());
        }
    }

    // ---------- Dokumentstruktur (Navigation) ----------

    /**
     * Ermittelt alle Überschriften des Dokuments (Ebene, Text, Caret-Position)
     * für die Dokumentstruktur-Anzeige (PROJEKTPLAN 7.1, Nachtrag).
     *
     * <p>Liest direkt aus dem ViewModel (ohne {@code save()}), damit die
     * Strukturanzeige den Gespeichert-Status nicht verfälscht.
     *
     * @return Überschriften in Dokumentreihenfolge; leer, solange kein
     *         Skin-ViewModel verfügbar ist oder keine Überschriften vorhanden sind
     */
    public java.util.List<DocumentHeading> getHeadings() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return List.of();
        }
        List<DocumentHeading> headings = new ArrayList<>();
        var buffer = viewModel.getTextBuffer();
        var source = getDocumentSnapshot();
        if (headingsSnapshot == source) return cachedHeadings;
        String text = source.getText();
        List<DecorationModel> models = source.getDecorations();

        // Decoration offsets refer to exported text; paragraph/caret offsets are
        // internal positions, where an image or emoji occupies a single unit.
        // Match styles and text in export coordinates, then convert only jump targets.
        int modelIndex = 0;
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end < 0) end = text.length();
            while (modelIndex < models.size()
                    && models.get(modelIndex).getStart() + models.get(modelIndex).getLength()
                            <= start) {
                modelIndex++;
            }
            if (modelIndex >= models.size()) break;
            DecorationModel model = models.get(modelIndex);
            if (end > start && model.getStart() <= start && model.getDecoration() instanceof TextDecoration td) {
                int level = MarkdownStyles.headingLevel(td.getFontSize());
                if (level > 0 && td.getFontWeight() == FontWeight.BOLD) {
                    int position = buffer.getInternalSelection(
                            new com.gluonhq.richtextarea.Selection(start, end)).getStart();
                    headings.add(new DocumentHeading(level, text.substring(start, end).trim(), position));
                }
            }
            start = end + 1;
        }
        headingsSnapshot = source;
        cachedHeadings = List.copyOf(headings);
        return cachedHeadings;
    }

    /**
     * Ermittelt die Dokumentstatistik nach dem Vorbild LO „Extras → Statistik“
     * (AddFeatures #3).
     *
     * <p>Liest direkt aus dem ViewModel (ohne {@code save()}), damit die
     * Statistik den Gespeichert-Status nicht verfälscht – wie
     * {@link #getHeadings()}. Tabellen werden über die Absatz-Dekorationen,
     * Bilder über die Text-Dekorationen gezählt.
     *
     * @return aktuelle Dokumentstatistik; leer, solange kein Skin-ViewModel
     *         verfügbar ist
     */
    public DocumentStatistics getStatistics() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return DocumentStatistics.empty();
        }
        var source = getDocumentSnapshot();
        if (statisticsSnapshot == source) return cachedStatistics;
        String text = source.getText();
        int tables = 0;
        for (com.gluonhq.richtextarea.model.Paragraph paragraph : viewModel.getParagraphList()) {
            ParagraphDecoration decoration = paragraph.getDecoration();
            if (decoration != null && decoration.hasTableDecoration()) {
                tables++;
            }
        }
        int images = 0;
        List<DecorationModel> models =
                source.getDecorations();
        for (DecorationModel model : models) {
            if (model.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration) {
                images++;
            }
        }
        statisticsSnapshot = source;
        cachedStatistics = DocumentStatistics.of(text, tables, images);
        return cachedStatistics;
    }

    /**
     * Setzt die Caret-Position (Navigation über die Dokumentstruktur) und macht
     * die Stelle sichtbar (PROJEKTPLAN 7.1, Nachtrag).
     *
     * <p>Zwei Punkte muss die Fassade selbst erledigen – die Skin reicht dafür
     * nicht aus:
     * <ul>
     *   <li><b>Scrollen:</b> Die Skin scrollt nur, wenn der Caret bereits
     *   **gerendert** ist. Nach einem Klick in die Strukturliste ist genau das
     *   nicht der Fall (die Zelle des Ziels liegt außerhalb des Viewports, die
     *   alte Caret-Form ist ohne Fokus unsichtbar) – der Caret würde zwar
     *   springen, das Dokument bliebe aber an der alten Stelle stehen; für den
     *   Anwender sieht das aus wie „keine Reaktion".</li>
     *   <li><b>Fokus:</b> Der Klick geht an die Strukturliste – der Caret im
     *   Dokument wäre unsichtbar. Wie in Word/LibreOffice wandert der Fokus
     *   zurück ins Dokument. Die Anforderung läuft bewusst verzögert
     *   ({@link Platform#runLater}): Bei einem Mausklick vergibt die Scene den
     *   Fokus erst nach Auslieferung des Ereignisses an das geklickte Element –
     *   ein synchrones {@code requestFocus()} aus dem Selektionen-Listener der
     *   Liste würde davon wieder überschrieben.</li>
     * </ul>
     *
     * @param position nullbasierte Textposition; Werte außerhalb des
     *                 Dokumentbereichs werden auf die gültige Spanne begrenzt
     */
    public void goToPosition(int position) {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return;
        }
        int target = Math.max(0, Math.min(position, viewModel.getTextLength()));
        viewModel.clearSelection();
        viewModel.setCaretPosition(target);
        scrollToParagraphWithPosition(target);
        Platform.runLater(() -> {
            if (control.getScene() != null) {
                control.requestFocus();
            }
        });
    }

    /** Current position in editor units, matching heading targets and {@link #goToPosition(int)}. */
    public int getInternalCaretPosition() {
        RichTextAreaViewModel model = viewModel();
        return model == null ? -1 : model.getCaretPosition();
    }

    /**
     * Scrollt den Absatz, der die gegebene Position enthaelt, in den
     * Sichtbereich – ohne Selection, Caret oder Fokus zu veraendern.
     * Wird von der Suchen-Funktion genutzt, damit ein markierter Treffer
     * auch dann sichtbar ist, wenn er ausserhalb des Viewports liegt.
     *
     * @param position nullbasierte Editor-Position (siehe {@link #goToPosition})
     */
    public void revealPosition(int position) {
        if (viewModel() == null) {
            return;
        }
        scrollToParagraphWithPosition(position);
    }

    /** Keeps a visible search hit in place, using the current skin after a skin change. */
    public void revealRangeIfNeeded(Selection range) {
        if (range == null || !range.isDefined()) return;
        if (control.getSkin() instanceof RichTextAreaSkin skin) {
            skin.revealRangeIfNeeded(range.getStart(), range.getEnd());
        } else {
            revealPosition(range.getEnd());
        }
    }

    /**
     * Scrollt den Absatz, der die gegebene Caret-Position enthält, in den
     * Sichtbereich (Ansprung oben – wie in Word/LibreOffice). Die Absatz-Liste
     * des Skins ist über ihre Style-Class erreichbar (wie in der
     * Zeilennummern-Anzeige, PROJEKTPLAN 10).
     */
    private void scrollToParagraphWithPosition(int position) {
        RichTextAreaViewModel viewModel = viewModel();
        ListView<com.gluonhq.richtextarea.model.Paragraph> listView = paragraphListView();
        if (viewModel == null || listView == null) {
            return;
        }
        if (control.getSkin() instanceof com.gluonhq.richtextarea.RichTextAreaSkin skin) skin.revealParagraph(position);
        int index = indexOfParagraphWithPosition(listView.getItems(), position);
        if (index >= 0 && index < listView.getItems().size()) {
            listView.scrollTo(index);
        }
    }

    /**
     * Index des Absatzes, der die Position enthält (Absätze sind nach Start
     * sortiert; der letzte Absatz mit {@code start <= position} enthält sie).
     */
    private static int indexOfParagraphWithPosition(
            java.util.List<com.gluonhq.richtextarea.model.Paragraph> paragraphs, int position) {
        int low = 0;
        int high = paragraphs.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (paragraphs.get(middle).getStart() <= position) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low - 1;
    }

    /** Absatz-Liste des Editor-Skins (Style-Class der Bibliothek). */
    @SuppressWarnings("unchecked")
    private ListView<com.gluonhq.richtextarea.model.Paragraph> paragraphListView() {
        return control.lookup(".paragraph-list-view") instanceof ListView<?> listView
                ? (ListView<com.gluonhq.richtextarea.model.Paragraph>) listView
                : null;
    }

    /**
     * Meldet eine Dokumentänderung (nach erfolgter Ausführung der Aktion).
     * Wird von der Dokumentstruktur-Anzeige genutzt.
     *
     * @param listener Callback, der nach einer Dokumentänderung auf dem
     *                 JavaFX Application Thread ausgeführt wird
     */
    public void addChangeListener(Runnable listener) {
        changeListeners.add(listener);
    }

    /**
     * Entfernt einen zuvor registrierten Änderungslistener.
     *
     * @param listener zu entfernender Listener
     */
    public void removeChangeListener(Runnable listener) {
        changeListeners.remove(listener);
    }

    private void notifyChanged() {
        if (changeListeners.isEmpty()) {
            return;
        }
        Platform.runLater(() -> {
            for (Runnable listener : changeListeners) {
                listener.run();
            }
        });
    }

    // ---------- Properties für Statusleiste/Toolbar ----------

    /**
     * Serialisiert den aktuellen Dokumentzustand als Markdown
     * (PROJEKTPLAN 5.2). Muss auf dem FX-Thread aufgerufen werden.
     *
     * <p>Hinweis: Die Bibliothek aktualisiert die {@code documentProperty} nur
     * über {@code save()} (oder autoSave). {@code save()} setzt dabei auch den
     * Gespeichert-Status – genau das gewünschte Verhalten beim Datei-Speichern.
     *
     * @return serialisierter Markdown-Quelltext
     */
    public String getMarkdown() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return "";
        }
        // synchroner Save über die ActionCmdFactory (viewModel.save() ist package-private)
        new com.gluonhq.richtextarea.viewmodel.ActionCmdFactory().save().apply(viewModel);
        return new de.richmarkdown.markdown.MarkdownWriter()
                .write(viewModel.getDocument(), currentFileDirectory());
    }

    /**
     * Liefert den Markdown-Quelltext als reiner Lesezugriff, ohne den
     * Gespeichert-Status zu ver\u00e4ndern (kein {@code save()}).
     *
     * <p>Eignet sich f\u00fcr-Ansichten, die das Dokument nur auslesen
     * (z. B. Dokumentstruktur), ohne den Änderungsstatus zu ber\u00fchren.
     *
     * @return serialisierter Markdown-Text oder leerer String bei fehlendem
     *         ViewModel
     */
    public String getMarkdownSource() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return "";
        }
        return new de.richmarkdown.markdown.MarkdownWriter().write(getDocumentSnapshot(), currentFileDirectory());
    }

    /** Captures current text and styles without serializing Markdown or marking the editor saved. */
    public com.gluonhq.richtextarea.model.Document getDocumentSnapshot() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            throw new IllegalStateException("Editor is not ready");
        }
        var buffer = viewModel.getTextBuffer();
        long revision = buffer.getRevision();
        int length = buffer.getTextLength();
        var cached = cachedSnapshot;
        if (cached != null && cached.matches(buffer, revision, length)
                && Objects.equals(cached.document().getPageFormat(), control.getPageFormat())
                && Objects.equals(cached.document().getHeadersFooters(), control.getHeadersFooters())
                && Objects.equals(cached.document().getAttributes(), control.getDocumentAttributes())) {
            return cached.document();
        }
        var snapshot = new com.gluonhq.richtextarea.model.Document(buffer.getText(),
                List.copyOf(buffer.getDecorationModelList(0, length)), 0,
                control.getPageFormat(), List.copyOf(control.getHeadersFooters()), control.getDocumentAttributes());
        cachedSnapshot = new CachedSnapshot(buffer, revision, length, snapshot);
        return snapshot;
    }

    /** Ordered background serialization and atomic I/O. Completion runs on FX after saved-state reconciliation. */
    public enum BeforeAction { WILL_SAVE, WILL_CLOSE, PASTE_TRANSFORM }
    public record ActionRequest(BeforeAction kind, String text) { }
    private final java.util.List<java.util.function.Function<ActionRequest, java.util.concurrent.CompletionStage<String>>> actionHooks = new java.util.ArrayList<>();
    /** Registers trusted asynchronous pre-action mediation. A failed stage vetoes the action. */
    public void addActionHook(java.util.function.Function<ActionRequest, java.util.concurrent.CompletionStage<String>> hook) {
        actionHooks.add(Objects.requireNonNull(hook)); control.setPasteTransform(text -> beforeAction(BeforeAction.PASTE_TRANSFORM, text));
    }
    public void removeActionHook(java.util.function.Function<ActionRequest, java.util.concurrent.CompletionStage<String>> hook) { actionHooks.remove(hook); if (actionHooks.isEmpty()) control.setPasteTransform(null); }
    /** Completes on FX after sequential hooks. Embedding hosts can use WILL_CLOSE before removing a pane. */
    public java.util.concurrent.CompletableFuture<String> beforeAction(BeforeAction kind, String text) {
        var result = java.util.concurrent.CompletableFuture.completedFuture(text);
        for (var hook : java.util.List.copyOf(actionHooks)) result = result.thenCompose(value -> {
            var next = new java.util.concurrent.CompletableFuture<String>();
            Runnable invoke = () -> {
                try { hook.apply(new ActionRequest(kind, value)).whenComplete((updated, failure) -> javafx.application.Platform.runLater(() -> {
                    if (failure != null) next.completeExceptionally(failure); else next.complete(updated);
                })); } catch (RuntimeException failure) { next.completeExceptionally(failure); }
            };
            if (javafx.application.Platform.isFxApplicationThread()) invoke.run(); else javafx.application.Platform.runLater(invoke);
            return next;
        });
        return result;
    }
    public java.util.concurrent.CompletableFuture<Void> saveAsync(File file) {
        Objects.requireNonNull(file, "file");
        return beforeAction(BeforeAction.WILL_SAVE, "").thenCompose(ignored -> saveAfterHooks(file));
    }
    private java.util.concurrent.CompletableFuture<Void> saveAfterHooks(File file) {
        Objects.requireNonNull(file, "file");
        var captured = getDocumentSnapshot();
        var buffer = viewModel().getTextBuffer();
        long revision = buffer.getRevision(), generation = ioGeneration.get();
        Path directory = file.toPath().toAbsolutePath().normalize().getParent();
        return background(() -> {
            String markdown = new de.richmarkdown.markdown.MarkdownWriter().write(captured, directory);
            fileHandler.write(file, markdown);
            return MarkdownFileHandler.fingerprint(markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }, hash -> {
            if (generation != ioGeneration.get() || viewModel() == null || viewModel().getTextBuffer() != buffer) return;
            currentFile = file;
            diskFingerprint = hash;
            if (buffer.getRevision() == revision) { markSaved(); notifyLifecycle(Lifecycle.SAVED); }
        });
    }

    /**
     * Writes an immutable Markdown copy without changing association, disk fingerprint,
     * selection, undo history or saved state. Captures the snapshot on the JavaFX thread,
     * then serializes and writes atomically in the same ordered queue as {@link #saveAsync}.
     * Local images are written relative to the target directory. Accepted exports complete
     * even after the owning pane closes, without accessing its controls. Future completion,
     * including failures, runs on the JavaFX thread.
     *
     * @param target destination for the copy
     * @return completion of the accepted write
     * @throws NullPointerException if the target is null
     * @throws IllegalArgumentException if the normalized target is the current document;
     *         use {@link #saveAsync} for that path
     * @throws IllegalStateException if called off the JavaFX thread or before the editor is ready
     */
    public java.util.concurrent.CompletableFuture<Void> exportMarkdownAsync(File target) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Use the JavaFX application thread");
        Objects.requireNonNull(target, "target");
        Path destination = target.toPath().toAbsolutePath().normalize();
        if (currentFile != null && destination.equals(currentFile.toPath().toAbsolutePath().normalize()))
            throw new IllegalArgumentException("Use saveAsync for the current document");
        var captured = getDocumentSnapshot();
        return background(() -> {
            fileHandler.write(target, new de.richmarkdown.markdown.MarkdownWriter().write(captured, destination.getParent()));
            return true;
        }, ignored -> { });
    }

    /** Reads and parses off FX; stale loads never replace a newer document or an intervening edit. */
    public java.util.concurrent.CompletableFuture<Void> openAsync(File file) {
        Objects.requireNonNull(file, "file");
        long generation = ioGeneration.incrementAndGet();
        var buffer = viewModel() == null ? null : viewModel().getTextBuffer();
        long revision = buffer == null ? -1 : buffer.getRevision();
        return background(() -> {
            if (generation != ioGeneration.get()) throw new java.util.concurrent.CancellationException("Load superseded");
            var loaded = fileHandler.readSnapshot(file);
            return new LoadedDocument(new de.richmarkdown.markdown.MarkdownParser().parseInto(loaded.content(),
                    file.toPath().toAbsolutePath().normalize().getParent()), loaded.fingerprint());
        }, loaded -> {
            if (generation != ioGeneration.get() || viewModel() == null || viewModel().getTextBuffer() != buffer
                    || buffer.getRevision() != revision) throw new java.util.concurrent.CancellationException("Load superseded");
            viewModel().openImmediately(loaded.document());
            currentFile = file;
            diskFingerprint = loaded.fingerprint();
            markSaved();
            notifyLifecycle(Lifecycle.OPENED);
        });
    }

    /** Associates an already parsed, securely loaded source with its normal save path. */
    public void openProjectSnapshot(File file, com.gluonhq.richtextarea.model.Document source, String fingerprint) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("FX thread required");
        cancelPendingIo();
        viewModel().openImmediately(source);
        currentFile = file;
        diskFingerprint = fingerprint;
        markSaved();
        notifyLifecycle(Lifecycle.OPENED);
    }

    /** Source positions are only used when the rendered text still matches the loaded file. */
    public void revealProjectPosition(int position, String expected) {
        if (!getDocumentSnapshot().getText().equals(expected) || position < 0 || position > expected.length()) return;
        var model = viewModel();
        int internal = model.getTextBuffer().getInternalPosition(position);
        if (internal >= 0) {
            model.clearSelection();
            model.setCaretPosition(internal);
            revealPosition(internal);
            control.requestFocus();
        }
    }

    private record LoadedDocument(com.gluonhq.richtextarea.model.Document document, String fingerprint) { }

    /** Invalidates pending load/save callbacks when a host disposes or replaces the document. */
    public void cancelPendingIo() { ioGeneration.incrementAndGet(); }

    private <T> java.util.concurrent.CompletableFuture<Void> background(java.util.concurrent.Callable<T> operation,
                                                                      java.util.function.Consumer<T> complete) {
        var future = new java.util.concurrent.CompletableFuture<Void>();
        try {
            IO.execute(() -> {
                try {
                    T value = operation.call();
                    Platform.runLater(() -> {
                        try { complete.accept(value); future.complete(null); }
                        catch (RuntimeException failure) { future.completeExceptionally(failure); }
                    });
                } catch (Exception failure) {
                    Platform.runLater(() -> future.completeExceptionally(failure));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) { future.completeExceptionally(busy); }
        return future;
    }

    private Path currentFileDirectory() {
        return currentFile == null ? null
                : currentFile.toPath().toAbsolutePath().normalize().getParent();
    }

    /**
     * Liefert die lesbare Property für den Änderungsstatus.
     *
     * @return Property, deren Wert bei ungespeicherten Änderungen {@code true} ist
     */
    public ReadOnlyBooleanProperty modifiedProperty() {
        return control.modifiedProperty();
    }

    /**
     * Gibt an, ob ungespeicherte Änderungen vorliegen.
     *
     * @return {@code true}, wenn das Dokument geändert wurde
     */
    public boolean isModified() {
        return control.isModified();
    }

    /**
     * Liefert die lesbare Property der aktuellen Caret-Position.
     *
     * @return nullbasierte Zeichenposition im Dokument
     */
    public ReadOnlyIntegerProperty caretPositionProperty() {
        return control.caretPositionProperty();
    }

    /**
     * Liefert die lesbare Property der aktuellen Dokumenttextlänge.
     *
     * @return Zeichenanzahl des Dokumentinhalts
     */
    public ReadOnlyIntegerProperty textLengthProperty() {
        return control.textLengthProperty();
    }

    // ---------- Interna ----------

    private void decorate(com.gluonhq.richtextarea.model.Decoration... decorations) {
        control.getActionFactory().decorate(decorations).execute(new ActionEvent());
        notifyChanged();
    }

    /**
     * Toggle-Logik für TextDecoration: Eine einheitliche Selektion wird umgeschaltet,
     * eine gemischte Selektion eingeschaltet. Andere Formatierungen bleiben erhalten.
     * Ohne Selektion setzt die Bibliothek das Decoration als decorationAtCaret
     * (Eingabemodus) – genau wie Word.
     */
    private <T> void toggleTextDecoration(Function<TextDecoration, T> nextValue,
                                          BiFunction<TextDecoration.Builder, T, TextDecoration> builderFunction) {
        TextDecoration current = control.getDecorationAtCaret() instanceof TextDecoration td
                ? td
                : TextDecoration.builder().presets().build();
        T value = nextValue.apply(current);
        Selection selection = control.getSelection();
        if (selection.isDefined() && viewModel() != null) {
            var buffer = viewModel().getTextBuffer();
            int length = buffer.getTextLength();
            var cached = cachedSnapshot;
            var runs = selection.getStart() == 0 && selection.getEnd() == length
                    && cached != null && cached.matches(buffer, buffer.getRevision(), length)
                    ? cached.document().getDecorations()
                    : buffer.getDecorationModelList(selection.getStart(), selection.getEnd());
            boolean found = false;
            for (var run : runs) {
                if (run.getLength() <= 0 || !(run.getDecoration() instanceof TextDecoration style)) continue;
                T next = nextValue.apply(style);
                if (found && !Objects.equals(value, next)) {
                    value = nextValue.apply(TextDecoration.builder().presets().build());
                    break;
                }
                found = true;
                value = next;
            }
        }
        // A partial decoration is merged with each selected fragment by the buffer.
        // Copying the caret style would erase unrelated formatting in mixed selections.
        TextDecoration.Builder builder = selection.isDefined() ? TextDecoration.builder()
                : TextDecoration.builder().fromDecoration(current);
        decorate(builderFunction.apply(builder, value));
    }

    private ParagraphDecoration paragraphWithLevel(ParagraphDecoration current, int level) {
        ParagraphDecoration.Builder builder = ParagraphDecoration.builder().presets();
        if (current != null && current.getGraphicType() != ParagraphDecoration.GraphicType.NONE) {
            builder.graphicType(current.getGraphicType());
        }
        return builder.indentationLevel(level).build();
    }

    private void toggleList(ParagraphDecoration.GraphicType graphicType) {
        ParagraphDecoration current = control.getDecorationAtParagraph();
        boolean active = current != null && current.getGraphicType() == graphicType;
        ParagraphDecoration.Builder builder = ParagraphDecoration.builder().presets();
        if (!active) {
            builder.graphicType(graphicType);
        }
        decorate(builder.build());
    }

    /**
     * Installiert das vollständige Enter-Regelwerk (PROJEKTPLAN 4.5) über den
     * {@code onAction}-Hook: Die Skin ruft bei gesetztem onAction (und nicht
     * Shift) unseren Handler statt {@code insertText("\n")} auf.
     *
     * <p>Reihenfolge (verbindlich):
     * <ol>
     *   <li>Leerer Absatz mit Überschriften-Dekoration → Stil „Absatz", kein Newline</li>
     *   <li>Nicht leerer Absatz mit Überschriften-Dekoration → Newline, dann Stil „Absatz" auf den neuen Absatz</li>
     *   <li>Leerer Absatz mit Zitat-Einzug (indentationLevel &gt; 0, kein graphicType) → Einzug 0, kein Newline</li>
     *   <li>Leerer Absatz mit Listendekoration → Builtin-Dedent replizieren (Ebene 0: graphicType entfernt; Ebene ≥ 1: eine Ebene ausrücken), kein Newline</li>
     *   <li>Alle anderen Fälle → {@code insertText("\n")} (Listen-/Zitat-Fortsetzung builtin)</li>
     * </ol>
     */
    private void installEnterBehavior() {
        control.setOnAction(event -> handleEnter());
    }

    private void handleEnter() {
        ParagraphDecoration decoration = control.getDecorationAtParagraph();
        boolean emptyParagraph = isEmptyParagraphAtCaret();
        boolean heading = isHeadingAtCaret();

        if (decoration != null && emptyParagraph && heading) {
            // 1. Leere Überschrift → zurück zu "Absatz", Absatz bleibt stehen
            resetToParagraphStyle();
            return;
        }

        if (decoration != null && !emptyParagraph && heading) {
            // 2. Nicht leere Überschrift → neue Zeile ist "Absatz"
            control.getActionFactory().insertText("\n").execute(new ActionEvent());
            resetToParagraphStyle();
            return;
        }

        if (decoration != null && emptyParagraph
                && decoration.getGraphicType() == ParagraphDecoration.GraphicType.NONE
                && decoration.getIndentationLevel() > 0) {
            // 3. Leerer Zitat-Absatz → Zitat endet
            decorate(ParagraphDecoration.builder().presets().build());
            return;
        }

        if (decoration != null && emptyParagraph
                && decoration.getGraphicType() != ParagraphDecoration.GraphicType.NONE) {
            // 4. Leerer Listeneintrag: Builtin-Dedent replizieren (der onAction-Hook
            //    übersteuert die Builtin-Behandlung der Skin vollständig).
            //    Ebene 0 → graphicType entfernt; Ebene >= 1 → eine Ebene ausrücken.
            //    (Hinweis: graphicType(!=NONE) erzwingt Level >= 1 im Builder,
            //    daher endet die Liste bei Ebene 1 über presets.)
            int level = decoration.getIndentationLevel();
            if (level <= 0) {
                decorate(ParagraphDecoration.builder().presets().build());
            } else {
                decorate(ParagraphDecoration.builder().presets()
                        .graphicType(decoration.getGraphicType())
                        .indentationLevel(level - 1)
                        .build());
            }
            return;
        }

        // 5. Alle anderen Fälle: normaler Absatzumbruch (Listen-/Zitat-Fortsetzung builtin)
        control.getActionFactory().insertText("\n").execute(new ActionEvent());
    }

    /**
     * Setzt Absatz- UND Textdekoration auf „Absatz" (Default). Beides ist nötig:
     * die Bibliothek verwendet die decorationAtCaret („Tipp-Modus") für neu
     * eingefügten Text – würde nur die ParagraphDecoration zurückgesetzt,
     * produzierte weiteres Tippen noch Überschrift-Text.
     */
    private void resetToParagraphStyle() {
        decorate(
                ParagraphDecoration.builder().presets().build(),
                TextDecoration.builder().presets().build());
    }

    /**
     * Überschriften-Erkennung an der Caret-Position über die TextDecoration:
     * fontSize ist eindeutiger Heading-Marker (MarkdownStyles), bold bestätigt.
     * Body-Text (14px) ist bewusst keine Heading-Größe.
     */
    private boolean isHeadingAtCaret() {
        if (control.getDecorationAtCaret() instanceof TextDecoration td) {
            return MarkdownStyles.isHeadingSize(td.getFontSize())
                    && td.getFontWeight() == FontWeight.BOLD;
        }
        return false;
    }

    /**
     * Prüft über den ViewModel der Skin, ob der Absatz an der Caret-Position
     * leer ist (nur das Absatzzeichen bzw. null Länge).
     */
    private boolean isEmptyParagraphAtCaret() {
        RichTextAreaViewModel viewModel = viewModel();
        if (viewModel == null) {
            return false;
        }
        return viewModel.getParagraphWithCaret()
                .map(viewModel::isEmptyParagraph)
                .orElse(true);
    }

    private RichTextAreaViewModel viewModel() {
        if (control.getSkin() instanceof RichTextAreaSkin skin) {
            return skin.getViewModel();
        }
        return null;
    }

    /**
     * Eigener Strg+U-Accelerator (in 1.2.6 nicht builtin). Wird auf dem Control
     * als KEY_PRESSED-Filter registriert und konsumiert, damit die Skin ihn
     * nicht anderweitig verarbeitet.
     */
    private void installUnderlineAccelerator() {
        KeyCombination underline = new KeyCodeCombination(KeyCode.U, KeyCombination.SHORTCUT_DOWN);
        control.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (underline.match(event)) {
                toggleUnderline();
                event.consume();
            }
        });
    }
}
