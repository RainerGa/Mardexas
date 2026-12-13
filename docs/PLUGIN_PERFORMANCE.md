# Plugin performance acceptance / Plugin-Performance-Abnahme

## English

`EditorWindow` opts into `RichTextArea.enableViewportLayout()` for its scrollable
editor. Ordinary text rows reuse their JavaFX text nodes. Tables, links, images,
background highlights and presentation overlays use the full rendering path.
Reading or observing the total height enables whole-document measurement again.
Explicit paragraph measurements for page layout remain available. Edit commands
use indexed offsets to map the caret and selection to exported UTF-16 positions
and read the clipboard once per menu refresh.
Formatting a full selection reuses the document's style runs when the buffer
and revision match. Partial selections still use the selected buffer range.
When a command changes the selection several times, viewport rows draw the
final selection after the command completes.

Build the pinned submodule with the editor. Its viewport API belongs to the
`3.7-RG-SNAPSHOT` development build. Install the reactor dependencies locally
before resolving the standalone editor classpath.

The text-area buffer indexes cumulative unit boundaries for range lookups. List
mutations, including iterator and sublist changes, invalidate the affected suffix.
Custom unit implementations and units wrapping mutable emoji metadata retain
linear lookup because their extent may change independently of the list.
This optimization does not establish plugin performance
acceptance; the complete measurement below remains required.

Paragraph height measurements survive position-only shifts after text insertion
without paragraph breaks and deletion within one paragraph. Changed paragraphs,
paragraph boundaries, styles, width changes, images and buffer replacement still
invalidate the relevant measurements. This avoids measuring unchanged following
paragraphs again on each keystroke. The reference and candidate use the same
text-area dependency; this optimization does not change the acceptance limits.

Paragraph list changes publish all updated coordinates together, avoiding an
individual list/focus notification for every shifted paragraph. Editing and
undo retain their usual behavior.

Literal input rules index their final UTF-16 unit. Keystrokes that cannot complete
any trigger pass directly to the built-in handler without reading document text.
Replacing the rules replaces this index as well; multi-character and supplementary
Unicode input retain the same literal expansion behavior. The window reuses its
existing editor row for diagnostics and adds the bottom dock wrapper only when a
bottom tool first becomes visible. Empty plugin contributions therefore avoid
additional layout ancestry around the editor and status bar.

Linux plugin JVMs use idle CPU scheduling (`SCHED_IDLE`), nice level 19 and
cgroup CPU weight 1. Their 20% CPU
quota uses a period of at most 5 ms to limit individual bursts. Mandatory startup
checks and seccomp prevent plugins from changing that scheduling policy. The
host diagnostic margin installs viewport, caret and pulse observers only while
diagnostic markers exist, and releases them when the last marker is removed.
Neither change replaces the full acceptance measurement or proves zero overhead.

The acceptance harness runs a real `EditorWindow` with a formatted document,
committed typed input, formatting transactions and page navigation. Enabled modes
activate a signed Java fixture in the installed OS sandbox. The overload fixture
runs until its deadline; the harness rejects a measurement if the overload ends
before the workload finishes. Declarative input rules and document events are
active in both enabled modes.

Use JDK 25 and the applicable sandbox prerequisites described in [PLUGINS.md](PLUGINS.md)
and [platform isolation](PLUGIN_PLATFORM_SANDBOXES.md).
Compile main and test sources, prepare a dependency classpath and choose an exact
Git commit from before the plugin implementation as the reference:

```sh
mvn -pl editor -am -Pfork-tests -DskipTests -Djacoco.skip=true install
mvn -f editor/pom.xml dependency:build-classpath \
  -Dmdep.outputFile=target/benchmark-classpath.txt -Dmdep.includeScope=test
python3 scripts/prepare-plugin-baseline.py \
  --revision "$REFERENCE_COMMIT" --javac "$JAVA_HOME/bin/javac" \
  --classpath-file editor/target/benchmark-classpath.txt --output /tmp/plugin-reference
python3 scripts/benchmark-plugins.py \
  --java "$JAVA_HOME/bin/java" \
  --baseline-classes /tmp/plugin-reference/classes \
  --current-classes editor/target/classes --test-classes editor/target/test-classes \
  --sdk-classes plugin-sdk/target/classes --runtime-classes plugin-runtime/target/classes \
  --classpath-file editor/target/benchmark-classpath.txt \
  --baseline-revision "$REFERENCE_COMMIT" --output /tmp/plugin-performance --pairs 5
```

Output directories must be new. Run serially without concurrent builds or other
benchmarks. Each GUI JVM uses a 64 MiB initial heap, 768 MiB maximum heap,
128 MiB maximum direct-buffer memory and two visible processors, with its own
JavaFX native-library cache, preferences and configuration directory. Source
fingerprints include the text-area implementation as well as editor, SDK and
runtime sources. Use the same explicit text-area dependency for reference and
candidate; changes to that shared dependency are outside the plugin-overhead
comparison. Each of at least five groups starts four fresh JVMs: the original
editor, the changed editor with plugins disabled, with a running plugin and with
an overloaded plugin. The script alternates reference placement and rotates the
other modes. Each process checks its document and records 100 input, 24 formatting
and 60 page-navigation samples after input warmup. Layout timings include event
queue admission and completion through a subsequent layout pulse. The additional
FX metric measures synchronous input dispatch. Raw CSV files, process logs,
reference revision, current source hash and paired results are retained.

For each process and metric, the script uses the nearest-rank p95. The acceptance
statistic is the median of the five paired p95 ratios: at most 1.03 disabled and
1.05 enabled or overloaded. The median paired difference in input-dispatch p95
must be at most 0.5 ms. All individual paired values remain in `gates.json`.
Incomplete, duplicate, nonfinite or negative samples invalidate the run. Failed
gates produce a nonzero exit status; thresholds must not be changed to fit results.

The harness uses headless JavaFX with software rendering and selects the installed
Windows or Linux sandbox. The platform workflow runs the same five groups
on Windows when `feature/java-plugin-api` / `feature/plugin-enhancement-v2-publication` is pushed or the workflow is started manually. Collected Linux results do not validate Windows, another renderer or
all document sizes. They also do not
replace security review, packaging tests or interactive testing on target systems.

## Deutsch

`EditorWindow` aktiviert `RichTextArea.enableViewportLayout()` für die scrollbare
Editoransicht. Einfache Textzeilen verwenden ihre JavaFX-Textknoten erneut.
Bei Tabellen, Links, Bildern, farbigen Hintergründen und Einblendungen bleibt
der vollständige Zeichenpfad aktiv. Wer die Gesamthöhe abfragt oder beobachtet,
aktiviert damit wieder die Messung des gesamten Dokuments. Das Seitenlayout
kann weiterhin einzelne Absätze messen. Bearbeitungsbefehle ermitteln die
exportierten UTF-16-Positionen von Cursor und Auswahl über einen Index und
lesen die Zwischenablage einmal pro Menüaktualisierung.
Bei einer vollständigen Auswahl nutzt die Formatierung die vorhandenen Stildaten,
wenn Puffer und Revision übereinstimmen. Bei einer Teilauswahl liest sie weiter
den gewählten Bereich. Ändert ein Befehl die Auswahl mehrfach, zeichnen die
sichtbaren Zeilen nach dem Befehl die endgültige Auswahl.

Das im Repository festgelegte Untermodul muss zusammen mit dem Editor gebaut
werden. Die neue API gehört zum Entwicklungsstand `3.7-RG-SNAPSHOT`. Vor der
separaten Ermittlung des Editor-Klassenpfads installiert Maven die Abhängigkeiten
aus dem gemeinsamen Build lokal.

Der Textfeldpuffer indiziert die kumulierten Einheitengrenzen für Bereichssuchen.
Listenänderungen, auch über Iteratoren und Unterlisten, invalidieren den betroffenen
Indexabschnitt. Benutzerdefinierte Einheiten und Einheiten mit veränderlichen
Emoji-Metadaten behalten die lineare Suche, weil sich ihre Ausdehnung unabhängig
von der Liste ändern kann. Diese Optimierung belegt noch
keine Plugin-Performance-Abnahme; die vollständige Messung bleibt erforderlich.

Absatzhöhen bleiben bei reinen Positionsverschiebungen durch Einfügungen ohne
Absatzwechsel und Löschungen innerhalb eines Absatzes im Cache. Geänderte
Absätze, Absatzgrenzen, Stile, Breitenänderungen, Bilder und Pufferwechsel
invalidieren weiterhin die betroffenen Messwerte. Unveränderte Folgeabsätze
müssen dadurch nicht bei jedem Tastendruck neu vermessen werden. Referenz und
Kandidat verwenden dieselbe Textkontroll-Abhängigkeit; die Abnahmegrenzen
bleiben unverändert.

Die Absatzliste meldet alle aktualisierten Koordinaten gemeinsam. Damit entfallen
einzelne Listen- und Fokusmeldungen für jeden verschobenen Absatz. Bearbeitung
und Rückgängig-Funktion behalten ihr gewohntes Verhalten.

Literale Eingaberegeln indizieren ihre letzte UTF-16-Einheit. Eingaben, die keinen
Trigger vervollständigen können, gehen ohne Lesen des Dokumenttexts direkt an den
vorhandenen Handler. Beim Austausch der Regeln wird auch der Index ersetzt;
mehrteilige Eingaben und zusätzliche Unicode-Ebenen behalten ihre Expansion.
Das Fenster nutzt seine vorhandene Editorzeile für Diagnosemarkierungen und
fügt den Container für das untere Dock erst beim ersten sichtbaren Werkzeug ein.
Leere Plugin-Beiträge verursachen dadurch keine zusätzlichen Layout-Vorfahren
um Editor und Statusleiste.

Linux-Plugin-JVMs verwenden Idle-CPU-Scheduling (`SCHED_IDLE`), Nice-Wert 19
und cgroup-CPU-Gewicht 1. Ihre CPU-Quote
von 20 % verwendet eine Periode von höchstens 5 ms, um einzelne Lastspitzen zu
begrenzen. Verbindliche Startprüfungen und seccomp verhindern Änderungen dieser
Scheduling-Regeln durch Plugins. Die Diagnoseleiste beobachtet Ansichtsbereich,
Cursor und Layoutpulse nur, solange Diagnosemarkierungen existieren; beim Entfernen
der letzten Markierung gibt sie diese Beobachter frei. Beide Änderungen ersetzen
weder die vollständige Abnahmemessung noch belegen sie einen Mehraufwand von null.

Das Abnahmeprogramm betreibt ein echtes `EditorWindow` mit formatiertem Dokument,
Texteingaben, Formatierungstransaktionen und Seitennavigation. Die aktivierten
Modi starten ein signiertes Java-Testplugin in der installierten Betriebssystem-Sandbox. Der
Überlastfall läuft bis zu seiner Frist; endet die Überlast vor dem Arbeitsablauf,
ist die Messung ungültig. Deklarative Eingaberegeln und Dokumentereignisse sind
in beiden aktivierten Modi eingeschaltet.

Erforderlich sind JDK 25 und die jeweiligen Sandbox-Voraussetzungen aus
[PLUGINS.md](PLUGINS.md) und [Plattformisolation](PLUGIN_PLATFORM_SANDBOXES.md). Die Befehle oben kompilieren Haupt- und Testquellen,
bereiten den Abhängigkeitsklassenpfad vor und verwenden einen exakten Git-Commit
vor der Plugin-Implementierung als Referenz. Die Ausgabeordner müssen neu sein.

Die Messung läuft seriell ohne gleichzeitige Builds oder weitere Benchmarks.
Jede GUI-JVM verwendet 64 MiB Anfangsheap, höchstens 768 MiB Java-Heap,
128 MiB direkten Pufferspeicher und zwei sichtbare Prozessoren sowie eigene
Verzeichnisse für JavaFX-Bibliotheken, Einstellungen und Konfiguration. Der
Quellenhash umfasst auch die Textfeldimplementierung neben Editor, SDK und
Runtime. Referenz und Kandidat verwenden dieselbe ausdrücklich gewählte
Textfeldabhängigkeit; Änderungen dieser gemeinsamen Abhängigkeit liegen
außerhalb des Vergleichs des Plugin-Mehraufwands.
Jede der mindestens fünf Gruppen startet vier neue JVMs: ursprünglicher Editor,
geänderter Editor mit deaktivierten Plugins, mit laufendem Plugin und mit
überlastetem Plugin. Die Referenzposition wechselt; die übrigen Modi rotieren.
Nach dem Aufwärmen der Eingabe prüft jeder Prozess sein Dokument und erfasst
100 Eingabe-, 24 Formatierungs- und 60 Seitennavigationswerte. Layoutzeiten
umfassen den Eintritt in die Ereigniswarteschlange bis zum Abschluss eines
nachfolgenden Layoutpulses. Die zusätzliche FX-Metrik misst die synchrone
Eingabeverarbeitung. CSV-Rohdaten, Prozessprotokolle, Referenzrevision, Hash der
aktuellen Quellen und gepaarte Ergebnisse bleiben erhalten.

Pro Prozess und Metrik gilt das p95 nach dem Nächstrangverfahren. Abnahmewert ist
der Median der fünf gepaarten p95-Verhältnisse: höchstens 1,03 bei deaktivierten
und 1,05 bei aktivierten oder überlasteten Plugins. Der Median der gepaarten
p95-Differenzen der Eingabeverarbeitung darf höchstens 0,5 ms betragen. Alle
Einzelverhältnisse stehen in `gates.json`. Unvollständige, doppelte, nicht endliche
oder negative Werte machen die Messung ungültig. Verletzte Grenzen führen zu
einem Fehlerstatus; Grenzen dürfen nicht an Ergebnisse angepasst werden.

Das Programm verwendet JavaFX ohne Bildschirm und mit Software-Rendering und
wählt das installierte Windows-/Linux-Backend. Die jeweils erhobenen Ergebnisse
gelten für die geprüfte Plattform, Rendering-Konfiguration und Dokumentgröße.
Sie ersetzen keine Sicherheitsprüfung, Pakettests oder
interaktiven Tests auf den Zielsystemen.

Der Abnahmeprozess wählt nun das installierte Windows-/Linux-Backend; der
Plattform-Workflow führt dieselben fünf Gruppen unter Windows bei Pushes auf
`feature/java-plugin-api` / `feature/plugin-enhancement-v2-publication` oder auf manuellen Aufruf aus. Java-Tempordner
und Javac-Argumentdateien berücksichtigen Windows-Pfade. Die bislang unter Linux
erhobenen Ergebnisse gelten weiterhin ausschließlich für diese Linux-Konfiguration.
