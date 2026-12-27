# Plugin compatibility and migration / Plugin-Kompatibilität und Migration

## API v2 foundation / API-v2-Fundament

**English.** The host accepts major 1, revisions 1–10, and major 2, revisions 1–12.
`PluginApi.VERSION = 1` and `REVISION = 10` retain their v1 meaning;
`SUPPORTED_VERSIONS` and `V2_REVISION` describe the second contract independently.
A v2 entry point implements `PluginV2.activate(PluginContextV2, HostCapabilities)`.
The handshake reports effective grants, not requested capabilities. Required v2
permissions need effective trust authorization and host consent before process
launch. Signed `optionalPermissions` are v2-only: each grant requires both policy
and consent, with unavailable prerequisite families omitted. Undeclared permissions
remain denied. `PluginManifest` and `PluginPackages.Verified` keep their original
record shapes. Use `PluginPackages.readMetadata`, `verifyPackage` or
`PluginStore.loadPackage` to retain optional declarations. A running handle's
manifest contains its resolved grants; the stored signed metadata remains intact.
Plugins must build their contribution and provider catalogs from the negotiated
grants; declaring a denied optional capability in a catalog still fails admission.

V2 logical messages use strict, contiguous chunks above the 1 MiB physical frame
limit, with a 4 MiB hard logical-message ceiling. Existing service-specific
budgets still apply. Full-document `document.read` responses in v2 admit up to
512 Ki UTF-16 units, validated before serialization; v1 retains its 64 Ki-unit
limit. Trusted hosts with a separately bounded v1 adapter can implement
`PluginDocumentReads.Provider` for the v2 path; document leases and broker
validation still apply. Larger documents require bounded range reads. V1 keeps its original wire format and frame bound.
Runner lifetime is independent of elapsed time and inactivity. Hosts can explicitly
restart an idle v2 runner. `Handle.restart()` rejects attempts while an HTTP
result is pending. The replacement re-verifies
the package and policy, reactivates the plugin and checks unchanged contribution,
file-format and renderer catalogs. Document registrations and host handles survive;
plugin process memory does not. Plugins must reconstruct their process state in
`activate`. Changed catalogs or restart failures revoke the session. Removing a
previously granted optional permission revokes the existing session as well.

The [v2 editor tools](PLUGIN_V2_TOOLS.md) add presentation, UI, live-model and
contextual hooks. Revision 2 adds [workspace, rich renderers and broker services](PLUGIN_V2_WORKSPACE_SERVICES.md). Concurrent broker lanes remain planned. The
separate v2 record-pattern baseline and sandbox fixture supplement the unchanged
v1 API descriptor fixture. Negative tests use major 3 as the unknown future major.

**Deutsch.** Der Host akzeptiert Major 1 mit Revisionen 1–10 sowie Major 2 mit
Revisionen 1–12. `PluginApi.VERSION = 1` und `REVISION = 10` behalten ihre v1-Bedeutung;
`SUPPORTED_VERSIONS` und `V2_REVISION` beschreiben den zweiten Vertrag getrennt.
Ein v2-Einstiegspunkt implementiert
`PluginV2.activate(PluginContextV2, HostCapabilities)`. Der Handshake enthält die
tatsächlich freigegebenen Rechte. Erforderliche v2-Rechte benötigen vor dem
Prozessstart die Freigabe der wirksamen Vertrauensrichtlinie und Host-Einwilligung. Signierte
`optionalPermissions` sind ausschließlich für v2 zulässig; jede Freigabe erfordert
Policy und Einwilligung. Fehlen Voraussetzungen, entfällt die optionale
Rechtefamilie. Nicht deklarierte Rechte bleiben gesperrt. Die ursprünglichen
Record-Komponenten von `PluginManifest` und `PluginPackages.Verified` bleiben
unverändert. `PluginPackages.readMetadata`, `verifyPackage` und
`PluginStore.loadPackage` erhalten optionale Deklarationen. Das Manifest eines
laufenden Handles enthält seine aufgelösten Freigaben; die gespeicherten signierten
Metadaten bleiben erhalten. Plugins müssen ihre Beitrags- und Provider-Kataloge
aus den ausgehandelten Freigaben bilden; ein Katalogeintrag für ein verweigertes
optionales Recht führt weiterhin zur Ablehnung.

V2-Nachrichten oberhalb des physischen 1-MiB-Frame-Limits verwenden streng geprüfte,
aufeinanderfolgende Chunks bei einem festen Gesamtnachrichtenlimit von 4 MiB.
Dienstspezifische Budgets gelten weiterhin. Vollständige `document.read`-Antworten
erlauben in v2 bis zu 512 Ki UTF-16-Einheiten, geprüft vor der Serialisierung; v1
behält sein Limit von 64 Ki Einheiten. Vertrauenswürdige Hosts mit einem separat
begrenzten v1-Adapter können für den v2-Pfad `PluginDocumentReads.Provider`
implementieren; Dokumentregistrierung und Broker-Prüfungen gelten weiterhin.
Größere Dokumente erfordern begrenzte
Bereichsabrufe. V1 behält Wire-Format und Frame-Limit.
Laufzeit und Inaktivität lösen keinen Prozesswechsel aus. Hosts können
einen inaktiven v2-Prozess ausdrücklich neu starten. Solange ein HTTP-Ergebnis
aussteht, lehnt `Handle.restart()` den Prozesswechsel ab.
Der Ersatzprozess prüft Paket und Policy erneut, aktiviert das Plugin und verlangt
unveränderte Beitrags-, Dateiformat- und Renderer-Kataloge. Dokumentregistrierungen
und Host-Handles bleiben erhalten, der Plugin-Prozessspeicher nicht. Plugins müssen
ihren Prozesszustand in `activate` wiederherstellen. Geänderte Kataloge oder
Neustartfehler widerrufen die Sitzung. Der Entzug eines zuvor gewährten optionalen
Rechts widerruft ebenfalls die bestehende Sitzung.

Die [v2-Editorwerkzeuge](PLUGIN_V2_TOOLS.md) ergänzen Darstellung, UI, Live-Modell
und Kontext-Hooks. Revision 2 ergänzt [Workspace, reichhaltige Renderer und Broker-Dienste](PLUGIN_V2_WORKSPACE_SERVICES.md). Parallele Broker-Lanes bleiben geplant. Eine separate v2-Record-Baseline und Sandbox-Fixture ergänzen die
unveränderte v1-Deskriptor-Fixture. Negative Tests verwenden Major 3 als unbekannte
Zukunftsversion.

## V2 revisions 5 and 6 / V2-Revisionen 5 und 6

**English.** Revision 5 adds revision-bound workspace automation, guarded
multi-document changes and asynchronous, host-configured HTTP requests. Revision
6 adds native document inspection and typed edits to the same workspace service.
Declare API major 2 and signed `minimumApiRevision` 5 or 6 according to the
service used. Existing callbacks and contracts remain available. The new
workspace request and result records use explicit wire encoding. The existing
API baselines remain unchanged. The service-specific grants and restrictions are
described in [workspace services](PLUGIN_V2_WORKSPACE_SERVICES.md#revision-5--vertragsrevision-5).

**Deutsch.** Revision 5 ergänzt revisionsgebundene Workspace-Automation,
abgesicherte dokumentübergreifende Änderungen und asynchrone, im Host
konfigurierte HTTP-Anfragen. Revision 6 erweitert denselben Workspace-Dienst
um native Dokumentinspektion und typisierte Änderungen. API-Major 2 und die
signierte `minimumApiRevision` 5 oder 6 entsprechend dem genutzten Dienst angeben.
Bestehende Callbacks und Verträge bleiben verfügbar. Die neuen Workspace-Request-
und Result-Records verwenden eine explizite Wire-Kodierung. Die bestehenden
API-Baselines bleiben unverändert. Berechtigungen und Grenzen stehen bei den
[Workspace-Diensten](PLUGIN_V2_WORKSPACE_SERVICES.md#revision-5--vertragsrevision-5).

## V2 revision 7 / V2-Revision 7

Revision 7 adds optional signed network dialog metadata and a document-scoped,
nonsecret service parameter read through `PluginExternalServices.httpConfiguration`.
The original metadata and verified-package record patterns remain compatible.
See [workspace services](PLUGIN_V2_WORKSPACE_SERVICES.md#revision-7--vertragsrevision-7).

Revision 7 ergänzt optionale signierte Metadaten für den Netzwerkdialog und das
dokumentgebundene Lesen eines nicht vertraulichen Dienstparameters mittels
`PluginExternalServices.httpConfiguration`. Die bisherigen Record-Formen
bleiben kompatibel. Siehe [Workspace-Dienste](PLUGIN_V2_WORKSPACE_SERVICES.md#revision-7--vertragsrevision-7).

## V2 revision 8 / V2-Revision 8

Revision 8 adds native wrapping layouts, message and composer controls,
trusted network configuration access and a non-committing workspace change preview.
Packages using these capabilities declare signed minimum revision 8.
See [tools](PLUGIN_V2_TOOLS.md) and [workspace services](PLUGIN_V2_WORKSPACE_SERVICES.md).

Revision 8 ergänzt umfließende native Layouts, Nachrichten- und Eingabe-Steuerelemente,
Zugriff auf den vertrauenswürdigen Netzwerkdialog und eine vorbereitende
Workspace-Änderungsvorschau. Pakete geben dafür die signierte Mindestrevision 8 an.
Siehe [Werkzeuge](PLUGIN_V2_TOOLS.md) und [Workspace-Dienste](PLUGIN_V2_WORKSPACE_SERVICES.md).

## V2 revision 9 / V2-Revision 9


Revision 9 adds configuration-bound asynchronous HTTP requests. Plugins can guard
against configuration changes by submitting the opaque generation
returned from `httpConfigurationDetails` with `submitConfiguredHttp`. Existing
HTTP signatures and wire operations remain compatible. Packages depending on
the new methods declare signed minimum revision 9.

Revision 9 ergänzt konfigurationsgebundene asynchrone HTTP-Anfragen. Plugins können
mit `httpConfigurationDetails` die Konfigurationskennung der freigegebenen Konfiguration
abrufen und bei `submitConfiguredHttp` übergeben. Die vorhandenen HTTP-Signaturen
und Wire-Operationen bleiben kompatibel. Pakete mit Abhängigkeit von den neuen
Methoden deklarieren die signierte Mindestrevision 9.

## V2 revision 10 / V2-Revision 10

Revision 10 adds native responsive action cards and section headings.
Packages using these node kinds declare signed minimum revision 10.
See [tools](PLUGIN_V2_TOOLS.md#revision-10--vertragsrevision-10).

Revision 10 ergänzt native responsive Aktionskarten und Abschnittsüberschriften.
Pakete mit diesen Knoten deklarieren die signierte Mindestrevision 10.
Siehe [Werkzeuge](PLUGIN_V2_TOOLS.md#revision-10--vertragsrevision-10).

## V2 revision 12 / V2-Revision 12

The signed minimum revision 12 enables icon buttons, vertical percentage layouts and bounded scroll regions. The broker checks this declaration when publishing the view and when recycling the runner.

Die signierte Mindestrevision 12 ermöglicht Symbolschaltflächen, vertikale Prozentaufteilungen und begrenzte Scrollbereiche. Der Broker prüft die Angabe bei der Veröffentlichung der Ansicht und bei der Prozesserneuerung.

## V2 revision 11 / V2-Revision 11

Packages using the [window session and dock callback](PLUGIN_V2_TOOLS.md#window-session--fenstersitzung)
declare API major 2 and signed minimum revision 11. Existing packages retain their
entry points. The default callback performs no action.

Pakete mit [Fenstersitzung und Seitenleisten-Callback](PLUGIN_V2_TOOLS.md#window-session--fenstersitzung)
geben API-Hauptversion 2 und die signierte Mindestrevision 11 an. Bestehende
Pakete behalten ihre Einstiegspunkte. Der Standard-Callback führt keine Aktion aus.

## English

The Java plugin API remains experimental. API major **1**, contract revision **1**
are the first explicitly tracked baseline. The current `PluginApi.VERSION` is **1**
and `PluginApi.REVISION` is **10**. Revision 2 adds data-only text import/export
providers (`PluginFileFormats`, `Plugin.fileFormats`, `Plugin.convertFile`). Plugins
using these capabilities must declare `"minimumApiRevision": 2`. Revision 3 adds
`PluginRenderers`, `Plugin.renderers` and asynchronous `Plugin.render` for bounded
Markdown, preview and print data. New rendering grants require a signed
`"minimumApiRevision": 3`; old plugin implementations inherit empty/declined
defaults. This does not
assert compatibility with historical released SDKs, Visual Studio extensions or arbitrary Java libraries. Java 25 remains the
minimum compilation and runner version. Artifact version `1.3.0`, plugin `version`
and the API identifiers are independent.

### Admission and evolution

The six required manifest fields remain unchanged. Publishers may additionally
declare `"minimumApiRevision": 1`. Omission means revision 1. Both `apiVersion`
and `minimumApiRevision` require positive integer JSON tokens; strings, fractions,
exponents, null, duplicates and unknown fields are rejected. The host accepts
the supported majors and a minimum revision no greater than the corresponding contract revision. This is
checked during offline packaging, installation and every activation, before any
plugin process starts. The optional field is covered by the original signature.
It does not grant capabilities or identify a settings schema version.

`PluginApi.supports(major, minimumRevision)` exposes the same compatibility test
for trusted host tooling. `PluginManifest` retains its six record components,
constructor and accessors. Revision requirements are validated from the signed
bytes; callers must use `PluginPackages.readManifest` or the complete package
verifier rather than deserialize manifests with a generic JSON mapper.

Compatible additions must increment the tracked contract revision when they add
SDK/wire capabilities. Existing public constructors, methods, descriptors, record
component order, enum values and established wire meanings must remain available
within a major. Add interface services as default methods with an explicit
unavailable result; existing implementors must not gain abstract obligations.
Do not add components to existing public records: introduce a separate contract
instead. Preserve bounded validation, Unicode positions, permission checks,
revision conflicts and fail-closed behavior. Incompatible changes require a new
major and an explicit migration path; never silently reinterpret an old payload.
Security fixes can reject formerly accepted unsafe packages without a relaxed
compatibility mode. New enum values can require source changes in exhaustive
switches; the policy does not promise that arbitrary source recompiles unchanged.

### Publisher and administrator migration

1. Keep a working signed package and its compatible runner as rollback artifacts.
   A six-field baseline manifest needs no rewrite or new signature for this update.
2. Compile against the lowest SDK contract actually needed. Use the runner's SDK;
   do not bundle or shade Mardexas SDK/runtime classes into the plugin JAR.
3. If a newer capability is used, declare the first revision providing it and
   request its individual permissions. A false revision declaration is not a
   sandbox escape: an unavailable service or binary linkage failure fails the
   plugin operation. It is not a supported compatibility strategy.
4. Sign the final original manifest bytes and JAR offline. Test the package on the
   intended isolated runner, including read-only, revision-conflict and revocation
   behavior. Re-sign any manifest/JAR change; never edit an installed archive.
5. Upgrade the host/runner before installing a package needing a newer revision.
   Older hosts unaware of the optional field reject it as unknown, even when it
   contains 1. Omit it only for baseline-compatible packages targeting those hosts;
   do not strip a real newer requirement to bypass admission.
6. Install through `PluginStore` or the manager. An incompatible update leaves
   the previous installed package, settings and active registration intact.
   An accepted update stops the prior session and requires explicit activation.
   Rolling back code does not migrate settings automatically; review schema
   compatibility separately, and do not assume undo of package installation
   restores prior preferences.

### Regression evidence and limits

`PluginApiSurfaceTest` retains a checked-in snapshot of the pre-revision-tracking
public SDK descriptors and record shapes. It detects removals, descriptor/shape
changes and new abstract obligations on existing interfaces. Do not regenerate
this baseline merely to make a failing compatibility check pass. Review additions
and their revision requirement separately; reflection cannot prove semantics,
permission behavior or all Java source compatibility.

`PluginCompatibilityTest` compiles a plugin against frozen minimal older API
signatures, in a classpath containing only those signatures. Only the resulting
plugin class is packaged. The host never loads that class. With sandbox tests
enabled, the current Linux runner activates it, accepts the original contribution
constructor, brokers Unicode reads/edits and answers the later default event
callback. Separate tests reject signed unsupported major/revision requirements
before process launch and preserve the previous archive after rejected updates.
These are reproducible migration checks for the tested baseline, not evidence
of every published SDK or target operating system.

Run the grouped validation with `-Dmardexas.sandbox.tests=true` under the
[test resource budget](DEVELOPMENT.md#ressourcenbudget-für-tests). A skipped
sandbox test does not establish binary migration acceptance. Platform-specific
acceptance and the independent security review remain required in the
[extension matrix](PLUGIN_EXTENSION_MATRIX.md).

## Deutsch

Die Java-Plugin-API bleibt experimentell. API-Hauptversion **1**, Vertragsrevision
**1** bilden den ersten ausdrücklich erfassten Stand. Aktuell gilt
`PluginApi.VERSION` **1**, `PluginApi.REVISION` **10**. Revision 2 ergänzt reine
Textdatenprovider für Import/Export (`PluginFileFormats`, `Plugin.fileFormats`,
`Plugin.convertFile`). Plugins mit diesen Funktionen müssen
`"minimumApiRevision": 2` angeben. Revision 3 ergänzt `PluginRenderers`,
`Plugin.renderers` und das asynchrone `Plugin.render` für begrenzte Markdown-,
Vorschau- und Druckdaten. Neue Render-Rechte benötigen die signierte
`"minimumApiRevision": 3`; ältere Implementierungen erben leere beziehungsweise
ablehnende Standardmethoden. Daraus folgt keine Kompatibilitätszusage
für historische veröffentlichte SDKs, Visual-Studio-Erweiterungen oder beliebige
Java-Bibliotheken. Java 25 bleibt die Mindestversion für Kompilierung und Runner.
Artefaktversion `1.3.0`, Plugin-`version` und API-Kennungen sind unabhängig.

### Zulassung und Weiterentwicklung

Die sechs verpflichtenden Manifestfelder bleiben unverändert. Herausgeber können
zusätzlich `"minimumApiRevision": 1` angeben. Ohne Angabe gilt Revision 1.
`apiVersion` und `minimumApiRevision` benötigen positive ganzzahlige JSON-Tokens;
Strings, Brüche, Exponenten, null, doppelte und unbekannte Felder werden abgewiesen.
Der Host akzeptiert die unterstützten Hauptversionen und eine Mindestrevision,
die die jeweilige Vertragsrevision nicht übersteigt. Dies wird beim Offline-Paketieren, Installieren
und vor jeder Aktivierung geprüft, bevor ein Plugin-Prozess startet. Das optionale
Feld ist durch die Originalsignatur geschützt. Es gewährt keine Rechte und
bezeichnet keine Version eines Einstellungsschemas.

`PluginApi.supports(major, minimumRevision)` bietet dieselbe Kompatibilitätsprüfung
für vertrauenswürdige Host-Werkzeuge. `PluginManifest` behält seine sechs
Record-Komponenten, den Konstruktor und die Zugriffsmethoden. Revisionsanforderungen
werden aus den signierten Bytes geprüft. Aufrufer müssen dafür
`PluginPackages.readManifest` oder die vollständige Paketprüfung verwenden,
anstatt Manifeste mit einem allgemeinen JSON-Mapper zu deserialisieren.

Kompatible Ergänzungen müssen die Vertragsrevision erhöhen, wenn sie SDK- oder
Nachrichtenfähigkeiten hinzufügen. Öffentliche Konstruktoren, Methoden, Deskriptoren,
Reihenfolge der Record-Komponenten, Enum-Werte und bestehende Nachrichtenbedeutungen
bleiben innerhalb einer Hauptversion verfügbar. Neue Interface-Dienste erhalten
Default-Methoden mit ausdrücklicher Nichtverfügbarkeit; bestehende Implementierungen
dürfen keine zusätzlichen abstrakten Pflichten erhalten. Bestehende öffentliche
Records erhalten keine weiteren Komponenten; dafür sind eigene Verträge einzuführen.
Begrenzte Validierung, Unicode-Positionen, Rechteprüfungen, Revisionskonflikte und
geschlossenes Fehlerverhalten bleiben erhalten. Inkompatible Änderungen benötigen
eine neue Hauptversion und einen ausdrücklichen Migrationsweg; alte Nachrichten
dürfen nicht still umgedeutet werden. Sicherheitskorrekturen dürfen zuvor akzeptierte
unsichere Pakete ohne gelockerten Kompatibilitätsmodus ablehnen. Neue Enum-Werte
können Quelltextänderungen an vollständigen Switches erfordern; beliebiger Quelltext
wird daher nicht pauschal als unverändert neu kompilierbar zugesichert.

### Migration für Herausgeber und Administration

1. Ein funktionsfähiges signiertes Paket und seinen passenden Runner als
   Rückfallartefakte aufbewahren. Ein Basismanifest mit sechs Feldern benötigt
   für diese Änderung weder Umschreiben noch eine neue Signatur.
2. Gegen den niedrigsten tatsächlich benötigten SDK-Vertrag kompilieren. Das SDK
   des Runners verwenden; Mardexas-SDK-/Runtime-Klassen nicht in das Plugin-JAR
   einbetten oder umbenannt mitliefern.
3. Für neue Fähigkeiten deren erste Vertragsrevision deklarieren und die jeweiligen
   Rechte anfordern. Eine falsche Revisionsangabe umgeht die Sandbox nicht:
   Nichtverfügbarkeit oder ein binärer Verknüpfungsfehler lässt die Plugin-Operation
   scheitern. Dies ist keine unterstützte Kompatibilitätsstrategie.
4. Die endgültigen unveränderten Manifestbytes und das JAR offline signieren.
   Das Paket im vorgesehenen isolierten Runner prüfen, einschließlich Schreibschutz,
   Revisionskonflikten und Widerruf. Jede Manifest-/JAR-Änderung erneut signieren;
   installierte Archive niemals bearbeiten.
5. Vor einem Paket mit neuerer Mindestrevision Host und Runner aktualisieren.
   Ältere Hosts ohne Kenntnis des optionalen Feldes lehnen es auch mit dem Wert 1
   als unbekannt ab. Nur für basisverträgliche Pakete für solche Hosts weglassen;
   eine tatsächlich höhere Anforderung darf nicht zur Zulassungsumgehung entfallen.
6. Über `PluginStore` oder den Manager installieren. Ein inkompatibles Update lässt
   vorheriges Paket, Einstellungen und aktive Registrierung bestehen. Ein
   angenommenes Update beendet die alte Sitzung und benötigt ausdrückliche
   Aktivierung. Ein Code-Rückwechsel migriert Einstellungen nicht automatisch;
   Schemakompatibilität gesondert prüfen und keine automatische Wiederherstellung
   früherer Einstellungen durch Zurücksetzen des Pakets annehmen.

### Regressionen und Aussagegrenzen

`PluginApiSurfaceTest` bewahrt einen eingecheckten Stand der öffentlichen
SDK-Deskriptoren und Record-Strukturen vor Einführung der Revisionserfassung.
Er erkennt entfernte oder geänderte Deskriptoren/Strukturen und neue abstrakte
Pflichten bestehender Interfaces. Dieser Stand darf nicht allein zur Behebung
eines fehlgeschlagenen Kompatibilitätstests neu erzeugt werden. Ergänzungen und
ihre Revisionsanforderungen getrennt prüfen; Reflection beweist weder Semantik
noch Rechteverhalten oder vollständige Java-Quelltextkompatibilität.

`PluginCompatibilityTest` kompiliert ein Plugin gegen eingefrorene minimale ältere
API-Signaturen mit ausschließlich diesen Signaturen im Klassenpfad. Nur die
erzeugte Plugin-Klasse gelangt ins Paket. Der Host lädt diese Klasse nie. Bei
aktivierten Sandbox-Tests aktiviert der aktuelle Linux-Runner sie, akzeptiert den
ursprünglichen Beitragskonstruktor, vermittelt Unicode-Lese-/Schreiboperationen
und beantwortet den späteren Default-Ereignisaufruf. Getrennte Tests lehnen signierte
unbekannte Hauptversionen/Mindestrevisionen vor dem Prozessstart ab und erhalten
das vorherige Archiv bei zurückgewiesenen Updates. Dies sind reproduzierbare
Migrationsprüfungen für den getesteten Stand, keine Abnahme jedes veröffentlichten
SDKs oder Zielbetriebssystems.

Die gebündelte Prüfung mit `-Dmardexas.sandbox.tests=true` unter dem
[Test-Ressourcenbudget](DEVELOPMENT.md#ressourcenbudget-für-tests) ausführen.
Ein übersprungener Sandbox-Test belegt keine binäre Migrationsabnahme.
Plattformspezifische Abnahme und unabhängige Sicherheitsprüfung bleiben laut
[Erweiterungsmatrix](PLUGIN_EXTENSION_MATRIX.md) erforderlich.

## Revision 4: rich output and binary files / Rich-Text-Ausgabe und Binärdateien

**English.** `PluginDocument` adds bounded styled paragraphs, raw RGBA image blocks
and typed tables with character formatting. Resource links are rejected in these
tables. Request `content.rich` and sign `"minimumApiRevision": 4`, in addition to
the individual rendering/file grants. `Plugin.renderDocument` defaults to declined;
`Plugin.convertBinaryFile` defaults to unavailable. No old record or method is
changed. Old providers keep their original wire messages and render results.

**Deutsch.** `PluginDocument` ergänzt begrenzte formatierte Absätze, RGBA-Bildblöcke
und typisierte Tabellen mit Zeichenformatierung. Ressourcenlinks in diesen Tabellen
werden abgewiesen. Zusätzlich zu den jeweiligen Render-/Dateirechten sind
`content.rich` und die signierte Angabe `"minimumApiRevision": 4` erforderlich.
`Plugin.renderDocument` lehnt standardmäßig ab; `Plugin.convertBinaryFile` ist
standardmäßig nicht verfügbar. Bestehende Records, Methoden und Wire-Nachrichten
bleiben erhalten.

## Revision 5: stored-model export / Export des gespeicherten Modells

**English.** `PluginModelExport` and the default `Plugin.exportModel` callback add
bounded binary export of the supported stored editor model. Sign
`"minimumApiRevision": 5` and request `content.model`, `file.export` and
`document.read`. The new `file.model` route does not change older record descriptors,
callbacks or wire messages. Missing callbacks fail as unavailable. Model positions
refer to raw stored UTF-16 content, independently of editing API coordinates.
Resource references remain literal; exporting them grants no file/network access.

**Deutsch.** `PluginModelExport` und der Standard-Callback `Plugin.exportModel`
ergänzen den begrenzten Binärexport des unterstützten gespeicherten Editormodells.
Erforderlich sind die signierte Angabe `"minimumApiRevision": 5` sowie
`content.model`, `file.export` und `document.read`. Die neue Route `file.model`
ändert keine bisherigen Record-Deskriptoren, Callbacks oder Wire-Nachrichten.
Fehlende Implementierungen melden Nichtverfügbarkeit. Modellpositionen beziehen
sich auf gespeicherte UTF-16-Rohdaten, unabhängig von Koordinaten der Bearbeitungs-API.
Ressourcenreferenzen bleiben wörtliche Daten und gewähren keinen Datei-/Netzzugriff.

## Revision 6: stored fields / Gespeicherte Felder

**English.** `PluginFieldModelExport.Request` wraps the unchanged revision 5 source
and adds ordered field descriptors referencing its text runs. Sign
`"minimumApiRevision": 6`, request `content.fields` and `content.model` as well as
`file.export` and `document.read`, and implement the new default callback
`Plugin.exportFieldModel`. The new `file.model.fields` route leaves all older
record descriptors, callbacks and messages unchanged. Unsupported implementations
fail as unavailable; old plugins never receive field descriptors implicitly.

**Deutsch.** `PluginFieldModelExport.Request` umschließt die unveränderte Quelle
ab Revision 5 und ergänzt geordnete Feldbeschreibungen mit Referenzen auf deren
Textbereiche. Erforderlich sind die signierte Angabe `"minimumApiRevision": 6`,
`content.fields`, `content.model`, `file.export` und `document.read` sowie die
Implementierung des neuen Standard-Callbacks `Plugin.exportFieldModel`.
Die neue Route `file.model.fields` erhält alle früheren Record-Deskriptoren,
Callbacks und Nachrichten. Fehlende Implementierungen melden Nichtverfügbarkeit;
ältere Plugins erhalten keine impliziten Feldbeschreibungen.

## Revision 7: image resource exports / Bildressourcenexport

**English.** `PluginResources`, `Plugin.exportResources` and
`PluginContext.readExportResource` are additive. Existing implementations inherit
explicitly unavailable defaults. The old model and field records and callback
meanings remain unchanged. The new signed `content.resources` grant requires
minimum revision 7 plus `content.model` and `content.fields`; actual export also
requires `file.export`, `document.read` and matching host consent. Byte ranges use
export-scoped tokens. Old data-only callbacks cannot call the resource service.
See [resource limits and host supply](PLUGINS.md#revision-7-export-image-resources--bildressourcen-beim-export).

**Deutsch.** `PluginResources`, `Plugin.exportResources` und
`PluginContext.readExportResource` sind additive Verträge mit ausdrücklich nicht
verfügbaren Standardmethoden. Bestehende Modell-/Feldobjekte und Callbacks bleiben
unverändert. Das signierte Recht `content.resources` benötigt Mindestvertragsrevision
7 sowie `content.model` und `content.fields`; beim Export sind außerdem `file.export`,
`document.read` und passende Host-Zustimmung erforderlich. Bytebereiche sind über
Kennungen an den Export gebunden. Ältere reine Daten-Callbacks erhalten keinen
Zugriff auf den Ressourcendienst. Grenzen und Host-Bereitstellung stehen in der
[Plugin-Dokumentation](PLUGINS.md#revision-7-export-image-resources--bildressourcen-beim-export).

## Additive revision 8 / Additive Revision 8

**English.** `PluginStreamExport`, default `Plugin.exportStream` and default
`PluginContext.writeExportChunk` add bounded binary output without changing
revision 7 source resources or older callbacks. Declare signed minimum revision
8 and `file.stream` plus all resource-export grants. Old implementations inherit
an unavailable callback/service. Hosts below revision 8 reject the package before
activation. The frozen API baseline must not be regenerated for this addition.

**Deutsch.** `PluginStreamExport`, die Standardmethode `Plugin.exportStream` und
`PluginContext.writeExportChunk` ergänzen begrenzte Binärausgabe. Ressourcenquelle
ab Revision 7 und ältere Callbacks bleiben gleich. Signierte Mindestrevision 8,
`file.stream` und sämtliche Ressourcenexportrechte sind erforderlich. Alte
Implementierungen erben einen nicht verfügbaren Callback/Dienst. Hosts unter
Revision 8 verweigern das Paket vor der Aktivierung. Die eingefrorene
API-Basis darf für diese Ergänzung nicht neu erzeugt werden.

## Revision 9 / Caret reads / Cursorposition

`PluginContext.readDocumentCaret(documentId)` returns the document ID, revision
and current caret in exported UTF-16 coordinates. The separately granted
`document.caret.read` permission requires signed minimum revision 9. The service
is scoped to the active document command and supports read-only documents.
The repository's signed sandbox fixture verifies insertion after an emoji using
this service without a `document.read` grant, followed by native undo.

`PluginContext.readDocumentCaret(documentId)` liefert Dokument-ID, Revision und
Cursorposition in exportierten UTF-16-Koordinaten. Das getrennte Recht
`document.caret.read` verlangt die signierte Mindestrevision 9. Der Dienst gilt
für das aktive Befehlsdokument und unterstützt schreibgeschützte Dokumente.
Das signierte Sandbox-Testplugin des Repositorys prüft damit das Einfügen nach
einem Emoji ohne `document.read`-Recht und anschließendes natives Undo.

## V2 revision 13 / V2-Revision 13

With the required `commands` permission, the signed manifest may declare
`"preferredShortcuts":{"inspect":"Shortcut+Shift+1"}`. Each key must name a
registered command. The host resolves conflicts and dispatches the command
in the active editor window. The user can override, remove or restore bindings
in Commands and shortcuts. Reserved and existing editor bindings take priority.
Conflicting plugin proposals require a personal assignment.

Mit der erforderlichen Berechtigung `commands` kann das signierte Manifest
`"preferredShortcuts":{"inspect":"Shortcut+Shift+1"}` enthalten. Jeder Schlüssel
bezeichnet einen registrierten Befehl. Der Host löst Konflikte und führt den
Befehl im aktiven Editorfenster aus. Unter Befehle und Tastenkürzel können
Benutzer Belegungen ändern, entfernen und zurücksetzen. Reservierte und
bestehende Editorbelegungen haben Vorrang. Bei konkurrierenden Vorschlägen
ist eine persönliche Zuweisung erforderlich.
