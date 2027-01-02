# Entwicklung unter Linux

Dieses Dokument beschreibt einen vollständigen Entwicklungs-Checkout von
**Mardexas / RichMarkDownEditor**, auch auf einem neuen Rechner. Das öffentliche
Hauptrepository ist <https://github.com/RainerGa/Mardexas>. Zum Projekt gehört
der in `.gitmodules` eingetragene RichTextArea-Fork als eigenes Git-Repository.
Ein GitHub-Download als ZIP ersetzt keinen rekursiven Git-Checkout.

## Voraussetzungen

- Linux mit Bash und Git; Internetzugriff auf GitHub.
- Für Build, Tests und IDE: **JDK 25**, inklusive `javac`, sowie Maven 3.8+.
  `JAVA_HOME` auf das JDK setzen und `$JAVA_HOME/bin` im `PATH` voranstellen.
  Neuere Java-Hauptversionen sind für diesen Ablauf nicht freigegeben: Sie
  können insbesondere mit der verwendeten JaCoCo-Version inkompatibel sein.
- Für den erstmaligen Build: Zugriff auf die in den POMs konfigurierten
  Maven-Repositories. Maven lädt JavaFX und weitere Bibliotheken selbst.
- Zum Start der Oberfläche: grafische Linux-Sitzung mit den für JavaFX nötigen
  GTK-Bibliotheken und installierten Schriftarten. Headless-Tests ersetzen
  keinen Test der Oberfläche auf dem jeweiligen Rechner.
- Optional: VS Code mit Java-Unterstützung oder Eclipse/IntelliJ mit Maven-Import.
  Python 3 wird nur für die zusätzlichen Skript-Tests benötigt.

GraalVM, native-image, Flatpak und Installer-Werkzeuge sind für die normale
Weiterentwicklung nicht erforderlich; siehe [PACKAGING.md](PACKAGING.md).

## Ein Skript vorab herunterladen und alles auschecken

Nach Veröffentlichung des Skripts im Standardbranch:

```bash
curl --fail --location --output checkout-linux.sh \
  https://raw.githubusercontent.com/RainerGa/Mardexas/main/scripts/checkout-linux.sh
# Heruntergeladenes Skript vor dem Ausführen ansehen.
bash checkout-linux.sh --help
bash checkout-linux.sh --verify "$HOME/Projekte/Mardexas"
cd "$HOME/Projekte/Mardexas"
```

`--verify` führt nach dem Checkout `mvn verify` einschließlich Tests aus.
Die Build-Ausgaben liegen pro Modul unter `target/checkout-verification`,
getrennt von den üblichen IDE-Ausgaben. Ohne `--verify` reichen Bash und Git;
JDK und Maven lassen sich anschließend einrichten. Das Skript installiert keine
Systempakete und überschreibt keine vorhandenen Verzeichnisse. Bei einem Fehler
bleibt ein eventuell angelegter Checkout zur Untersuchung erhalten.

**Veröffentlichung:** Ein Checkout enthält ausschließlich bereits gepushte
Commits. Solange dieses Skript nur lokal vorliegt, kann es als einzelne Datei
auf den neuen Rechner kopiert und dort mit `bash checkout-linux.sh ...`
ausgeführt werden. Der Download oben funktioniert erst, wenn die Datei auf
GitHub im angegebenen Branch veröffentlicht ist. Ein lokaler Entwicklungsbranch
muss ebenfalls zuerst gepusht werden, bevor er auf einem anderen Rechner
ausgecheckt werden kann.

Branch oder Tag sowie eigenes Fork-Repository auswählen:

```bash
bash checkout-linux.sh --ref main "$HOME/Projekte/Mardexas-main"
bash checkout-linux.sh --repository https://github.com/DEIN-NAME/Mardexas.git \
  --ref feature/meine-aenderung --verify "$HOME/Projekte/MeinMardexas"
```

`--ref` akzeptiert einen vorhandenen Branch oder Tag; ein Tag ergibt einen
detached HEAD. Zum Weiterentwickeln anschließend `git switch -c feature/name`
verwenden. Ohne `--ref` gilt der Standardbranch des gewählten Remote-Repositorys.
Für private Repositories oder SSH müssen die üblichen Git-Zugangsdaten bzw.
SSH-Schlüssel vorher eingerichtet sein. `MVN=/pfad/zu/mvn` wählt bei Bedarf ein
anderes Maven-Executable. Der Repository-Parameter ändert die in `.gitmodules`
festgelegte Quelle der Submodule nicht.

## Alternative mit Git und Maven

```bash
git clone --recurse-submodules https://github.com/RainerGa/Mardexas.git
cd Mardexas
mvn --batch-mode --no-transfer-progress \
  '-Dmardexas.build.directory=${project.basedir}/target/checkout-verification' verify
```

Die einfachen Anführungszeichen sind erforderlich: Maven soll
`${project.basedir}` für jedes Modul getrennt auflösen. Die Root-POM aktiviert
das RichTextArea-Modul automatisch, wenn `rich-text-area/rta/pom.xml` vorhanden
ist. Kein separates JAR und keine Kopie aus einem `Downloads`-Ordner sind nötig.

Bei einem bereits ohne Submodule angelegten Checkout:

```bash
git submodule sync --recursive
git submodule update --init --recursive
```

`./start.sh` baut und startet die Anwendung mit eigenen Ausgaben unter
`target/standalone` in jedem Modul. Beide Maven-Aufrufe verwenden dieses
Verzeichnis. Damit überschreibt der IDE-Compiler keine Klassen der laufenden
Anwendung; der Start muss auch keine von der IDE beschriebenen
`target/classes` oder `target/test-classes` löschen. Compiler-Platzhalter wie
`java.lang.Error: Unresolved compilation problems` sind kein gültiger Build.
Der Start überspringt Tests; die separate Verifikation muss zusätzlich die
Ribbon-Bedienung im Dokument-Tab und den modularen Anwendungsstart mit frischem
Native-Cache und Standardgrafikpfad abdecken. Headless-Tests mit Software-Rendering
decken diesen plattformspezifischen Startpfad nicht ab.

`./start.sh` baut die benachbarte Arbeitskopie `../rich-text-area/rta` automatisch
mit, wenn dort eine `pom.xml` liegt. Sonst verwendet es das initialisierte
Submodul. Das Skript zeigt die gewählte Quelle vor dem Build an.
`MARDEXAS_LOCAL_RTA=0 ./start.sh` ignoriert die benachbarte Arbeitskopie,
`MARDEXAS_LOCAL_RTA=1 ./start.sh` setzt sie voraus. Für einen direkten
Maven-Build mit der Arbeitskopie die Profile
`'-Prich-text-area-local,!include-rich-text-area-module'` auswählen.

Jeder Start erhält einen privaten JavaFX-Native-Cache unter dem lokalen `/tmp`,
außerhalb geteilter Checkout-Dateisysteme. Nach regulärem Ende oder gemeldetem
Anwendungsfehler wird er entfernt; unterbrochene Skripte können einen Cache
zurücklassen. Direktes `mvn javafx:run` verwendet den Cache im Benutzerverzeichnis;
bei Bedarf lässt sich mit `-Dmardexas.javafx.cachedir=/pfad/auf/lokalem/dateisystem`
ein anderer Speicherort wählen.

Submodule werden auf genau die im Hauptrepository festgelegten Commits gesetzt.
`git submodule update --remote` gehört nicht zum reproduzierbaren Einrichten.

## Statische Prüfung der Plugin-Grenzen

`mvn verify` führt SpotBugs für Plugin-SDK und Plugin-Runtime sowie den Editor
aus. Neue Befunde ab mittlerer Priorität lassen die Prüfung scheitern. Die
Runtime-Ausnahmen in `plugin-runtime/spotbugs-suppressions.xml` sind auf bewusst
geteilte Host-Objekte und feste Sandbox-Mountpfade begrenzt und einzeln begründet.
Archivparser, Signaturprüfung und Berechtigungsprüfungen sind nicht ausgenommen.
Compilerwarnungen sind unabhängig davon gemäß den IDE-Prüfregeln zu beheben.

## Zusammenhängende Arbeitspakete

Vor Beginn das funktionale Ergebnis und die Abnahmekriterien kurz festlegen.
Das Paket anschließend eigenständig bis zu diesen Kriterien durchführen;
Routineentscheidungen bei der Umsetzung benötigen keine Zwischenbestätigung.

In großen, zusammenhängenden Arbeitspaketen arbeiten: Ein Funktionsbereich umfasst
die betroffenen Schichten einschließlich Implementierung, Integration,
Dokumentation und Regressionstests. Bei Plugins gehören SDK, Broker/Runtime und
Editor-Integration zusammen, sofern die Funktion diese Schichten betrifft.
Verwandte offene Anforderungen zu einem sinnvollen Meilenstein bündeln;
einzelne Methoden, Dateien, Befehle oder kleine Teilfunktionen sind keine eigenen
Arbeitsabschlüsse. Fortschrittsmeldungen und erfolgreiche Teilprüfungen ersetzen
nicht den Abschluss des vereinbarten Umfangs.

Paketgrenzen an einem nutzbaren, prüfbaren Funktionsergebnis ausrichten. Ist ein
größerer Umfang bereits beauftragt, nach einem abgeschlossenen Zwischenmeilenstein
mit dem nächsten zusammenhängenden Paket fortfahren, ohne allein deshalb die
Bearbeitung an den Auftraggeber zurückzugeben.

Planung und Berichte auf diese Pakete ausrichten: Zusammengehörige
Umsetzungsschritte und Prüfergebnisse gemeinsam am funktionalen Ergebnis
bewerten. Nicht jede Dateiänderung, jeden Befehl oder erfolgreichen Einzeltest
separat melden. Die Paketgröße folgt dem fachlichen Zusammenhang, keiner
festen Dateianzahl oder Laufzeit. Notwendige Fortschrittsmeldungen und
Fehlerdiagnosen bleiben davon unberührt.

Bei Änderungen an Plugin-Verträgen gelten die
[Kompatibilitäts- und Migrationsregeln](PLUGIN_COMPATIBILITY.md). Den eingefrorenen
API-Stand erhalten und die binäre Migration im isolierten Runner prüfen;
Testvorlagen nicht allein zur Annahme inkompatibler Änderungen neu erzeugen.

Nach dem zusammenhängenden Paket einen passenden Testblock und anschließend die
erforderlichen Compiler- und Qualitätsprüfungen ausführen. Nicht nach jeder
kleinen Änderung erneut bauen oder testen. Wiederholungen benötigen neue
Änderungen, Fehler oder offene Fragen als Anlass; gezielte Fehlerdiagnose bleibt
möglich. Dabei gilt das folgende Ressourcenbudget. Abschlussmeldungen müssen
den gesamten vereinbarten Umfang anhand tatsächlich erhobener Ergebnisse bewerten.

## Ressourcenbudget für Tests

Nur einen Maven-Build/Testlauf gleichzeitig starten und kein Maven `-T`
verwenden. Parallele Tests bevorzugen, wenn die unten genannten Ressourcenprüfungen
dies erlauben. Die Grenze von zwei Forks gilt gemeinsam über alle Module und
Prüfprozesse. Die Fork-Anzahl nicht an die Anzahl der CPU-Kerne koppeln und
während eines Maven-Testblocks keine zusätzlichen IDE-Testläufe starten.
Editor und Integrationsdemos verwenden höchstens zwei Test-JVMs
gleichzeitig und starten für jede Testklasse eine frische JVM. So sammelt sich
JavaFX-Zustand nicht über die gesamte Suite an. Das erhöht die Startzeit je Klasse.
Innerhalb jeder JVM führt JUnit die Tests sequenziell aus, weil
JavaFX/TestFX gemeinsamen Zustand verwenden.

Pro GUI-Test-JVM gelten 64 MiB initialer und höchstens 768 MiB Java-Heap,
höchstens 128 MiB direkter Pufferspeicher und zwei für die JVM sichtbare
Prozessoren. Damit beträgt das gemeinsame Heap-Budget der beiden GUI-Forks
1,5 GiB. Maven, native JavaFX-Allokationen, Thread-Stacks und gegebenenfalls
gestartete Sandbox-Prozesse benötigen zusätzlichen Speicher. Die Einstellungen
sind keine harte Grenze für den gesamten Arbeitsspeicher und keine CPU-Quote
des Betriebssystems.

Geöffnete Testfenster nach jedem Test auf dem FX-Thread verstecken; bei gemeinsam
genutzten Fenstern spätestens nach der Testklasse. Fenster dürfen nicht bis zum
Prozessende angesammelt werden. `FxTestUtil.hideAllWindows()`
übernimmt dies für ältere GUI-Testklassen; das Toolkit bleibt dabei aktiv.

Jeder GUI-Fork erhält eigene Verzeichnisse für extrahierte JavaFX-Bibliotheken,
Preferences und Anwendungseinstellungen. Ein gemeinsamer Bibliothekscache kann
bei paralleler Extraktion bereits eingeblendete native Bibliotheken verändern.

Vor jedem Testblock verfügbaren Speicher und laufende Prüfprozesse kontrollieren.
Zwei GUI-Forks nur verwenden, wenn innerhalb des Rechner-/Containerbudgets
mindestens 4 GiB Speicher und zwei CPUs verfügbar sind. Maven, IDE und
Sandbox-Unterprozesse bei dieser Bewertung berücksichtigen. Bei weniger oder
unbekannten Ressourcen die Parallelität auf einen Fork reduzieren:

```bash
mvn -Dtest.forkCount=1 verify
```

Die konfigurierten Ressourcenlimits nicht automatisch erhöhen, um fehlgeschlagene
Tests zu umgehen. Leistungsmessungen laufen seriell; Benchmarks, Paket-Builds
und andere aufwendige Prüfungen einschließlich separater Compiler-Prüfungen
nicht gleichzeitig mit Tests starten. Bei anhaltendem Swapping, Ressourcenmangel
oder unerwartetem JVM-Abbruch eigene Prüfprozesse stoppen und vorhandene
Diagnosedaten untersuchen. Vor einem erneuten Lauf die Parallelität reduzieren;
dieselbe Last nicht automatisch wiederholen oder Speicherlimits erhöhen. Nach einem
zusammenhängenden Änderungspaket einen passenden Testblock ausführen und nur
bei neuen Änderungen, Fehlern oder offenen Fragen wiederholen bzw. erweitern.
Bei einer Arbeitspause eigene Hintergrundprüfungen beenden.

## JUnit-Abdeckung je Produktmodul

Ein frischer Lauf mit `mvn -Pfork-tests -Dtest.forkCount=1 clean verify` erfasst
die JUnit-Tests einschließlich der JavaFX-Tests mit JaCoCo 0.8.14. Die Berichte
stehen in jedem Produktmodul unter `target/site/jacoco/index.html` und
`target/site/jacoco/jacoco.xml`. Ein gezielter Testlauf mit `-Dtest=...` liefert
nur eine Teilmessung. Für vergleichbare Werte vorher immer `clean` ausführen.

Für den vollständigen Plattformlauf zusätzlich `-Dmardexas.sandbox.tests=true`
setzen. Dazu sind die Voraussetzungen aus der
[Sandbox-Dokumentation](PLUGIN_PLATFORM_SANDBOXES.md) erforderlich. Die Tests
der Integrationsbeispiele besitzen eigene Surefire-Berichte. Ihre Ergebnisse
werden separat ausgewertet.

`python3 scripts/check-coverage.py` prüft die Zeilenabdeckung für Editor, SDK,
Emoji-Bibliothek und Textbibliothek getrennt. Für das Editorpaket
`de.richmarkdown.features.tables` gilt das Ziel auch für Zweige. Die Prüfung
verlangt jeweils mehr als 90 Prozent anhand der ungerundeten Zähler.
Die Zweigabdeckung der übrigen Module wird gesondert ausgegeben.

### Regressionstests zuordnen

Vor einer Ergänzung die Testmethode, ihre Parameter und die geprüften Ergebnisse
mit der neuen Anforderung vergleichen. Die Surefire-XML-Dateien zeigen, welche
Varianten tatsächlich ausgeführt oder übersprungen wurden. Eine fehlende
Eingabevariante gehört in die vorhandene Fallliste. Für ein zusätzliches
Ergebnis desselben Ablaufs die bestehende Prüfung erweitern.

- Die Textbibliothek prüft Tastatur, Zellgrenzen, Formatierung und
  Rückgängig/Wiederholen in `TableKeyboardTest` und `TableStructureTest`.
  Bei identischem Quell- und Teststand genügt der Bibliothekslauf im
  Editor-Reaktor. Lokale Änderungen im separaten Checkout vorher vergleichen.
- `TableKeyboardMarkdownTest` prüft zusätzlich die gespeicherte Markdown-Datei
  und die Zellstruktur nach dem Öffnen. `TableNeighborTest` deckt die
  Kombinationen mit angrenzenden Blöcken ab.
- `EditorPluginMultiEditorTest` prüft Berechtigungen und Lebensdauer pro Editor.
  `EditorPluginChangesTest` prüft ausstehende Rückrufe beim Schließen.
  `PluginSharedSessionTest` prüft die Zustellung und den Abbruch im Broker.
  Fachliche Plugin-Fälle gehören in die Tests des jeweiligen Plugins.

Für die Plugin-Laufzeit sichert die CI die Ausführungsdaten und Klassendateien
beider Plattformen. Sie prüft anhand der Surefire-Berichte, ob die erwarteten
Sandbox-Tests erfolgreich ausgeführt wurden. Der gemeinsame Bericht entsteht
nur bei identischen Dateinamen und SHA-256-Prüfsummen aller ausführbaren
Klassendateien. Für `module-info.class` vergleicht die CI die mit `javap`
ausgelesene Moduldeklaration. Die Reihenfolge der Einträge im Konstantenpool
dieser Datei kann je nach Plattform variieren. JaCoCo vereinigt
die tatsächlich ausgeführten Anweisungen. Der Bericht im Artefakt
`runtime-coverage` wird anschließend auf mehr als 90 Prozent Zeilenabdeckung
geprüft.

## Fehlgeschlagene Tests in GitHub Actions untersuchen

Die CI sichert nach dem Maven-Testschritt auch bei einem Fehler die
Surefire-Berichte aller getesteten Module. Im jeweiligen Workflow-Lauf stehen
sie unter **Artifacts** als `test-reports-<Betriebssystem>-java-<Version>` zum
Download bereit. Die Textdateien nennen die fehlgeschlagenen Tests und deren
Stacktraces; `TEST-*.xml` enthält die strukturierten Ergebnisse. Ein Pfad wie
`D:\a\Mardexas\Mardexas\editor\target\surefire-reports` im Maven-Log
bezeichnet das Dateisystem des temporären GitHub-Runners.

Für die Diagnose eines älteren Laufs ohne diese Artefakte im Schritt
**Tests ausführen** die einzelnen Fehlermeldungen vor der abschließenden
Zusammenfassung `Tests run: …, Failures: …, Errors: …` ansehen. Die
Zusammenfassung allein nennt die Fehlerursache nicht. Nach Veröffentlichung
der Workflow-Änderung einen neuen Lauf mit dem aktualisierten Commit starten;
ein erneuter Lauf des alten Commits verwendet weiterhin dessen Workflow.

### Plattformübergreifende CI-Verträge

Die CI verwendet JDK 25 und feste Runner-Versionen: Ubuntu 24.04, Windows 2025
sowie macOS 15 auf ARM und Intel. `mvn clean verify` führt neben den Tests auch
die konfigurierten statischen Prüfungen aus. Die Release-Workflows verwenden
dieselben gepflegten Checkout-, Java-, Python- und Artefakt-Actions.

Für reproduzierbare Tests gelten folgende Regeln:

- `.gitattributes` hält Quelltexte auf LF. Geprüfte Tabler-, Noto- und
  Lizenzdateien bleiben bytegetreu, damit ihre SHA-256-Prüfsummen auch bei
  `core.autocrlf=true` unter Windows stimmen. Die Prüfsummen nicht an einen
  lokal umgeschriebenen Checkout anpassen.
- Testdokumente gehören nach `editor/src/test/resources/`; die persönliche,
  ignorierte `demo.md` ist keine Voraussetzung für einen Build.
- Native Tastenkürzel verwenden `GuiTestSupport.shortcut`: Command auf macOS,
  Control auf Windows/Linux. Layout-Prüfungen warten auf gerenderte JavaFX-Pulse.
  Ein abgearbeiteter `runLater`-Aufruf garantiert noch kein fertiges Layout.
- Geometrie-Prüfungen vergleichen sichtbare Positionen bzw. gemessene
  Referenzabsätze statt plattformabhängiger Schriftmetriken oder geschätzter
  `VirtualFlow`-Scrollverhältnisse.
- Tests setzen Sprache und Einstellungen ausdrücklich. Autosave-Tests erhalten
  eine temporäre Datei, statt `os.name` und `user.home` global zu ändern oder
  von `XDG_CONFIG_HOME`/`APPDATA` des Runners abzuhängen.
- Zwei getrennte JavaFX-Test-JVMs verwenden jeweils eigene Einstellungs- und
  Preferences-Verzeichnisse. FX-Aktionen haben 30 Sekunden Zeit; abgeschlossene
  Aktionen warten nicht bis zum Ablauf dieser Frist. Fenster und Timer werden
  nach den betreffenden Tests geschlossen bzw. gestoppt.

Zusätzliche Offline-Prüfungen der Checkout- und Release-Werkzeuge:

```bash
python3 -B -m unittest discover -s scripts -p 'test_*.py'
python3 -B -m unittest discover -s packaging -p 'test_*.py'
```

`packaging/test_checkout_contracts.py` prüft die Drittanbieterdateien mit einem
echten temporären Git-Checkout bei aktivem `core.autocrlf`. Die Timeout-Tests der
Paketprüfung simulieren sowohl Unix-Prozessgruppen als auch Windows-Prozessbäume,
ohne das Betriebssystem des Python-Prozesses umzudefinieren.

Ein erfolgreicher lokaler Linux-Lauf ersetzt keine Ausführung auf Windows und
macOS. Diese Bestätigung liefert erst ein neuer GitHub-Lauf mit dem korrigierten
Commit; bereits fehlgeschlagene historische Läufe bleiben in der Historie stehen.

## Projektstruktur

```text
Mardexas/
├── pom.xml                         Maven-Reaktor und gemeinsame Konfiguration
├── .gitmodules                     Quellen der Git-Submodule
├── RichMarkDownEditor.code-workspace  Portabler VS-Code-Workspace
├── scripts/
│   ├── checkout-linux.sh           Eigenständig ausführbares Checkout-Skript
│   └── test_checkout_linux.py      Offline-Tests mit lokalen Git-Repositories
├── start.sh                        Editor unter Linux starten
├── editor/
│   ├── pom.xml
│   └── src/{main,test}/            Anwendung, öffentliche API, Ressourcen, Tests
├── emoji-noto/                     Emoji-Daten als Maven-Modul
├── rich-text-area/                 Eigenes Git-Repository (Submodul)
│   └── rta/                        Verwendetes RichTextArea-Maven-Modul
├── integration-demos/              JavaFX-Integrationsbeispiele mit Tests
├── packaging/                      Bibliotheks-/Release-Builds und Prüfwerkzeuge
├── docs/                           Entwicklung, API, Packaging und Validierung
└── .github/workflows/              CI und Release-Workflows
```

`target/`, `dist/`, lokale Caches und IDE-Metadaten sind erzeugte bzw. lokale
Dateien. Sie werden beim Einrichten nicht von einem anderen Rechner übernommen.
Die Java-Quellen liegen in den Maven-Modulen; `scripts/` enthält die
Entwicklungswerkzeuge, `packaging/` die Werkzeuge zur Auslieferung.

## IDE öffnen, entwickeln und prüfen

```bash
code RichMarkDownEditor.code-workspace
# Alternativ den Projektordner in der IDE öffnen und die Root-pom.xml importieren.
./start.sh
```

Der Workspace verwendet ausschließlich relative Projektpfade. In der IDE JDK 25
für das Projekt einstellen und den Maven-Import vollständig abwarten. Die
Java-Erweiterung selbst kann eine eigene Laufzeit verwenden. Startskript und
`--verify` sind getrennte Schritte: `start.sh` überspringt beim Bauen die
Tests und ersetzt deshalb keinen geprüften Build.

Bei jeder Änderung gehören Dokumentation, passende Regressionstests und zwei
Prüfungen zum Abschluss:

1. Maven-Build einschließlich relevanter Tests erfolgreich ausführen; für eine
   vollständige Prüfung den oben angegebenen `verify`-Befehl verwenden.
2. IDE-Diagnosen für **Haupt- und Testquellen aller Module** prüfen. Fehler und
   Compilerwarnungen im Quellcode beheben, statt Warnungen abzuschalten.
   Maven/javac und der Eclipse-Compiler der VS-Code-Java-Erweiterung prüfen
   unterschiedlich; ein erfolgreicher Maven-Build belegt keine leere Problemliste.
   TODO-Aufgaben von Compilerwarnungen unterscheiden.

Bleiben nach einer Korrektur veraltete Meldungen, in VS Code
`Java: Clean Java Language Server Workspace` ausführen und neu importieren.
Den tatsächlichen IDE-Zustand anschließend erneut kontrollieren.

Tests für das Checkout-Werkzeug (ohne Netzwerk oder Java-Build):

```bash
bash -n scripts/checkout-linux.sh
python3 -B -m unittest discover -s scripts -p 'test_*.py'
```

Siehe auch [API.md](API.md), [VALIDATION.md](VALIDATION.md) und
[CONTRIBUTING.md](../CONTRIBUTING.md).

## Änderungen an RichTextArea veröffentlichen

Das Submodul hat seine eigene Git-Historie. Dort zuerst einen Arbeitsbranch
anlegen, Änderungen prüfen, committen und in ein erreichbares Fork-Repository
pushen. Erst danach im Hauptrepository den neuen Submodul-Commit übernehmen,
gezielt stagen, committen und pushen. Bei einem anderen Fork auch `.gitmodules`
aktualisieren. Sonst können Dritte den referenzierten Commit nicht auschecken.

Vor jedem Commit den Status von Hauptrepository und Submodul getrennt prüfen;
generierte Dateien und lokale Einstellungen nicht pauschal mit aufnehmen.
