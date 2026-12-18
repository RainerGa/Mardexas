# Extension coverage / Erweiterungsabdeckung

## English

This matrix distinguishes the current experimental API from the intended complete
extension system. A row marked **pending** is a required implementation or
acceptance task. Access to text editing does not implicitly provide access to file
operations, printing, network services or host commands. Those services need
separate bounded contracts and explicit permission checks. The stable built-in
command catalog is [COMMANDS.md](COMMANDS.md); plugin commands use their own
verified namespace and do not currently invoke arbitrary built-in commands.

| Area | Current implementation | Remaining work |
| --- | --- | --- |
| Java SDK and encoding | Java 25, immutable contracts, UTF-8 transport, UTF-16 positions, signed minimum contract revision, frozen API surface and isolated baseline binary migration | Re-run compatibility gates for every contract change; platform acceptance below |
| Package identity | Signed offline `.mpx`, strict local/central ZIP agreement, bounded manifest/expansion, adversarial archive corpus, atomic installation and activation recheck | Independent security review (see production security) |
| Administrator control | Protected Linux/Windows policy with precedence over personal grants bound to plugin ID, key, permissions and exact package digest, allow/block, installation/update restriction, key revocation and metadata-only audit | Windows policy operational acceptance and security review |
| Execution | Separate JVM per plugin; Linux namespaces/seccomp/cgroups, experimental Windows LPAC/Job and Flatpak host-mediated isolation | Windows/Flatpak target-system acceptance and independent review; see [platform isolation](PLUGIN_PLATFORM_SANDBOXES.md) |
| Broker admission | Global four-process bound, shared activation for up to 64 revocable documents per registry/plugin, bounded workers/queue, single operation, deadlines, cancellation, document-local pause/resume, late-completion revocation checks and four-caller/64-scope churn regression | Broader GUI/platform multi-editor stress coverage |
| Main editor text | Scoped snapshots/ranges capped before serialization, revision checks, atomic edits, undo, read-only checks, Unicode and atomic-object boundaries | Extended large-document and multi-host acceptance |
| Inline formatting | Bold, italic, underline, strike, installed font family, bounded size, nine weights, hex colors and code-language metadata in one undo transaction | Additional typed external-navigation operations |
| Paragraphs and structure | Typed revision-bound paragraph/list/heading/layout changes, paginated structure queries and bounded typed rich-cell table insert/replace/remove with one undo step | Broader empty-paragraph and embedded-object cell acceptance |
| Images and embedded objects | Independently granted link edits, bounded raw-RGBA image insert/replace/remove, literal atomic mention/tag insert/replace/remove, paginated image/block/link metadata, native undo and atomic boundaries | Larger image assets and embedded objects inside table cells |
| UI commands | Host-rendered menu, actual editor context menu, toolbar, ribbon and palette; typed, independently granted undo/redo, selection and reveal | Remaining typed host commands with individual grants |
| Input rules | Host-evaluated bounded literal rules; no plugin IPC on key dispatch | Additional declarative rules only after resource analysis |
| Diagnostics and views | Revision-bound diagnostics, literal-text host sidebar, virtualized severity/count margin markers and user-initiated atomic range navigation with stale-view invalidation | Broader platform/accessibility acceptance |
| Lifecycle | Coalesced opened/changed/successfully-saved metadata including native typing, formatting and undo/redo; skin/buffer tracking, pause/resume, disposable registrations | Additional lifecycle phases with explicit cancellation semantics |
| Settings | Bounded ID/key-scoped persistence, revision conflicts, per-instance write throttling, document-specific consent, declarative schema and host settings UI | Broader schema-upgrade and multi-host acceptance |
| Markdown and preview | Revision 3 typed asynchronous data providers plus revision 4 paragraph/image/table output, independent grants, deterministic priority/fallback, revision-bound replacement with undo and read-only host previews | Broader platform acceptance |
| Import and export | Revision 2 UTF-8 text, revision 4 binary import/rich output and Markdown-to-binary export, revision 5 bounded stored-model binary export, revision 6 literal built-in field configuration and revision 7 bounded inline/host-supplied image resource input and revision 8 bounded chunked binary output, attributed format choice, separate grants, bounded/atomic host I/O and revision-bound append with undo | Automatic external resource loading, larger source-model streaming, custom field contracts and broader platform acceptance |
| Printing | Revision 3 bounded print copies plus revision 4 rich output through the normal host printer dialog, without replacing the document | Physical printer and target-platform acceptance |
| Embedding | Explicit opt-in for bare editor, pane and window, shared document registrations; existing constructors remain opt-out; executable three-host example with real Linux sandbox acceptance, read-only consent, file/preview providers and independent host closure | Additional target-platform and embedding-framework acceptance |
| Packaged runner | Linux FAT-JAR, linked runtime and native broker installation probes exercise the actual sandbox, edits, all three renderers, text/binary file conversion, rich paragraph/image/table output, revision 5 model metadata and revision 6 stored-field configuration and revision 7 host-supplied image resources and revision 8 binary output transferred in bounded chunks (300,001-byte input and output above 300,001 bytes in installation probes); linked images retain Java and three trusted runner JARs; Native Image has a fixed adjacent Java companion with incomplete-installation rejection; internal range requests work across module boundaries | Release-runner and other target-platform runner acceptance |
| Workspace and services | API v2 revision 2: bounded host command allowlist, window document inspection/result tabs, explicit descriptor-relative file roots, rich renderers/interactive preview and broker HTTP/peer IPC; see [contracts and limits](PLUGIN_V2_WORKSPACE_SERVICES.md) | Windows/Flatpak backends implemented; target-platform acceptance and independent review remain open |
| Performance | Reproducible five-group, four-mode full-window harness and fixed p95/FX gates | Repeat on the feature-complete candidate and target platforms |
| Production security | Fail-closed behavior and adversarial runtime tests | Independent security review and closure of findings |

The [Linux host acceptance](PLUGIN_HOST_ACCEPTANCE.md) additionally covers complete range reads of documents exceeding one million UTF-16 units, eight successive shown host replacements, granted edits with native undo, read-only denial, and signed settings-schema upgrades and downgrades with document-local consent. Broader document shapes and other platforms remain pending.

The measured performance procedure is [PLUGIN_PERFORMANCE.md](PLUGIN_PERFORMANCE.md).
The security model and current limits are [PLUGINS.md](PLUGINS.md).
Passing a subset of tests does not make pending rows complete. There is no claim
of Visual Studio binary compatibility, absolute safety or zero overhead.

## Deutsch

Diese Matrix trennt die aktuelle experimentelle API vom angestrebten vollständigen
Erweiterungssystem. **Ausstehende** Einträge bleiben verpflichtende Implementierungs-
oder Abnahmeaufgaben. Textbearbeitung gewährt nicht automatisch Dateioperationen,
Druck, Netzwerkdienste oder Host-Befehle. Dafür sind eigene begrenzte Verträge und
ausdrückliche Berechtigungsprüfungen erforderlich. Der stabile Katalog eingebauter
Befehle steht in [COMMANDS.md](COMMANDS.md). Plugin-Befehle verwenden einen eigenen
verifizierten Namensraum; beliebige eingebaute Befehle sind derzeit nicht aufrufbar.

| Bereich | Aktueller Stand | Ausstehende Arbeiten |
| --- | --- | --- |
| Java-SDK und Kodierung | Java 25, unveränderliche Verträge, UTF-8-Transport, UTF-16-Positionen, signierte Mindestvertragsrevision, eingefrorene API-Oberfläche und isolierte binäre Basismigration | Kompatibilitätsprüfungen bei jeder Vertragsänderung; Plattformabnahme siehe unten |
| Paketidentität | Signierte Offline-Pakete `.mpx`, strikter Abgleich lokaler/zentraler ZIP-Einträge, begrenztes Manifest/Entpacken, Korpus manipulierter Archive, atomare Installation und erneute Aktivierungsprüfung | Unabhängige Sicherheitsprüfung (siehe produktive Sicherheit) |
| Administration | Geschützte Linux-/Windows-Richtlinie mit Vorrang vor persönlichen Freigaben je Plugin-ID, Schlüssel, Rechten und Paketprüfwert, Zulassen/Sperren, Installations-/Updatesperre, Schlüsselentzug und Audit nur mit Metadaten | Windows-Policy-Betriebsprüfung |
| Ausführung | Eigene JVM je Plugin; Linux-Namensräume/seccomp/cgroups, experimentelle Windows-LPAC/Job- und hostvermittelte Flatpak-Isolation | Windows-/Flatpak-Zielsystemabnahme und unabhängiges Review; siehe [Plattformdokumentation](PLUGIN_PLATFORM_SANDBOXES.md) |
| Broker-Zulassung | Global höchstens vier Plugin-Prozesse, gemeinsame Aktivierung für bis zu 64 widerrufbare Dokumente je Registry/Plugin, begrenzte Worker/Warteschlange, eine Operation, Fristen, Abbruch, dokumentbezogenes Pausieren/Fortsetzen, Widerrufsprüfung später Ergebnisse und Regression mit vier Aufrufern/64 wechselnden Bereichen | Breitere GUI-/Plattform-Stresstests mit mehreren Editoren |
| Haupttextfeld | Vor Serialisierung begrenzte Dokument-Snapshots/Bereiche, Revisionsprüfung, atomare Änderungen, Undo, Schreibschutz, Unicode- und Objektgrenzen | Erweiterte Abnahme großer Dokumente und mehrerer Hosts |
| Zeichenformatierung | Fett, Kursiv, Unterstrichen, Durchgestrichen, installierte Schriftfamilie, begrenzte Größe, neun Gewichte, Hex-Farben und Code-Sprachmetadaten in einer Undo-Transaktion | Weitere typisierte Operationen zur externen Navigation |
| Absätze und Struktur | Typisierte revisionsgebundene Absatz-/Listen-/Überschriften-/Layoutänderungen, seitenweise Strukturabfragen und begrenzte typisierte Operationen mit formatierten Tabellenzellen und einem Undo-Schritt | Breitere Abnahme leerer Absätze und eingebetteter Zellobjekte |
| Bilder und eingebettete Objekte | Getrennt freigegebene Linkänderungen, begrenztes Einfügen/Ersetzen/Entfernen von RGBA-Bildern und wörtlichen atomaren Erwähnungen/Tags, seitenweise Bild-/Block-/Linkmetadaten, natives Undo und Objektgrenzen | Größere Bildressourcen und eingebettete Objekte in Tabellenzellen |
| UI-Befehle | Vom Host erzeugtes Menü, echtes Editor-Kontextmenü, Toolbar, Ribbon und Palette; typisiertes, getrennt freigegebenes Undo/Redo, Auswahl und Scrollen | Weitere typisierte Host-Befehle mit eigenen Rechten |
| Eingaberegeln | Begrenzte wörtliche Regeln im Host; kein Plugin-IPC bei Tasteneingaben | Weitere deklarative Regeln erst nach Ressourcenanalyse |
| Diagnosen und Ansichten | Revisionsgebundene Diagnosen, Klartext-Seitenbereich, virtualisierte Randmarkierungen mit Schwere/Anzahl und benutzergesteuerte atomare Navigation mit Entkräftung alter Ansichten | Breitere Plattform-/Barrierefreiheitsabnahme |
| Lebenszyklus | Zusammengefasste Metadaten für Öffnen/Ändern/erfolgreiches Speichern einschließlich nativer Eingabe, Formatierung und Undo/Redo; Skin-/Pufferbeobachtung, Pause/Fortsetzen und entfernbare Registrierungen | Weitere Phasen mit ausdrücklicher Abbruchsemantik |
| Einstellungen | Begrenzte Persistenz je ID/Schlüssel, Revisionskonflikte, Schreibratenlimit je Instanz, dokumentbezogene Zustimmung, deklaratives Schema und Host-Einstellungsoberfläche | Breitere Schema-Upgrade- und Mehrhost-Abnahme |
| Markdown und Vorschau | Typisierte asynchrone Datenprovider ab Revision 3 und Absatz-/Bild-/Tabellenausgabe ab Revision 4, eigene Rechte, deterministische Priorität/Fallback, revisionsgebundenes Ersetzen mit Undo und schreibgeschützte Host-Vorschau | Breitere Plattformabnahme |
| Import und Export | UTF-8-Textprovider ab Revision 2, Binärimport/Rich-Text-Ausgabe und Markdown-zu-Binärexport ab Revision 4 sowie begrenzter Binärexport des gespeicherten Modells ab Revision 5 sowie wörtliche eingebaute Feldkonfiguration ab Revision 6 und begrenzte Inline-/Host-Bilddaten ab Revision 7 und begrenzte blockweise Binärausgabe ab Revision 8, zugeordnete Formatauswahl, getrennte Rechte, begrenzte/atomare Host-Dateioperationen und revisionsgebundenes Anhängen mit Undo | Automatisches Laden externer Ressourcen, größere Quellmodellströme, Verträge für benutzerdefinierte Felder und breitere Plattformabnahme |
| Druck | Begrenzte reine Druckdaten ab Revision 3 und Rich-Text-Ausgabe ab Revision 4 über den normalen Host-Druckdialog, ohne das Dokument zu ersetzen | Abnahme physischer Drucker und Zielplattformen |
| Einbettung | Ausdrückliche Aktivierung für Textfeld, Pane und Fenster, gemeinsame Dokumentregistrierungen; bestehende Konstruktoren bleiben deaktiviert; ausführbares Beispiel mit drei Hosts und echter Linux-Sandbox-Abnahme, Schreibschutzrechten, Datei-/Vorschauprovidern und unabhängigem Schließen der Hosts | Weitere Zielplattform- und Einbettungsframework-Abnahme |
| Paketierter Runner | Installationsproben für Linux-FAT-JAR, verknüpfte Laufzeit und nativen Broker prüfen echte Sandbox, Änderungen, alle drei Renderer, Text-/Binärdatei-Konvertierung, Rich-Text-Ausgabe mit Absätzen/Bildern/Tabellen, Modellmetadaten ab Revision 5 und gespeicherte Feldkonfiguration ab Revision 6 und vom Host bereitgestellte Bildressourcen ab Revision 7 sowie Binärausgabe ab Revision 8 in begrenzten Blöcken (Installationsproben mit 300.001 Eingabebytes und über 300.001 Ausgabebytes); verknüpfte Abbilder enthalten Java und drei vertrauenswürdige Runner-JARs; Native Image besitzt eine feste benachbarte Java-Begleitlaufzeit und verweigert unvollständige Installationen; interne Bereichsabfragen funktionieren über Modulgrenzen | Runner-Abnahme auf Release-Runnern und weiteren Zielplattformen |
| Workspace und Dienste | API v2 Revision 2: begrenzte Host-Befehls-Allowlist, Fensterdokumente/Ergebnistabs, explizite deskriptorrelative Dateiwurzeln, reichhaltige Renderer/interaktive Vorschau und Broker-HTTP/Peer-IPC; siehe [Verträge und Grenzen](PLUGIN_V2_WORKSPACE_SERVICES.md) | Windows-/Flatpak-Backends implementiert; Zielplattformabnahme und unabhängiges Review bleiben offen |
| Performance | Reproduzierbares Vollfenster-Messprogramm mit fünf Gruppen, vier Modi und festen p95-/FX-Grenzen | Wiederholung am vollständigen Kandidaten und auf Zielplattformen |
| Produktive Sicherheit | Geschlossenes Fehlerverhalten und gegnerische Runtime-Tests | Unabhängige Sicherheitsprüfung und Behebung ihrer Befunde |

Die [Linux-Hostabnahme](PLUGIN_HOST_ACCEPTANCE.md) umfasst zusätzlich vollständige Bereichslesungen von Dokumenten über einer Million UTF-16-Codeeinheiten, acht aufeinanderfolgende sichtbare Hostwechsel, erlaubte Änderungen mit nativem Undo, verweigerte Schreibzugriffe sowie signierte Einstellungsschema-Upgrades und Downgrades mit dokumentbezogenen Rechten. Weitere Dokumentformen und Plattformen bleiben ausstehend.

Das Messverfahren steht in [PLUGIN_PERFORMANCE.md](PLUGIN_PERFORMANCE.md),
Sicherheitsmodell und aktuelle Grenzen in [PLUGINS.md](PLUGINS.md). Bestandene
Teilprüfungen schließen ausstehende Zeilen nicht ab. Es gibt keine Zusage zur
Visual-Studio-Binärkompatibilität, absoluter Sicherheit oder völliger Lastfreiheit.
