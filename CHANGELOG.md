# Changelog

All notable changes to the RichMarkDownEditor / Mardexas project are documented
in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/).

## [1.6.0]

[Release notes / Versionshinweise](releases/1.6.0.md)

- Move paragraphs, list items with their children, table rows and columns using Alt+Shift and the arrow keys.
- Keep the table header fixed when moving rows and undo each move in one step.
- Improve caret contrast and preserve its horizontal position across wrapped lines.
- Keep paragraph widths stable when scrolling up.
- Start the editor on Linux with `./start.sh` from the repository root.

## [1.5.1]

[Release notes / Versionshinweise](releases/1.5.1.md)

- Preserve empty final paragraph styles and improve Markdown parsing with Windows line endings.
- Keep numbered lists continuous across blank lines and verify table editing, undo and Markdown persistence.
- Check JaCoCo coverage for each module and the table package in CI.
- Bound Linux plugin shutdown to allow time for confirmation of process group cleanup.

## [1.5.0] - 2026-12-29

[Release notes / Versionshinweise](releases/1.5.0.md)

### Table editing

- Tab and Shift+Tab select the next and previous cell contents, including at the end of a document. Tab in the last cell adds one row. Undo restores the previous selection.
- Arrow keys follow wrapped text within a cell. Selecting and deleting text preserves cell boundaries. Row and column edits retain the formatting of the other cells.
- Empty tables with a single cell survive saving and reopening. A literal pipe in a cell, such as `A|B`, is saved as `A\|B` in Markdown. Pipes in inline code and link destinations also stay in the same cell.

### Tabellenbearbeitung

- Tab und Umschalt+Tab markieren auch am Dokumentende den Inhalt der nächsten beziehungsweise vorherigen Zelle. In der letzten Zelle fügt Tab eine Zeile an. Rückgängig stellt die vorherige Auswahl wieder her.
- Die Pfeiltasten folgen den Textumbrüchen innerhalb einer Zelle. Beim Markieren und Löschen von Text bleiben Zellgrenzen erhalten. Änderungen an Zeilen und Spalten bewahren die Formatierung der übrigen Zellen.
- Leere Tabellen mit einer einzigen Zelle bleiben beim Speichern und erneuten Öffnen erhalten. Mardexas speichert einen senkrechten Strich im Zelltext, etwa in `A|B`, als `A\|B` in Markdown. Auch in Inline-Code und Linkzielen bleiben senkrechte Striche in derselben Zelle.

## [1.3.1] - 2026-12-13

- Update RichTextArea to 3.8-RG to reduce edit allocations in large documents and open the page view progressively.
- Compact the text edit buffer while preserving undo and redo.

See the [1.3.1 release notes](releases/1.3.1.md) for the plugin and editor changes included in this release.

## [1.3.0] - 2026-12-13

- Added Plugin API v2 for structured editing, diagnostics, file formats and tool views.
- Reduced layout work during typing, formatting and when opening additional editor windows.
- Updated the bundled RichTextArea dependency to 3.7-RG.

See the [1.3.0 release notes](releases/1.3.0.md) for platform evidence and downloads.

## [1.2.0] - 2026-11-29

- Added host-controlled command visibility, formatted Markdown append and asynchronous copy export.
- Improved Native Image integration, icon theming and relative image export.

See the [1.2.0 release notes](releases/1.2.0.md) for details.

## [1.1.0] - 2026-11-12

### Added
- Extended find/replace, navigation history, configurable wrapping and document statistics.
- Editing commands, snippets, templates, link checks, document comparison and print options.
- Public JavaFX embedding API, disposable host-menu contributions and ten integration demos.
- Asynchronous file operations, revision-cached document snapshots and performance regressions.
- Integration library ZIP, source archive and package/font verification with release checksums.

### Changed
- Updated the RichTextArea fork to 3.5-RG, including indexed buffers and virtualized layout improvements.
- Reduced repeated parsing, serialization and auxiliary-view work for large documents.
- Moved recovery writes and settings persistence away from the JavaFX application thread.
- Updated GitHub Actions and runner images; corrected macOS Monocle keyboard handling.
- Limited all automated builds and release packages to Linux and Windows; removed macOS Intel and Apple Silicon targets.

See [release notes](releases/1.1.0.md) for package selection and current limitations.

## [1.0.0] - 2026-10-16

### Added
- Initial public release of RichMarkDownEditor (Mardexas)
- Rich-text WYSIWYG Markdown editor based on JavaFX 25 and RichTextArea
- Markdown parser/writer supporting CommonMark/GFM subset (headings, lists,
  quotes, code fences, tables, images, inline formatting, links, escapes)
- Document structure panel and optional line-number gutter
- Zoom control, status bar, print support with pagination
- File open/save with UTF-8 encoding and dirty-check
- Internationalisation (de, en, fr, es, pt-BR, ja, zh-CN, it, ko, nl)
- GraalVM native image build, Flatpak, MSI, and portable packages
- Maven reactor with pinned `rich-text-area` Git submodule (commit e3796be5)
- GPL-3.0 licensing with copyright headers in all source files

### Fixed
- UI test stability improvements for headless Monocle test execution
