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

In the editor window and the EditorPane adapter, right-docked plugin views
are grouped by plugin into labeled tabs. A plugin with several views has a
single tab. Drag the divider to adjust the sidebar width, or focus it and use
the left/right arrow keys. The width is saved in the application profile and
restored on restart. Open editor documents share the preferred width. A temporarily smaller window limits the displayed width
to leave room for the editor. Bare hosts retain control of their own layout.
The workspace sidebar defines its own default command icon color because it
sits outside the document's style hierarchy. Hosts can override
`-rme-icon-color` on `.rme-workspace-sidebar`.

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

Im Editorfenster und im EditorPane-Adapter werden rechts angedockte
Plugin-Ansichten in beschrifteten Tabs je Plugin zusammengefasst. Auch bei
mehreren Ansichten erhält ein Plugin einen Tab. Die Breite des Seitenbereichs
lässt sich durch Ziehen der Trennleiste oder mit den Pfeiltasten links/rechts
bei fokussierter Trennleiste einstellen. Die Breite wird im Anwendungsprofil
gespeichert und beim Neustart wiederhergestellt. Geöffnete Editor-Dokumente teilen
sich diese bevorzugte Breite. Bei vorübergehend kleineren
Fenstern wird die dargestellte Breite begrenzt, damit Platz für den Editor
bleibt. Bare Hosts gestalten ihr Layout weiterhin selbst.
Die Seitenleiste des Arbeitsbereichs liegt außerhalb der Stilhierarchie des
Dokuments und definiert deshalb eine eigene Standardfarbe für Befehlssymbole.
Hosts können `-rme-icon-color` auf `.rme-workspace-sidebar` anpassen.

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


## Revision 8 / Vertragsrevision 8

The native UI tree adds `FLOW` (wrapping layout), `DETAILS` (collapsible single
child), `CHAT_MESSAGE` (labelled message with copy action), `COMPOSER` (bounded
multiline input), `PRIMARY_BUTTON` and `NETWORK_BUTTON` (trusted host network
configuration, requiring `net.http.async`; optional `primary` styling). A composer may specify the submit
and cancel control IDs in `options`. Enter submits and Shift+Enter inserts a
newline; Escape activates the specified cancel control when available. A scroll
node may specify `end` to initially position the view at its end. These controls
use the existing data-only tree limits and UI-event contract. Declare signed
minimum API revision 8 when using them.

Die nativen UI-Bäume unterstützen `FLOW` (umfließendes Layout), `DETAILS`
(aufklappbarer Einzelinhalt), `CHAT_MESSAGE` (beschriftete Nachricht mit
Kopierfunktion), `COMPOSER` (begrenzte mehrzeilige Eingabe), `PRIMARY_BUTTON`
und `NETWORK_BUTTON` (vertrauenswürdiger Host-Netzwerkdialog mit Recht
`net.http.async`; optionale Hervorhebung mit `primary`). Die ersten beiden `options` des Composers können die
Kennungen der Sende- und Abbruchschaltflächen angeben. Enter sendet,
Umschalt+Enter erzeugt einen Zeilenumbruch und Escape löst gegebenenfalls den
Abbruch aus. Der Wert `end` eines Scroll-Knotens setzt die Anfangsposition ans
Ende. Die vorhandenen Grenzen und Ereignisverträge gelten weiterhin. Die
signierte Mindestrevision ist 8.


Revision 8 also supports settings fields of type `DATA`. These retain the
existing settings value limits and optimistic replacement semantics. The plugin
provides its own presentation; generic host settings forms preserve the stored
values when saving or resetting visible fields.

Revision 8 unterstützt außerdem Einstellungsfelder vom Typ `DATA`. Die
vorhandenen Wertgrenzen und die revisionsgebundenen Schreibvorgänge gelten
weiterhin. Das Plugin stellt eine eigene Bedienoberfläche bereit. Allgemeine
Host-Einstellungsdialoge erhalten die gespeicherten Werte beim Speichern oder
Zurücksetzen sichtbarer Felder.


## Revision 10 / Vertragsrevision 10

Native plugin UI trees support `HEADING` (title in `label`, supporting text in
`value`), `ACTION_CARD` (button with title and short description in `value`,
optional host command icon ID in the first `options` entry, optional composer
submit ID in the second entry to focus that composer on action), and `CARD_GRID`
(responsive one- to three-column layout for child controls). Cards use the host
theme, native keyboard focus, accessible names and existing UI action events.
Package manifests using these node kinds declare signed minimum revision 10.

Die nativen Plugin-Oberflächen unterstützen `HEADING` (Titel in `label`,
Begleittext in `value`), `ACTION_CARD` (Schaltfläche mit Titel und kurzer
Beschreibung in `value`, optionale Host-Symbolkennung im ersten `options`-Eintrag,
optionale Composer-Sendekennung im zweiten Eintrag für den Eingabefokus)
und `CARD_GRID` (responsive Anordnung der Kindknoten in einer bis drei Spalten).
Karten verwenden das Host-Design, nativen Tastaturfokus, zugängliche Namen
und die bestehenden UI-Ereignisse. Pakete mit diesen Knoten deklarieren die
signierte Mindestrevision 10.

## Window session / Fenstersitzung

**English.** In the desktop workspace a single right dock spans the window. Selecting
a document or focusing a split editor switches the document context. The selected
plugin remains visible. A v2 plugin with `ui.panels` can implement
`onShowView(documentId)` to publish a right panel for the requested registration,
including after process recycling. Keep this callback free of document edits and
other side effects. Standalone integrations retain their existing layouts.

Revision 11 provides `readSession(key)` and `writeSession(PluginSessionData)` during
document callbacks. A missing key returns revision zero and an empty value. Use
the returned revision for the next write. Stale writes and quota violations fail
without changing the previous value. Each activation shares at most 256 keys and
8 MiB of UTF-8 values across its documents. Keys have 1–128 ASCII letters, digits,
periods, hyphens or underscores. Values have at most 2,000,000 UTF-16 units and
must fit the negotiated message budget. This volatile memory survives runner
replacement. It is cleared on deactivation, revocation and window closure.
It requires no `settings` grant. Never store an approval for replay.
For a user-initiated view change, a `COMPOSER` may request focus at the end of its
text with `focus` as the third option after the submit and cancel IDs.

**Deutsch.** Eine rechte Leiste nutzt die gesamte Höhe des Arbeitsfensters.
Dokumentwechsel und Fokuswechsel in der geteilten Ansicht aktualisieren den Kontext.
Das gewählte Plugin bleibt sichtbar. Ein v2-Plugin mit `ui.panels` kann in
`onShowView(documentId)` die passende Ansicht veröffentlichen, auch nach einem
Prozesswechsel. Der Aufruf dient nur der Darstellung. Eigenständige Integrationen
behalten ihre bisherige Anordnung.

Bei einem vom Benutzer ausgelösten Ansichtswechsel kann ein `COMPOSER` mit
`focus` als dritter Option nach den Kennungen für Senden und Abbrechen den
Eingabefokus am Textende anfordern.

Revision 11 bietet bei Dokumentaufrufen `readSession(key)` und
`writeSession(PluginSessionData)`. Neue Schlüssel liefern Revision null und
einen leeren Wert. Für den nächsten Schreibzugriff die zurückgegebene Revision
verwenden. Veraltete Schreibzugriffe und Überschreitungen der Grenzen lassen den
bisherigen Wert bestehen. Eine Aktivierung teilt höchstens 256 Schlüssel und
8 MiB UTF-8-Werte über alle Dokumente. Schlüssel bestehen aus 1–128 ASCII-Buchstaben,
Ziffern, Punkten, Bindestrichen oder Unterstrichen. Werte dürfen höchstens
2.000.000 UTF-16-Einheiten umfassen und müssen in das Nachrichtenbudget passen.
Der Arbeitsspeicher übersteht den Prozesswechsel. Deaktivierung, Widerruf und
Schließen des Fensters leeren ihn. Er benötigt keine Freigabe für `settings`.
Bestätigungen dürfen nicht zur Wiederverwendung gespeichert werden.

## Revision 12 / Vertragsrevision 12

Declare signed minimum revision 12 for these native controls. `ICON_BUTTON` uses its label and one host command icon ID in `options`. `VERTICAL_SPLIT` takes two children in top-to-bottom order. Its `min` gives the lower region's percentage from 1 to 99. A `SCROLL` in a vertical box can use `limit` in `options` to cap its height at `min` percent of the box. The `fill` option lets scroll content fill the viewport and a composer fill its remaining vertical space.

Die signierte Mindestrevision 12 ermöglicht folgende native Bedienelemente. `ICON_BUTTON` verwendet die Beschriftung und eine Symbolkennung des Hosts in `options`. `VERTICAL_SPLIT` enthält zwei Bereiche von oben nach unten. `min` bestimmt den Anteil des unteren Bereichs in Prozent von 1 bis 99. Bei `SCROLL` in einer vertikalen Box begrenzt `limit` in `options` die Höhe auf `min` Prozent der Box. Mit `fill` füllt der Scrollinhalt den sichtbaren Bereich und die Eingabe den verfügbaren Restplatz.
