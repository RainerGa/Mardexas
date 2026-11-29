# Bibliotheksintegration 1.2.0

Die Version 1.2.0 ergänzt die kompatible öffentliche API um
`WindowCommandRegistry.setVisible`, `EditingCommands.appendMarkdown` und
`MarkdownEditor.exportMarkdownAsync`. Verträge und Hostbeispiele stehen in
[API.md](API.md). `NativeConsumerSmoke` ist ein ausführbarer modularer Verbraucher
dieser drei APIs mit einer tatsächlich gezeigten JavaFX-Szene.

## Prüfbefehle

Java 25 und JavaFX 25.0.4:

```sh
mvn -o -Pfork-tests verify
python3 -B -m unittest discover -s packaging -p 'test_*.py'
mvn -f editor/pom.xml dependency:build-classpath -Dmdep.outputFile=target/diagnostics-classpath.txt
python3 scripts/check-ecj.py --settings /path/to/actual/vscode/org.eclipse.jdt.core.prefs
```

`check-ecj.py` verwendet den Compiler der installierten Red-Hat-Java-Erweiterung
und die angegebenen tatsächlichen VS-Code-Einstellungen. Es prüft Haupt- und
Testquellen von Editor und Integrationsdemos getrennt. Die Ausgabe steht unter
`editor/target/ecj/` und `integration-demos/target/ecj/`.

Native Minimalverbraucher mit Liberica NIK Full 25.0.4-1:

```sh
JAVA_HOME=/path/to/nik-25.0.4 bash packaging/build-native-consumer.sh
```

Der Verbraucher erhält keine kopierten editorinternen Reflection- oder
Ressourcenregistrierungen. Sein Build übernimmt ausschließlich Plattform-/JDK-
Einträge. Editor, Sprachdateien, Icons und Emoji müssen aus den eingebetteten
Metadaten des dünnen JARs stammen. Das Skript startet das erzeugte Programm
unter Xvfb und erwartet `NATIVE_CONSUMER_OK`.

Standalone mit GraalCE 25.0.2 und JavaFX-JARs 25.0.4:

```sh
JAVAFX_PLATFORM=linux JAVA_HOME=/path/to/25.0.2-graalce bash packaging/build-native-image.sh
bash packaging/smoke-test-native-linux.sh
```

Der Modulpfad muss die einzelnen JARs nennen: Native Image durchsucht ein
Verzeichnis auf dem Modulpfad nicht rekursiv nach JAR-Metadaten. Deshalb
enumerieren beide Skripte ihre JARs ausdrücklich. Die portablen Ressourcen-Globs
werden sowohl mit Modulnamen als auch ohne Modulnamen für Klassenpfad-Verbraucher
ausgeliefert. Agent-Aufzeichnungen landen ausschließlich unter `target/`.

Die Linux-Abnahme vom 29.11.2026 umfasst zusätzlich den AI_Book_Writer als
Klassenpfad-Verbraucher unter Liberica NIK Full 25.0.4-1. Dessen versioniertes
Projekt-Maven-Repository enthält das dünne 1.2.0-JAR, POM und SHA-256-Nachweise.
Version 1.1.0, RichTextArea- und Emoji-Quellen bleiben unverändert.

## Testergebnisse vom 29.11.2026

Vollständiger Reactor mit `-Pfork-tests`: 1.212 Editor-, 116 Fork- und 13
Demo-Tests, keine Fehler und keine Skips. Zusätzlich bestanden 51 Python-
Packaging-Tests. Protokolle: `/tmp/rme12-accepted-final.log` und
`/tmp/rme12-packaging-accepted.log`.

ECJ 3.46.200.v20261008-1115 aus Red-Hat-Java 1.58.0: Editor und Demos, jeweils
Haupt- und Testquellen, ohne Fehler oder Warnungen. Die tatsächlichen Workspace-
Einstellungen sind in `editor/target/ecj/result.json` dokumentiert. Diese Prüfung
ist eine echte ECJ-Kompilierung; sie behauptet keine Live-Abnahme der Problems-
Ansicht in VS Code.

Javadoc mit JDK 25 wurde erfolgreich erzeugt. Zwei vorhandene Warnungen betreffen
`@param document` am MarkdownWriter-Modell-Overload und `@see EditorWindow` in
RichMarkDownEditorApp. Die neuen öffentlichen API-Verweise werden aufgelöst.
Protokoll: `editor/target/javadoc-1.2.log`.

## Native Ergebnisse

Minimalverbraucher: Neubau und tatsächlicher Start mit Liberica NIK Full
25.0.4-1 bestanden, `NATIVE_CONSUMER_OK`. Protokoll:
`/tmp/rme12-consumer-accepted.log` sowie
`integration-demos/target/native-consumer/run.log`.

Standalone: Neubau mit GraalCE 25.0.2 und JavaFX 25.0.4 bestanden. Die erzeugte
Anwendung wurde mit Standard- und Software-Renderer gestartet und auf Rendering
und Fonts geprüft. Zusätzlich bestand der tatsächliche File-Menü-Smoke.
Protokolle: `/tmp/rme12-standalone-accepted.log` und
`/tmp/rme12-standalone-accepted-smoke.log`; Nachweise unter
`editor/target/package-check/linux/native-{default,sw}/`.

AI_Book_Writer: 200 Tests ohne Fehler, ein voraussetzungsbedingter Pandoc-PDF-
Skip; vollständiger nativer Neubau mit NIK Full 25.0.4-1 und isoliertem Maven-
Repository bestanden. Die tatsächliche Hauptfensterprüfung kontrollierte
Ribbon-Bereinigung, Projektöffnung, Tabellenzellenänderung, formatierte simulierte
KI-Einfügung, Anhängen, Kopieexport, Speichern, erneutes Öffnen und Freigabe.
Ergebnis: `EDITOR_INTEGRATION_OK`.

Das in allen Verbrauchern verwendete dünne 1.2.0-JAR hat SHA-256
`633c4811b41f23bfcb02c81eaff82fd2a8f62a8d9f62563d14bfb34fcf308ecd`.
Standalone-Binary SHA-256:
`ab33f2ece22d0def71854df3636e1b6ca3035261e8c1e27376efb49c3d2a4fd0`.

Kein Commit, Push oder Release. Windows/macOS, Druckerhardware und externe
kostenpflichtige KI-Dienste wurden nicht abgenommen.
