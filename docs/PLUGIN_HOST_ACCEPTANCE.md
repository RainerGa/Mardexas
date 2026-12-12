# Plugin host acceptance / Abnahme eingebetteter Plugin-Hosts

## English

`PluginHostAcceptanceTest` complements the three-host integration demo with a
bounded Linux GUI acceptance workload. It signs temporary Java test plugins and
executes their actual bytecode through the Linux sandbox. It does not replace
target-platform testing, security review or the separate performance gates.

The large-document case retains the demo's bare editor, read-only Ribbon pane
and independent window as three anchor registrations. Eight additional visible
panes are opened and closed sequentially, alternating Classic and Ribbon
presentation and writable/read-only consent. All registrations share one plugin
process; there are at most four live registrations in this workload. Each new pane
contains over one million UTF-16 code units, including German, Japanese and an
emoji deliberately crossing the first 65,536-unit read boundary. The plugin
reads the entire document in bounded ranges and publishes its UTF-8 SHA-256 as
literal host-rendered text. The test compares it with the original content,
checks a granted append and native undo or a denied read-only edit, closes the
pane and confirms that an anchor can still use the same process. Closing the
final anchors must terminate the process. This is integrity and lifecycle
acceptance, not a timing benchmark or an unbounded-document guarantee.

Atomic editor commands keep paragraph coordinates current for their internal
buffer events, but defer text-flow measurement until the command commits. This
also applies to native undo and redo. The editor regression suite checks that
replacement and undo publish the committed height once rather than measuring
the intermediate empty and partially decorated documents. GUI action timeouts
include the JavaFX thread stack so a blocked layout can be distinguished from
an IPC failure. These checks do not establish the separate performance gates.

The settings case activates the plugin in the three demo hosts and a fourth
host without settings consent. It saves an integer value, verifies denial in
the fourth document, installs a signed update with an incompatible Boolean
field and a new Unicode text default, and checks schema resolution and invalid
write rejection. Reinstalling the original package must reveal the original
stored value and revision: merely reading another schema must not rewrite
storage. The denied document must remain denied after reactivation. Package
replacement must terminate the previous process and revoke its registrations.
Every shown window is released on FX during normal completion and failure.

Use JDK 25 and the [Linux sandbox prerequisites](PLUGINS.md). Prepare the current
reactor artifacts once, then run the acceptance classes against that candidate:

```sh
mvn -B -ntp -pl editor -am -Dmaven.test.skip=true -Djacoco.skip=true install
mvn -B -ntp -f integration-demos/pom.xml \
  -Dmardexas.sandbox.tests=true \
  -Dtest=PluginHostDemoTest,PluginHostAcceptanceTest verify
```

Run only one build at a time. Check available resources first and use
`-Dtest.forkCount=1` if the [test resource budget](../AGENTS.md#test-resource-budget)
does not permit two GUI forks. The classes also run as part of the reactor's
ordinary verification when `mardexas.sandbox.tests=true`. Without that opt-in,
these actual-sandbox acceptance classes are skipped rather than replaced by a
mock launcher. Inspect the report for skips and failures before claiming
acceptance. Other operating systems, accessibility frameworks and physical
printers still require their own evidence.

## Deutsch

`PluginHostAcceptanceTest` ergänzt die Einbettungsdemo mit drei Hosts um eine
begrenzte Linux-GUI-Abnahme. Temporäre Java-Testplugins werden signiert und ihr
echter Bytecode in der Linux-Sandbox ausgeführt. Die Prüfung ersetzt weder die
Zielplattformabnahme noch Sicherheitsprüfung oder separate Performance-Grenzen.

Der Großdokumentfall behält das einfache Textfeld, das schreibgeschützte
Ribbon-Pane und das unabhängige Fenster der Demo als drei Ankerregistrierungen.
Acht weitere sichtbare Panes werden nacheinander geöffnet und geschlossen,
abwechselnd mit Classic- und Ribbon-Darstellung sowie schreibenden oder nur
lesenden Rechten. Alle Registrierungen teilen einen Plugin-Prozess; gleichzeitig
leben in diesem Ablauf höchstens vier Registrierungen. Jedes neue Pane enthält
über eine Million UTF-16-Codeeinheiten, darunter deutschen und japanischen Text
sowie ein Emoji über der ersten Lesegrenze von 65.536 Codeeinheiten. Das Plugin
liest das gesamte Dokument in begrenzten Bereichen und veröffentlicht dessen
UTF-8-SHA-256 als vom Host dargestellten Klartext. Geprüft werden der Vergleich
mit dem Originalinhalt, erlaubtes Anhängen mit nativem Undo beziehungsweise ein
verweigerter Schreibzugriff, das Schließen des Panes und die weitere Nutzung
desselben Prozesses durch einen Anker. Nach Schließen der letzten Anker muss
der Prozess enden. Dies ist eine Inhalts- und Lebenszyklusabnahme, kein
Zeitbenchmark und keine Zusage unbegrenzter Dokumentgrößen.

Atomare Editorbefehle halten bei internen Pufferereignissen die Absatzkoordinaten
aktuell, verschieben die Textflussmessung aber bis zum fertigen Befehlszustand.
Das gilt auch für natives Undo und Redo. Die Editor-Regression prüft, dass
Ersetzen und Undo die fertige Höhe einmal veröffentlichen, statt leere oder
teilweise formatierte Zwischenzustände zu messen. Bei einem GUI-Zeitlimit wird
der Stack des JavaFX-Threads mit ausgegeben, damit blockiertes Layout von einem
IPC-Fehler unterschieden werden kann. Die separaten Performance-Grenzen werden
dadurch nicht nachgewiesen.

Der Einstellungsfall aktiviert das Plugin in den drei Demo-Hosts und einem
vierten Host ohne Einstellungsrecht. Er speichert einen Integerwert, prüft die
Verweigerung im vierten Dokument, installiert ein signiertes Update mit einem
inkompatiblen Boolean-Feld und einem neuen Unicode-Textstandard und prüft
Schemaauflösung sowie die Ablehnung ungültiger Schreibversuche. Nach erneuter
Installation des ursprünglichen Pakets müssen Originalwert und Speicherrevision
wieder vorliegen: Das bloße Lesen eines anderen Schemas darf den Speicher nicht
umschreiben. Das Dokument ohne Recht muss nach erneuter Aktivierung weiterhin
abgewiesen werden. Ein Paketwechsel muss den vorherigen Prozess beenden und
dessen Registrierungen widerrufen. Alle sichtbaren Fenster werden bei Erfolg
und Fehler auf FX freigegeben.

Die Befehle oben verwenden JDK 25 und die [Linux-Sandbox-Voraussetzungen](PLUGINS.md).
Zuerst werden die aktuellen Reactor-Artefakte einmal vorbereitet; anschließend
laufen die Abnahmeklassen gegen diesen Kandidaten. Immer nur einen Build
ausführen, vorher Ressourcen prüfen und bei unzureichendem Budget
`-Dtest.forkCount=1` verwenden; siehe [Testressourcen](../AGENTS.md#test-resource-budget).
Mit `mardexas.sandbox.tests=true` laufen die Klassen auch in der normalen
Reactor-Verifikation. Ohne diese Aktivierung werden die echten Sandbox-Prüfungen
übersprungen und nicht durch einen simulierten Launcher ersetzt. Vor einer
Abnahmeaussage den Bericht auf Fehler und übersprungene Fälle prüfen. Weitere
Betriebssysteme, Barrierefreiheitsframeworks und physische Drucker benötigen
weiterhin eigene Nachweise.
