# API v2 editor tools / API-v2-Editorwerkzeuge

## English

API major 2, revision 1 extends `PluginContextV2` with host-rendered presentation,
UI, live document transactions and contextual input. The contracts are experimental.
Each capability needs a signed declaration, policy authorization and host consent.
Document reads additionally require `document.read`; mutations require
`document.edit`, an editable document and its current revision. Offsets count
exported UTF-16 units. Object boundaries are indivisible. No plugin classes or
JavaFX nodes enter the editor process.


If the package requires an unsupported API version or revision, the plugin
manager displays both requirements and rejects the installation. Use a
compatible editor build with the original signed package.

Revision 3 adds `DocumentStructure.Paragraph.codeBlock()` and
`DocumentEventV2.baseRevision()`. The latter identifies the document state
before the ordered deltas. A consumer that missed that state must refresh its
index. Both SDK types retain their previous constructor. A host-confirmed v2 UI
action can read the caret of its originating document with `document.caret.read`.

Revision 4 adds the native calendar control `UiNode.Kind.DATE_PICKER`.
Declare `"minimumApiRevision": 4` when using it. The initial value is empty
or an ISO date such as `2028-02-29`. The control shows a localized date and
sends the ISO value under its control ID on selection. A required date must
be selected before submission.

### Presentation and UI

- `editor.overlays`: `replaceOverlays(EditorOverlays)` updates a named ephemeral
  layer, with foreground/background, opacity, strike-through, tooltip and solid,
  wave or dashed underlining. A plugin has at most 16 layers, each with 1,024
  ranges. Layers either clear or shift on local edits. They do not change document
  contents, dirty state, Undo or Markdown.
- `editor.widgets`: `replaceWidgets(EditorWidgetContribution)` installs up to 256
  paragraph-start checkboxes, disclosure controls, badges or buttons. Clicks call
  `PluginV2.onWidgetAction`; stale revisions and foreign documents are rejected.
  Republish widgets after document changes.
- `editor.folding`: `replaceFoldRanges(EditorFoldRanges)` composes up to 256
  temporary hidden ranges with host folding. Moving the caret into a hidden
  region reveals it. Document changes discard plugin folds.
- `ui.panels`, `ui.commands.v2`, `ui.statusbar`: `publishUiView(UiView)` replaces a
  view by ID. Native controls include forms, tabs, scroll/grid layouts, lists,
  filterable/sortable tables, progress, badges and read-only code previews.
  Row actions return stable IDs. Commands support enabled/visible/selected state,
  action/toggle/radio behavior, curated icons, menu anchors and preferred shortcuts.
  Host shortcut conflicts retain the existing command. Menu, toolbar, Ribbon and
  palette share command state. Each plugin has up to four views, 32 commands and
  two compact status slots. `persistAcrossEdits` retains a view across typing.
- `ui.dialogs`: `showDialog(DialogSpec)` returns `CompletionStage<DialogResult>`.
  Required fields disable confirmation until valid; cancel, timeout and revocation
  close the native modal dialog. A registration has one open dialog, with a
  1–180 second interaction deadline. UI trees admit 256 nodes, depth 12 and a
  shared 262,144-character content budget. Individual input values admit 16,384
  characters, with a shared 262,144-character result/event budget. Input events
  are debounced and action events throttled. Plugins supply data, never CSS or code.

Bare hosts attach the bottom dock and status slots using
`EditorPlugins.mountBottomPanel(Pane)` and `mountStatusItems(Pane)`, alongside
`getSidePanel()` and `getToolBar()`. Mounting is idempotent for the same parent;
closing the registration detaches these contributions. `forWindow` and the `EditorPane` adapter attach
them automatically. Disable, revoke or close removes controls, listeners, command
registrations, presentation and pending dialogs.

### Live document model

`PluginLiveModel` supplies `readFields`/`editField`, `readLayout`/`editLayout`,
`readMetadata`/`editMetadata`, `readAnnotations`/`editAnnotations` and
`readDocumentModel`/`importDocumentModel`. The respective permissions are
`document.fields`, `document.layout`, `document.metadata`, `document.annotations`
and `document.model.import`. A successful mutation is one native Undo step.

`DocumentModelV2.Model` includes styled runs, lists, table cell styles/links and
column widths, embedded images, built-in and plugin fields, page format,
headers/footers, metadata and anchored comments/tags/review markers. Import modes
are `REPLACE_DOCUMENT`, `REPLACE_RANGE` and `INSERT_AT_CARET`. Model runs must cover
the entire text, with at most 524,288 UTF-16 units and 4,096 runs. Additional count
and serialization budgets are checked before application. Narrow field/layout
reads do not require exporting unrelated content.

Image runs cover exactly their URL in `rawText`; parser image placeholders are
normalized and following text is retained. Adjacent equal ordinary text runs are
coalesced to match native exports; field and table-width indices refer to the
resulting runs.

`PLUGIN_FIELD` stores its owner, type, JSON object configuration and cached text.
Only its owner may update/remove it. The host refresh action invokes
`PluginV2.onFieldRefresh`; all accepted values commit together after revision
validation. The annotations sidebar navigates to stored ranges; text edits shift
anchors, and Undo restores them.

`DocumentImageStreamEdit` accepts ordered base64 chunks of up to 64 KiB for one
PNG/JPEG upload per registration, up to 16 MiB, with a total length and SHA-256.
Revision, write access, type and dimensions are validated before commit (at most
16,384 per dimension and 16,777,216 pixels). Images are embedded as data URLs;
the live-model text and transport budgets still apply to their encoded form.
Streaming avoids the legacy raw-RGBA pixel limit; it does not remove snapshot
budgets. Imported model images must be embedded PNG/JPEG, without host-file or
network resolution. A model import also limits the combined decoded image area
to 16,777,216 pixels.

Extended Markdown documents retain their complete model in a bounded
`mardexas-model-v2` comment tied to the SHA-256 of the Markdown body. An external
body edit invalidates that extension; the ordinary Markdown body is then parsed.
The extension admits up to 4 MiB of model JSON. Applications should handle budget
errors before offering an extended-model save for very large embedded documents.

### Input and lifecycle

`registerHooks(EditorHooks.Registration)` negotiates `input.rules.v2`,
`editor.keyhooks`, `editor.interactions` and `document.lifecycle.hooks` separately.
Up to 32 host input rules use literal patterns or a restricted linear grammar
(literals and bounded digit/word/space repetitions), with optional line-start
matching. Composed replacement, text/paragraph style and widget actions need their
own mutation/presentation grants. Unmatched typing invokes no plugin callback;
matching inspects at most 256 preceding native units.

Enter, Tab, Shift-Tab and Backspace callbacks run only in registered pattern
contexts. Decline, failure or a 10–2,000 ms timeout replays the standard action
when the buffer, caret and revision are still current. Link/object clicks can be
intercepted through the same asynchronous mechanism. A timed-out sandbox callback
revokes its process and mutable document access; late results cannot commit.

`WILL_SAVE`, `WILL_CLOSE` and `PASTE_TRANSFORM` complete before the associated
operation. Save hooks may perform revision-checked cleanup before the save
snapshot. Veto rejects the action; timeout uses the registration's `ALLOW` or
`BLOCK` policy. Rich-text/image paste and drop also pass through this gate.
`document.events.v2` delivers OPENED, CHANGED with exported UTF-16 deltas,
CARET_MOVED, SELECTION_CHANGED, SAVED and CLOSED. Notifications coalesce over
100 ms; more than 256 pending edits collapse to one whole-document delta.
Callbacks have bounded admission; busy contextual callbacks use host fallback.

The runtime still serializes operations per plugin. Prioritized concurrent lanes
and cooperative background cancellation remain planned. Workspace/host-command
bridges and external services are documented in [revision 2](PLUGIN_V2_WORKSPACE_SERVICES.md). See [compatibility](PLUGIN_COMPATIBILITY.md)
and [performance acceptance](PLUGIN_PERFORMANCE.md) for broader acceptance limits.

## Deutsch

API-Hauptversion 2, Revision 1 erweitert `PluginContextV2` um native Darstellung,
UI, Live-Dokumenttransaktionen und kontextabhängige Eingaben. Die Verträge sind
experimentell. Jedes Recht verlangt signierte Deklaration, Policy und
Host-Einwilligung. Lesen benötigt zusätzlich `document.read`, Schreiben
`document.edit`, Schreibzugriff und die aktuelle Revision. Positionen zählen
exportierte UTF-16-Einheiten; Objekte bleiben atomar. Plugin-Klassen und
JavaFX-Nodes gelangen nicht in den Editorprozess.


Verlangt ein Paket eine nicht unterstützte API-Version oder Revision, zeigt
der Plugin-Manager beide Anforderungen an und lehnt die Installation ab.
Starte eine kompatible Editorversion mit dem unveränderten signierten Paket.

Revision 3 ergänzt `DocumentStructure.Paragraph.codeBlock()` und
`DocumentEventV2.baseRevision()`. Die Basisrevision bezeichnet den Zustand
vor den geordneten Änderungen. Wenn dem Plugin dieser Stand fehlt, muss es
seinen Index aktualisieren. Beide SDK-Typen behalten ihre bisherigen
Konstruktoren. Eine vom Host ausgelöste v2-UI-Aktion darf mit
`document.caret.read` den Cursor ihres Ursprungsdokuments lesen.

Revision 4 ergänzt den Kalender `UiNode.Kind.DATE_PICKER`. Pakete mit diesem
Steuerelement geben `"minimumApiRevision": 4` an. Der Startwert ist leer
oder ein ISO-Datum wie `2028-02-29`. Der Kalender zeigt das lokale Datumsformat
und übermittelt bei der Auswahl das ISO-Datum unter der Feld-ID. Ein Pflichtfeld
erfordert vor dem Absenden eine Auswahl.

### Darstellung und UI

- `editor.overlays`: `replaceOverlays` ersetzt ephemere, benannte Layer mit
  Farben, Deckkraft, Durchstreichen, Tooltip und gerader/gewellter/gestrichelter
  Unterstreichung. Je Plugin sind 16 Layer mit je 1.024 Bereichen zulässig.
  Lokale Änderungen löschen oder verschieben sie. Dokumentinhalt, Dirty-Zustand,
  Undo und Markdown werden nicht verändert.
- `editor.widgets`: `replaceWidgets` setzt bis zu 256 Checkboxen,
  Aufklapp-Steuerelemente, Badges oder Buttons an Absatzanfängen. Klicks lösen
  `onWidgetAction` aus; veraltete Revisionen und fremde Dokumente werden abgelehnt.
  Nach Textänderungen müssen Widgets neu veröffentlicht werden.
- `editor.folding`: `replaceFoldRanges` kombiniert bis zu 256 temporär versteckte
  Bereiche mit Host-Faltung. Cursorbewegung in einen Bereich öffnet ihn;
  Dokumentänderungen verwerfen Plugin-Faltungen.
- `ui.panels`, `ui.commands.v2`, `ui.statusbar`: `publishUiView` ersetzt eine Ansicht
  anhand ihrer ID. Native Formulare, Tabs, Scroll-/Rastercontainer, Listen,
  filter-/sortierbare Tabellen, Fortschritt, Badges und schreibgeschützte
  Code-Vorschauen sind verfügbar. Zeilenaktionen liefern stabile IDs. Commands
  unterstützen Aktivierung, Sichtbarkeit, Auswahl, Action/Toggle/Radio, kuratierte
  Icons, Menüanker und bevorzugte Tastenkürzel. Bei Konflikten bleibt das
  vorhandene Host-Kürzel erhalten. Menü, Toolbar, Ribbon und Palette teilen den
  Command-Zustand. Je Plugin gelten vier Ansichten, 32 Commands und zwei
  Status-Slots. `persistAcrossEdits` erhält Ansichten beim Tippen.
- `ui.dialogs`: `showDialog` liefert asynchron `DialogResult`. Pflichtfelder
  sperren die Bestätigung bis zur gültigen Eingabe. Abbruch, Timeout und Widerruf
  schließen den modalen nativen Dialog. Je Registrierung ist ein Dialog mit
  1–180 Sekunden Interaktionsfrist zulässig. UI-Bäume erlauben 256 Knoten,
  Tiefe 12 und insgesamt 262.144 Zeichen. Einzelne Eingabewerte erlauben
  16.384 Zeichen, gemeinsame Ergebnisse/Events 262.144 Zeichen.
  Eingabeereignisse werden zusammengefasst, Aktionen gedrosselt. Plugins liefern
  Daten, keinen CSS- oder Programmcode.

Bare Hosts hängen unteren Dockbereich und Statusslots mit
`mountBottomPanel(Pane)` und `mountStatusItems(Pane)` zusätzlich zu Seitenbereich
und Toolbar ein. Derselbe Elterncontainer kann erneut übergeben werden;
Schließen der Registrierung entfernt die Beiträge wieder. `forWindow` und `EditorPane` integrieren sie automatisch.
Deaktivierung, Widerruf und Schließen entfernen Nodes, Listener, Commands,
Präsentation und offene Dialoge.

### Live-Dokumentmodell

`PluginLiveModel` stellt Lesen und Schreiben von Feldern, Layout, Metadaten,
Annotationen und Gesamtmodell über die jeweiligen `document.*`-Rechte bereit.
Jede erfolgreiche Änderung ist ein nativer Undo-Schritt. Das Gesamtmodell enthält
Formatläufe, Listen, Tabellen mit Zellformaten/Links/Spaltenbreiten, eingebettete
Bilder, Felder, Seitenformat, Kopf-/Fußzeilen, Metadaten und verankerte
Kommentare/Tags/Review-Markierungen. Import unterstützt `REPLACE_DOCUMENT`,
`REPLACE_RANGE` und `INSERT_AT_CARET`. Läufe müssen den Text lückenlos abdecken;
524.288 UTF-16-Einheiten und 4.096 Läufe sowie weitere Mengen-/Transportgrenzen
werden geprüft. Einzelne Feld-/Layoutabfragen exportieren keine fremden Inhalte.

Bildläufe decken in `rawText` exakt ihre URL ab. Parser-Platzhalter werden
normalisiert und nachfolgender Text bleibt erhalten. Gleiche benachbarte
Textläufe werden entsprechend dem nativen Export zusammengefasst; Feld- und
Tabellenbreiten-Indizes beziehen sich auf die resultierenden Läufe.

`PLUGIN_FIELD` speichert Besitzer, Typ, JSON-Objektkonfiguration und Anzeigetext.
Nur der Besitzer darf es ändern/entfernen. Die Host-Aktualisierung ruft
`onFieldRefresh` auf und übernimmt die Ergebnisse nach Revisionsprüfung gemeinsam.
Die Annotationsliste navigiert zu Bereichen. Textänderungen verschieben Anker;
Undo stellt sie wieder her.

`DocumentImageStreamEdit` nimmt sequenzielle Base64-Chunks bis 64 KiB für einen
PNG-/JPEG-Upload je Registrierung entgegen: bis 16 MiB, mit Gesamtlänge und
SHA-256. Revision, Schreibschutz, Typ und Dimensionen werden geprüft (maximal
16.384 je Dimension und 16.777.216 Pixel). Bilder werden als Daten-URLs gespeichert;
Modelltext- und Transportgrenzen gelten weiterhin für die codierte Form.
Streaming hebt das bisherige RGBA-Pixellimit auf, nicht die Snapshot-Grenzen.
Modellimporte verlangen eingebettete PNG-/JPEG-Bilder ohne Datei-/Netzwerkauflösung.
Die gemeinsame dekodierte Bildfläche je Modellimport ist ebenfalls auf
16.777.216 Pixel begrenzt.

Erweiterte Markdown-Dokumente bewahren das vollständige Modell in einem begrenzten
`mardexas-model-v2`-Kommentar mit SHA-256 des Markdown-Inhalts. Externe Änderungen
am Inhalt verwerfen die Erweiterung; dann gilt gewöhnliches Markdown. Maximal
4 MiB Modell-JSON sind zulässig. Hosts müssen Größenfehler vor einem erweiterten
Modellspeichern sehr großer eingebetteter Dokumente behandeln.

### Eingaben und Lebenszyklus

`registerHooks` prüft `input.rules.v2`, `editor.keyhooks`, `editor.interactions`
und `document.lifecycle.hooks` getrennt. Bis zu 32 Host-Regeln nutzen Literale
oder eine beschränkte lineare Mustersprache (Literale und begrenzte Ziffern-/Wort-/
Leerraumwiederholungen), optional am Zeilenanfang. Zusammengesetzte Ersetzungs-,
Formatierungs- und Widget-Aktionen benötigen die jeweiligen Rechte. Ohne Treffer
entsteht kein Plugin-Callback; die Suche betrachtet maximal 256 vorangehende
native Einheiten.

Enter, Tab, Shift-Tab und Backspace werden nur in registrierten Musterkontexten
abgefangen. Ablehnung, Fehler oder Timeout nach 10–2.000 ms führen die
Standardaktion aus, sofern Puffer, Cursor und Revision noch aktuell sind.
Link-/Objektklicks verwenden denselben asynchronen Mechanismus. Ein abgelaufener
Sandbox-Callback widerruft Prozess und Dokumentzugriff; verspätete Ergebnisse
können nicht mehr schreiben.

`WILL_SAVE`, `WILL_CLOSE` und `PASTE_TRANSFORM` laufen vor der jeweiligen Aktion.
Save-Hooks dürfen vor dem Speichersnapshot revisionsgeprüft bereinigen. Ein Veto
verhindert die Aktion; Timeout nutzt die konfigurierte `ALLOW`-/`BLOCK`-Policy.
Auch Rich-Text-/Bild-Paste und Drop durchlaufen diese Schranke.
`document.events.v2` liefert OPENED, CHANGED mit exportierten UTF-16-Deltas,
CARET_MOVED, SELECTION_CHANGED, SAVED und CLOSED. Events werden über 100 ms
zusammengefasst; mehr als 256 wartende Änderungen ergeben ein Gesamtdokument-Delta.
Callbacks sind begrenzt; ein belegtes Plugin führt bei Kontext-Hooks zum Fallback.

Die Laufzeit serialisiert weiterhin Operationen je Plugin. Priorisierte parallele
Lanes und kooperative Hintergrund-Cancellation bleiben geplant. Workspace-/Host-Command-
Bridges und externe Dienste beschreibt [Revision 2](PLUGIN_V2_WORKSPACE_SERVICES.md). Übergreifende Grenzen erläutern
[Kompatibilität](PLUGIN_COMPATIBILITY.md) und
[Performance-Abnahme](PLUGIN_PERFORMANCE.md).


## Workspace and services / Workspace und Dienste

API v2 revision 2: [contracts, limits and reference / Verträge, Grenzen und Referenz](PLUGIN_V2_WORKSPACE_SERVICES.md).
