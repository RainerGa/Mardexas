# Plugin v2 workspace, renderers and services / Workspace, Renderer und Dienste

## English

These experimental additions require API major 2, `minimumApiRevision: 2`.
Major 1 and its record components remain unchanged. Every permission needs the
signed declaration, effective trust policy and current document consent. Embedding
applications explicitly opt in through `EditorPlugins`.

### Workspace and host commands

`PluginContextV2.workspace(Request)` uses an originating, consented `documentId`.
`workspace.documents` lists at most 256 documents in the current window and reads
other listed documents in chunks of at most 65,536 UTF-16 units. Returned opaque
IDs belong to that registration; foreign or closed IDs fail. Titles, read-only
and dirty state are included. Absolute paths are never returned; the optional
relative-path field is currently empty. Document reads preserve surrogate pairs;
`offset` and `nextOffset` count UTF-16 units, while file offsets count bytes.

`workspace.tabs` focuses a listed tab or creates an untitled result tab in a
`WorkspaceWindow`. A standalone host can inspect its own document but cannot
create result tabs. `OPEN_FILE` also needs `workspace.files.read`: it reads strict
UTF-8, at most 256 KiB, into a new untitled tab as literal source text. It does not
establish a file association or load image references. Saving remains a host/user
action. `NEW_TAB` accepts at most 262,144 UTF-16 units of literal text.

Hosts call `EditorPlugins.setWorkspaceRoots(Map<String,Path>)` on the FX thread.
Aliases identify up to 16 explicitly selected directories; no current directory,
profile or home directory is implicitly shared. The desktop configuration dialog uses
`EditorPlugins.setWorkspaceRoots(pluginId, roots)` for the selected active plugin.
The grant ends on revocation or deactivation. The host-wide overload continues
to replace roots for all registrations. `workspace.files.read` returns
canonical Base64 chunks of at most 64 KiB from files up to 16 MiB.
`workspace.files.write` atomically replaces or creates a relative file using one
Base64 payload of at most 64 KiB; it is not an append/streaming-write operation.
Revocation is checked again before commit or delivery. Paths reject traversal,
absolute paths and symlinks, including symlinked root ancestors. Traversal uses
open directory descriptors. Platforms without `SecureDirectoryStream` refuse
these file operations. Never grant directories containing secrets. A workspace
root grants regular-file access, including regular hardlinks already in that root.
Replacement writes replace the directory entry rather than modifying a hardlink's
external target. Concurrent modification of file contents by other applications
is not a revisioned transaction.

Revision 3 adds `LIST_MARKDOWN` and `OPEN_PROJECT_MARKDOWN`. The first uses
`workspace.files.read` and lists relative paths for up to 256 regular
`.md`/`.markdown` files in a consented root. It skips hidden entries and symlinks,
and reports whether it reached a search bound via `eof`. The second also needs
`workspace.tabs`. It loads at most 256 KiB of strict UTF-8 through the same
descriptor-relative checks, parses Markdown and opens the file in a normal
workspace tab. The request offset is a one-based Markdown source line. A tab with
unsaved edits keeps its current buffer and caret.


`executeHostCommand(HostCommand)` routes through `WindowCommandRegistry` after
origin, permission, active-tab, editability and enabled-state checks. Arguments
must currently be empty. `HostCommand.ALLOWLIST` is the authoritative stable-ID
mapping; no arbitrary command dispatch is available:

| Permission | IDs |
| --- | --- |
| `host.commands.search` | `menu.findNext` |
| `host.commands.navigation` | `menu.selectAll` |
| `host.commands.editing` | `edit.uppercase`, `edit.lowercase`, `edit.duplicateParagraph`, `edit.removeLinks` |
| `host.commands.tabs` | `tabs.new`, `tabs.next`, `tabs.previous` |
| `host.commands.print` | `menu.print` |

### Rich renderers and interactive preview

`PluginV2.renderV2` receives a `PluginRenderersV2.Request` for an explicitly
selected provider from the existing provider catalog. Independent grants are
`markdown.render.v2` and `preview.render.v2`, with `document.read`.
`EditorPluginRendering.renderV2`, `applyMarkdownV2` and `showPreviewV2` integrate
these providers; the plugin menu exposes them too. Markdown replacement needs
edit/format/paragraph grants, plus table/link grants when used, and removal rights
for protected source objects. It uses a revision-checked native undo transaction.
Rendering is data-only; plugins cannot invoke host services during a renderer
callback, apart from the existing bounded settings reads.

Blocks include paragraphs, headings, lists with depth/start number, checklists,
quotes, code with language, rules, footnote labels and tables with styled links.
Runs support bold, italic, underline, strike and code. Check marks, rules and
footnote labels are literal host-rendered text; they do not create a new stored
semantic footnote model. Tables use native table decorations. Links are limited
to HTTP(S)/mailto and never fetch resources automatically. A result allows 1,024
blocks, 4,096 runs/cells and an aggregate text/link budget of 512 KiB. Sources
allow 524,288 UTF-16 units, with additional expansion checks during conversion.
The existing v2 chunk protocol retains its 4 MiB logical-message ceiling.

`showInteractivePreview(Preview)` displays one native, bounded `UiNode` tree per
registration. Its actions return through `PluginV2.onUiEvent`, bound to the exact
source revision and document consent. An obsolete action closes the preview;
revocation and host disposal release it. No HTML, CSS, script or plugin-supplied
JavaFX objects enter the host.

### Broker HTTP and peer services

`net.http` never opens sockets in the plugin process. The host broker performs
GET/HEAD/POST with canonical Base64 bodies/responses, at most 64 KiB each, a
2-second request/connect budget, no redirects and ten requests per minute per
plugin. Only content type may be supplied; cookies, authentication headers and
ambient proxies are absent. Response headers are restricted to content-type,
etag and last-modified.

Use the separate immutable `PluginServicePolicy`, obtained with
`PluginPolicy.withExternalServices`, and the corresponding registry constructor
or `updateServicePolicy`. Existing `PluginPolicy` record components remain frozen.
The protected system-policy file accepts an optional `http` object:

```json
"http": {
  "example.checker": [
    {"origin": "https://reference.example", "path": "/public"}
  ]
}
```

Rules match exact scheme/hostname/effective port and a normalized path subtree
(`/public` does not match `/publicity`). Encoded or traversal paths, credentials
and fragments are rejected. There are at most 16 rules per plugin. No HTTP rule
means no network access, even with `net.http`. DNS and certificates of approved
origins are trusted administrator choices; this is not IP pinning. Endpoints for
`net.http` require the central administrator policy. An explicit HTTP origin can expose its traffic in clear text. Revoked rules invalidate pending
results but cannot undo a request already delivered to its server.

`ipc.services` registers up to 16 named services for an active signed plugin and
consented document. `callService` carries a bounded string map and returns another
bounded map (16 Ki characters). `onServiceCall` receives broker-stamped caller
identity. Both registrations must remain active and consented through completion.
The broker rejects unavailable/busy peers, cycles and call chains beyond depth
four; each peer callback has at most two seconds. A plugin's latest registration
replaces its earlier advertised document/service set. Registrations are process
state and must be re-established after runner recycling.

### Reference and acceptance boundaries

[ChecklistPluginV2](../integration-demos/src/main/java/de/richmarkdown/demo/ChecklistPluginV2.java)
is an SDK-only reference entry point, intended to be packaged separately and
executed in the sandbox. Its tools show a paragraph checkbox, overlay, status,
dialog, field/layout inspection, renderer and interactive preview. Its workspace
command inspects listed documents (first bounded chunk each) and opens a report
tab. The normal `PluginHostDemo` uses a tabbed window; `--workspace=/chosen/root`
optionally grants that root under alias `workspace`. Supply all permissions from
`ChecklistPluginV2.PERMISSIONS` to both policy and host consent. Package only this
class in the plugin JAR, declare its fully qualified entry point, API 2/minimum
revision 2, and sign using the offline publisher tooling. Never embed a private
publisher key in the demo or plugin.

Distribution probes require both v1 and v2 success markers. The v2 probe checks
signed execution, service registration, network default denial, a large chunked
renderer result and runner recycling. The probe selects the installed OS backend.
Experimental Windows AppContainer/Job Objects and Flatpak host-mediated backends
are described in [platform isolation](PLUGIN_PLATFORM_SANDBOXES.md). Their actual
target-platform acceptance and independent security review remain required;
unsupported or incomplete installations refuse activation.
Full performance acceptance follows [PLUGIN_PERFORMANCE.md](PLUGIN_PERFORMANCE.md).

## Deutsch

Die experimentellen Ergänzungen benötigen API-Major 2 und
`minimumApiRevision: 2`. Major 1 und seine Record-Komponenten bleiben unverändert.
Jedes Recht benötigt signierte Deklaration, Freigabe der wirksamen Vertrauensrichtlinie und aktuelle
Dokumenteinwilligung. Hosts aktivieren Plugins ausdrücklich mit `EditorPlugins`.

### Workspace und Host-Befehle

`workspace(Request)` verwendet die freigegebene Ursprungs-`documentId`.
`workspace.documents` listet höchstens 256 Dokumente desselben Fensters und liest
aufgelistete Dokumente in Abschnitten von höchstens 65.536 UTF-16-Einheiten.
Opake IDs gelten nur für diese Registrierung; fremde oder geschlossene IDs werden
abgewiesen. Titel, Schreibschutz und Änderungsstatus werden geliefert, absolute
Pfade niemals; das optionale relative Pfadfeld bleibt derzeit leer. Dokument-
Offsets zählen UTF-16-Einheiten und trennen keine Surrogatpaare, Datei-Offsets Bytes.

`workspace.tabs` fokussiert Tabs oder erzeugt unbenannte Ergebnistabs in einem
`WorkspaceWindow`. Ein eigenständiger Host kann sein Dokument inspizieren, aber
keine Ergebnistabs erzeugen. `OPEN_FILE` benötigt zusätzlich
`workspace.files.read`: höchstens 256 KiB gültiges UTF-8 gelangen als literaler
Quelltext in einen neuen unbenannten Tab, ohne Dateibindung oder Laden referenzierter
Bilder. Speichern bleibt eine Host-/Benutzeraktion. `NEW_TAB` erlaubt höchstens
262.144 UTF-16-Einheiten literalen Text.

`EditorPlugins.setWorkspaceRoots(Map<String,Path>)` setzt auf dem FX-Thread bis
zu 16 explizite Verzeichnis-Aliase. Aktuelles Verzeichnis, Profil und Home werden
nicht automatisch freigegeben. Der Konfigurationsdialog verwendet
`EditorPlugins.setWorkspaceRoots(pluginId, roots)` nur für das ausgewählte aktive
Plugin. Widerruf oder Deaktivierung beendet die Freigabe. Die Variante ohne ID
ersetzt wie bisher die Ordner aller Registrierungen. `workspace.files.read` liefert kanonische Base64-Abschnitte bis 64 KiB
aus Dateien bis 16 MiB. `workspace.files.write` erzeugt/ersetzt eine relative Datei
atomar mit einem Base64-Paket bis 64 KiB; Anhängen und gestreamtes Schreiben sind
nicht vorgesehen. Vor Schreibabschluss bzw. Ergebnisübergabe wird der Widerruf
erneut geprüft. Absolute Pfade, Traversal und Symlinks einschließlich Root-Vorfahren
werden abgewiesen. Die Traversierung verwendet offene Verzeichnisdeskriptoren;
ohne `SecureDirectoryStream` bleiben Dateioperationen gesperrt. Keine Verzeichnisse
mit Geheimnissen freigeben. Bereits darin vorhandene reguläre Hardlinks gehören
zum Lesezugriff; Ersetzung ändert deren Verzeichniseintrag statt des externen Ziels.
Parallele Inhaltsänderungen anderer Anwendungen sind keine revisionierte Transaktion.

Revision 3 ergänzt `LIST_MARKDOWN` und `OPEN_PROJECT_MARKDOWN`. Mit
`workspace.files.read` liefert die Liste relative Pfade zu höchstens 256
regulären `.md`-/`.markdown`-Dateien unter einem freigegebenen Ordner.
Versteckte Einträge und Symlinks werden übersprungen. `eof` gibt an, ob
die Suche vollständig war. Das Öffnen braucht zusätzlich `workspace.tabs`.
Der Host liest höchstens 256 KiB gültiges UTF-8 über dieselben Verzeichnis-
deskriptoren und öffnet die Datei als Markdown im normalen Tab. Der Request
verwendet die ab eins gezählte Quellzeile. Ein bereits geänderter Tab behält
seinen Inhalt und die Cursorposition.


`executeHostCommand(HostCommand)` verwendet die `WindowCommandRegistry` nach
Prüfung von Ursprung, Recht, aktivem Tab, Editierbarkeit und Aktivierungszustand.
Argumente müssen leer sein. Die Tabelle im englischen Abschnitt bzw.
`HostCommand.ALLOWLIST` enthält die stabilen IDs und ihre fünf Rechtefamilien;
eine beliebige Befehlsausführung ist nicht möglich.

### Renderer und interaktive Vorschau

`PluginV2.renderV2` erhält einen ausdrücklich ausgewählten Provider des bestehenden
Katalogs. `markdown.render.v2` und `preview.render.v2` benötigen `document.read`.
`EditorPluginRendering.renderV2`, `applyMarkdownV2`, `showPreviewV2` und das
Plugin-Menü integrieren die Provider. Markdown-Ersetzung benötigt zusätzlich
Bearbeitungs-/Formatierungs-/Absatzrechte, bei Nutzung Tabellen-/Linkrechte und
Löschrechte für geschützte Quellobjekte. Sie erfolgt revisioniert mit einem
nativen Undo-Schritt. Renderer dürfen außer begrenzten Einstellungslesezugriffen
keine Host-Dienste aufrufen.

Absätze, Überschriften, Listen mit Ebene/Startnummer, Checklisten, Zitate,
Code samt Sprache, Linien, Fußnotenbeschriftungen und Tabellen mit formatierten
Links werden unterstützt; Läufe erlauben auch Durchstreichen. Checkzeichen,
Linien und Fußnotenbeschriftungen sind literaler Host-Text, kein zusätzliches
semantisches Fußnotenmodell. Tabellen verwenden native Dekorationen. Links sind
auf HTTP(S)/mailto beschränkt und laden Ressourcen nicht automatisch.
Grenzen: 1.024 Blöcke, 4.096 Läufe/Zellen, insgesamt 512 KiB Text/Links;
Quellen bis 524.288 UTF-16-Einheiten mit zusätzlicher Expansionsprüfung.
Der v2-Chunk-Vertrag behält seine 4-MiB-Nachrichtengrenze.

`showInteractivePreview` zeigt je Registrierung einen begrenzten nativen
`UiNode`-Baum. Aktionen erreichen `onUiEvent` nur bei unveränderter Quellrevision
und Einwilligung. Veraltete Aktionen schließen die Vorschau; Widerruf und
Host-Abbau geben sie frei. HTML, CSS, Skripte und Plugin-JavaFX-Objekte entfallen.

### HTTP und Peer-Dienste

`net.http` öffnet keine Sockets im Plugin: Der Broker übernimmt GET/HEAD/POST,
Base64-Pakete/Antworten bis je 64 KiB, zwei Sekunden Verbindungs-/Anfragebudget,
keine Redirects und zehn Anfragen pro Minute und Plugin. Nur Content-Type darf
angegeben werden; Cookies, Authentifizierungsheader und Umgebungs-Proxys entfallen.
Antwortheader sind auf content-type, etag und last-modified begrenzt.

Die getrennte unveränderliche `PluginServicePolicy` entsteht über
`PluginPolicy.withExternalServices`; Registry-Konstruktor und `updateServicePolicy`
verwenden sie. Die bisherigen `PluginPolicy`-Komponenten bleiben unverändert.
Die geschützte System-Policy erlaubt das oben gezeigte optionale `http`-Objekt.
Regeln vergleichen Schema/Hostname/effektiven Port exakt und den normalisierten
Pfad samt Unterpfaden (`/public` erlaubt nicht `/publicity`). Kodierte/Traversal-
Pfade, Anmeldedaten und Fragmente werden abgewiesen; höchstens 16 Regeln je Plugin.
Ohne Regel bleibt HTTP trotz Recht gesperrt. DNS und Zertifikate erlaubter Ziele
sind administrative Vertrauensentscheidungen, keine IP-Fixierung. Ziele für
`net.http` benötigen die zentrale Administratorrichtlinie. HTTP kann Klartextverkehr offenlegen. Regelentzug verwirft ausstehende Ergebnisse, kann aber
bereits beim Server eingegangene Anfragen nicht rückgängig machen.

`ipc.services` registriert bis zu 16 Dienste eines aktiven signierten Plugins und
freigegebenen Dokuments. `callService` und `onServiceCall` verwenden begrenzte
String-Maps mit je 16 Ki Zeichen; der Broker setzt die Aufruferidentität.
Beide Registrierungen müssen bis zum Abschluss aktiv und freigegeben bleiben.
Nicht verfügbare/beschäftigte Peers, Zyklen und Aufrufketten über Tiefe vier werden
abgewiesen; Peer-Callbacks erhalten höchstens zwei Sekunden. Die letzte Anmeldung
ersetzt die vorherige Dokument-/Dienstmenge. Nach Runner-Erneuerung muss erneut
registriert werden.

### Referenz und Abnahmegrenzen

Das oben verlinkte `ChecklistPluginV2` ist ein getrennt zu paketierender SDK-
Einstiegspunkt für die Sandbox: Absatzcheckbox, Overlay, Status, Dialog,
Feld-/Layoutabfrage, Renderer und interaktive Vorschau. Der Workspace-Befehl liest
jeweils den ersten begrenzten Dokumentabschnitt und erzeugt einen Berichtstab.
`PluginHostDemo` verwendet dafür ein Tabfenster; `--workspace=/gewählter/ordner`
gibt optional den Alias `workspace` frei. Alle Rechte aus `PERMISSIONS` benötigen
Policy und Host-Einwilligung. Nur die Referenzklasse ins Plugin-JAR aufnehmen,
Entry-Point vollständig angeben, API 2/Revision 2 deklarieren und offline signieren.
Private Herausgeberschlüssel gehören weder ins Plugin noch in die Demo.

Distributionsproben verlangen v1- und v2-Erfolgsmarker; v2 prüft signierte
Ausführung, Dienstregistrierung, standardmäßige Netzsperre, großes Chunk-Rendering
und Runner-Erneuerung. Die Probe wählt das installierte Betriebssystem-Backend.
Experimentelle Windows-AppContainer/Job- und hostvermittelte Flatpak-Backends sind
in der [Plattformdokumentation](PLUGIN_PLATFORM_SANDBOXES.md) beschrieben. Ihre echte
Zielplattformabnahme und das unabhängige Review bleiben verbindlich offen;
unvollständige oder nicht unterstützte Installationen verweigern die Aktivierung.
Die vollständige Performance-Abnahme folgt dem oben verlinkten Messverfahren.

## Revision 5 / Vertragsrevision 5

### English

`WorkspaceAutomation` operates on the live buffers of already open documents in
all windows of the desktop instance. The signed, consented `workspace.automation`
permission exposes opaque revision-bound document identifiers, titles, lengths,
selection coordinates and read-only state. Listing does not export document
contents. `READ_RANGE`, `SEARCH` and `STRUCTURE` additionally require the applicable
read or structure grant. Literal search returns offsets only. A plugin can
transfer only the ranges needed for its task. No file discovery or loading is
performed by these operations.

`APPLY` needs `workspace.automation.edit` and `document.edit`; paragraph and
heading changes also need `document.paragraphs`. Submit all targets and any
additional source references together. Heading conversion and literal replacement
are performed locally, without returning the content. The host captures the
originals, prepares the edits off the FX thread and checks all revisions and
editability before committing on the FX thread. Closed or modified participants
reject the entire batch. `UNDO` restores the latest batch of this registration
while all changed targets remain open and unchanged. Bounds include 256 open
documents, 32 targets and 16 Mi UTF-16 units of original text per batch, up to
1,000 edits per target and 256 Ki UTF-16 units of explicit replacement text.

With `host.commands.automation`, `COMMANDS` returns the available native commands
and registered plugin contributions; `COMMAND` dispatches a selected command
through its ordinary host handler. Normal confirmations, file choosers, enabled
states and access checks apply. The result acknowledges scheduling; dialogs still
require user interaction. The allowlist excludes plugin management, trust and
permission operations, and direct file deletion, including saved templates and snippets. `REVEAL` with `workspace.tabs`
focuses a revision-bound location.

The `net.http.async` grant permits asynchronous JSON POSTs against a single
explicitly configured endpoint per plugin. The plugin cannot supply a URL or
credential. The trusted plugin manager configures an HTTPS endpoint (or plain
HTTP on loopback or an unauthenticated literal private IPv4 address) and optional bearer credential for HTTPS or loopback in the desktop user profile. Embedded registries retain their in-memory configuration. Requests and responses are bounded to 64 KiB, with up to four pending
jobs, 60 submissions per minute, a 180-second request deadline and no redirects.
Results return via `PluginV2.onHttpResult`; `cancelHttp` cancels a pending job.
With a central policy, its endpoint and permission allowlists take precedence.
With personal trust, the user grants access and explicitly chooses the endpoint.
Revoking the configuration prevents further responses from that profile.

### Deutsch

`WorkspaceAutomation` arbeitet mit den aktuellen Editorpuffern bereits geöffneter
Dokumente in sämtlichen Fenstern derselben Desktop-Instanz. Die signierte und
freigegebene Berechtigung `workspace.automation` ermöglicht Dokumentkennungen,
Revisionen, Titel, Länge, Auswahlkoordinaten und Schreibschutzstatus. Die Liste
überträgt keinen Dokumentinhalt. `READ_RANGE`, `SEARCH` und `STRUCTURE` benötigen
zusätzlich die jeweiligen Lese- und Strukturrechte. Eine Literalsuche liefert
Positionen. Plugins können gezielt benötigte Bereiche abrufen. Diese Operationen
suchen oder öffnen keine Dateien auf dem Datenträger.

`APPLY` erfordert `workspace.automation.edit` und `document.edit`, für Absatz-
und Überschriftenänderungen zusätzlich `document.paragraphs`. Alle Zieldokumente
und weitere Quellen werden gemeinsam angegeben. Überschriftenumwandlung und
wörtliches Ersetzen erfolgen lokal ohne Rückgabe des Inhalts. Der Host erfasst
Originale, bereitet Änderungen außerhalb des FX-Threads vor und prüft unmittelbar
vor der gemeinsamen Übernahme alle Revisionen und Schreibrechte. Geschlossene
oder geänderte Beteiligte verwerfen den gesamten Änderungssatz. `UNDO` macht den
letzten Änderungssatz dieser Registrierung rückgängig, solange alle geänderten
Ziele geöffnet und unverändert sind. Die Grenzen betragen 256 Dokumente, 32
Ziele, 16 Mi UTF-16-Einheiten Originaltext pro Vorgang, bis zu 1.000 Einzeländerungen
pro Ziel und 256 Ki UTF-16-Einheiten für explizite Ersetzungstexte.

Mit `host.commands.automation` liefert `COMMANDS` den verfügbaren nativen
Befehlskatalog einschließlich registrierter Plugin-Beiträge. `COMMAND` ruft den
üblichen Host-Handler auf. Bestätigungen, Dateiauswahl, Verfügbarkeit und
Berechtigungsprüfungen gelten weiterhin. Die Rückgabe bestätigt die Einplanung,
Dialoge erfordern weiterhin Benutzereingaben. Plugin-Verwaltung, Vertrauens- und
Berechtigungsänderungen sowie direkte Dateilöschung einschließlich gespeicherter Vorlagen und Textbausteine sind ausgeschlossen.
`REVEAL` mit `workspace.tabs` springt zu einer revisionsgebundenen Fundstelle.

`net.http.async` ermöglicht asynchrone JSON-POST-Anfragen an einen vom Host je
Plugin explizit konfigurierten Endpunkt. URL und Zugangsdaten werden im
vertrauenswürdigen Plugin-Manager im Benutzerprofil dauerhaft hinterlegt (eingebettete Registries halten die Konfiguration im Arbeitsspeicher). HTTPS
oder HTTP auf Loopback ist zulässig. Explizit freigegebene private IPv4-Adressen im LAN erlauben HTTP ohne Zugangsdaten. Anfragen und Antworten sind auf 64 KiB
begrenzt; bis zu vier laufende Aufträge, 60 Anfragen pro Minute und maximal
180 Sekunden Anfragedauer sind möglich. Weiterleitungen werden verweigert.
`PluginV2.onHttpResult` erhält das Ergebnis, `cancelHttp` bricht laufende Aufträge
ab. Eine zentrale Administratorrichtlinie hat mit ihren Berechtigungs- und
Endpunktfreigaben Vorrang. Ohne zentrale Richtlinie kann der Benutzer die Rechte
über die persönliche Vertrauensverwaltung erteilen und den Endpunkt wählen.
Der Entzug der Konfiguration verhindert weitere Antworten dieses Profils.

## Revision 6 / Vertragsrevision 6

### English

Use `INSPECT` for explicitly requested native data (`OBJECTS`, `TABLE`,
`FORMATTING`, `FIELDS`, `LAYOUT`, `METADATA`, `ANNOTATIONS`, `MODEL`).
It requires document read access and the corresponding capability. `MODEL`
returns the complete bounded native document model and should be used only when
needed. The ordinary structure and range operations remain available.

`WorkspaceNative.Edit` adds typed editing through the same revision-guarded
workspace transaction. It accepts formatting, links, tables, blocks, images,
fields, layout, metadata, annotations and document model transactions, plus
local table transformations and chapter movement. The host checks the allowed
range, relevant permissions and native object boundaries. `COMPOUND` executes
up to 32 native operations sequentially on a prepared document; inner ranges
refer to the preceding result. All prepared target documents still commit
together. Native view commands cover zoom, chapter folding, filtering, heading
depth and navigation. The optional command argument carries the explicit
view setting. `insert.specialCharacter` accepts a Unicode code point and
`insert.dateTime` accepts `DATE`, `ISO_DATE`, `TIME` or `TIME_SECONDS`.
`insert.insertShortcut` accepts an exact shortcut, and `library.insertSnippet`
and `library.newFromTemplate` accept a stored entry's name. These operations
resolve content locally. Template fields retain their normal dialogs; asynchronous
insertion revalidates the captured document revisions and insertion location.
Dialog-only commands retain their existing user interaction. UI callbacks of
plugins granted workspace automation use the bounded host operation deadline
so they can prepare multiple service calls; network operations remain asynchronous.

### Deutsch

`INSPECT` liefert gezielt angeforderte native Daten (`OBJECTS`, `TABLE`,
`FORMATTING`, `FIELDS`, `LAYOUT`, `METADATA`, `ANNOTATIONS`, `MODEL`).
Neben dem Dokumentleserecht wird die jeweilige Fachberechtigung benötigt.
`MODEL` liefert das vollständige begrenzte native Dokumentmodell und sollte
nur bei Bedarf verwendet werden.

`WorkspaceNative.Edit` ergänzt typisierte Änderungen innerhalb derselben
revisionsgebundenen Workspace-Transaktion. Dazu gehören Formatierung, Links,
Tabellen, Blöcke, Bilder, Felder, Layout, Metadaten, Annotationen und
Dokumentmodelloperationen sowie lokale Tabellenoperationen und Kapitelverschiebung.
Der Host prüft Bereich, Fachberechtigungen und Objektgrenzen. `COMPOUND`
führt bis zu 32 native Schritte auf dem vorbereiteten Dokument aus. Die
Koordinaten beziehen sich jeweils auf das vorherige Ergebnis. Die gemeinsam
vorbereiteten Zieldokumente werden weiterhin zusammen übernommen. Native
Ansichtsoperationen umfassen Zoom, Kapitelfaltung, Filter, Überschriftenebene
und Navigation. Das optionale Befehlsargument übergibt die Ansichtseinstellung.
`insert.specialCharacter` übernimmt einen Unicode-Codepunkt, `insert.dateTime`
`DATE`, `ISO_DATE`, `TIME` oder `TIME_SECONDS`. `insert.insertShortcut` übernimmt
das exakte Kürzel, `library.insertSnippet` und `library.newFromTemplate` den Namen
des gespeicherten Eintrags. Die Auflösung bleibt lokal. Vorlagenfelder behalten
ihre Eingabedialoge. Bei asynchronen Einfügungen werden Revisionen und
Einfügeposition erneut geprüft. Dialoggebundene Befehle behalten die üblichen
Benutzereingaben. UI-Callbacks von Plugins mit Workspace-Automatisierung nutzen
die begrenzte Host-Vorgangsfrist für mehrere Dienstaufrufe; Netzwerkoperationen
bleiben asynchron.


## Revision 7 / Vertragsrevision 7

A signed v2 manifest with `minimumApiRevision: 7` and `net.http.async`
may include this optional descriptor. It supplies the host dialog title, a
visible URL example and a required nonsecret service parameter.

```json
"networkConfiguration": {
  "title": "Service configuration",
  "endpointExample": "https://example.org/api/service",
  "parameterLabel": "Service identifier",
  "parameterExample": "example-service"
}
```

`PluginExternalServices.httpConfiguration(documentId)` reads the parameter
for the calling plugin using its consented `net.http.async` grant and current
document scope. An empty string indicates that no approved parameter is
configured. The URL and bearer credential remain in the broker. Desktop
configurations are persisted per plugin ID and verified publisher signing key.
Current central policies and consent still govern every use.

**Deutsch.** Ein signiertes v2-Manifest mit `minimumApiRevision: 7` und dem
Recht `net.http.async` kann die oben gezeigten optionalen Metadaten enthalten.
Der Host zeigt den Dialogtitel, das URL-Beispiel und ein Pflichtfeld für einen
nicht vertraulichen Dienstparameter mit Beispiel an.
`PluginExternalServices.httpConfiguration(documentId)` liest den Parameter
des aufrufenden Plugins im freigegebenen Dokumentkontext. Ein leerer String
bedeutet, dass kein freigegebener Parameter eingerichtet ist. URL und
Zugangsschlüssel verbleiben im Broker. Die Desktop-Konfiguration bleibt je
Plugin-ID und geprüftem Signaturschlüssel über Neustarts erhalten. Die
aktuellen Freigaben und zentralen Richtlinien gelten bei jeder Verwendung.


## Revision 8 / Vertragsrevision 8

`WorkspaceAutomation.Operation.PREVIEW` accepts the same references, changes and
permissions as `APPLY`. The host prepares the changes against the referenced
snapshots and verifies their revisions without committing. The `detail` array
contains changed document IDs, titles, bounded before/after excerpts, offsets and
format/attribute change indicators. For up to 32 individual text replacements,
the preview includes each replacement index. An eventual `APPLY` must validate the
references again. `PREVIEW` never returns a transaction ID.

The desktop also supports independently named broker-owned network profiles.
Only the active configuration parameter is visible to the plugin; endpoint and
credential remain within the trusted host. Switching or clearing the active
configuration invalidates pending requests under the previous profile. Current
policy applies to each endpoint, including optional parameter discovery.

**Deutsch.** `WorkspaceAutomation.Operation.PREVIEW` verwendet dieselben
Referenzen, Änderungen und Berechtigungen wie `APPLY`. Der Host bereitet die
Änderungen revisionsgebunden vor und liefert in `detail` Dokumentkennungen,
Titel, begrenzte Vorher-/Nachher-Ausschnitte, Positionen und Hinweise auf
Format- oder Eigenschaftsänderungen. Bei bis zu 32 einzelnen Textersetzungen
enthält die Vorschau zusätzlich deren Index. Die Dokumente bleiben unverändert. Ein
anschließendes `APPLY` prüft die Referenzen erneut. Die Vorschau liefert keine
Transaktionskennung.

Der Desktop unterstützt außerdem benannte Netzwerkprofile im Broker. Das Plugin
liest weiterhin den Dienstparameter der aktiven Konfiguration. Endpunkt und
Zugangsschlüssel verbleiben im Host. Wechsel oder Löschung der aktiven
Konfiguration entwerten ausstehende Anfragen des vorherigen Profils. Die aktuelle
Richtlinie gilt auch für optionale Parameterabfragen.

## Revision 9 / Vertragsrevision 9

`httpConfigurationDetails(documentId)` returns the nonsecret configured parameter
and an opaque generation for the current broker session. A plugin using
`submitConfiguredHttp(ConfiguredHttpRequest)` supplies that generation with its
request. The broker rejects a request if its approved endpoint configuration has
changed, including changes to credentials or parameters. No endpoint or credential
is disclosed by the generation. The existing asynchronous HTTP methods are
retained for older plugins. These methods require `net.http.async` and signed
minimum API revision 9.

`httpConfigurationDetails(documentId)` liefert den nicht geheimen Konfigurations-
parameter und eine undurchsichtige Kennung der Konfiguration in der aktuellen
Brokersitzung. Bei `submitConfiguredHttp(ConfiguredHttpRequest)` übermittelt das
Plugin diese Kennung mit der Anfrage. Der Broker verweigert Anfragen, falls die
freigegebene Endpunktkonfiguration einschließlich Zugangsdaten oder Parametern
geändert wurde. Die Kennung legt weder den Endpunkt noch Zugangsdaten offen.
Die bestehenden asynchronen HTTP-Methoden bleiben verfügbar. Die neuen Methoden
benötigen `net.http.async` und die signierte API-Mindestrevision 9.
