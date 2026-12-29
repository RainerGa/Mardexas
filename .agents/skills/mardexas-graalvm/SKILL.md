---
name: mardexas-graalvm
description: GraalVM Native Image für RichMarkDownEditor (Mardexas) unter Linux oder Windows bauen, prüfen und reparieren. Verwenden bei nativen Release-Builds, Startfehlern von Mardexas.exe oder Mardexas, fehlenden JavaFX-, JNI-, Reflection- oder Ressourcenregistrierungen und Änderungen an nativen Paketprüfungen.
---

# Mardexas mit GraalVM

Arbeite im Projektstamm. Der einzige Build-Einstieg für die Desktopanwendung
ist `packaging/build-native-image.sh`. Er führt auch die Laufzeitprüfungen aus.
Für Einbettung oder konsumierende Anwendungen gilt ein anderer Build.

## Vor dem Lauf

- Prüfe `git status --short` einschließlich des RichTextArea-Submoduls.
  Übernimm den aktuellen Arbeitsstand. Prüfe bei fehlender
  `rich-text-area/rta/pom.xml` die Submodulinitialisierung.
- Baue auf dem Zielsystem x86-64. Verwende unter Linux `linux` und unter
  Windows `win` in Git Bash mit MSVC und Windows SDK. Gleiche die Toolchain
  mit `.github/workflows/release-packages.yml` ab. Aktuell sind GraalVM
  Community 25.0.2, Maven und Python 3.12 vorgesehen. Setze `GRAALVM_HOME`
  auf das JDK mit `bin/native-image` und `JAVA_HOME` auf dasselbe JDK.
- Nutze ein frisches lokales Arbeitsverzeichnis mit Symlinks und genug Platz,
  vor allem auf VirtualBox-Freigaben. Der fertige Build ersetzt
  `dist/native/<plattform>`. Für reine Validierung mit bereits vorhandener
  Distribution nutze eine temporäre Kopie des aktuellen Quellstands.
- Beachte `AGENTS.md` für Ressourcen und parallele Prozesse. Release-Tests
  (`mvn -B -ntp -Pfork-tests verify`) und die Python-Tests
  (`python3 -B -m unittest discover -s packaging -p 'test_*.py'`) laufen
  separat und seriell. Nutze vorhandene Ergebnisse desselben Stands.

## Ein Build

Starte aus Bash. Ersetze unter Windows `linux` durch `win`.
Der Build führt die Vorprüfung automatisch aus. Verwende `--preflight`
allein zur Diagnose einer ungeklärten Umgebung.

```bash
export JAVAFX_PLATFORM=linux
export JAVA_HOME="${GRAALVM_HOME:?GraalVM 25 auswählen}" PATH="$GRAALVM_HOME/bin:$PATH"
NATIVE_WORK_DIR="$(mktemp -d)" || exit 1
export NATIVE_WORK_DIR
log="$NATIVE_WORK_DIR/build.log"
echo "$log"
bash packaging/build-native-image.sh >"$log" 2>&1
rc=$?
tail -n 24 "$log"
test "$rc" -eq 0
```

Warte den laufenden Prozess ab. Lies bei Fehlern nur den ersten relevanten
Fehlerblock und das zugehörige `run.log` unter
`$NATIVE_WORK_DIR/check/$JAVAFX_PLATFORM`. Vermeide parallele Wiederholungen
und erneute Kompilierung ohne geänderte Ursache.

## Fehler eingrenzen

| Befund | Nächster Schritt |
| --- | --- |
| Vorprüfung scheitert | Prüfe JDK, Compiler, zlib, unter Linux Xvfb, xauth und `packaging/check-linux-sandbox.sh` im Benutzerkontext. `setup-linux-release-ci.sh` ist nur für CI-Runner. |
| JVM-Trace scheitert | Repariere den JVM-Pfad zuerst. `jvm-*` prüft Schrift und Darstellung, `startup-jvm-*` den echten Start. Beide müssen vollständige Agentendaten liefern. |
| Umlaute oder Zahlen fehlerhaft | Prüfe UTF-8-Dokument und de-DE-Formatierung in `startup-*/run.log`. Vergleiche für Darstellungsfehler die `fonts.properties` beider Laufzeiten. Die Messwerte belegen keine einzelnen Glyphen. |
| Nur das Native Image scheitert | Vergleiche `native-*` bzw. `startup-native-*` mit dem passenden JVM-Lauf und Renderer. Behalte `--no-fallback`, `--exact-reachability-metadata` und `-XX:MissingRegistrationReportingMode=Exit` bei. |
| Registrierung fehlt | Ergänze den auslösenden Bedienablauf in `StartupVerification` oder `PackageVerification`. Prüfe die Metadaten im Bibliotheks-JAR, `packaging/native-image/{common,linux,linux-sw,win}` und die Generierung in `packaging/native-metadata.py`. Registriere nur die belegten Zugriffe. Ergänze einen Regressionstest. |
| Plugin-Prüfung scheitert | `startup-*` prüft die Bereitschaft der Pluginverwaltung. `verify-native-plugin-runner.py` prüft die Installation separat. Prüfe das mitgelieferte `plugin-runner`-Verzeichnis, den Sandbox-Start und die beiden Installationsmeldungen in `build.log`. |

Bei unverändertem Programm und korrigierter Laufzeitumgebung kannst du
`packaging/verify-package.py native` mit den Parametern aus dem Buildscript
am vorhandenen Kandidaten mit den JVM-Berichten desselben Laufs wiederholen.
Setze dafür unter Linux `export GDK_BACKEND=x11`. Neue Metadaten oder Java-Änderungen
erfordern ein neues Image. Veröffentliche keinen manuell kopierten Zwischenstand.

## Abnahme

Melde Erfolg nur bei Exitcode 0 und `Native build verified` aus demselben Lauf.
Prüfe die Ergebnisse beider Renderer, echten Editorstart mit deutscher Sitzung,
Bearbeitung, Pluginverwaltung sowie `PLUGIN_INSTALLATION_OK` und
`PLUGIN_INSTALLATION_V2_OK`. Nenne Ziel, JDK, Ausgabe- und Protokollpfad,
ausgeführte Prüfungen und offene Plattformen. Neue dynamische Funktionen
brauchen einen tatsächlich ausgeführten Testpfad. Details stehen in
[PACKAGING.md](../../../docs/PACKAGING.md).
