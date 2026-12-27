# Performance der Desktopanwendung prüfen

## Abnahmekriterien

Windows und Linux werden getrennt bewertet. Auf beiden Systemen ist der
Referenzrechner auf zwei CPU-Kerne und 4 GB Arbeitsspeicher begrenzt. Je ein
größerer Rechner dient zur Kontrolle auf Rückschritte. Zwei für die JVM
sichtbare Prozessoren allein bilden diese Hardwaregrenze nicht ab.

Alltag und große Dokumente zählen gleich. Für beide Lasten müssen jeweils
alle verbindlichen Kriterien erfüllt sein. Je Last ohne Erweiterungen, mit
jeder Erweiterung einzeln und mit allen zusammen testen. Den normalen
Grafikpfad separat von der reproduzierbaren Softwaredarstellung messen.

| Messgröße | Ziel auf dem Referenzrechner |
|---|---|
| CPU-Zeit für den gleichen Ablauf | mindestens 50 % weniger |
| Spitzenwert des residenten Speichers einschließlich Sandbox | Alltag mindestens 30 % weniger und höchstens 500 MiB, groß mindestens 40 % weniger und höchstens 900 MiB |
| Allokation pro Eingabe, Pausenzeit der Speicherbereinigung | mindestens 60 % bzw. 50 % weniger, höchstens 128 KiB pro Eingabe auf dem FX-Thread |
| Leerlauf, Wachstum nach dem Schließen | unter 0,5 % eines CPU-Kerns, höchstens 5 % Wachstum nach 2 und 8 Stunden |
| Start bis bedienbar | mindestens 40 % schneller, höchstens 3 s, 20 frische Starts |
| Öffnen bis bedienbar | Alltag mindestens 50 % weniger Zeit und höchstens 500 ms, groß mindestens 60 % weniger und höchstens 3 s |
| Eingabe bis Layout, p95 | höchstens 16 ms im Alltag und 33 ms bei großen Dokumenten |
| Scrollen, Formatieren, Undo, Tabwechsel, Suche, p95 | höchstens 33, 100, 50, 100 und 150 ms |
| Speichern, Seitenansicht | höchstens 1 und 2 s |

Jede Änderung muss die Funktionstests im jeweiligen Modul und die
Integrationstests bestehen. Bei Abweichungen von Text, Formatierung, Auswahl,
Verlauf, Dateiinhalt oder Erweiterungsverhalten ist die Messung ungültig.
Rückschritte über 5 % je Messgröße getrennt untersuchen. Für den Vergleich
mit der Version vor Einführung der Erweiterungen gelten zusätzlich die
Grenzen von `scripts/benchmark-plugins.py`.

## Messungen reproduzieren

Zwei isolierte Builds mit identischen Abhängigkeiten vorbereiten. Beide
Quellstände einschließlich uncommitteter Änderungen und Submodulstand
archivieren. JDK 25, Python 3 und psutil verwenden. Nur einen Lauf gleichzeitig
starten und vorher freien Speicher und laufende Prüfungen kontrollieren.
Benchmarkklassen außerhalb der Builds ablegen. Die Klassenpfade enthalten
jeweils die kompilierten Module, die Testklassen des Editors und alle
Laufzeitabhängigkeiten einschließlich JavaFX und für Headless-Läufe Monocle.
Die folgenden Beispiele verwenden eine POSIX-Shell.

```sh
javac -cp "$AFTER" -d "$PROBES" scripts/performance/*.java \
  rich-text-area/scripts/performance/BufferProbe.java \
  rich-text-area/scripts/performance/ExportProbe.java \
  rich-text-area/scripts/performance/MixedExportProbe.java \
  rich-text-area/scripts/performance/FormatProbe.java
python3 scripts/benchmark-components.py --probes "$PROBES" \
  --before "$BEFORE" --after "$AFTER" --output "$OUT/components" \
  --case de.richmarkdown.api.PluginRangeProbe:200 --case de.richmarkdown.api.PluginRangeProbe:3000 \
  --case perf.WriterProbe:200 --case perf.WriterProbe:3000 \
  --case perf.BufferProbe:10000 --case perf.ExportProbe:10000 \
  --case perf.MixedExportProbe:500 --case perf.MixedExportProbe:2000 \
  --case perf.ChapterProbe:200 --case perf.ChapterProbe:3000 \
  --case perf.FormatProbe:10000 --case perf.FormatProbe:50000 \
  --case perf.TabProbe:200 --case perf.TabProbe:3000
python3 scripts/benchmark-desktop.py --classpath "$PROBES:$AFTER" \
  --paragraphs 200 --tabs 5 --output "$OUT/workspace"
```

Der Komponentenvergleich startet fünf JVM-Paare in wechselnder Reihenfolge.
Je JVM und Operation laufen 30 Aufwärmschritte und 100 Messungen. Die
Prüfungen des Ergebnisses liegen außerhalb der Zeitmessung. `samples.csv`
enthält Operation, Index, Dauer in ns, CPU-Zeit in ns und allokierte Bytes
des aufrufenden Threads. `comparison.json` enthält den Median der gepaarten
Quotienten und ein 95-%-Bootstrapintervall. Überschreitet die Obergrenze
1,05, endet das Skript mit einem Fehlerstatus. Bei fünf Paaren können
einzelne Ausreißer die Aussage stark einschränken. Ergebnisse mit
`uncertain` bleiben offen. Die Eingaben werden vor und nach dem Lauf gehasht. Neue Messungen erfassen
auch den physischen Arbeitsspeicher, die CPU-Affinität und unter Linux die
erkennbaren cgroup-v2-Limits. Vergleiche mit unterschiedlichen Ressourcenlimits
werden abgelehnt. Nur der physische Gesamtspeicher wird für den Vergleich
auf das nächste MiB gerundet. Die Rohwerte bleiben bytegenau erhalten.
Die JVM startet im jeweiligen Messverzeichnis, sodass
GC-Protokollpfade auch unter Windows mit Laufwerksbuchstaben funktionieren.
Mit `--resume` lässt sich ein unterbrochener Komponentenvergleich bei
identischen Eingaben und Einstellungen fortsetzen. Vollständige Paare werden
anhand der Rohdaten überprüft. Unterbrochene Paare bleiben im Unterverzeichnis
`interrupted` erhalten und werden vollständig wiederholt.

Für die Fensterprüfung mit 200 und 3.000 Absätzen je Last dieselbe Abfolge
mit alten und neuen Builds ausführen. Für lokale Testpakete je Erweiterung
`--plugin MANIFEST JAR` angeben. Die Laufzeit lädt die native Bibliothek
aus dem kompilierten Laufzeitmodul. Nur vertrauenswürdige Testpakete verwenden.
Das Skript signiert sie mit einem flüchtigen Testschlüssel und erlaubt ihre
angeforderten Berechtigungen im separaten Testprofil. Mit
`--open-panel ID BEFEHL` lässt sich ein bekannter Öffnungsbefehl ausführen.
`--headless` wählt Monocle mit Softwaredarstellung. Für die Dauerläufe
`--seconds 7200` bzw. `--seconds 28800` ergänzen. Jeder Lauf benötigt ein
neues Ausgabeverzeichnis. Profile, Schlüsselmaterial und Logs lokal halten.

Mit `--extended` wird zusätzlich der Prozessstart bis zur ersten bedienbaren
Workspace-Ansicht gemessen. Der Zeitstempel wird vor dem Start der JVM erfasst.
Die Startmessung umfasst keine externen Installations- oder Startprogramme.
Der zusätzliche Ablauf öffnet die gespeicherte Datei über den asynchronen
Dateilader und prüft das Ergebnis. Je 100 Absatzsprünge in der Fließansicht,
Formatierungsänderungen eines Wortes und Volltextsuchen werden nach 30
Aufwärmschritten bis zum Layoutpuls gemessen. Sichtbarkeit des Zielabsatzes,
Formatierung, Trefferanzahl, jede Trefferposition und unveränderter Text
werden überprüft. Mit `--extended --search-diagnostics` erfasst der Test
zusätzlich die Ausführungszeit von `findAll` auf dem JavaFX-Thread
(`search_dispatch`), dessen CPU-Zeit (`search_cpu`) und die dort
allozierten Bytes (`search_allocated_bytes`). Die Messung bis zum
Layoutpuls bleibt enthalten.
Während eines zehnsekündigen Leerlaufintervalls ermittelt der Prozessmonitor
die CPU-Zeit einschließlich der erfassten Sandbox-Dienste. Der Prozentwert
bezieht sich auf einen CPU-Kern. Neuere Messungen weisen die CPU-Zeit des
Editorprozesses und der übrigen erfassten Prozesse zusätzlich getrennt aus.
Mit `--idle-only` in beiden Aufrufprofilen werden der Zeitraum unmittelbar
nach dem Aktivieren der Erweiterungen und ein zweiter zehnsekündiger
Zeitraum nach 20 Sekunden Wartezeit gemessen. Der vollständige Ablauf wird
bei dieser Diagnose nach dem Leerlauf beendet.
Für das Startziel werden mindestens 20
frische JVM-Läufe je Build verlangt. Beim Paarvergleich dafür `--pairs 20`
verwenden. Für diese anfängliche Workspace-Messung kann alternativ
`--startup-only` in beiden Aufrufprofilen und `--pairs 20 --paragraphs 200`
beim Paarvergleich angegeben werden. Der Ablauf endet nach dem ersten
Layoutpuls. Die Aktivierung von Erweiterungen und das Laden von Dokumenten
gehören zu den vollständigen Fensterläufen. Bei den Dauerläufen wird zusätzlich die relative Änderung des
belegten Java-Heaps und des residenten Prozessspeichers zwischen erstem und
letztem Schließen ausgewertet. Für die Abnahme zählt der höhere Zuwachs.

Die Fensterprüfung erfasst das Erzeugen eines Fensters ab Java-Einstieg,
Textimport aus dem Speicher, Tabwechsel, Eingabe, Undo/Redo, Wechsel zur
Seitenansicht und asynchrones Speichern. Die Layoutzeit endet beim nächsten
beobachteten Post-Layout-Puls. Mit `--extended` werden Prozessstart und
Dateiladen separat erfasst. Die tatsächliche Bildschirmausgabe erfordert
zusätzlich einen grafischen Lauf.
`dispatch_allocated_bytes` deckt nur die synchrone Ereignisverarbeitung ab.
Im Dauerlauf wird erst nach dem Schließen eine Speicherbereinigung angefordert.
Die Prozessstichproben im Abstand von etwa 50 ms können kurze Spitzen
verpassen. Die RSS-Summe zählt gemeinsam genutzte Seiten mehrfach.
Unter Linux werden externe Sandbox-Dienste über die zum Testprozess
gehörenden systemd-Einheiten erfasst. Leere Felder für Handles und E/A
bedeuten fehlende Leserechte. Die übrigen Szenarien und die historischen
Vergleiche stehen in [PERFORMANCE.md](PERFORMANCE.md).

## Suche mit geöffnetem Plugin-Panel untersuchen

In beiden Aufrufprofilen `--search-study` angeben. Allein beginnt diese
Last nach dem Öffnen der Tabs und der Aktivierung der angegebenen Plugins.
Mit `--extended --complete-pages --search-study` läuft vorher der ursprüngliche
Gesamtablauf einschließlich Eingabeserie, vollständiger Paginierung, Speichern
und erneutem Laden. Eine Kontrollmessung ohne zusätzliche Pulsbeobachter
ist mit `--extended --complete-pages --search-diagnostics` möglich.
Die Vorbereitung beeinflusst das Timing der nachfolgenden Suchaufträge.
Messergebnisse der verschiedenen Abläufe getrennt auswerten.

```sh
python3 scripts/compare-desktop.py "$OUT/search" --run search-profiles.json \
  --pairs 10 --paragraphs 200 3000 --targets
```

Jede JVM führt für die folgenden drei Abläufe jeweils 30 Aufwärmschritte und
100 Messungen aus. Für die Abnahme sind pro Größe zehn Paare mit wechselnder
Startreihenfolge vorgesehen. Beide Plugins zusammen mit geöffnetem Panel
sowie als Kontrollen jedes Plugin einzeln und der Editor allein messen.

* `search` folgt auf Scrollen, Positionieren und Formatieren. Die Prüfung
  umfasst alle Treffergrenzen. `format_search` summiert die zusammengehörigen
  Einzelzeiten, ohne die Prüfungen dazwischen.
* `isolated` sucht ohne vorangehende Formatierung. Der Messprozess wartet
  vor dem Auftrag abwechselnd 0, 3, 6, 9 oder 12 ms. Die tatsächliche Zeit
  seit dem letzten Layout beim Eintritt in den FX-Thread steht in `_phase`.
* `dialog` löst im geöffneten Suchdialog „Alle suchen“ mit zwei wechselnden
  Begriffen aus. Die Messung endet, wenn sowohl das Arbeitsfenster als auch
  der Dialog den beobachteten Layoutpuls erreicht haben. Der Test kontrolliert
  Trefferzahl, Auswahl und Sichtbarkeit des Absatzes. Die Eingabe des
  Suchbegriffs und die anschließende Kontrolle liegen außerhalb der Messung.

Die Gesamtzeit umfasst die FX-Warteschlange (`_queue`), die Vorbereitung
der Zähler (`_setup`), den Aufruf (`_dispatch`), die Wartezeiten bis zu
den beiden aufeinanderfolgenden FX-Aufträgen (`_later1`, `_later2`),
die Zeit bis zum Beginn des Layouts (`_pulse_wait`) und die Layoutphase
des Arbeitsfensters (`_layout`). Beim Dialog zählt der spätere Zeitpunkt
aus dieser Summe und `dialog_status_layout`. Die Auswertung prüft diese
Identität pro Stichprobe. `_cpu` und `_allocated_bytes` beziehen sich nur
auf die Aktion im FX-Thread. `_changes` zählt Änderungsbenachrichtigungen
des Editors und `_busy` die bei Eintritt und Abschluss beschäftigten
Plugin-Instanzen. Aktivitäten zwischen diesen beiden Stichproben können
unentdeckt bleiben. `search-phases.json` enthält die Anteile der Wartezeit
und der Aktion an der Gesamtdauer aller Stichproben, die Zahl der Stichproben
mit beobachteter Plugin-Aktivität und die Verteilung nach angeforderter
Verzögerung. Die Werte erfassen keine physische Bildschirmausgabe.

Für die Suchstudie gelten zusätzliche Ziele von höchstens 6 ms Median
bei 200 und 5 ms bei 3.000 Absätzen sowie 12 ms im p95 je Größe. Die
Auswertung weist Median, p95 und p99 und die gepaarten 95-%-Intervalle
getrennt aus. Die Wartezeit bis zum nächsten Puls bleibt vollständig
enthalten. Ein schnellerer Methodenaufruf allein erfüllt das Layoutziel
nicht. Bei den Kontextwerten wie `_phase` ist ein höherer Wert für sich
genommen kein Beleg für eine langsamere Benutzeraktion.

## Sichtbare Suchtreffer und natürliche Layoutpulse

Für diese eigenständige Messreihe in beiden Profilen `--navigation-study`
verwenden. Beide Plugins und das geöffnete Panel in beiden Profilen identisch
konfigurieren. Fünf Tabs, 30 Aufwärmschritte und 100 Messungen je Ablauf
sind vorgesehen. Den Vergleich für 200 und 3.000 Absätze getrennt auswerten.

```sh
python3 scripts/compare-desktop.py "$OUT/navigation" --run navigation-profiles.json \
  --pairs 10 --paragraphs 200 3000 --targets
```

* `direct` sucht nach einer Formatierung und prüft alle Treffer. `forced` führt
  dieselbe Suche mit den beiden zusätzlichen FX-Aufträgen und dem angeforderten
  Puls der bisherigen Messung aus. `control` führt eine leere Aktion aus.
* Bei `direct` und `control` warten passive Beobachter höchstens 40 ms auf
  einen Puls. `_observed` hält fest, ob einer eintraf. Die Rohdaten führen
  bei fehlendem Puls für `_wait` und `_layout` den Platzhalter 0. Die Zusammenfassung
  wertet diese Zeiten bewusst nicht aus.
  Ein beobachteter Puls kann von einer anderen Aktion stammen.
* `navigation` löst im Dialog „Alle suchen“ mit zwei wechselnden Begriffen
  aus. Beide ersten Treffer liegen auf derselben sichtbaren Zeile. Die
  Verzögerungen vor der Aktion betragen abwechselnd 0, 3, 6, 9 und 12 ms.
  Geprüft werden der Trefferbereich, der Statustext und die sichtbare
  Markierung im Arbeitsfenster. Die Markierung muss ihre horizontale Lage
  wechseln. Die Messung endet beim ersten passenden Post-Layout-Puls.
  Das ist ein Layoutzeitpunkt des Arbeitsfensters. Die physische Ausgabe
  und das Layout des Dialogfensters werden hier nicht gemessen.
* `navigation_scrolls` zählt Scrollanforderungen der Absatzliste.
  `navigation_pulses` zählt die beobachteten Pulse bis zum sichtbaren
  Treffer. `navigation_first` gibt die Anzahl der Treffer im ersten Puls
  je JVM an. Bei mehreren Pulsen umfasst `_wait` die Zeit bis zum Beginn
  des letzten Layouts einschließlich der vorherigen Pulse.
  `_cpu` und `_allocated_bytes` messen ausschließlich den synchronen
  Aufruf auf dem FX-Thread. Die Auswertung prüft die Vollständigkeit
  der Stichproben und die Summe der Zeitanteile. `navigation-phases.json`
  enthält die Anzahlen, den Anteil von Wartezeit und Aufruf an der
  Gesamtdauer und die Verteilung je angeforderter Verzögerung.

Je JVM sind null Scrollanforderungen und mindestens 99 Treffer im ersten
Puls vorgesehen. Für die Navigation gelten 20 ms im p95 und 33 ms im p99,
für den synchronen Aufruf 0,8 bzw. 1,5 ms im Median. Für die direkte Suche
gelten 0,2 bzw. 0,75 ms im Median. Der gepaarte Median der CPU-Zeit soll
um mindestens 25 % sinken, die Allokation um mindestens 30 %. Für
`forced` bleiben die bisherigen Ziele von 6 bzw. 5 ms im Median und
12 ms im p95 bestehen. Die Ergebnisse unterstützen die Diagnose, welche
Zeitanteile die Anwendung beeinflussen kann. Die übrigen Abnahmekriterien
erfordern eigene Messreihen.

## Gepaarte Fensterläufe

Eine lokale JSON-Datei legt die beiden Aufrufe fest. Als `--classpath` den
vollständigen Klassenpfad inklusive Messklassen angeben. Ergänzende Optionen
für Testpakete stehen in beiden Arrays. Die Platzhalter in diesem Beispiel
sind durch die tatsächlichen Pfade zu ersetzen.

```json
{
  "before": ["--classpath", "KLASSENPFAD_ALT", "--headless", "--complete-pages"],
  "after": ["--classpath", "KLASSENPFAD_NEU", "--headless", "--complete-pages"]
}
```

```sh
python3 scripts/compare-desktop.py "$OUT/pairs" --run profiles.json
python3 scripts/compare-desktop.py "$OUT/pairs" --targets
```

Mit `--run` startet das Skript die beiden Größen mit fünf abwechselnd
angeordneten Paaren. Ohne diese Option prüft es vorhandene Rohdaten und
berechnet die Auswertung erneut. `--complete-pages` wartet zusätzlich auf
das Ende der Paginierung und einen weiteren Layoutpuls. Abweichende
Seitenzahlen machen diesen Vergleich ungültig. Ohne diese Option misst
`page_view` nur die erste Darstellung einschließlich Layout. Die unmittelbar
folgende Rückkehr zur Fließansicht kann noch ausstehende Berechnungen abbrechen.
Bei einer Unterbrechung denselben `--run`-Aufruf mit `--resume` wiederholen.
Die zuvor gespeicherten Aufrufparameter müssen dabei übereinstimmen.

`--targets` schreibt zusätzlich `targets.json` mit dem Erfüllungsgrad
der gemessenen Abnahmekriterien. Absolute Grenzen werden auf den Median
der p95-Werte der einzelnen Läufe angewandt. Bei relativen Grenzen zählt
der Median der gepaarten Quotienten. Offene Kriterien werden als
`unmeasured` ausgewiesen. Ein verfehltes oder offenes Kriterium führt zu
einem Fehlerstatus. Die Prüfung auf statistisch gesicherte Rückschritte
bleibt zusätzlich bestehen.

Zeitangaben in der Fenster-CSV sind Nanosekunden. `pages` ist eine Anzahl,
`dispatch_allocated_bytes` und `heap_used_bytes` sind Bytewerte. Der Vergleich
ergänzt die CPU-Sekunden des Prozessbaums, das RSS-Maximum in Bytes und die
Summe der im GC-Protokoll des Editors gemeldeten Pausen in Millisekunden.
Bei einmaligen Aktionen pro JVM ist der ausgewiesene Wert der Median der
Läufe. Ein p95 über Eingaben bezieht sich auf jeweils 100 Ereignisse pro JVM.

## Komponentenvergleich vom 22. Dezember 2026

Linux x86-64, OpenJDK 25.0.5.1, JavaFX 25.0.4, zwei JVM-sichtbare CPUs.
Die Messung verwendet den oben beschriebenen Paarvergleich und den
Ausgangsstand der Entwicklungsversion 1.2.0. Die Texte enthalten pro Zeile
fett und kursiv markierte Bereiche, Code und einen Link. Die Schreibprüfung
verlangt eine identische Markdown-Ausgabe. Die Leseprüfung vergleicht Text
und Dekorationen mit dem Referenzdokument innerhalb desselben Prozesses.

| Zeilen und Vorgang | Median CPU-Zeit vorher → nachher | Median allokierte Bytes vorher → nachher |
| --- | ---: | ---: |
| 200, schreiben | 1,45 → 0,86 ms | 1,01 → 0,31 MB |
| 3.000, schreiben | 9,16 → 3,93 ms | 13,39 → 4,36 MB |
| 200, lesen | 1,81 → 1,45 ms | 1,52 → 1,09 MB |
| 3.000, lesen | 8,25 → 7,49 ms | 18,60 → 13,64 MB |

MB sind hier 1.000.000 Bytes. Die CPU-Zeit beim Lesen von 200 Zeilen streut
zu stark für eine Freigabe anhand des 5-%-Kriteriums. Bei 3.000 Zeilen
blieb das p95 der verstrichenen Lesezeit im Paarvergleich praktisch gleich.
Der Writer durchläuft Formatierungen und Absatzgrenzen in Textreihenfolge.
Nur bei einer Zusammenführung werden neue Inline-Objekte angelegt.
Die Messungen belegen keine Freigabe auf einem 4-GB-Rechner.

## Fenstervergleich vom 23. Dezember 2026

Fünf JVM-Paare pro Dokumentgröße mit fünf Tabs, zwei aktiven Erweiterungen
und vollständiger Paginierung. Linux x86-64, vier CPUs, 22 GiB RAM,
OpenJDK 25.0.5.1, JavaFX 25.0.4 mit Softwaredarstellung. Die JVM war auf
zwei sichtbare CPUs begrenzt. Als Ausgangsstand wurden die zuvor
eingecheckten Text- und Markdown-Komponenten sowie ältere Erweiterungspakete
verwendet. Der übrige Editorstand entsprach in beiden Builds einander.
Der Vergleich umfasst die Optimierungen vor dem zusätzlichen Textexport.

| Messgröße | 200 Absätze vorher → nachher | 3.000 Absätze vorher → nachher |
| --- | ---: | ---: |
| CPU-Zeit des Ablaufs | 33,99 → 25,83 s | 39,78 → 30,87 s |
| Spitzen-RSS | 581 → 586 MiB | 794 → 616 MiB |
| Eingabe bis Layout, p95 | 55,92 → 29,22 ms | 77,15 → 45,64 ms |
| Synchrone Allokation pro Eingabe, p95 | 1.214 → 46 KiB | 6.509 → 45 KiB |
| Vollständige Paginierung | 524 → 428 ms | 5.026 → 1.878 ms |
| GC-Pausen gesamt | 423 → 379 ms | 748 → 464 ms |

Die Seitenzahlen stimmen in allen Läufen überein (6 bzw. 84 Seiten).
Die CPU-Zeit, Eingabeallokation und Eingabelatenz verbesserten sich in beiden
Größen. Der Speichergewinn ist bei großen Dokumenten belastbar. Die Streuung
bei Tabwechseln und mehreren weiteren Messgrößen lässt die Freigabe offen.
Die absoluten Latenzgrenzen sowie der relative CPU- und Speichergewinn der
Abnahmekriterien wurden noch nicht erreicht. Die Auswertung auf Windows und
Linux mit der verbindlichen Hardwaregrenze steht aus.

### Ergänzender Komponentenvergleich zum Textexport

Der direkte Textexport reduziert die Allokation für 1.000 Fragmente von
107.112 auf 28.104 Byte und für 10.000 Fragmente von 995.208 auf 280.104 Byte
(72 bis 74 Prozent). Der Vergleich mit dem zuvor optimierten Textpuffer
umfasst jeweils fünf JVM-Paare. Der CPU-Median sinkt bei 1.000 abwechselnd
formatierten Fragmenten von 98 auf 66 µs und bei 10.000 gleich formatierten
Fragmenten von 924 auf 648 µs. Die beiden Verbesserungen sind anhand der
Paarintervalle abgesichert. Bei den übrigen Zeitmessungen bleibt die
Streuung zu groß. Die Formatierungsbereiche werden weiterhin mit dem
bewährten Verfahren exportiert.

Der erneute Markdown-Komponentenvergleich vom 23. Dezember mit dem finalen
Textexport bestätigt die vorherigen Ergebnisse. Der CPU-Median des Writers
sank bei 200 Absätzen von 1,38 auf 0,87 ms und bei 3.000 Absätzen von 9,29
auf 4,07 ms. Bei 3.000 Absätzen sank die Allokation von 13,32 auf 4,36 MB.
Die Leseallokationen sanken von 1,52 auf 0,98 MB bzw. von 18,60 auf 13,64 MB.
Die CPU-Zeit beim Lesen von 3.000 Absätzen sank von 8,51 auf 7,66 ms.
Bei 200 Absätzen streute der CPU-Gewinn beim Lesen zu stark für eine Freigabe.

### Erweiterter Fenstervergleich mit aktiven Erweiterungen

Fünf weitere JVM-Paare pro Größe, mit dem direkten Textexport, zwei aktiven
Erweiterungen und vollständiger Paginierung. Die Läufe enthielten zusätzlich
Dateiladen, Absatzsprünge, Formatierungsänderungen und Volltextsuche.
Alle Ergebnisprüfungen waren in sämtlichen 20 Läufen erfolgreich.

| Messgröße | 200 Absätze vorher → nachher | 3.000 Absätze vorher → nachher |
| --- | ---: | ---: |
| CPU-Zeit des Ablaufs | 50,00 → 40,79 s | 77,71 → 50,82 s |
| Spitzen-RSS | 638 → 641 MiB | 876 → 649 MiB |
| Synchrone Allokation pro Eingabe, p95 | 1.214 → 45 KiB | 6.510 → 44 KiB |
| Eingabe bis Layout, p95 | 59,67 → 26,73 ms | 80,09 → 46,22 ms |
| Rückgängig, p95 | 26,47 → 16,47 ms | 43,13 → 14,15 ms |
| Tabwechsel, p95 | 117,99 → 153,11 ms | 115,23 → 134,88 ms |
| Dateiladen | 46,87 → 82,95 ms | 282,89 → 164,73 ms |
| Scrollen, p95 | 26,27 → 20,78 ms | 29,90 → 22,41 ms |
| Formatieren, p95 | 52,17 → 25,56 ms | 82,81 → 38,25 ms |
| Suche, p95 | 17,98 → 15,56 ms | 19,25 → 20,46 ms |
| Vollständige Paginierung | 434 → 564 ms | 5.849 → 2.520 ms |
| GC-Pausen gesamt | 474 → 407 ms | 1.234 → 590 ms |
| CPU unmittelbar nach Aktivierung, 10 s | 2,21 → 6,78 % | 14,88 → 14,67 % |

Die Allokation pro Eingabe und das Rückgängigmachen verbesserten sich in
beiden Größen belastbar. Bei 3.000 Absätzen bestätigen die Paarintervalle
auch die Verbesserungen bei CPU-Zeit, Spitzen-RSS, Formatieren, Paginierung
und GC-Pausen. Im Leerlaufintervall nach Erweiterungsaktivierung zeigt der
kleine Ablauf einen gesicherten Rückschritt. Die übrigen Werte streuen
teilweise erheblich. Die Abnahmekriterien sind in beiden Größen verfehlt.

### Formatierung im Textpuffer

Der Positionsindex bleibt bei reinen Formatierungsänderungen erhalten.
Zeichen- und Absatzformatierungen ersetzen den betroffenen zusammenhängenden
Bereich direkt. Die Rückgängig-Funktion stellt den vorherigen Bereich wieder
her. Bei veränderlichen atomaren Einheiten wird der Exportindex wie zuvor
invalidiert. Der zusätzliche Test prüft 100 deterministische Folgen aus
Zeichen- und Absatzformatierungen, Undo und Redo mit Emoji und leerem
Schlussabsatz.

| Fragmente / Vorgang mit Undo | CPU-Median vorher → nachher | p95 allokierte Byte vorher → nachher |
| --- | ---: | ---: |
| 10.000, Zeichen am Anfang | 652 → 43 µs | 81.128 → 1.144 |
| 10.000, Zeichen in der Mitte | 641 → 24 µs | 81.128 → 1.144 |
| 50.000, Zeichen am Ende | 3.446 → 7 µs | 401.128 → 1.144 |
| 50.000, Absatz am Anfang | 3.657 → 93 µs | 401.128 → 1.144 |
| 50.000, Absatz in der Mitte | 3.629 → 28 µs | 401.128 → 1.144 |
| 50.000, 1.000 Fragmente formatieren | 33,29 → 0,31 ms | 621.672 → 221.704 |

Alle sieben Vorgänge je Dokumentgröße verbesserten sich anhand der fünf
Paarintervalle bei CPU-Zeit, Wandzeit und Allokation. 149 Textpuffer- und
173 Editor-Tests (einschließlich Formatierung und Koordinaten) bestanden.
Die Komponentenzeiten enthalten kein JavaFX-Layout.

### Leerlaufdiagnose mit fokussiertem Cursor

`IdleProbe` prüft das Blinken des Cursors über zehn Sekunden und dessen
Anhalten nach einem Fokuswechsel. Für diesen Langzeitmesswert werden fünf
unabhängige JVM-Paare pro Größe verwendet. Ein reproduzierbarer Aufruf lautet
mit den oben kompilierten Messklassen wie folgt.

```sh
python3 scripts/benchmark-components.py --probes "$PROBES" \
  --before "$BEFORE" --after "$AFTER" --output "$OUT/idle" \
  --case perf.IdleProbe:200 --case perf.IdleProbe:3000 \
  --long-window --samples 1 --warmup 0
```

Eine untersuchte alternative Cursorsteuerung reduzierte die Allokation
pro zehn Sekunden bei 200 Absätzen von 524.560 auf 116.360 Byte und bei
3.000 Absätzen von 524.736 auf 116.344 Byte. Die CPU-Mediane lagen bei
2,4 → 2,6 bzw. 5,4 → 3,6 Prozent eines CPU-Kerns. Die Paarintervalle
waren für die CPU-Zeit breit und das verwendete 5-%-Kriterium blieb offen.
Alle Funktionsprüfungen waren erfolgreich. Die alternative Steuerung wurde
wegen der offenen CPU-Auswirkung verworfen. Die Leerlaufdiagnose bleibt
für weitere Versuche verfügbar.

### Leerlauf nach Aktivierung der Erweiterungen

Fünf weitere JVM-Paare mit 200 Absätzen, fünf Tabs und zwei aktiven
Erweiterungen untersuchen den früheren Leerlaufrückschritt. Die CPU-Mediane
in den ersten zehn Sekunden lagen bei 2,41 → 3,72 % eines CPU-Kerns. Davon
entfielen 2,41 → 3,62 % auf den Editorprozess. Nach zusätzlichen 20 Sekunden
Wartezeit lagen die Gesamtwerte bei 0,40 → 0,30 %. Damit liegt der Median
des optimierten Ablaufs im späteren Leerlauf unter dem Abnahmegrenzwert.
Der gepaarte CPU-Vergleich unmittelbar nach Aktivierung streut weiterhin;
der frühere signifikante Rückschritt konnte in dieser Wiederholung nicht
bestätigt werden. Die Prüfung mit 3.000 Absätzen, auf den Referenzrechnern
und mit normaler Grafikausgabe steht aus.

## Fenstervergleich unter 2-Kern-/4-GiB-Prozesslimit

Linux, fünf JVM-Paare pro Dokumentgröße ohne aktive Erweiterungen, fünf Tabs,
Softwaredarstellung und vollständige Paginierung. Die CPU-Affinität umfasste
zwei logische CPUs, die cgroup-v2-Prozessgruppe war auf zwei CPU-Kerne,
4 GiB Speicher und 0 Byte Swap begrenzt. Die zugrunde liegende Maschine
verfügte über vier logische CPUs und rund 22 GiB RAM. Diese Messung prüft die
Anwendung unter begrenzten Prozessressourcen. Die Abnahme auf einem Rechner
mit insgesamt 4 GB RAM steht weiterhin aus. Die Ausgangsfassung entspricht
dem vorherigen Fenstervergleich, die neue Fassung enthält zusätzlich den
optimierten Textexport und die Formatierungsänderungen.

| Messgröße | 200 Absätze vorher → nachher | 3.000 Absätze vorher → nachher |
| --- | ---: | ---: |
| CPU-Zeit, s | 41,88 → 30,70 | 62,26 → 38,33 |
| Spitzen-RSS, MiB | 455,86 → 448,81 | 674,38 → 488,60 |
| Eingabe bis Layout p95, ms | 61,86 → 29,43 | 88,87 → 31,27 |
| Allokation pro Eingabe p95, KiB | 1195,27 → 34,70 | 6494,59 → 34,90 |
| GC-Pausen gesamt, ms | 454,82 → 358,28 | 1013,92 → 486,82 |
| Tabwechsel p95, ms | 146,29 → 111,83 | 136,01 → 154,33 |
| Undo p95, ms | 19,65 → 11,33 | 59,10 → 13,65 |
| Speichern, ms | 71,40 → 43,56 | 95,21 → 68,66 |
| Vollständige Paginierung, ms | 642,03 → 670,18 | 5468,18 → 2739,48 |
| Dateiladen, ms | 88,01 → 88,29 | 225,06 → 185,67 |
| Früher Leerlauf, % eines Kerns | 3,21 → 4,61 | 5,13 → 4,62 |
| Scrollen p95, ms | 21,92 → 21,06 | 31,49 → 21,78 |
| Formatieren p95, ms | 47,81 → 24,77 | 91,89 → 29,65 |
| Suche p95, ms | 16,24 → 15,58 | 19,66 → 19,52 |

Die Seitenzahlen (6 und 84) und alle funktionalen Prüfungen stimmen überein.
Bei 3.000 Absätzen sind die Verbesserungen für CPU-Zeit, RSS, Eingabelatenz,
Allokation, GC-Pausen, Undo, Paginierung, Scrollen und Formatieren statistisch
abgesichert. Die Eingabelatenz erreicht mit 31,27 ms das Ziel großer
Dokumente. Bei 200 Absätzen liegen die belastbaren Verbesserungen bei
Eingabelatenz, Allokation und Undo. In beiden Größen liegen die absoluten
RSS-Werte unter den Grenzwerten. Der verlangte relative Rückgang des RSS
und der CPU-Zeit bleibt offen. Der kleine Eingabe-p95, beide Tabwechsel,
die große Paginierung, das relative Dateiöffnungsziel sowie der frühe
Leerlauf verfehlen die jeweiligen Grenzen. Die Startmessung umfasst bislang
fünf statt zwanzig Wiederholungen je Build. Die Langzeitmessungen fehlen.
Die Paarintervalle zeigen in dieser Messung keinen statistisch gesicherten
Rückschritt über fünf Prozent. Mehrere Messgrößen bleiben unentschieden.

## Komponentenvergleich vom 26. Dezember 2026

Die Kapitelberechnung zählt Wörter nur in den Abschnitten ab der ersten
Überschrift. Bei fehlenden Überschriften entfällt der Zähldurchlauf. Ein
Index pro Kapitel verknüpft die Abschnittsgrenzen mit den kumulierten
Wortzahlen. `ChapterProbe` prüft Titel, Ebenen, Grenzen und Wortzahlen
einschließlich verschachtelter Kapitel und Unicode-Zeichen.

| Absätze / Gliederung | Median CPU vorher → nachher | p95 Allokation in Byte vorher → nachher |
| --- | ---: | ---: |
| 200, ohne Überschrift | 149 → 39 µs | 400 → 24 |
| 200, eine Überschrift | 315 → 239 µs | 704 → 368 |
| 200, verschachtelt | 358 → 182 µs | 7.576 → 6.848 |
| 3.000, ohne Überschrift | 971 → 98 µs | 376 → 0 |
| 3.000, eine Überschrift | 1.057 → 780 µs | 680 → 368 |
| 3.000, verschachtelt | 1.779 → 1.000 µs | 116.864 → 101.408 |

Linux, zehn JVM-Paare pro Größe, 100 Aufwärmschritte und 200 Messungen.
Die CPU-Mediane und Allokationswerte sind in allen sechs Fällen durch die
Paarintervalle abgesichert. Der p95 der Dauer bei 200 Absätzen mit
verschachtelten Kapiteln bleibt offen. Der Vergleich misst die
Kapitelberechnung ohne JavaFX-Layout.

### Export mit Emoji

Ein Emoji-Fragment hält den zuletzt berechneten UTF-16-Text zusammen mit
seiner Unicode-Schreibweise. Änderungen an der Schreibweise führen zu einer
Neuberechnung. Eigene Emoji-Implementierungen werden bei jedem Zugriff
aufgerufen. Der Komponentenvergleich mit `MixedExportProbe` enthält alle
20 Fragmente ein Emoji und prüft die vollständige Dekorationsliste.

| Fragmente / Formatierung | Median CPU vorher → nachher | p95 Allokation in Byte vorher → nachher |
| --- | ---: | ---: |
| 500, einheitlich | 2,13 → 0,99 ms | 2.882.704 → 17.704 |
| 500, abwechselnd | 2,35 → 1,03 ms | 2.889.384 → 24.384 |
| 2.000, einheitlich | 34,15 → 12,96 ms | 44.530.504 → 70.504 |
| 2.000, abwechselnd | 32,59 → 20,50 ms | 44.563.992 → 103.992 |

Linux, fünf JVM-Paare pro Größe, 30 Aufwärmschritte und 100 Messungen.
Alle aufgeführten Ergebnisse sind anhand der Paarintervalle abgesichert.
Die Messung betrifft wiederholte Exporte nach dem ersten Aufbau des Puffers.
Beim p95 der verstrichenen Zeit für 2.000 abwechselnd formatierte Fragmente
bleibt das Ergebnis offen.

### Start bis zum ersten Layoutpuls

Am 26. Dezember wurden 20 Paare frischer JVMs ohne Erweiterungen unter dem
beschriebenen 2-Kern-/4-GiB-Prozesslimit gemessen. Die erste bedienbare
Workspace-Ansicht erreichte im Median 3,907 → 3,836 Sekunden. Der Median
der gepaarten Quotienten betrug 0,984, das 95-%-Intervall 0,963 bis 0,998.
Der gemessene Zeitgewinn von rund 1,6 Prozent verfehlt das relative Ziel von
40 Prozent und die absolute Grenze von drei Sekunden. Die Messung endet
vor dem Laden von Dokumenten und der Aktivierung von Erweiterungen.

### Gesamtlauf mit beiden Plugins

Unter Linux mit Monocle, fünf Tabs und geöffnetem Plugin-Panel wurden je
Dokumentgröße fünf alternierende Paare mit frischen JVMs gemessen. Der
Rechner hatte vier Kerne und rund 23 GiB RAM. Die JVM sah zwei Prozessoren.
Die Tabelle zeigt die Mediane der Laufwerte, bei wiederholten Aktionen
die Mediane der jeweiligen p95. Die relative Abnahme verwendet die
Quotienten innerhalb der Paare.

| Messwert | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| CPU-Zeit, s | 52,66 → 30,23 | 52,38 → 37,29 |
| Spitzen-RSS, MiB | 635,18 → 639,64 | 875,69 → 666,49 |
| Eingabe bis Layout p95, ms | 48,37 → 16,81 | 48,88 → 17,66 |
| Allokation pro Eingabe p95, KiB | 1211,04 → 44,77 | 6509,34 → 46,12 |
| GC-Pausen gesamt, ms | 506,87 → 284,26 | 769,53 → 371,77 |
| Tabwechsel p95, ms | 118,32 → 82,76 | 84,09 → 95,20 |
| Undo p95, ms | 20,93 → 13,52 | 23,04 → 13,88 |
| Speichern, ms | 21,74 → 19,09 | 40,93 → 40,67 |
| Vollständige Paginierung, ms | 392,99 → 402,37 | 4843,99 → 1152,94 |
| Dateiladen, ms | 57,45 → 60,76 | 178,56 → 114,98 |
| Früher Leerlauf, % eines Kerns | 2,51 → 3,02 | 12,67 → 15,92 |
| Scrollen p95, ms | 21,32 → 19,25 | 19,05 → 18,98 |
| Formatieren p95, ms | 27,89 → 16,14 | 38,87 → 16,13 |
| Suche p95, ms | 16,11 → 14,15 | 17,92 → 14,39 |

Die Seitenzahlen blieben bei 6 und 84. Bei 200 Absätzen bestanden 8 von
14 geprüften Zielen. CPU-Zeit, Spitzen-RSS, GC-Pausen, Eingabe, Dateiladen
und früher Leerlauf verfehlten die Vorgaben. Bei 3.000 Absätzen bestanden
10 von 14. CPU-Zeit, Spitzen-RSS, Dateiladen und früher Leerlauf blieben
über den Zielwerten. Die Paginierung sank im Paarvergleich um 71,6 %.

Bei 200 Absätzen stieg der Median der Suche bis zum Layout von 7,25 auf
13,28 ms. Der gepaarte Faktor 1,85 mit 95-%-Intervall 1,65 bis 2,18
belegt einen Rückschritt trotz bestandenem p95-Ziel. Bei 3.000 Absätzen
zeigte der Vergleich keinen statistisch gesicherten Rückschritt.

### Suchdiagnose mit beiden Plugins

In fünf weiteren Paaren mit 200 Absätzen wurden je Lauf nach 30
Aufwärmschritten 100 Suchen geprüft. Alle Trefferpositionen stimmten.
Der Median bis zum Layout stieg von 6,83 auf 11,06 ms. Der gepaarte
Faktor betrug 1,83 (95-%-Intervall 1,09 bis 1,92). Die direkte
Ausführungszeit von `findAll` lag bei 287 bzw. 330 µs. Der gepaarte
Faktor von 0,95 (0,88 bis 1,42) lässt die Veränderung offen. Auch der
CPU-Zeitvergleich bleibt offen. Die Allokation sank von 81.152 auf
19.312 Byte je Suche. Der größte Teil der gemessenen Latenz liegt
außerhalb von `findAll`. Die Ursache des Rückschritts bleibt offen.

### Textexport bei reinen Textdokumenten

Der Versuch überspringt für ursprüngliche Textstücke die erneute
Einheitensuche, sofern das Original ausschließlich aus einfachen
Textobjekten besteht. Eingefügte Einheiten und gemischte Originale
verwenden die bestehende Prüfung. Je Größe wurden fünf Paare mit
30 Aufwärm- und 100 Messschritten geprüft.

| Fragmente | CPU-Median einheitlich, µs | CPU-Median wechselnd, µs |
|---|---:|---:|
| 1.000 | 130,39 → 65,64 | 77,60 → 36,37 |
| 10.000 | 730,73 → 301,26 | 893,80 → 434,53 |

Die CPU-Mediane für den reinen Textexport sanken in allen vier Fällen
statistisch gesichert. Die Allokation im p95 stieg um 8 Byte je Export.
Die Kontrollen für Stilbereiche sowie Dokumente mit Emojis zeigten
keinen gesicherten Rückschritt. Mehrere Zeitvergleiche bleiben offen.

Im Editor mit beiden Plugins, 200 Absätzen und fünf weiteren Paaren
sank die direkte Suchzeit im Paarvergleich um 24 % (Faktor 0,76,
95-%-Intervall 0,70 bis 0,84). Der Median bis zum Layout blieb offen
(Faktor 1,004, Intervall 0,962 bis 1,068). Das p95 der Tabwechsel
stieg von 105,93 auf 121,32 ms. Alle fünf Paare überschritten die
5-%-Grenze (Faktor 1,081, Intervall 1,061 bis 1,320).
Die Variante wurde verworfen.

### Einzellauf mit Aufgaben-Plugin

Linux mit Monocle, fünf Tabs und je fünf Paaren pro Größe.
Die Werte folgen der gleichen Auswertung wie beim Gesamtlauf.

| Messwert | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| CPU-Zeit, s | 50,90 → 38,16 | 69,69 → 46,48 |
| Spitzen-RSS, MiB | 560,58 → 555,20 | 794,32 → 568,21 |
| Eingabe bis Layout p95, ms | 51,34 → 23,50 | 68,35 → 30,20 |
| Allokation pro Eingabe p95, KiB | 1213,82 → 45,97 | 6509,57 → 46,19 |
| GC-Pausen gesamt, ms | 554,14 → 358,46 | 879,61 → 538,15 |
| Tabwechsel p95, ms | 113,82 → 119,57 | 110,78 → 107,26 |
| Undo p95, ms | 19,94 → 13,84 | 34,09 → 13,26 |
| Speichern, ms | 20,78 → 24,43 | 50,73 → 40,45 |
| Vollständige Paginierung, ms | 469,87 → 390,71 | 5094,60 → 1397,72 |
| Dateiladen, ms | 65,74 → 67,46 | 170,98 → 125,77 |
| Früher Leerlauf, % eines Kerns | 29,69 → 32,44 | 45,28 → 34,26 |
| Scrollen p95, ms | 21,94 → 21,56 | 21,50 → 20,80 |
| Formatieren p95, ms | 38,81 → 24,32 | 61,86 → 18,96 |
| Suche p95, ms | 15,70 → 14,19 | 17,54 → 19,06 |
| Direkte Suche p95, ms | 0,58 → 0,56 | 3,42 → 3,24 |
| Suchallokation p95, KiB | 79,25 → 18,86 | 1185,59 → 267,24 |

Bei 200 Absätzen bestanden 7 von 14 geprüften Zielen. Verfehlte Ziele
CPU-Zeit, Spitzen-RSS, Eingabe bis Layout p95, GC-Pausen gesamt, Tabwechsel p95, Dateiladen, Früher Leerlauf.


Bei 3000 Absätzen bestanden 8 von 14 geprüften Zielen. Verfehlte Ziele
CPU-Zeit, Spitzen-RSS, GC-Pausen gesamt, Tabwechsel p95, Dateiladen, Früher Leerlauf.

### Einzellauf mit geöffnetem Plugin-Panel

Linux mit Monocle, fünf Tabs und je fünf Paaren pro Größe.
Die Werte folgen der gleichen Auswertung wie beim Gesamtlauf.

| Messwert | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| CPU-Zeit, s | 35,54 → 27,70 | 50,74 → 32,24 |
| Spitzen-RSS, MiB | 532,42 → 534,84 | 771,78 → 548,93 |
| Eingabe bis Layout p95, ms | 38,31 → 16,69 | 48,30 → 17,53 |
| Allokation pro Eingabe p95, KiB | 1200,43 → 39,70 | 6498,86 → 38,61 |
| GC-Pausen gesamt, ms | 364,31 → 270,84 | 737,39 → 328,11 |
| Tabwechsel p95, ms | 88,99 → 94,32 | 94,24 → 89,64 |
| Undo p95, ms | 13,66 → 11,37 | 24,82 → 13,83 |
| Speichern, ms | 21,07 → 16,87 | 39,17 → 33,05 |
| Vollständige Paginierung, ms | 351,12 → 362,06 | 4389,92 → 1060,03 |
| Dateiladen, ms | 69,74 → 72,98 | 169,95 → 122,49 |
| Früher Leerlauf, % eines Kerns | 7,50 → 5,32 | 2,62 → 4,71 |
| Scrollen p95, ms | 19,07 → 18,91 | 19,72 → 18,73 |
| Formatieren p95, ms | 24,32 → 15,80 | 45,07 → 15,63 |
| Suche p95, ms | 9,86 → 14,26 | 18,36 → 14,16 |
| Direkte Suche p95, ms | 0,35 → 0,34 | 2,98 → 2,41 |
| Suchallokation p95, KiB | 79,25 → 18,86 | 1185,59 → 267,24 |

Bei 200 Absätzen bestanden 8 von 14 geprüften Zielen. Verfehlte Ziele
CPU-Zeit, Spitzen-RSS, Eingabe bis Layout p95, GC-Pausen gesamt, Dateiladen, Früher Leerlauf.

Rückschritt bei `search.median` im Paarvergleich um 65,3 % (95-%-Intervall 1,640 bis 1,794).
Rückschritt bei `search.p95` im Paarvergleich um 46,0 % (95-%-Intervall 1,145 bis 1,679).

Bei 3000 Absätzen bestanden 10 von 14 geprüften Zielen. Verfehlte Ziele
CPU-Zeit, Spitzen-RSS, Dateiladen, Früher Leerlauf.

Rückschritt bei `search.median` im Paarvergleich um 145,5 % (95-%-Intervall 2,245 bis 2,599).

### Formatieren und anschließende Suche

Zur Einordnung wurden je Durchlauf die Zeiten von Formatierung und
direkt folgender Suche anhand der gemeinsamen Stichprobennummer summiert.
Die Summe enthält beide Layoutmessungen. Die Prüfung der einzelnen
Aktionen bleibt bestehen.

| Konfiguration | Absätze | Median, ms | p95, ms |
|---|---:|---:|---:|
| Aufgaben-Plugin | 200 | 28,20 → 25,38 | 50,53 → 32,86 |
| Aufgaben-Plugin | 3.000 | 55,52 → 27,21 | 74,10 → 36,26 |
| Plugin mit geöffnetem Panel | 200 | 28,24 → 28,02 | 30,62 → 29,08 |
| Plugin mit geöffnetem Panel | 3.000 | 28,93 → 28,28 | 57,64 → 29,11 |
| Beide Plugins | 200 | 27,99 → 27,92 | 42,45 → 29,39 |
| Beide Plugins | 3.000 | 28,88 → 28,23 | 45,35 → 29,45 |

Alle oberen Intervallgrenzen der gepaarten Summen lagen unter 1,05.
Die Einzelmessung der Suche bis zum Layout bleibt auffällig. Die
direkte Suche bei geöffnetem Panel blieb bei 200 Absätzen im p95
mit 0,35 → 0,34 ms innerhalb der Toleranz.

### Leerlauf mit dem Aufgaben-Plugin

Je Größe fünf Paare mit zehn Sekunden Messung nach Aktivierung, 20 Sekunden
Wartezeit und weiteren zehn Sekunden Messung. Prozentwerte beziehen sich
auf einen CPU-Kern.

| Absätze | Früh, % | Nach Wartezeit, % |
|---:|---:|---:|
| 200 | 22,53 → 23,11 | 0,30 → 0,40 |
| 3000 | 27,23 → 29,62 | 0,30 → 0,30 |

Der spätere Median lag bei beiden Größen unter 0,5 %. Bei 200 Absätzen
bleibt der relative Vergleich offen. Der frühe Leerlauf überschritt
in beiden Fällen die Grenze. Eine separate Profilierung der ersten
zehn Sekunden bei 3.000 Absätzen lieferte 30 CPU-Stichproben des Editors.
Darunter waren zwei direkte Treffer in der Zuordnung von Plugin-Bereichen
und drei in der Emoji-Erkennung. Die Stichprobe erlaubt keine belastbare
Aufteilung der CPU-Zeit.

### Positionsübersetzung für Plugin-Darstellungen

`de.richmarkdown.api.PluginRangeProbe` vergleicht die Zuordnung von
Widgets und Markierungen mit der Positionsumrechnung des Textpuffers.
Die Lasten umfassen den Dokumentanfang, das Ende, alle Beispielabsätze
und einen Bereich mit Emoji. Je Größe wurden fünf Paare mit 30
Aufwärm- und 100 Messschritten ausgeführt.

Der Abbruch nach dem letzten angeforderten Bereich senkte die CPU-Zeit
für ein Widget am Anfang bei 200 Absätzen von 942 auf 25 µs und bei
3.000 Absätzen von 5.445 auf 24 µs. Die Allokation sank von 1.477.568
bzw. 21.125.192 auf jeweils 5.144 Byte. Bei einer Markierung am Ende
des kleinen Dokuments stieg die CPU-Zeit von 594 auf 982 µs.
Die Wiederholung mit 150 Aufwärm- und 200 Messschritten bestätigte
einen Rückschritt der verstrichenen Zeit im p95 (Faktor 1,27,
95-%-Intervall 1,08 bis 2,14). Der alternative Ansatz mit einer
vorab gekürzten Liste zeigte ebenfalls einen Rückschritt am Ende.
Beide Varianten wurden verworfen.

### Suchdialog und Zeit bis zum Layout

Zehn abwechselnde Paare frischer JVMs je Größe, fünf Tabs und beide
Plugins mit geöffnetem Panel. Der Vergleich isoliert die Änderung an
Textpuffer und Suche gegenüber dem Stand nach der Kapiteloptimierung.
Die Plugin-Builds sind auf beiden Seiten identisch. Linux, Monocle,
Softwaredarstellung, zwei für die JVM sichtbare Prozessoren, 768 MiB
maximaler Java-Heap. Der Rechner hatte vier logische Prozessoren und
rund 23 GiB RAM. Der Lauf ist keine Abnahme unter der 4-GB-Grenze.

| Messgröße, Median je Lauf und dann über die Läufe | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| Suche nach Formatierung bis Layout, ms | 7,58 → 7,22 | 13,31 → 13,37 |
| Dieselbe Suche bis Layout, p95 in ms | 10,16 → 9,63 | 14,43 → 14,38 |
| Direkter Aufruf von `findAll`, ms | 0,242 → 0,151 | 1,936 → 0,580 |
| Allokation pro `findAll`, Byte | 19.056 → 8.904 | 273.400 → 123.248 |
| Formatierung plus Suche, ms | 25,30 → 25,19 | 27,79 → 27,87 |
| Isolierte Suche bis Layout, ms | 9,62 → 9,59 | 9,67 → 9,62 |
| Dialog bis Layout beider Fenster, ms | 12,02 → 11,93 | 19,70 → 12,24 |
| Dialog bis Layout beider Fenster, p95 in ms | 19,16 → 19,03 | 25,57 → 19,27 |
| Dialog bis Layout beider Fenster, p99 in ms | 19,86 → 19,99 | 30,59 → 20,13 |
| Synchrone Dialogaktion, ms | 1,120 → 0,758 | 6,111 → 1,207 |
| CPU-Zeit der Dialogaktion, ms | 1,145 → 0,774 | 6,204 → 1,233 |
| Allokation pro Dialogaktion, Byte | 170.176 → 20.944 | 2.356.472 → 135.256 |
| CPU-Zeit aller erfassten Prozesse, s | 33,76 → 33,40 | 35,31 → 32,34 |
| Spitzen-RSS, MiB | 584 → 582 | 604 → 623 |

Die Treffergrenzen werden über den Positionsindex auf Editorpositionen
abgebildet. Der Textpuffer hält höchstens einen vollständigen Text mit
bis zu 262.144 UTF-16-Codeeinheiten vor. Textänderungen verwerfen ihn
vor der Benachrichtigung der Längenbeobachter. Formatierungen lassen den
Text gültig. Bei veränderlichen Einheiten wie Emojis erfolgt ein neuer
Export einschließlich Aktualisierung der Positionen. Trefferlisten,
Formatfilter und Suchoptionen werden jeweils neu ausgewertet.

Der gepaarte Zeitfaktor des Dialogs bis zum Layout lag bei 0,999
(95-%-Intervall 0,967 bis 1,010) und 0,619 (0,602 bis 0,631).
Bei großen Dokumenten sank auch der p95 mit Faktor 0,751
(0,737 bis 0,760). Der Spitzen-RSS bleibt dort mit einem Faktor
von 1,039 (0,861 bis 1,139) ungeklärt. Das geringere Allokationsvolumen
der Aktion lässt keinen direkten Schluss auf den Spitzenverbrauch zu.

Nach dem Formatieren entfielen im neuen Stand 89,9 % bzw. 91,8 % der
gesamten Suchzeit auf das Warten zwischen dem zweiten FX-Auftrag und dem
Layoutbeginn. Die Wartezeit stieg bei 3.000 Absätzen im Median von
10,19 auf 12,53 ms, während der direkte Aufruf schneller wurde.
Das Intervall der Gesamtdauer der Suche reicht dort von 0,996 bis 1,085.
Die Summe aus Formatierung und Suche liegt bei 0,999 (0,988 bis 1,009).
Bei isolierter Suche mit 0 bzw. 12 ms angeforderter Verzögerung betrugen
die Mediane bis zum Layout bei 200 Absätzen 15,84 bzw. 3,60 ms und bei
3.000 Absätzen 15,86 bzw. 3,57 ms. Der Startzeitpunkt innerhalb der
Pulsfolge beeinflusst die Messung wesentlich. Die neuen Medianziele
bleiben offen. Das p95-Ziel von 12 ms erreicht in dieser Reihe allein
die Suche nach dem Formatieren bei 200 Absätzen.

### Suche nach erneutem Laden im vollständigen Ablauf

Je Größe zehn abwechselnde Paare mit beiden Plugins, geöffnetem Panel,
vollständiger Paginierung und erneuter Dateiladung. Der ältere Stand ist
die rekonstruierte Ausgangsversion vor den Optimierungen einschließlich
der damaligen Plugin-Builds. Der Vergleich umfasst daher auch Änderungen
vor der Suchoptimierung. Das erste, durch eine längere Unterbrechung
beeinflusste Experiment ohne Phasenmessung bleibt außer Wertung.
Beim späteren Neustart während der Messreihe mit Pulsbeobachtern waren
zwei Paare pro Größe vollständig. Die Prüfung der Rohdaten und
Ressourceneinstellungen erlaubte ihre Wiederverwendung. Das angebrochene
Paar wurde vollständig neu ausgeführt.

| Messgröße | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| Suche nach Formatierung, Median in ms | 8,49 → 10,48 | 10,82 → 10,80 |
| Suche nach Formatierung, p95 in ms | 17,75 → 14,73 | 18,20 → 16,98 |
| Warten auf Layoutbeginn, Median in ms | 6,29 → 9,36 | 6,94 → 8,49 |
| Direkte Suche, Median in ms | 0,320 → 0,190 | 2,337 → 0,649 |
| Direkte Suche, Byte pro Aufruf | 81.152 → 8.904 | 1.214.040 → 123.248 |
| Formatierung plus Suche, Median in ms | 35,05 → 25,36 | 55,67 → 27,80 |
| Isolierte Suche bis Layout, Median in ms | 9,29 → 9,36 | 11,32 → 9,42 |
| Dialog bis Layout, Median in ms | 17,31 → 12,43 | 31,33 → 16,68 |
| Dialog bis Layout, p95 in ms | 26,12 → 20,06 | 47,65 → 23,34 |
| Dialog bis Layout, p99 in ms | 29,06 → 23,22 | 56,87 → 26,62 |
| Dialogaktion, Byte pro Aufruf | 300.954 → 20.664 | 4.333.956 → 134.880 |
| CPU-Zeit aller erfassten Prozesse, s | 62,46 → 45,83 | 79,09 → 57,52 |
| Spitzen-RSS, MiB | 646 → 636 | 885 → 651 |

Der Dialog verbesserte sich im gepaarten Median bei 200 Absätzen mit
Faktor 0,863 (95-%-Intervall 0,635 bis 0,954) und bei 3.000 Absätzen
mit Faktor 0,490 (0,456 bis 0,583). Der Median der Quotienten kann vom
Quotienten der beiden dargestellten Mediane abweichen.

Der frühere Rückschritt der Einzelmessung nach Formatierung bleibt
bei 200 Absätzen ungeklärt. Der Faktor 1,310 (0,950 bis 1,795) schließt
einen Rückschritt über 5 % ein. Bei 3.000 Absätzen lag das Intervall bei
0,949 bis 1,025. Die Wartezeit auf den Puls stieg in beiden Größen
statistisch gesichert. Die isolierte Suche bei wechselndem Startzeitpunkt
ergab Faktoren von 1,001 (0,954 bis 1,020) und 0,827 (0,790 bis 0,939).
Die Layoutziele der Suchstudie wurden in diesem Ablauf verfehlt.
Auch die FX-Warteschlange vor der Dialogaktion bei großen Dokumenten
stieg im p95 von 1,49 auf 2,09 ms. Der p95 der gesamten Dialogzeit sank.

Der Tabwechsel bei 3.000 Absätzen stieg im p95 von 118,30 auf 144,54 ms
(95-%-Intervall des Faktors 1,08 bis 1,36). Bei zehn Wechseln pro JVM
entspricht der p95 dem Maximum. In allen 20 JVMs war das der erste Wechsel
nach dem Leerlauf, noch vor der ersten Suchaktion.

### Kontrollläufe ohne Plugins und mit je einem Plugin

Je Konfiguration und Größe zehn Paare der Suchstudie vor und nach der
Änderung an Textpuffer und Suche. Der jeweilige Plugin-Build blieb gleich.
Diese Reihen liefen nach dem Neustart. Die absoluten Zeiten verschiedener
Reihen lassen sich wegen wechselnder Systemlast nicht direkt als
Mehrkosten eines Plugins interpretieren.

| Konfiguration | Absätze | Suche nach Formatierung, Median in ms | Dialog, Median in ms | Dialog, p95 in ms |
|---|---:|---:|---:|---:|
| Ohne Plugins | 200 | 10,73 → 10,75 | 19,94 → 17,71 | 34,89 → 30,81 |
| Aufgaben-Plugin | 200 | 10,80 → 10,51 | 18,31 → 18,41 | 30,24 → 35,56 |
| Plugin mit Panel | 200 | 10,73 → 10,66 | 18,37 → 18,71 | 28,50 → 34,49 |
| Ohne Plugins | 3.000 | 14,12 → 10,77 | 32,99 → 19,27 | 50,57 → 36,76 |
| Aufgaben-Plugin | 3.000 | 14,66 → 11,10 | 31,87 → 20,92 | 54,71 → 36,77 |
| Plugin mit Panel | 3.000 | 12,65 → 11,49 | 31,00 → 20,39 | 52,17 → 38,36 |

Bei großen Dokumenten lagen die oberen 95-%-Intervallgrenzen der
gepaarten Dialogmediane in allen drei Kontrollen unter 0,73. Bei kleinen
Dokumenten bleiben die p95-Vergleiche mit jeweils einem Plugin offen.
Die Intervalle reichten mit Aufgaben-Plugin von 0,957 bis 1,267 und mit
Panel von 0,889 bis 1,109. Beim Panel stieg außerdem der p95 der Suche
nach Formatierung von 16,11 auf 17,72 ms (Faktor 1,077, Intervall 1,023
bis 1,191). Die 5-%-Toleranz lässt sich hier nicht bestätigen.

### Kontrollmessung der ursprünglichen Suchfolge mit beiden Plugins

Zehn abwechselnde JVM-Paare je Größe verglichen den Stand unmittelbar vor
und nach der Suchoptimierung. Beide Plugins und das geöffnete Panel
blieben gleich. Der vollständige Ablauf mit Speichern, Laden und
Paginierung lief mit `--headless --extended --complete-pages --search-diagnostics`
ohne die zusätzlichen Pulsbeobachter und Dialogaktionen der Suchstudie.
Die Zeit bis zum Layout enthält weiterhin die Wartezeit auf den Puls.

| Messgröße | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| Suche nach Formatierung bis Layout, Median in ms | 10,99 → 10,94 | 11,71 → 11,20 |
| Suche nach Formatierung bis Layout, p95 in ms | 14,75 → 16,74 | 21,11 → 18,83 |
| Direkte Suche, Median in ms | 0,290 → 0,191 | 2,259 → 0,627 |
| Allokation pro direkter Suche, Byte | 19.312 → 8.904 | 273.656 → 123.248 |
| Tabwechsel, p95 in ms | 138,54 → 129,55 | 134,48 → 162,56 |

Der gepaarte Median der direkten Suchzeiten sank auf das 0,636-Fache
(95-%-Intervall 0,586 bis 0,667) bzw. 0,264-Fache (0,227 bis 0,293).
Beim Spitzen-RSS lagen beide oberen Intervallgrenzen innerhalb der
5-%-Toleranz, mit Faktoren von 1,004 (0,991 bis 1,017) und 1,010
(1,003 bis 1,021).

Bis zum Layout lagen die Medianfaktoren bei 1,014 (0,974 bis 1,056)
und 0,921 (0,714 bis 1,022). Für den p95 ergaben sich 1,025 (0,959 bis
1,095) und 0,907 (0,815 bis 1,057). Damit ist die 5-%-Toleranz lediglich
für den Median bei großen Dokumenten belegt. Beide Größen verfehlen die
absoluten Zeitziele. Beim Tabwechsel mit 3.000 Absätzen bleibt der p95
mit Faktor 1,136 (0,937 bis 1,342) offen. Der im historischen Vergleich
festgestellte Rückschritt lässt sich der Suchoptimierung allein nicht
sicher zuordnen.

### Umfang der Prüfung der Suchoptimierung

Alle sechs Reihen umfassen zusammen 240 vollständige JVM-Läufe. Der
erneute Abgleich prüfte die Prüfsummen der Eingaben und berechnete
Paarvergleiche, Zielauswertung und, soweit erfasst, Phasenanteile aus
den Rohdaten. Unterbrochene Läufe sind ausgeschlossen.

Die ausgewählten Regressionstests für Textpuffer und Editor ergaben
291 bestandene Tests und einen übersprungenen Druckertest. Nach Korrektur
der Synchronisation eines neuen Tests liefen alle 39 Tests der Suchklasse
erneut erfolgreich. Die Prüfung umfasst unter anderem Emoji-Grenzen,
Ersetzen, Rückgängig und Wiederholen. Alle 35 Tests der Benchmarkskripte
bestanden. Checkstyle, SpotBugs für den Editor und der separate
Eclipse-Compilerlauf mit den Projekteinstellungen meldeten keine Befunde.
Eine Prüfung im laufenden IDE-Fenster erfolgte nicht.

Die Suchreihen liefen unter Linux mit Softwaredarstellung. Die verbindliche
Abnahme auf Windows und Linux mit je zwei CPU-Kernen und 4 GB RAM sowie
die Gegenprüfung auf größeren Systemen mit regulärer Grafikausgabe
stehen noch aus.

### Sichtbare Suchtreffer bei natürlichem Puls

Die Navigationsstudie verglich zwei Varianten mit derselben Referenz.
Pro Variante und Dokumentgröße liefen zehn abwechselnde Paare frischer
JVMs unter Linux mit Monocle und Softwaredarstellung. Beide Plugins
waren aktiv und das Panel geöffnet. Je JVM folgten auf 30 Aufwärmschritte
100 Messungen pro Ablauf. Die JVM sah zwei Prozessoren. Der Rechner
hatte vier logische CPUs und rund 23 GiB RAM.

Die erste Variante erzeugte eine zusätzliche Treffergeometrie. Bei
200 Absätzen stieg die Allokation pro Dialogaufruf um 8,7 %. Die
übernommene Variante verwendet die vorhandene Markierung und ermittelt
für „Alle suchen“ die Trefferzahl und den ersten Treffer in einem
Durchlauf. Die vollständige Liste bleibt für andere Aufrufer verfügbar.

| Messgröße | 200 Absätze | 3.000 Absätze |
|---|---:|---:|
| Treffer im ersten Puls | 922 → 1.000 | 938 → 1.000 |
| Scrollanforderungen | 1.000 → 0 | 1.000 → 0 |
| Sichtbarer Treffer, Median in ms | 9,29 → 7,98 | 10,42 → 9,51 |
| Sichtbarer Treffer, p95 in ms | 16,92 → 15,95 | 18,71 → 17,21 |
| Sichtbarer Treffer, p99 in ms | 17,62 → 16,68 | 19,97 → 18,24 |
| CPU pro Dialogaufruf, Median in ms | 0,835 → 0,823 | 2,357 → 1,257 |
| Allokation pro Dialogaufruf, Median in Byte | 20.912 → 11.980 | 278.752 → 12.008 |

Die gepaarten Medianfaktoren bis zum sichtbaren Treffer betrugen
0,866 (95-%-Intervall 0,802 bis 0,931) und 0,936 (0,872 bis 0,963).
Der CPU-Faktor lag bei 0,986 (0,974 bis 1,002) und 0,533 (0,523 bis
0,546). Bei 200 Absätzen bleiben das CPU-Ziel und das Ziel für den
synchronen Aufruf offen. Dieser dauerte im Median 0,807 ms.

Auch nach allen Leeraktionen wurde ein Puls beobachtet. Die direkte
Suche nach Formatierung dauerte im Median 0,099 bzw. 0,537 ms. Der
Ablauf mit angefordertem Puls verfehlte mit 12,01 bzw. 13,67 ms
weiterhin die Zeitziele. Die passive Beobachtung erfasst den Zeitpunkt
der Markierung im Arbeitsfenster. Für die Abnahme auf Windows und Linux
mit je zwei Kernen und 4 GB RAM sind separate Messungen erforderlich.
