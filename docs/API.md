# Embedding Mardexas in another JavaFX application

Mardexas supplies a bare Markdown control, a complete editor pane, independent
classic/Ribbon surfaces and disposable contributions to a host MenuBar. The
standalone application remains available. All compositions use the same editing
engines and save ordinary UTF-8 Markdown; host settings, tabs and menu choices
are not encoded into the Markdown document.

The library is GPL-3.0 licensed. See [LICENSE](../LICENSE) and
[third-party notices](../THIRD-PARTY-NOTICES.md) for the actual terms and sources.

## Build, dependency and module

Requirements: JDK 25, JavaFX 25.0.4 and the pinned RichTextArea fork. Use a full
checkout including submodules. The fork and offline Noto emoji module are local
Maven artifacts; replacing them with similarly named Central artifacts changes
the implementation and emoji assets.

```sh
git submodule update --init --recursive
mvn verify
mvn -pl integration-demos -am install
```

Application/library artifact: `de.richmarkdown:RichMarkDownEditor:1.3.1`.
Use the **thin** JAR as a dependency, rather than an executable FAT JAR:

```xml
<dependency>
  <groupId>de.richmarkdown</groupId>
  <artifactId>RichMarkDownEditor</artifactId>
  <version>1.3.1</version>
</dependency>
```

```java
module my.novel.application {
    requires RichMarkDownEditor;
}
```

`javafx.controls` and `com.gluonhq.richtextarea` are transitive module requirements.
`java.prefs` is also transitive because the public print API exposes preferences;
`java.desktop` is an internal requirement.
The pinned RichTextArea fork exports its viewmodel package: consumers need no
`--add-exports` or `--add-opens`. Native JavaFX loading on JDK 25 should be enabled
with `--enable-native-access=javafx.graphics`. Compile and run with matching
JavaFX native libraries for the host architecture.

`bash packaging/build-library.sh` creates
`dist/Mardexas-1.3.1-library.zip`, containing the five custom artifacts (editor, text area, emoji, plugin SDK and
plugin runtime) and their
POMs in `repository/`, generated `javadoc/`, this reference, the complete command
catalog, third-party notices and the executable demo project. Point a Maven
repository at the extracted directory, for example:

```xml
<repositories>
  <repository>
    <id>mardexas-local</id>
    <url>file:///absolute/path/Mardexas-library/repository</url>
  </repository>
</repositories>
```

JavaFX and test dependencies are resolved normally from their declared
repositories. The archive does not bundle a JDK or a universal JavaFX runtime.
The release source archive includes the complete application and fork sources.

## Choose a composition

| Integration | Entry point | Executable demo (`--case=...`) |
| --- | --- | --- |
| Just the text field | `new MarkdownEditor().getControl()` | `BARE` |
| Custom host toolbar / individual actions | `MarkdownEditor`, `EditingCommands` | `TOOLBAR` |
| Complete editor with classic menus | `new EditorPane(CLASSIC)` | `CLASSIC` |
| Complete editor with Ribbon | `new EditorPane(RIBBON)` | `RIBBON` |
| Editor commands inside the host menu | `EditorMenus`, `EditorPane(TOOLBAR)` | `HOST_MENUS` |
| Menus inside each document tab | One `EditorPane` per `Tab` | `TAB_LOCAL` |
| One host menu following the active document tab | `EditorMenus.setActiveEditor(...)` | `TABS_HOST_MENUS` |
| Independent editable and read-only panes | `SplitPane`, `setReadOnly(true)` | `SPLIT_PREVIEW` |
| Commands in a host context menu | `getCommands()`, `EditorCommand` | `CONTEXT_MENU` |
| Editor inside a host-owned dialog | `Dialog`, `EditorPane` | `HOST_DIALOG` |

A docking container is another JavaFX parent: use the same pane and lifecycle
as a tab. For multiple host windows, create separate panes/menu contributions;
a JavaFX Node or MenuItem cannot have two parents. FXML support is deliberately
not required; a host can add these programmatically created nodes from its own
FXML controller without opening library packages for reflection.

The full pane reuses the standalone document shell rather than duplicating its
features. Its internal Stage stays unshown; the displayed scene, dialog owner,
window lifecycle and close policy belong to the host. The bare control does not
construct that shell, Ribbon, live checks or speech service.

## Opt into isolated Java plugins

Existing constructors leave Java plugins disabled. A trusted host can create
`EditorPlugins` for a bare editor or an `EditorPane`, supplying a shared
`PluginRegistry` and explicit host permissions. The registry requires a protected
publisher policy and an OS isolation backend. Keep the registration for the pane's
lifetime and close it on FX; process cleanup runs asynchronously. A host that owns
the registry should await its shutdown away from FX.

Several `EditorPlugins` instances using the same registry share one process per
plugin ID, with at most 64 live document registrations. Permissions and local
`pause(id)`/`resume(id)` remain independent for each editor. Closing one instance
revokes its documents; closing the final registration also stops the process.
A timeout, process crash or malformed protocol revokes every registration in
that process. Raw hosts can use `PluginRegistry.registerDocument(...)` and close
its `DocumentRegistration` to release one document. Use a fresh document ID for
each registration. Explicitly closing its shared `handle()` stops all documents;
`start(...)` remains the exclusive, fixed-scope API.

With `views` consent, diagnostics are host-rendered in the sidebar and a virtualized
margin. Bare hosts place `getSidePanel()` and `getDiagnosticGutter()` beside the
editor; pane/window registrations attach them automatically. Double-click a row,
press Enter on its selection or activate a marker to select/reveal the current
range. This user action rechecks view identity, revision and live registration;
it does not expose a selection service to the plugin. Partial native objects are
selected atomically. Changed/replaced/revoked views invalidate old callbacks.
Coordinate preparation runs off FX (16-MiB document cap); layout processes visible
cells without document export. The view text budget is 131,072 UTF-16 units across
messages and panel titles/text; a margin accepts at most 1,024 diagnostics.

Revision 2 data-only text converters are available through `plugins.files(id)`
(`EditorPluginFiles`). Grant `file.import` with `document.edit`, or `file.export`
with `document.read`, in both signed manifest/policy and this editor's consent.
The attributed plugin menu offers formats and host-owned file choosers; embedded
hosts can call `formats`, `importText`/`exportText` or `importFile`/`exportFile` on FX.
Await stages away from FX. Inputs/results are capped at 64 KiB UTF-8; imports
append literal text in one revision-bound undo transaction and exports preserve
document state. The plugin never receives paths or file handles. See
[text import/export contracts](PLUGINS.md#data-only-text-import-and-export).

Revision 3 adds `plugins.rendering()` (`EditorPluginRendering`) for explicit
Markdown preparation, read-only preview and host printing. Grant the individual
`markdown.render`, `preview.render` or `print.render` capability with `document.read`.
`render(kind)` returns an attributed immutable host document; `applyMarkdown()`
also needs edit/format/paragraph grants and performs one undo transaction.
`showPreview()` owns disposable read-only copies; `print()` uses the window's
normal print flow. Priority, fallback, cancellation and revision checks apply.
See [rendering contracts](PLUGINS.md#markdown-preview-and-print-providers).

Include `settings` in the host permission set to expose host-rendered plugin
settings forms. Signed manifest and administrator policy must also grant it.
Reads/writes are asynchronous, schema-validated and revision-checked. Settings
persist separately from documents, scoped to verified plugin ID and signing key.

Grant `document.paragraphs` explicitly for revision-bound paragraph, heading, list
and layout changes. `document.format` grants character formatting only. Both use
atomic undo transactions; paragraph ranges must cover complete paragraphs.
Grant `document.structure` for revision-bound, paginated paragraph metadata and
bounded plain-text table reads, `readRichTable` with typed cell styles/links, and
`readObjects` with paginated image/block/link metadata. Object previews are bounded
literal data; no image resources are loaded. `document.tables` independently
permits insertion, full replacement and removal as one undo step per request.
Rich table cells additionally require `document.format` and/or `document.links`
when their respective spans are supplied. The original plain-cell constructor and
`readTable` contract remain available.
Grant `document.links`, `document.images` and `document.blocks` independently for
`applyLinks`, `applyImageEdit` and `applyBlockEdit`. They provide revision-bound
links, bounded raw RGBA images and literal native atomic mentions/tags, each as
one undo transaction. Images are placed in separate paragraphs and cannot be
inserted inside tables; replacement/removal targets exactly one native object.
Links keep the host click confirmation. Text/formatting grants do not imply these
rights. See [content limits](PLUGINS.md) before enabling them in a host.
Grant `document.history` separately for typed UNDO/REDO, including earlier user
edits, and `document.selection` for selection and reveal. Use
`executeDocumentCommand` with a current document ID/revision; history requires a
writable document. Selection and reveal also work read-only. These operations
expose no arbitrary host command IDs, clipboard, file access or dialogs.
See [table and structure contracts](PLUGINS.md) for bounds and replacement semantics.

Plugins receive immutable, scoped SDK contracts and contribute host-rendered UI.
They receive no live editor or JavaFX objects. Java plugin support is currently
experimental and the execution backend is Linux only. See [Java plugins](PLUGINS.md)
for supported capabilities, limits, platform gaps and security status, and
[administrator setup](PLUGIN_ADMIN.md) for signed packages and protected policy.

## Threading, asynchronous actions and lifecycle

Construct, access and dispose live editors, commands and menus on the **JavaFX
application thread**. `EditorPane` and `EditorMenus` enforce this contract. Pure
engines operating on strings/immutable snapshots can run on host workers; do not
access live JavaFX controls from those workers.

Show/attach the control to a Scene before expecting a skin, geometry, selection
or action execution. `setMarkdown`, open, format, insert and undo use RichTextArea
actions and can complete on subsequent FX pulses. A return from such a method
is not a document-loaded notification. Observe the control's document/text-length
properties or wait for rendered pulses in GUI tests; do not block the FX thread.
Use `MarkdownEditor.openAsync(File)` / `saveAsync(File)` for UI file operations.
Call on FX after skin creation. Reading, parsing, serialization and atomic file
replacement run on a bounded shared worker. Their `CompletableFuture<Void>`
completes on FX after installation/saved-state reconciliation; never `join()` or
`get()` it on FX. A successful save clears dirty only if the captured buffer
revision is still current. An obsolete load completes exceptionally with
`CancellationException`, preserving intervening edits or a replacement document.
`EditorWindow` file commands use this path; `pendingFileOperation()` is its
completion barrier. The legacy `open`/`save` methods retain synchronous CPU/I/O
for compatibility (legacy `open` still queues document installation).

`EditorPane.close()` is idempotent and releases its live checking, speech,
command listeners and UI-mode subscriptions. It does not ask to save, close the
host Stage or call `Platform.exit()`. First apply your save/discard policy using
`mayClose()`; a cancelled close keeps the pane alive. Temporary reparenting does
not require disposal. After close, pane access throws `IllegalStateException`.
A previously retained command registry refuses command execution after close.

Close `EditorMenus` **before** its active pane. On tab changes call
`setActiveEditor(newPane)` (or `null` when none remains); it detaches old bindings
and removes only the menus it contributed. Host menus are retained. Never retain
an active menu binding to a disposed document.

## Bare editor and custom toolbar

```java
MarkdownEditor editor = new MarkdownEditor();
hostPane.setCenter(editor.getControl());
editor.setMarkdown("# Chapter\n\nStart writing.");
Button bold = new Button("Bold");
bold.setOnAction(event -> editor.toggleBold());
```

The alternative `new MarkdownEditor(existingRichTextArea)` adopts the supplied
control, installing the editor's link handling, Enter behavior and shortcuts.
Do not wrap one control in multiple MarkdownEditor instances.

File operations do not open dialogs:

```java
editor.openAsync(file).thenRun(() -> updateHostTitle()); // Completion on FX
editor.saveAsync(file).thenRun(() -> updateHostTitle()); // Error via exceptional completion
editor.open(file);             // Legacy synchronous read/parse, queued installation
editor.save(file);             // Save as / associate target, throws IOException
editor.save();                 // Existing association; otherwise IllegalStateException
editor.getCurrentFile();       // Optional<File>
editor.clear();                // Explicitly empties document and clears association
```

These low-level methods do not prompt before discarding or overwriting. The host
handles that policy and IOException. `getMarkdownSource()` exports the current
content without changing dirty; `getDocumentSnapshot()` returns an immutable,
revision-cached rich-text snapshot for the pure engines. `getMarkdown()` retains
its legacy saved-state side effect and must not be used for previews or recovery.
`getDiskFingerprint()` exposes the hash of the last successful file operation's
actual bytes, including original line endings when reading.
`cancelPendingIo()` invalidates pending load/save UI callbacks when a standalone
host disposes or replaces an editor. Accepted writes still finish in order;
`EditorPane.close()` already invalidates its owned callbacks.
`replaceDocument(...)` / range replacement provide undoable modifications; use
`EditingCommands` for the existing selection/caret-preserving transformations.

Optional independent UI parts remain available: `FormatToolBar`, `StatusBar`,
`ZoomController`, `DocumentStructureView`, `LineNumberGutter`, `ViewModeController`
and reduced `MenuBarFactory.create(editor)`. `EditorWindow` is a **Stage**, not a
BorderPane; use `EditorPane` for a complete embedded surface.

## Full pane and host policy

```java
EditorPane pane = new EditorPane(EditorPane.Presentation.RIBBON);
hostPane.setCenter(pane);
pane.setOutlineVisible(false);
pane.setLineNumbersVisible(true);
pane.setStatusVisible(true);
pane.getEditor().setMarkdown(chapterText);
pane.setErrorHandler(message -> hostStatus.setText(message));
pane.setConfirmationHandler((title, message) -> hostConfirmsDiscard(title, message));
```

`setPresentation` supports `CLASSIC`, `RIBBON`, `TOOLBAR`, `EDITOR_ONLY` without
replacing the document or resetting undo history. Embedded modes are local;
standalone windows continue to follow their shared preference.
`EDITOR_ONLY` hides top chrome; outline, status and line numbers have independent
visibility setters. `setReadOnly(true)` disables document-mutating UI commands;
host code can still intentionally load/update that document with the core API.

Default file/template/print/find/check/diff dialogs resolve the actual host window
when created. Close open auxiliary dialogs before moving an editor to a different
host window: JavaFX dialog owners cannot be reassigned. `setErrorHandler` covers shell file/validation and
uncaught command errors; specialized feature dialogs retain their own validation
UI. For a completely custom interaction policy, override the relevant command or
use the corresponding lower-level service.

```java
var commands = pane.getCommands();
commands.setHandler("menu.save", () -> saveChapterInHost(pane.getEditor()));
commands.setHandler("menu.open", () -> openChapterInHost(pane.getEditor()));
commands.setHandler("menu.new", () -> newChapterInHost(pane.getEditor()));
commands.setHandler("tabs.close", () -> closeDocumentTabIfConfirmed(pane));
commands.setAllowed("tabs.close", true);
```

Toolbar New/Open/Save uses the same dispatcher. `setHandler(id, null)` restores
the original action; `setAllowed(id, false)` applies an additional host gate.
Context/read-only restrictions still apply to overridden commands. Unknown IDs
throw `IllegalArgumentException`. `execute(id)` returns false if unavailable,
closed or the handler fails. `refresh()` updates context immediately when a host
has changed state; regular editor changes already schedule an update.

Embedded `menu.quit`, `menu.minimize`, `menu.maximize`, `menu.closeAll`, and all
`tabs.*` commands are initially blocked. Enable only those implemented by your
host. This avoids closing an unrelated window or offering ineffective tab actions.
The library does not provide a second document manager with implicit host policy.

## Host menus, buttons and active tabs

```java
EditorPane pane = new EditorPane(EditorPane.Presentation.TOOLBAR);
EditorMenus contribution = new EditorMenus(hostMenuBar);
contribution.setActiveEditor(pane);
// On tab change:
contribution.setActiveEditor(selectedPane);  // null removes editor menus
// On host view disposal:
contribution.close();
if (pane.mayClose()) pane.close();
```

`EditorMenus` clones the hierarchy and creates fresh icon nodes, binds command
availability/selection/labels and routes actions to the selected pane. It never
moves the editor's own MenuItems into the host MenuBar. The host decides whether
to offer internal classic/Ribbon mode commands alongside its own menus; block
`ui.mode.classic` / `ui.mode.ribbon` when the host fixes the presentation.

For selected commands in your own toolbar, context menu or command palette, use
`commands.get(id)` and `commands.execute(id)`. `EditorCommand` exposes read-only
label, description, enabled, visible, selected and shortcut properties plus a
stable `id()` / `iconId()`. `CommandIcons.create(id, size)` creates an independent
MIT-licensed icon node; `command.explanation()` includes contextual availability
and the shortcut. Bind button disable to `command.enabledProperty().not()` and
update its tooltip when these properties change. Do not bind a user-toggleable
CheckMenuItem selected property bidirectionally to read-only command state.

See [COMMANDS.md](COMMANDS.md) for every actual command ID, label and shortcut.
The catalog is generated from the registry by the external demo, not maintained
as a second hand-written dispatch implementation.

## Public service map

Generated Javadoc documents public/protected signatures in every exported package.
The following table maps feature families to their reusable entry points. Full
menus, Ribbon and `getCommands()` connect the same services to UI actions.

| Family | Public entry points |
| --- | --- |
| Markdown parsing, writing, formatting, headings, blocks, issues | `markdown.MarkdownParser`, `MarkdownWriter`, `MarkdownModel`, `MarkdownChecker`, `MarkdownStyles`, block/inline types; `editor.MarkdownEditor` |
| Selection, caret, navigation, document statistics | `MarkdownEditor`, `DocumentHeading`, `DocumentStatistics`, `WritingMetrics`, `ui.NavigationHistory` |
| Case, sorting, duplicates, paragraph/chapter operations, focus views | `features.editing.EditingCommands`, `DocumentEdits`, `ChapterModel`, `ChapterFolding`, `WritingViewController` |
| Find/replace, regular expressions, replacement previews, folder search | `findreplace.FindReplaceEngine`, `FolderSearch`, `io.SearchPresetStore`, search dialogs |
| Tables, cell operations, numeric calculations, delimited import/export | `features.tables.TableData`, `TableDocuments`, `DelimitedTables`, `TableTools` |
| Markdown/live checks, link management and quick fixes | `features.checking.AdvancedMarkdownCheck`, `LiveMarkdownCheck`, `LinkManagement`, `CheckingTools`, `IssueNavigation`, `MarkdownSourceMask` |
| Diff, accept/reject, review undo/redo, comments and review reports | `markdown.TrackChangesEngine`, change/status/view types; `ui.TrackChangesView`, `ReviewPane`, `DiffDialog` |
| Print scope, page selection/layout, print preparation/preview | `features.printing.PrintOptions`, `PrintDocuments`, `PrintOptionsDialog`; `ui.PrintPageView`, `PrintSupport`, full-pane print commands |
| Templates, snippets, dates, special characters and code assistance | `io.MarkdownLibraryStore`, `TemplateFields`, `InsertionContent`; `ui.dialogs.*`, `markdown.CodeEditing` |
| File I/O, autosave, external changes, sessions and speech | `io.MarkdownFileHandler`, `AutoSaveService`, `ExternalFileMonitor`, `WorkspaceSession`, `SpeechReader` |
| Chrome, Ribbon, palettes, accessibility, statistics, credits | `ui.*`, `ui.dialogs.*`; full `EditorPane` commands |
| Settings and language | `settings.ApplicationSettings`, `i18n.I18n` |

For services implementing `AutoCloseable`, the creator owns disposal. File/network
and speech services can perform I/O and propagate their declared failures. Print
requires an OS printer; speech requires the documented platform speech facility.
Snapshots and UI positions use different coordinate spaces when images/tables
are present: use the editor/engine conversion methods rather than assuming every
rendered object occupies the length of its Markdown source.

## Settings, language and persistence

Language/settings remain intentionally process-global. Configure once **before**
constructing editors; per-instance languages are not supported:

```java
I18n.setSettingsStore(ApplicationSettings.inMemory()); // no settings-file writes
// Or: new ApplicationSettings(hostSettingsDirectory)
I18n.setCurrentLanguage("de");
```

Supported language bundles: de, en, es, fr, it, ja, ko, nl, pt-BR, zh-CN.
Some existing extended-feature dialogs still contain German or German/English
labels; a fully localized embedded UI is not claimed by this integration API.
Some services (for example print settings and snippet libraries) have their own
Preferences/user-library persistence. An in-memory I18n store does not sandbox all
I/O: select your own stores or override those commands when the host needs that.

`PrintOptions.save/load` exposes `java.util.prefs.Preferences`. The editor module
therefore requires `java.prefs` transitively; a JPMS host that requires
`RichMarkDownEditor` can use these persistence methods without declaring an
additional `requires java.prefs`.

## Run and verify every demo

After `JAVA_HOME` points to JDK 25, on Linux/macOS:

```sh
bash packaging/build-library.sh
python3 packaging/run-demo.py --case=BARE
python3 packaging/run-demo.py --case=RIBBON
python3 packaging/run-demo.py --case=TABS_HOST_MENUS
python3 packaging/run-demo.py --plugin-hosts --store=/path/to/installed/packages --plugin=publisher.plugin
```

`run-demo.py` uses the platform path separator and Java executable on all three
operating systems. On Windows, prepare its inputs with Maven:

```powershell
mvn -pl integration-demos -am install
mvn -f editor/pom.xml dependency:copy-dependencies -DincludeScope=runtime -DoutputDirectory=target/library-input
python packaging/run-demo.py --case=HOST_MENUS
```

Each case listed above is separately executable. The demo source shows active-tab
switches, close confirmation, host command overrides and independent preview
updates. Its tests run in a separate module against only the exported API.

The Linux plugin-host example additionally shares a real isolated plugin across a
bare editor, read-only Ribbon pane and independent window. It requires an already
installed signed package and the protected system publisher policy; it creates
neither. `--permissions` defaults to `commands,document.read,preview.render`.
Grant additional capabilities explicitly, for example
`--permissions=commands,document.read,document.edit,preview.render,file.import,file.export`.
The read-only pane still omits document mutation grants. The example refreshes
administrator policy, closes document registrations on FX and shuts down its
registry away from FX. The optional end-to-end acceptance test runs with
`mvn -pl integration-demos -am -Dmardexas.sandbox.tests=true verify` on a configured
Linux host; it exercises all three compositions, real providers, bounded range
access to larger documents and independent host closure. This test remains gated
on ordinary test hosts without the required Linux sandbox facilities.

```sh
mvn verify
python3 -m unittest discover -s packaging -p 'test_*.py'
```

API tests use shown JavaFX stages and real skins/actions, with rendered pulses,
selection, undo, menu switching, read-only checks, dialog ownership and disposal.
The demo tests render all ten compositions. Packaging separately launches the
modular JVM, portable launcher, FAT JAR and native executable and compares rendered
font metrics/pixels. Automated GUI coverage does not establish correctness on an
OS/architecture that has not actually run those checks.

## Host-owned files (since 1.2.0)

Hide actions rather than offering disabled alternatives when the host owns file
selection. Apply this to each pane before showing it:

```java
for (String id : List.of("menu.new", "menu.open", "menu.newFromTemplate", "menu.openReadOnly")) {
    pane.getCommands().setVisible(id, false);
    pane.getCommands().setAllowed(id, false);
}
new EditingCommands(pane.getEditor()).appendMarkdown("## Generated chapter\n\n**Text**");
pane.getEditor().exportMarkdownAsync(copy); // immutable copy; association and dirty unchanged
```

`setVisible` is a reversible per-registry filter shared by menus, Ribbon and
file toolbar buttons. Hidden commands cannot execute and release their editor
accelerators; host shortcuts must be installed by the host. Existing context
visibility and `setAllowed` capability gates still apply. Standalone defaults
are unchanged. Empty Ribbon groups and columns do not occupy layout space.

`appendMarkdown` requires FX and a ready, editable editor. It ignores the current
selection and inserts outside the final block with paragraph separation, as one
undoable edit. Relative images use the associated document directory. Null/empty
input is a no-op. `paste(markdown, true)` remains the selection/caret operation.

`exportMarkdownAsync` captures on FX, serializes and writes atomically on the
ordered I/O worker, and completes on FX. It never changes association, fingerprint,
selection, history or saved state. The current normalized document path is rejected;
use `saveAsync` instead. Accepted exports finish even after closing the pane.

Icons use the scoped CSS lookup `-rme-icon-color`, defaulting to the editor palette.
Hosts can override it on `.rme-editor-root`; selected controls retain a contrasting
foreground. No external theme library is required.

The thin JAR embeds portable editor/fork/emoji resource metadata under
`META-INF/native-image/de.richmarkdown/RichMarkDownEditor/`. JavaFX platform/JDK
registrations and host FXML/controllers remain the consumer's responsibility.
After building the reactor, run `JAVA_HOME=<NIK Full 25.0.4> bash
packaging/build-native-consumer.sh` for an external native consumer with no copied
editor resource metadata. Both build artifacts and runtime logs remain in `target/`.

For Native Image, pass explicit JAR entries on `--module-path` (joined with the
platform path separator). GraalVM 25 scans embedded `META-INF/native-image`
configuration on those entries; a directory containing modular JARs does not
trigger that metadata scan. `packaging/build-native-consumer.sh` demonstrates
this without copying library registrations into the host.

### Rich plugin output and binary files

Opt-in plugin registrations also support revision 4 `PluginDocument` providers
when the administrator, signed manifest and document consent include
`content.rich`. Host file-dialog actions select binary conversions for those
plugins. `files(pluginId).importBytes(formatId, bytes)` and
`exportBytes(formatId)` are FX-thread entry points returning asynchronous results;
file paths are never passed to plugins. Imports append typed paragraphs, raw
images and tables in one undo transaction, with separate mutation grants.
Exports convert bounded Markdown source to binary bytes. The explicit text
methods retain their earlier text contract. See [PLUGINS.md](PLUGINS.md#revision-4-rich-providers)
for bounds, callback restrictions and the distinction from lossless model export.

### Stored-model plugin export

Revision 5 adds `files(pluginId).exportModelBytes(formatId)` as an asynchronous
FX-thread entry point. Grant `content.model`, `file.export` and `document.read`
explicitly, together with the signed manifest and administrator policy.
`exportFile` selects this callback when the manifest declares `content.model`.
The immutable model retains supported stored formatting, object references,
paragraph/table metadata and page/header/footer configuration without Markdown
normalization. Old explicit export methods retain their contracts. See
[stored-model export](PLUGINS.md#revision-5-stored-model-export) for raw coordinate
semantics, resource-reference disclosure, bounds and revision-specific field support.

Revision 6 additionally provides `files(pluginId).exportFieldModelBytes(formatId)`
on FX, with `content.fields`, `content.model`, `file.export` and `document.read`.
The signed field grant selects this contract for `exportFile`. Stored built-in
field names, date/time patterns/locales and stored metadata/variable values are copied
without evaluation. The revision 5 methods and records remain unchanged; see
[stored-field export](PLUGINS.md#revision-6-stored-field-model-export).

Revision 7 adds `files(pluginId).exportResourceBytes(formatId)` with the separate
`content.resources` grant in addition to the revision 6 export grants. Inline
images are captured automatically. To supply other images explicitly, call
`EditorPlugins.setExportResources(Map<String, byte[]>)` on FX with exact stored
reference keys. The method defensively copies at most 16 MiB in total and revokes
captured, preparing and active exports when replaced. Neither stored paths nor
network URLs trigger I/O.
Resources use bounded export-scoped byte slices; output remains at most 64 KiB.
The host export action prefers revision 7 for a plugin declaring this grant.

Ab Revision 7 stellt `files(pluginId).exportResourceBytes(formatId)` mit zusätzlichem
Recht `content.resources` Bilddaten über begrenzte, exportgebundene Bytebereiche
bereit. Inline-Bilder werden automatisch erfasst. Andere Bilddaten können Hosts
auf FX mit `EditorPlugins.setExportResources(Map<String, byte[]>)` ausdrücklich
bereitstellen; Schlüssel entsprechen exakt den gespeicherten Referenzen. Die API
kopiert insgesamt höchstens 16 MiB und entkräftet beim Ersetzen auch erfasste,
vorbereitete und aktive Exporte.
Gespeicherte Pfade/Netzwerkadressen lösen keine Ein-/Ausgabe aus. Die Ausgabe bleibt
auf 64 KiB begrenzt; Host-Exportdialoge bevorzugen Revision 7 bei diesem Recht.

## Chunked plugin exports / Blockweiser Plugin-Export

**English.** On FX, call `EditorPluginFiles.exportStreamBytes(formatId)` for a
revision 8 provider with `file.stream` and all resource-export permissions, or use
`exportFile(formatId, hostSelectedPath)` to write the verified result atomically.
Output is limited to 16 MiB, transferred in at most 256 KiB blocks and checked
against the provider's final size/SHA-256. Source metadata remains limited to
64 KiB. Cancellation, registration disposal and replacing `setExportResources`
invalidate pending output. The plugin never receives the destination path.
See [the full contract](PLUGINS.md#revision-8-bounded-binary-output--begrenzte-binärausgabe).

**Deutsch.** Auf FX `EditorPluginFiles.exportStreamBytes(formatId)` für einen
Provider ab Revision 8 mit `file.stream` und sämtlichen Ressourcenexportrechten
aufrufen oder `exportFile(formatId, hostSelectedPath)` für atomare Dateiausgabe
verwenden. Höchstens 16 MiB werden in Blöcken von maximal 256 KiB übertragen und
gegen Länge/SHA-256 des Providers geprüft. Quellmetadaten bleiben auf 64 KiB
begrenzt. Abbruch, Schließen der Registrierung und Ersetzen von
`setExportResources` entkräften ausstehende Ausgabe. Das Plugin erhält keinen
Zielpfad. Details stehen im oben verlinkten Vertrag.

## Plugin API v2 / Plugin-API v2

English: See [API v2 editor tools](PLUGIN_V2_TOOLS.md) for host-rendered UI,
ephemeral presentation, live document transactions and asynchronous hooks.

Deutsch: [API-v2-Editorwerkzeuge](PLUGIN_V2_TOOLS.md) beschreibt native Plugin-UI,
ephemere Darstellung, Live-Dokumenttransaktionen und asynchrone Hooks.

API v2 revision 2 adds explicitly consented [workspace, rich renderer and broker
service contracts / Workspace-, Renderer- und Broker-Dienstverträge](PLUGIN_V2_WORKSPACE_SERVICES.md).
`EditorPlugins.setWorkspaceRoots` assigns host-selected root aliases; v2 renderer
selection is available through `EditorPluginRendering` and the plugin menu.
Hosts müssen Workspace-Wurzeln ausdrücklich auswählen; die v2-Rendererwahl erfolgt
über `EditorPluginRendering` oder das Plugin-Menü.
