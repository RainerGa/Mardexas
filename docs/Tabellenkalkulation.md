# Tabellenkalkulation

Das Symbol am rechten Tabellenrand öffnet genau diese Tabelle in RichCalcArea.
Ein Klick in eine Zelle lässt sie direkt im Dokument bearbeiten.
Im Tabellenmenü öffnet **In Tabellenkalkulation öffnen…** die Tabelle unter
dem Cursor. **Neue Kalkulation einfügen…** steht im Fließtext zur Verfügung.
Im schreibgeschützten Dokument lässt sich eine vorhandene Tabelle ansehen.

Die erste Zeile enthält Überschriften. Für eine Beispielrechnung in einer
Tabelle mit Beträgen in Spalte B lässt sich in B4 die Formel
`=SUMME(B2:B3)` eingeben. Die Formelzeile zeigt die Eingabe, die Zelle das
Ergebnis. Weitere Blätter lassen sich über **+** anlegen und mit
`=Tabelle1!B4` referenzieren.

**Übernehmen** schreibt die Ergebnisse des ersten Blatts als Markdown-Tabelle
ins Dokument. Ein einzelnes Rückgängig stellt den vorherigen Dokumentzustand
wieder her. **Abbrechen** verwirft die Änderungen der Sitzung.

Die Formatierung ganzer Zeilen oder Spalten bleibt in der Arbeitsmappe
erhalten. Die Tabelle im Dokument wächst erst, wenn außerhalb ihrer bisherigen
Grenzen Werte oder Formeln eingegeben werden.
Fett formatierte Zellen erscheinen auch im Dokument fett. Mardexas schreibt
dafür beispielsweise `**Name**` in die Markdown-Tabelle.

Der HTML-Kommentar unmittelbar nach der Tabelle enthält die Arbeitsmappe
einschließlich Formeln, weiterer Blätter und gespeicherter Auswertungen.
Die Base64-Kodierung ist lesbar und bietet keine Verschlüsselung. Beim
Entfernen des Kommentars bleiben die sichtbaren Werte erhalten. Wurden die
Werte außerhalb der Kalkulation geändert, kann beim Öffnen zwischen den
sichtbaren Werten und der gespeicherten Arbeitsmappe gewählt werden.

## Entwicklung

Für den lokalen Build wird das Modul `de.richcalcarea:richcalcarea:0.1.0-SNAPSHOT`
benötigt. Ein Checkout unter `RichCalcArea/` im Projektstamm wird automatisch
erkannt. Fehlt dieses Modul, baut `./start.sh` die separate Arbeitskopie unter
`../RichCalcArea/RichCalcArea/` automatisch mit. Für den direkten Maven-Aufruf
mit dieser Arbeitskopie das Profil `richcalcarea-local` aktivieren.

```bash
mvn -Prichcalcarea-local -pl editor -am -Dtest.forkCount=1 \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest=CalculationTableTest,TableEditorTest,TableMenuGuiTest test
```
