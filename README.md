# Mardexas — Modern WYSIWYG Markdown Editor for Desktop

<p align="center">
  <strong>Write Markdown visually without typing formatting markers by hand.</strong><br>
  <em>A fast, native desktop editor for Linux and Windows that saves clean, standard UTF-8 CommonMark & GFM files.</em>
</p>

<p align="center">
  <a href="https://rainerga.github.io/Mardexas/"><img src="https://img.shields.io/badge/Website-rainerga.github.io%2FMardexas-blue.svg" alt="Project Website"></a>
  <a href="https://github.com/RainerGa/Mardexas/releases"><img src="https://img.shields.io/github/v/release/RainerGa/Mardexas?include_prereleases&color=success" alt="Latest Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License: GPL-3.0"></a>
  <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-25-orange.svg" alt="Java 25"></a>
  <a href="https://openjfx.io/"><img src="https://img.shields.io/badge/JavaFX-25.0.4-royalblue.svg" alt="JavaFX 25.0.4"></a>
  <a href="#download--installation"><img src="https://img.shields.io/badge/Platforms-Linux%20%7C%20Windows-lightgrey.svg" alt="Platforms"></a>
  <a href="README-de.md"><img src="https://img.shields.io/badge/README-Deutsch-ffe082" alt="README Deutsch"></a>
</p>

---

![Mardexas screenshot](screenshot.png)

![Mardexas screenshot – tables](screenshot_tables.png)

---

## What is Mardexas?

**Mardexas (RichMarkDownEditor)** is a desktop Markdown editor designed for writers, researchers, developers, and note-takers who want the portability and simplicity of plain Markdown without having to write formatting markers (`#`, `**`, `*`, `|---|`) manually.

Mardexas is a native desktop application built with **JavaFX 25**.

- **True WYSIWYG editing:** Headings, bold, italic, strikethrough, underline, quotes, links, and tables style live in place as you type.
- **Clean Standard Markdown:** Files are read and saved as 100% standard UTF-8 CommonMark and GitHub Flavored Markdown (GFM), ready for Git, VS Code, Hugo, or any plain text editor.
- **100% Offline & Private:** Zero telemetry, no cloud sync lock-in, no accounts required.
- **Lightweight & Fast:** Bundled standalone runtimes or GraalVM native binaries start instantly with minimal RAM usage.
- **Available in 10 Languages:** English, German, French, Spanish, Brazilian Portuguese, Japanese, Simplified Chinese, Italian, Korean, and Dutch.

> This project is built on the rich-text-area library provided by [Gluon](https://gluonhq.com/). We warmly thank Gluon for providing this foundation.

---

## Plugin support in Mardexas 1.6.0

Plugin API v2 lets developers extend the editor with their own commands and integrate document tools such as diagnostics. Open Tools → Manage plugins to install signed packages from a file or GitHub.

Version 1.6.0 lets you move paragraphs, list items, table rows and columns with the keyboard. The caret is easier to see and keeps its horizontal position across wrapped lines.

[Plugin guide](docs/PLUGINS.md) · [Release notes](releases/1.6.0.md)

## Test coverage

**94.29% of editor lines** and **98.73% of table lines** are exercised by JUnit tests on Linux. Table tests cover 95.36% of branches. [Coverage by module](https://rainerga.github.io/Mardexas/#coverage) · [Measurement and reports](docs/DEVELOPMENT.md#junit-abdeckung-je-produktmodul)

## Download & Installation

Ready-to-run release packages bundle an optimized runtime image — **you do not need to install Java**:

| Platform | Package Format | Quick Start / Install |
| :--- | :--- | :--- |
| **Linux (x86-64)** | **Flatpak** (`.flatpak`) | `flatpak install --user ./Mardexas-<version>-linux-x86_64.flatpak`<br>Run: `flatpak run io.github.rainerga.Mardexas` |
| **Linux (x86-64)** | **Portable Tarball** (`.tar.gz`) | Extract archive and run `./Mardexas/bin/Mardexas` |
| **Linux (x86-64)** | **GraalVM Native Binary** | Extract archive and execute `./Mardexas` directly (instant startup) |
| **Windows (x86-64)** | **MSI Installer** (`.msi`) | Double-click installer and follow the setup wizard |
| **Windows (x86-64)** | **Portable ZIP** (`.zip`) | Extract archive and run `Mardexas\Mardexas.exe` |

👉 **[Download the Latest Releases on GitHub](https://github.com/RainerGa/Mardexas/releases)**

The release matrix, platform-specific FAT JARs, native font checks, notices,
and reproducible build commands are documented in [Packaging](docs/PACKAGING.md).

---

## Key Features

Dark interface and high contrast display white text on a black writing surface. Drag the divider between the editor and the plugin sidebar to adjust the sidebar width.

The additional writing tools and their Markdown compatibility rules are documented in [Writing features](editor/WRITING_FEATURES.md) (German).

- **Classic menus or Ribbon:** Switch immediately under View → User interface. Both presentations share commands, shortcuts, favorites and scalable icons. The preference is stored outside Markdown files. [Usage and implementation (German)](editor/RIBBON_IMPLEMENTATION.md).

- **✨ Visual Formatting:** Apply headings (H1–H6), bold, italic, underline, strikethrough, blockquotes, lists, links, images, and horizontal rules using standard hotkeys or the intuitive toolbar.
- **📊 Interactive Table Editor:** Create and edit GitHub-Flavored Markdown tables with column alignment, keyboard navigation across cells, and visual row/column management. Tab and Shift+Tab select the next and previous cell contents. Tab in the last cell adds a row. Literal pipes in cells are escaped automatically when saving Markdown.
- **🔍 Advanced Find & Replace:** Find text and table cell content with case matching, whole-word filtering, occurrences highlighting, and instant replacement.
- **📈 Document Statistics:** Live word count, character count, estimated reading time, and paragraph style indicator in the status bar.
- **🧭 Structure & Navigation:** Browse headings in the collapsible document outline panel and navigate backward/forward through your editing history.
- **📏 Optional Line Numbers:** Toggle paragraph line numbers in the gutter for quick reference.
- **Document comparison:** Review text, formatting and image changes, undo decisions, apply results, and export Markdown results or review reports. [Usage guide (German)](editor/DIFF_DIALOG.md).
- **🖨️ Print & Export:** Direct print support and clean UTF-8 `.md` export.
- **🌍 10 UI Languages:** Fully localized interface in English, German, French, Spanish, Portuguese, Japanese, Chinese, Italian, Korean, and Dutch.

---

## What Markdown Does It Support?

Mardexas supports a practical subset of CommonMark and GitHub Flavored Markdown:
- Headings (levels 1–6)
- Paragraphs and line breaks
- Bold, italic, strikethrough, and inline code
- Links and images
- Bulleted, numbered, and nested lists
- Blockquotes and horizontal rules
- Fenced code blocks
- GitHub-style Markdown tables (with left, center, and right column alignments)
- Underlining (serialized cleanly as standard HTML `<u>` tags)

---

## Use as a JavaFX Library

Mardexas can be embedded into your own JavaFX application as an interactive editor component without dialogs:

### 1. Maven Dependency

```xml
<dependency>
  <groupId>de.richmarkdown</groupId>
  <artifactId>RichMarkDownEditor</artifactId>
  <version>1.1.0</version>
</dependency>
```

### 2. Embed into your Scene Graph

```java
import de.richmarkdown.editor.MarkdownEditor;
import javafx.scene.layout.StackPane;

MarkdownEditor editor = new MarkdownEditor();
myPane.getChildren().add(editor.getControl());

// Direct File API (without dialogs):
editor.open(new File("document.md"));
editor.save(new File("document.md"));
String markdown = editor.getMarkdown();
```

See [docs/API.md](docs/API.md) for the complete library API documentation.

For the complete editing UI, embed `new EditorPane(EditorPane.Presentation.RIBBON)`
from `de.richmarkdown.api` on the JavaFX application thread. Other presentations
provide classic menus, a toolbar or the editor alone. `EditorMenus` contributes
commands for the active document to a host menu bar. Close these components
when their host removes them. Ten runnable integration examples, the library ZIP
and lifecycle rules are described in [docs/API.md](docs/API.md).

---

## Plugin management

The experimental Java plugin system supports signed `.mpx` packages under
**Extras → Manage plugins**. With no central administrator policy, and when its
absence can be verified securely, users can personally approve publishers and
permissions and install plugins without administrator rights. A protected
system-wide policy takes precedence for managed deployments. Enterprise deployments
can prohibit user installation and updates while retaining administrator-deployed
plugins, or prohibit all plugins. See [plugin management and administration](docs/PLUGIN_ADMIN.md)
for both modes and their platform requirements.

---

## Build and Run from Source

If you prefer building from source:

### Requirements
- [JDK 25](https://adoptium.net/) (use this version for verified builds)
- [Maven 3.8+](https://maven.apache.org/)
- Git with submodule support

### 1. Clone with Submodules

On Linux, the standalone [checkout script](scripts/checkout-linux.sh) can clone
the complete project and run Maven verification:

```sh
bash checkout-linux.sh --verify "$HOME/Projects/Mardexas"
```

See [Linux development setup](docs/DEVELOPMENT.md) (German) for downloading the
script before cloning, prerequisites, forks, branches, IDE checks, and the full
project layout. The script must first be published to the selected GitHub branch.
Alternatively, clone directly:

```sh
git clone --recurse-submodules https://github.com/RainerGa/Mardexas.git
cd Mardexas
```

### 2. Build and Test

Reproducible JavaFX/Markdown benchmarks and the prioritized bottleneck analysis
are documented in [Performance measurements and refactoring](docs/PERFORMANCE.md) (German).
```sh
mvn test
```

### 3. Run the Editor
On Linux:
```sh
./start.sh
```

Or via Maven:
```sh
mvn -pl editor -am install
mvn -f editor/pom.xml javafx:run
```

---

## Project Layout

- `editor/` — Mardexas / RichMarkDownEditor application, UI components, and unit tests.
- `rich-text-area/` — Git submodule containing the upstream-derived RichTextArea fork.
- `emoji-noto/` — Emoji data Maven module.
- `integration-demos/` — JavaFX embedding examples and tests.
- `scripts/` — Standalone Linux checkout and its offline regression tests.
- `packaging/` — Build and packaging scripts for Linux (Flatpak, portable, native), Windows (MSI, portable).
- `docs/` — Development, public API, packaging, and validation documentation.

---

## License & Third-Party Software

- **Mardexas** is licensed under the **GNU General Public License, Version 3 (GPL-3.0)**. See [LICENSE](LICENSE).
- The **RichTextArea** library fork declares GPL-3.0.
- **OpenJFX** is distributed under GPL-2.0 with the Classpath Exception.
- For complete dependency details and licenses, see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).

---

## Contributing & Community

Bug reports, feature suggestions, and pull requests are warmly appreciated!
- Open an issue or join discussions on [GitHub Issues](https://github.com/RainerGa/Mardexas/issues).
- Check [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines.
- Visit the official website: [https://rainerga.github.io/Mardexas/](https://rainerga.github.io/Mardexas/)
