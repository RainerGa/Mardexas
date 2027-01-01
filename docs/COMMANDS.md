# Editor command reference

Generated from the public command registry. Labels follow the selected language; IDs are stable. Availability and selected state depend on the active document. Embedded window/tab commands require a host handler and explicit permission.

## Moving content

Alt+Shift+Up and Alt+Shift+Down move the current paragraph, list item with its children, or table row by one position. Select several paragraphs or rows to move them together. The first table row stays in place. Alt+Shift+Left and Alt+Shift+Right move the columns between the selection endpoints. With a selection spanning several rows, the caret follows its cell and the selection clears. Each move can be undone in one step.

## Inhalte verschieben

Alt+Umschalt+↑ und Alt+Umschalt+↓ verschieben den aktuellen Absatz, den Listenpunkt mit seinen Unterpunkten oder die Tabellenzeile um eine Position. Eine Auswahl verschiebt mehrere Absätze oder Zeilen gemeinsam. Die Kopfzeile bleibt an erster Stelle. Alt+Umschalt+← und Alt+Umschalt+→ verschieben die Spalten zwischen den beiden Auswahlenden. Bei einer Auswahl über mehrere Zeilen folgt der Cursor seiner Zelle und die Markierung wird aufgehoben. Jede Verschiebung lässt sich in einem Schritt rückgängig machen.

| Command ID | Label | Shortcut | Toggle |
| --- | --- | --- | --- |
| `commands.search` | Commands and shortcuts … | Ctrl+Shift+P |  |
| `edit.capitalizeSentences` | Capitalize sentences |  |  |
| `edit.clearTextFormatting` | Clear text formatting |  |  |
| `edit.duplicateParagraph` | Duplicate paragraph |  |  |
| `edit.lowercase` | lowercase |  |  |
| `edit.moveColumnLeft` | Move column left | Alt+Shift+Left |  |
| `edit.moveColumnRight` | Move column right | Alt+Shift+Right |  |
| `edit.moveParagraphDown` | Move paragraph down | Alt+Shift+Down |  |
| `edit.moveParagraphUp` | Move paragraph up | Alt+Shift+Up |  |
| `edit.ordinaryParagraph` | Convert to ordinary paragraph |  |  |
| `edit.pasteLiteralMarkdown` | Paste Markdown source literally |  |  |
| `edit.pasteMarkdown` | Paste as Markdown |  |  |
| `edit.pastePlainText` | Paste plain text |  |  |
| `edit.removeLinks` | Remove links, keep text |  |  |
| `edit.selectParagraph` | Select paragraph |  |  |
| `edit.sortLines` | Sort lines |  |  |
| `edit.uniqueLines` | Remove duplicate lines |  |  |
| `edit.uppercase` | UPPERCASE |  |  |
| `file.printLayout` | Print range and layout … |  |  |
| `insert.codeAssistant` | Code assistant … |  |  |
| `insert.dateTime` | Datum / Uhrzeit einfügen… |  |  |
| `insert.insertShortcut` | Textbaustein über Kürzel einfügen… |  |  |
| `insert.manageSnippets` | Textbausteine verwalten / einfügen… |  |  |
| `insert.manageTemplates` | Eigene Dokumentvorlagen… |  |  |
| `insert.saveSnippet` | Auswahl als Textbaustein speichern… |  |  |
| `insert.saveTemplate` | Dokument als Vorlage speichern… |  |  |
| `insert.specialCharacter` | Sonderzeichen einfügen… |  |  |
| `links.checkLocal` | Lokale Linkziele prüfen… |  |  |
| `links.checkWeb` | Weblinks prüfen (Netzwerk)… |  |  |
| `links.inventory` | Alle Links anzeigen… |  |  |
| `links.replaceDestination` | Linkziel gesammelt ersetzen… |  |  |
| `menu.about` | About Mardexas |  |  |
| `menu.body` | Body Text |  |  |
| `menu.bold` | Bold | Ctrl+B | yes |
| `menu.bulletList` | Bulleted List |  | yes |
| `menu.closeAll` | Close All Windows |  |  |
| `menu.codeBlock` | Code Block... |  |  |
| `menu.copy` | Copy | Ctrl+C |  |
| `menu.cut` | Cut | Ctrl+X |  |
| `menu.documentStructure` | Document Outline |  | yes |
| `menu.file.compareWith` | Compare with another file... |  |  |
| `menu.findNext` | Find Next | F3 |  |
| `menu.findReplace` | Find & Replace... | Ctrl+F |  |
| `menu.heading1` | Heading 1 |  |  |
| `menu.heading2` | Heading 2 |  |  |
| `menu.heading3` | Heading 3 |  |  |
| `menu.heading4` | Heading 4 |  |  |
| `menu.heading5` | Heading 5 |  |  |
| `menu.heading6` | Heading 6 |  |  |
| `menu.horizontalRule` | Horizontal Rule |  |  |
| `menu.image` | Image... |  |  |
| `menu.indent` | Increase Indent |  |  |
| `menu.inlineCode` | Inline Code |  | yes |
| `menu.insertTable` | Insert Table... |  |  |
| `menu.italic` | Italic | Ctrl+I | yes |
| `menu.language.de` | Deutsch |  | yes |
| `menu.language.en` | English |  | yes |
| `menu.language.es` | Español |  | yes |
| `menu.language.fr` | Français |  | yes |
| `menu.language.it` | Italiano |  | yes |
| `menu.language.ja` | 日本語 |  | yes |
| `menu.language.ko` | 한국어 |  | yes |
| `menu.language.nl` | Nederlands |  | yes |
| `menu.language.pt-BR` | Português (Brasil) |  | yes |
| `menu.language.zh-CN` | 简体中文 |  | yes |
| `menu.licensing` | Licensing |  |  |
| `menu.lineNumbers` | Line Numbers |  | yes |
| `menu.lineWrap.AUTOMATIC` | Automatic |  | yes |
| `menu.lineWrap.CONTINUOUS` | Continuous |  | yes |
| `menu.link` | Link... |  |  |
| `menu.listStartNumber` | Start Number… |  |  |
| `menu.maximize` | Maximize |  |  |
| `menu.minimize` | Minimize |  |  |
| `menu.new` | New | Ctrl+N |  |
| `menu.newFromTemplate` | New from Template… |  |  |
| `menu.numberedList` | Numbered List |  | yes |
| `menu.open` | Open... | Ctrl+O |  |
| `menu.openReadOnly` | Open (read-only)... |  |  |
| `menu.outdent` | Decrease Indent |  |  |
| `menu.paste` | Paste | Ctrl+V |  |
| `menu.print` | Print... | Ctrl+P |  |
| `menu.quit` | Exit |  |  |
| `menu.quote` | Quote |  |  |
| `menu.recentFiles.1` | 1  — |  |  |
| `menu.recentFiles.10` | 10  — |  |  |
| `menu.recentFiles.2` | 2  — |  |  |
| `menu.recentFiles.3` | 3  — |  |  |
| `menu.recentFiles.4` | 4  — |  |  |
| `menu.recentFiles.5` | 5  — |  |  |
| `menu.recentFiles.6` | 6  — |  |  |
| `menu.recentFiles.7` | 7  — |  |  |
| `menu.recentFiles.8` | 8  — |  |  |
| `menu.recentFiles.9` | 9  — |  |  |
| `menu.recentFiles.clear` | Clear Recent Files |  |  |
| `menu.recentFiles.empty` | No recent files |  |  |
| `menu.redo` | Redo | Ctrl+Shift+Z |  |
| `menu.save` | Save | Ctrl+S |  |
| `menu.saveAs` | Save As... | Ctrl+Shift+S |  |
| `menu.selectAll` | Select All | Ctrl+A |  |
| `menu.showHelp` | View Help |  |  |
| `menu.statistics` | Statistics... |  |  |
| `menu.strikethrough` | Strikethrough |  | yes |
| `menu.thanks` | Thank you |  |  |
| `menu.tools.checkIssues` | Check Document for Formatting Issues... |  |  |
| `menu.underline` | Underline | Ctrl+U | yes |
| `menu.undo` | Undo | Ctrl+Z |  |
| `plugins.manage` | Manage plugins … |  |  |
| `search.folder` | Search and replace in folder … |  |  |
| `speech.read` | Read selection or document |  |  |
| `speech.stop` | Stop reading |  |  |
| `table.calculateColumn` | Spalte berechnen… |  |  |
| `table.copyRegion` | Zellbereich kopieren (TSV)… |  |  |
| `table.duplicateColumn` | Spalte duplizieren… |  |  |
| `table.duplicateRow` | Zeile duplizieren… |  |  |
| `table.exportDelimited` | Tabelle als CSV/TSV exportieren… |  |  |
| `table.importDelimited` | CSV-/TSV-Tabelle importieren… |  |  |
| `table.joinNext` | Mit nächster Tabelle verbinden… |  |  |
| `table.moveColumn` | Spalte verschieben… |  |  |
| `table.moveRow` | Zeile verschieben… |  |  |
| `table.pasteRegion` | Zellen aus Zwischenablage einsetzen (TSV)… |  |  |
| `table.pasteTsv` | Tabelle aus Zwischenablage (TSV)… |  |  |
| `table.sortColumns` | Nach Spalten sortieren… |  |  |
| `table.split` | Tabelle teilen… |  |  |
| `table.transpose` | Transponieren |  |  |
| `tabs.close` | Close tab |  |  |
| `tabs.closeSideView` | Close side view |  |  |
| `tabs.new` | New tab |  |  |
| `tabs.next` | Next tab |  |  |
| `tabs.previous` | Previous tab |  |  |
| `tabs.reopenClosed` | Reopen closed tab |  |  |
| `tabs.sideBySide` | Two documents side by side |  |  |
| `tools.accessibility` | Readability and accessibility … |  |  |
| `tools.writingDashboard` | Writing statistics and goals … |  |  |
| `ui.mode.classic` | Classic menu |  | yes |
| `ui.mode.ribbon` | Ribbon |  | yes |
| `view.distractionFree` | Distraction-free writing |  | yes |
| `view.focusParagraph` | Focus current paragraph |  | yes |
| `view.readingWidth` | Limit reading width |  | yes |
| `view.typewriter` | Typewriter mode |  | yes |
