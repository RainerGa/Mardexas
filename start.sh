#!/usr/bin/env bash
#
# start.sh – Startet Mardexas.
#
# Verwendung:
#   ./start.sh
#
# Das Skript prüft die Voraussetzungen (Java 25, Maven), baut den Maven-Reactor
# einschließlich Rich Text Area und startet danach den Editor.
#
# Umgebungsvariablen (optional):
#   JAVA_HOME   – Java-Installation (falls java nicht im PATH)
#   MVN         – Maven-Binary (falls mvn nicht im PATH)
#   MARDEXAS_LOCAL_RTA – auto (Standard), 1 (lokale Arbeitskopie erforderlich)
#                        oder 0 (benachbarte Arbeitskopie ignorieren)

set -euo pipefail

# Projektwurzel anhand dieses Skripts bestimmen (unabhängig vom Aufrufort)
PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"

echo "=== Mardexas ==="

# ---------- Java prüfen ----------
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    PATH="$JAVA_HOME/bin:$PATH"
    export PATH
fi

if ! command -v java >/dev/null 2>&1; then
    echo "FEHLER: Keine Java-Laufzeit gefunden." >&2
    echo "        Benötigt wird Java 25 (oder neuer)." >&2
    echo "        Bei Bedarf JAVA_HOME setzen, z. B.:" >&2
    echo "        JAVA_HOME=/pfad/zu/jdk-25 ./start.sh" >&2
    exit 1
fi

JAVA_VERSION="$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+).*/\1/')"
if [ -n "$JAVA_VERSION" ] && [ "$JAVA_VERSION" -lt 25 ]; then
    echo "FEHLER: Java $JAVA_VERSION gefunden – benötigt wird Java 25." >&2
    exit 1
fi
echo "Java:  $(java -version 2>&1 | head -1)"

# ---------- Maven prüfen ----------
MVN_BIN="${MVN:-mvn}"
if ! command -v "$MVN_BIN" >/dev/null 2>&1; then
    echo "FEHLER: Maven nicht gefunden (gesucht: '$MVN_BIN')." >&2
    echo "        Maven installieren oder den Pfad über MVN angeben:" >&2
    echo "        MVN=/pfad/zu/mvn ./start.sh" >&2
    exit 1
fi
echo "Maven: $MVN_BIN"

# ---------- Anwendung starten ----------
REACTOR_PROFILES=()
# Maven aktiviert das Submodul automatisch. In der Entwicklungsumgebung
# stattdessen die benachbarte Arbeitskopie mit derselben Maven-Version bauen.
RTA_MODE="${MARDEXAS_LOCAL_RTA:-auto}"
LOCAL_RTA_POM="$PROJECT_DIR/../rich-text-area/rta/pom.xml"
if [[ "$RTA_MODE" == 1 && ! -f "$LOCAL_RTA_POM" ]]; then
    echo "FEHLER: ../rich-text-area/rta/pom.xml fehlt." >&2
    exit 1
fi
if [[ ( "$RTA_MODE" == auto || "$RTA_MODE" == 1 ) && -f "$LOCAL_RTA_POM" ]]; then
    REACTOR_PROFILES+=("-Prich-text-area-local,!include-rich-text-area-module")
    echo "Rich Text Area: ../rich-text-area/rta (lokale Arbeitskopie)"
elif [[ -f "$PROJECT_DIR/rich-text-area/rta/pom.xml" ]]; then
    echo "Rich Text Area: rich-text-area/rta (Submodul)"
else
    echo "Rich Text Area: Maven-Abhängigkeit"
fi
if [[ ! -f "$PROJECT_DIR/RichCalcArea/richcalcarea/pom.xml" &&
      -f "$PROJECT_DIR/../RichCalcArea/RichCalcArea/richcalcarea/pom.xml" ]]; then
    REACTOR_PROFILES+=(-Prichcalcarea-local)
fi
# Der Start überspringt die Tests; diese laufen separat mit `mvn test`.
# IDE-Compiler dürfen die laufende Anwendung nicht mit partiell kompilierten
# Klassen überschreiben. Beide Maven-Aufrufe verwenden dieselben, pro Modul
# getrennten Start-Ausgaben; target/classes und target/test-classes bleiben frei.
BUILD_DIRECTORY='-Dmardexas.build.directory=${project.basedir}/target/standalone'
# Danach startet das javafx-maven-plugin das Editor-Modul.
echo "Starte Anwendung ..."
echo

"$MVN_BIN" -f "$PROJECT_DIR/pom.xml" "$BUILD_DIRECTORY" "${REACTOR_PROFILES[@]}" \
    -pl editor -am -Dmaven.test.skip=true clean install
# Native Bibliotheken müssen außerhalb geteilter Projektlaufwerke liegen.
# Jede Instanz erhält einen privaten Cache; ein weiterer Start darf geladene
# Bibliotheken weder überschreiben noch durch `clean` entfernen.
JAVAFX_CACHE="$(mktemp -d /tmp/mardexas-javafx.XXXXXXXXXX)"
LAUNCH_STATUS=0
"$MVN_BIN" -f "$PROJECT_DIR/editor/pom.xml" "$BUILD_DIRECTORY" \
    "-Dmardexas.javafx.cachedir=$JAVAFX_CACHE" javafx:run || LAUNCH_STATUS=$?
# Erst nach Ende der Anwendung entfernen. Bei einem abgebrochenen Skript darf
# der Cache liegen bleiben, damit weiterlaufende Prozesse ihn behalten.
rm -rf -- "$JAVAFX_CACHE"
exit "$LAUNCH_STATUS"
