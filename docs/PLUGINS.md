# Java plugins / Java-Plugins

## API v2 foundation / API-v2-Fundament

**English.** Signed API-major-2 packages now have a separate capability handshake,
optional permissions, bounded frame chunking and controlled runner recycling.
The following legacy limits and manifest examples describe API major 1 unless
explicitly stated otherwise. See [compatibility and migration](PLUGIN_COMPATIBILITY.md#api-v2-foundation--api-v2-fundament)
for the v2 budgets, lifecycle and currently implemented scope. The implemented presentation, UI, live-model and hook contracts are described in
[API v2 editor tools](PLUGIN_V2_TOOLS.md). Workspace bridges and broker services
are described in [API v2 workspace services (revisions 2, 5, 6, 7 and 8)](PLUGIN_V2_WORKSPACE_SERVICES.md).

**Deutsch.** Signierte Pakete der API-Hauptversion 2 besitzen jetzt einen eigenen
Capability-Handshake, optionale Rechte, begrenztes Frame-Chunking und kontrollierte
Runner-Erneuerung. Die folgenden bisherigen Grenzen und Manifestbeispiele beziehen
sich auf API-Hauptversion 1, sofern nicht anders angegeben. Der
[Kompatibilitäts- und Migrationsleitfaden](PLUGIN_COMPATIBILITY.md#api-v2-foundation--api-v2-fundament)
beschreibt v2-Budgets, Lebenszyklus und den derzeit implementierten Umfang.
Die umgesetzten Verträge für Darstellung, UI, Live-Modell und Hooks beschreibt
[API-v2-Editorwerkzeuge](PLUGIN_V2_TOOLS.md). Workspace-Bridges und Broker-Dienste
beschreibt [API v2 Workspace-Dienste (Revisionen 2, 5, 6, 7 und 8)](PLUGIN_V2_WORKSPACE_SERVICES.md).

## English

Mardexas has an **experimental Java 25 plugin API**. `plugin-sdk` defines the
public contracts; `plugin-runtime` verifies packages and brokers a separate JVM
for each plugin. `EditorPlugins` opts a standalone `MarkdownEditor` or `EditorPane`
into these services. The desktop exposes **Extras → Manage plugins**. Installing
an archive does not activate it. The manager displays whether each package is active
in the current editor and enables the corresponding activation or deactivation action.
During activation, the manager displays a wait cursor and temporarily disables
management actions. A failure opens a resizable dialog with selectable exception
details, including cause chains and available diagnostics from the isolated runner.
Runner diagnostics are bounded to 65,536 characters and explicitly marked if shortened.
The Plugins menu appears when the editor has an active plugin registration and
disappears when the last plugin is unloaded. Manage plugins remains available under Extras.
Existing embedding constructors remain opt-out.

Double-click a plugin, press Enter or use its context menu to open its configuration.
The dialog shows the selected package's permissions and available actions. Network
profiles, folder access, editable settings and personal approval are specific to
that plugin. Editable settings and folder grants require an active plugin.
Resetting network access deletes all profiles and saved credentials for that plugin.
Deleting a single profile affects only that profile. Both actions require confirmation.
The manager checks for policy changes every five seconds, without a restart.

The desktop remembers successful manual activation in the user profile. On restart
it rechecks package trust and permissions and starts the same plugins in the
selected tab. Installation alone does not enable a plugin. Disabling, removing,
revoking personal approval or installing an update clears the startup choice.

This is a Mardexas API inspired by isolated extensibility. It is not binary or
source compatible with Visual Studio extensions. Plugins are ordinary Java JARs.
WebAssembly, WIT and a WIT SDK are not required. Documents on disk, manifests and
broker messages use UTF-8. Java API offsets count UTF-16 code units, as Java
strings do; UTF-8 encoding does not change Java's indexing rules.

### Package and trust

An `.mpx` ZIP contains `manifest.json`, `plugin.jar` and `signature.ed25519`,
with an optional fourth entry `publisher-public.der` containing the Ed25519
X.509 DER public key. Existing three-entry packages remain supported. No archive
paths are extracted. The manifest fields are
`id`, `version`, `apiVersion` (1), `publisher`, `entryPoint` and `permissions`.
The optional `minimumApiRevision` defaults to 1; requirements beyond the host revision are
rejected before process launch. The current v1 contract revision is 10. See [compatibility and migration](PLUGIN_COMPATIBILITY.md)
for evolution rules, binary regression acceptance and older-host limitations.
Strict UTF-8 parsing rejects unknown or duplicate manifest fields and unsupported
permissions. The JAR limit is 16 MiB, metadata limit 64 KiB. The Ed25519 signature
covers the original manifest bytes and complete JAR, with the domain and big-endian
lengths specified by `PluginPackages.signaturePayload`. Signing proves publisher
identity under a configured key; it does not prove that code is benign.

Before decompression, the verifier checks both local records and the central
ZIP directory, including the terminal record, offsets, non-overlapping contiguous
entries, sizes, CRCs, compression flags and descriptors. Only the three required
regular entries and the optional publisher key are allowed, each named identically
in both views. Stored and DEFLATE
entries, ordinary comments and well-formed metadata extras are supported; there
is no path extraction. ZIP64, multi-disk, encryption, symlink/device/directory
entries, alternate Unicode paths, executable prefixes, trailing bytes and
concatenated archives are rejected. The entire archive is limited to
16 MiB + 128 KiB; expansion is independently limited per entry, and the signature
must be exactly 64 bytes. The JAR stays opaque in the host and is loaded only in
the sandbox; signing does not authorize the host to load plugin classes.
`apiVersion` must be an integer JSON token, without coercion from strings,
fractions or exponent notation. Existing packages with a nonconforming envelope
must be repackaged by their publisher; there is no relaxed activation path.
The local/central distinction follows the [JDK ZIP stream contract](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/zip/ZipInputStream.html);
the supported envelope is a restricted profile of the [ZIP format](https://pkware.cachefly.net/webdocs/casestudies/APPNOTE.TXT).

The deterministic regression corpus in `PluginArchiveTest` covers truncation,
conflicting ZIP metadata, aliases, unexpected entries, decompression limits,
malformed signed manifests, CRC and signature changes. `PluginPackageAdmissionTest`
checks the same boundary at installation and activation, including rejected
updates preserving the previous archive, settings and active document. A failed
verification never reaches the sandbox launcher or emits a successful install
event. These tests complement, and do not replace, independent security review.

Installation verifies first and atomically replaces the stored archive. Activation
rechecks it. A policy change, publisher key replacement or uninstall revokes all
document capabilities and stops the process. Disabling or disposing an editor
revokes its document registration; the final registration stops the process. Audit events
contain only verified plugin ID, event kind and timestamp, without document text
or plugin-provided exception messages.

The desktop has two trust modes.

- **Personal trust.** When the absence of the system-wide administrator policy
  can be established securely, users can install signed plugins via **Extras →
  Manage plugins** without administrator rights. A package carrying a public key
  supplies a candidate key. For an existing three-entry package, obtain the
  publisher's Ed25519 public key (X.509 DER) separately and select it when prompted.
  The manager verifies the package signature and displays the plugin ID, version,
  publisher, SHA-256 key fingerprint and requested permissions. Compare the
  fingerprint with information from a trusted source before granting trust.
  Required permissions must be accepted in full. Optional permissions can be
  selected individually. Personal grants are bound to the plugin ID, publisher,
  key, approved permissions and SHA-256 digest of the exact verified MPX bytes.
  Any change to the package requires renewed approval, even with the same signing
  key. Grants are stored in the user's configuration profile and can be revoked
  in the plugin manager. The `net.http` grant requires an administrator endpoint
  policy. Revision 5 `net.http.async` supports a user-configured endpoint
  in personal mode, subject to the central allowlist when managed.
  Profile and parameter lists accept arrow keys on opening. The profile name
  and endpoint fields start with their contents selected so typing replaces them.
- **Managed trust.** A system-wide policy takes precedence over all personal
  grants. On Linux, `/etc/mardexas/plugins/policy.json` and every ancestor must be
  root-owned, free of symbolic links and protected from group/other write access.
  Windows uses its protected system policy location (see
  [platform isolation](PLUGIN_PLATFORM_SANDBOXES.md)). Administrators control the
  permitted publisher keys, plugin IDs and capability ceiling. The optional JSON
  field `"allowInstallation": false` blocks users from installing or updating
  packages in the manager, including permitted IDs. Administratively deployed
  authorized packages can still be activated. The field defaults to `true`.
  A valid policy with empty allowlists denies all plugins, including installations.
  Policy errors, inaccessible paths or an inability to verify the absence of the policy block
  plugin use. The manager refreshes the effective policy every five seconds.

Embedded applications supply their own protected immutable `PluginPolicy` and
explicit host permission set. See [personal trust, publisher packaging and
enterprise administration](PLUGIN_ADMIN.md).

### Execution and limits

The implemented Linux launcher requires cgroup v2, a systemd user manager and
Bubblewrap with user namespaces. All layers are mandatory. A plugin sees its
read-only JAR, trusted runner, JRE and system libraries, a private process and
network namespace and an 8 MiB temporary filesystem. Host home directories, user
bus and arbitrary application environment variables are not exposed. Before
loading plugin bytecode, a native seccomp filter applies to all JVM threads and
blocks process creation/execution, sockets, new namespaces and privileged kernel
interfaces. The runner verifies its read-only kernel resource limits.

Each process is limited to 512 MiB total memory, no swap, 64 tasks and 20% of one
CPU, with a CPU quota period of at most 5 ms, cgroup CPU weight 1 and inherited
nice level 19 and idle CPU scheduling (`SCHED_IDLE`). The runner checks these scheduling limits before loading plugin
code; seccomp rejects priority and scheduling changes, including from new threads.
These settings reduce contention and quota bursts; they do not guarantee zero
host latency. Java heap is 64 MiB. At most four plugin processes run across registries.
The broker has four workers, a bounded queue of 32 jobs, one outstanding operation
per plugin, at most 64 service requests per operation and 1 MiB UTF-8 JSON frames.
Deadlines are configurable from 100 ms to 30 seconds (desktop: 10 seconds).
Overlapping operations are rejected. Hosts can pause new commands and callbacks and
resume them later. Document event admission retains at most the newest state for
each of at most 64 authorized documents; delivery is deferred by 100 ms and shares
the same single operation slot. Timeout, protocol failure and cancellation
revoke the session. Plugin processes have no age or idle timeout. They remain
active until the host ends the activation, explicitly restarts the runner,
or revokes the session. Individual operation deadlines still apply.

Within one registry, `registerDocument` shares one activation per plugin ID among
at most 64 live documents. A desktop trust registry supports up to 100 registrations
for a single workspace. `EditorPlugins` uses these registrations automatically.
Each context retains its own permissions and supports independent pause/resume.
Closing one registration immediately revokes its document; the last registration
stops the process. Raw hosts must assign a fresh ID to each registration, including
reopened documents, and recheck revocation before committing queued host work.
Shared routing also rechecks the same live registration when an asynchronous host
service completes. Late snapshots, ranges, edit results and views from a removed
or disposed registration are rejected, even while sibling documents keep the
process alive. This completion check does not replace host-side checks before
committing a mutation. The regression corpus covers pending full/range reads and
64 scopes registered by four concurrent callers, with revocation, replacement and
192 scoped command/read exchanges through one transport. Broader GUI/platform
stress and independent security review remain pending.
Settings requests use the consent of the command/event document; another editor's
settings consent does not grant access. Host-owned settings forms can use the
shared handle while at least one live registration grants settings. A timeout,
crash or protocol failure affects every document sharing the process. The global
four-process limit remains unchanged.

Unsupported systems fail closed. Experimental Windows AppContainer/Job isolation
and a Flatpak host-mediated sandbox are implemented; their architecture, required
permissions and remaining target-platform acceptance are documented in
[platform isolation](PLUGIN_PLATFORM_SANDBOXES.md).
An independent security review and target-platform release performance gates remain pending.
This development API does not carry a production security certification, an
absolute safety guarantee or a guarantee of zero resource overhead.

### Distribution runner checks

The Linux portable, FAT-JAR and Native Image release jobs prepare their ephemeral
GitHub Actions host with `packaging/setup-linux-release-ci.sh`. The script installs
the distribution's Bubblewrap and user-session packages, starts the runner's
systemd user manager and checks namespace creation and effective cgroup-v2 limits
before the expensive build. It does not relax AppArmor or kernel policies. A
host that cannot provide the restrictions fails the job. On an already configured
Linux build host, run `bash packaging/check-linux-sandbox.sh` without installation
or administrative changes. This preflight executes only a fixed trusted shell;
the actual distribution probes below still provide the plugin acceptance check.

Linux FAT-JAR and linked application-image builds run
`packaging/verify-plugin-runner.py` before accepting the distribution. This check
requires the same Bubblewrap, user-systemd and cgroup-v2 facilities as normal
plugin execution. It compiles a test-only fixture outside the distribution, then
uses the shipped SDK/broker/JSON classes and the installation's Java launcher.
The probe verifies sandbox restrictions, a revision-bound edit, all three data
renderers, both text file-conversion directions, rich paragraph/image/table output,
binary import/export, revision 5 stored-model export, revision 6 field configuration,
revision 7 image input chunks and revision 8 binary output chunks. The resource
probe reads 300,001 image bytes and verifies output larger than 300,001 bytes by
size and SHA-256. The model check compares
all supplied stored metadata and confirms that implicit context reads remain
denied during the export callback. It changes neither system
administrator policy nor the user's application profile. A timeout, failed exit
or missing success acknowledgement fails the build; the probe stops its owned
sandbox during normal cleanup and termination.

For a separately built artifact, run one check at a time:

```sh
python3 packaging/verify-plugin-runner.py --java "$JAVA_HOME/bin/java" \
  --javac "$JAVA_HOME/bin/javac" --fat-jar /path/to/Mardexas-fat.jar
python3 packaging/verify-plugin-runner.py --java /path/to/Mardexas/lib/runtime/bin/java \
  --javac "$JAVA_HOME/bin/javac" --runner-dir /path/to/Mardexas/lib/plugin-runner
```

The compiler must be JDK 25; the linked probe uses the packaged Java runtime,
not the compiler's runtime. Java plugins require an installed `bin/java`.
Missing Java is rejected without searching the host's `PATH`.

Linux Native Image builds include a separate `plugin-runner/` Java companion
beside the native executable. They run `packaging/verify-native-plugin-runner.py`
against that installation after the native GUI/font checks. The temporary native
broker checks the same signed fixture operations and rejects missing or symlinked
companion directories. It uses the installation resolved from its own executable;
neither the build machine's Java home nor `PATH` provides a fallback. See the
[companion layout and build prerequisites](PLUGIN_ADMIN.md#native-image-java-companion-linux).
Release-runner and other target-platform acceptance remain required.

### Editor and UI contracts

`de.richmarkdown.demo.PluginHostDemo` is an executable integration example for a
bare editor, a read-only Ribbon pane and an independent editor window sharing one
registry. Supply `--store=/path/to/installed/packages` and
`--plugin=publisher.plugin`; optional
`--permissions=commands,document.read,preview.render` is the host consent set.
It reads the protected system policy and refreshes it every five seconds, denying
execution if the policy becomes unavailable. It never installs packages or
creates publisher trust. Closing the embedded host revokes its two registrations
while the independent window can continue. See [running the demos](API.md#run-and-verify-every-demo).

Implemented permissions are `document.read`, `document.edit`, `document.format`, `document.paragraphs`, `document.structure`, `document.tables`,
`document.links`, `document.images`, `document.blocks`, `document.history`, `document.selection`, `document.caret.read`, `document.events`, `views`, `commands`, `input.rules`, `settings`, `file.import`, `file.export`,
`markdown.render`, `preview.render` and `print.render`. Signed package permissions, effective trust grants and embedding
host consent all apply. A session exposes one opaque document identifier.
Reads return immutable snapshots. Both complete snapshots and range responses
are limited to 65,536 UTF-16 code units, checked before JSON serialization by
the editor adapter and independently by the broker. Larger documents remain
accessible through `readDocumentRange`; `(0, 0)` returns revision and total length
without document text. Each chunk carries its revision: restart a multi-chunk
read if the revision changes. Range boundaries must not split a surrogate pair,
including zero-length ranges. A rejected end boundary can be retried one code
unit earlier. Range results must match the requested document and coordinates.
A changed exported document advances revision, including formatting and undo.
Edits require the current revision and writable document. Up to 1,000 ordered,
non-overlapping replacements form one undoable transaction. Surrogate pairs,
emoji units and atomic non-text objects cannot be split. Preparation runs away
from FX, followed by a second authorization and revision check on FX. Untouched
decorations, page settings and headers/footers are retained. Preparation rejects
documents or proposed results above 16 MiB of Java code units.

Character formatting supports bold, italic, underline and strikethrough, plus
`DocumentFormatting.Style` for installed font families (at most 128 code units),
finite font sizes from 6 to 256, nine named weights, foreground/background colors
in `#RRGGBB` or `#RRGGBBAA` form and code-language metadata (at most 64 code units).
Null attributes preserve existing values; an empty code language clears that
metadata. A span cannot set both `bold` and an explicit weight. Control characters,
bidirectional format controls, external font loading and arbitrary paint syntax
are excluded from these style values. Existing links and unmodified attributes
are preserved; plugins cannot create hyperlinks through this contract. The
original six-argument `Span` constructor and boolean-only wire form remain accepted.

For example, after reading a current range starting at zero with `Hello` at the start:

```java
var style = new DocumentFormatting.Style("Noto Sans", 22.0,
        DocumentFormatting.Weight.SEMI_BOLD, "#123456", "#ffffff80", null);
var formatting = new DocumentFormatting(range.documentId(), range.revision(),
        List.of(new DocumentFormatting.Span(0, 5, null, null, null, null, style)));
context.applyFormatting(formatting); // asynchronous, revision checked, one undo step
```

Plugins declare up to 32 commands. Host-owned controls can present them in menus,
context menus, toolbars, ribbon and the command palette. Labels identify the
verified plugin. Bare editor hosts place the returned context menu themselves. Window registrations
add a disposable plugin group to the existing editor popup through the public
JavaFX popup API, preserving built-in commands.
No plugin receives JavaFX nodes, the editor instance or an in-process callback.
Registrations are disposable and are removed when a plugin is revoked.

Literal input rules are declarative: up to 1,000 rules, triggers up to 32 code
units and suffixes up to 256. The host uses a reverse trie, chooses the longest
trigger and breaks ties by plugin ID. Matching does not invoke plugin code or
wait for a process. It runs after host event filters for ordinary committed typed
input with empty selection, and groups the input and suffix in one undo step.
Across active plugins, the host still enforces the 1,000-rule limit.

`document.format` applies explicit bold, italic, underline and strikethrough changes
in revision-bound transactions with one undo step, preserving unspecified attributes
and non-text objects. `views` publishes up to four plain-text panels and 256 bounded
diagnostics for the current revision. Views are cleared after document changes;
publication is limited to once per 100 ms per session. The host renders all controls
and never evaluates panel markup or loads resources. Messages and panel titles/text
share an aggregate limit of 131,072 UTF-16 code units, including when individually
valid elements are combined. Bare hosts place `getSidePanel()` themselves;
embedded and standalone window registrations attach it to the editor's side area.
Plugins with right-side contributions receive individual labeled tabs.
The interface text size in Readability and accessibility applies to the sidebar
and its plugin controls immediately, including when switching documents. Plugin
dialogs, previews and configuration windows use the saved size when opened.
The divider adjusts the sidebar width and the application profile restores
the preferred width after a restart.

Diagnostics also appear as host-owned margin markers. A marker groups diagnostics
whose starts belong to the same visible native paragraph, shows the highest severity
and a count, and navigates to that severity's first diagnostic when activated.
Every diagnostic remains available in the sidebar: double-click its row or press
Enter on the selected row. Only this user gesture selects and reveals the current
range; publication never moves selection, focus or the viewport. This host action
uses the existing `views` consent and does not give the plugin a selection service.
Programmatic plugin selection still needs `document.selection`.

Navigation rechecks the published view identity, current revision and live scope;
read-only documents remain navigable. Partial native emoji, image or block ranges
expand to the full atomic object; a point inside one anchors at its leading edge.
A replacement view, document change, plugin revocation or disposal removes stale
markers and disables old callbacks. Views remain separate for shared-process
editor registrations. Bare hosts place `getDiagnosticGutter()` beside the editor
with the same vertical origin; pane/window registrations attach and dispose it
automatically, independently of line-number visibility. Native visible-cell geometry
keeps markers aligned under scrolling, wrapping and zoom. At most 1,024 diagnostics
are retained across the margin's plugin contributions. Coordinate preparation
uses the bounded worker pool and queue, with a 16-MiB document limit and checks
before/after preparation; scrolling only searches sorted anchors for visible cells
and never exports or parses the document.

`document.paragraphs` provides `PluginContext.applyParagraphFormatting` with a
`DocumentParagraphFormatting` transaction of at most 1,000 sorted, nonoverlapping
full-paragraph ranges. Include each terminating newline; only the empty final
paragraph may have equal start/end offsets. The host checks the document ID,
revision, writable state and atomic-object boundaries before committing one undo
step. Preparation runs outside FX; authorization and revision are checked again
on FX before replacement. Table paragraphs require separate table operations and
reject this transaction without changing the document.

A nullable `Style` attribute preserves its existing value. Heading levels 1..6
select the host's canonical heading size and bold weight; level 0 selects body
size and normal weight, preserving other inline attributes. Lists are NONE,
BULLETED or NUMBERED; explicit indentation is 0..16, numbered-list start is
1..1,000,000 and requires an explicit NUMBERED style. NONE removes indentation
unless another level is supplied. Alignment is LEFT, CENTER, RIGHT or JUSTIFY;
spacing is 0..128, each inset 0..256 and page-break flags are booleans. No CSS,
resource paths, paragraph callbacks or plugin nodes are accepted. Existing
`document.format` consent does not grant paragraph access.

`document.structure` permits revision-bound `readStructure` pages of 1..256
paragraphs and `readTable` at an exported UTF-16 caret position, including read-only
documents. Structure pages contain full paragraph bounds (including the newline),
heading/list/alignment/indentation/start-number/page-break metadata and table
dimensions. Start at 0 and continue with `nextStart` while `hasMore` is true,
keeping the same revision. A trailing newline has an empty final paragraph;
`nextStart` can equal document length while that final paragraph is still pending.
Queries require the current revision and a paragraph boundary for structure pages;
any revision change requires restarting pagination. A table read returns null
for an ordinary paragraph. No filenames, native decorations or host nodes are exposed.

`document.tables` permits `applyTableEdit` INSERT, REPLACE and REMOVE as one undo
transaction. INSERT splits an ordinary paragraph at the caret into complete
paragraphs around the table. REPLACE selects an existing table by a caret in its
paragraph and replaces its cells with the supplied literal content, alignment,
typed character spans and links. The original two-argument `Cell` constructor
still creates plain cells and therefore resets their formatting on replacement.
REMOVE leaves an ordinary empty paragraph. Tables have
1..64 rows and columns, at most 4,096 UTF-16 units per cell and 32,768 aggregate
cell-text units. Cells accept well-formed Unicode and literal text, with no line
separators, editor object markers or control characters. Native tables outside
these limits, malformed tables and embedded objects fail before conversion.
`readTable` retains its plain-text/alignment contract. `readRichTable(DocumentPosition)`
returns relative character-format spans and links as well, under `document.structure`.
Colors are normalized to RGBA hex. A rich read rejects unrepresentable host styles
or unsafe legacy link targets instead of silently losing them; plain reads remain
available. Empty cells have no spans. Cell formatting and link ranges must stay
inside the cell and cannot split surrogate pairs or native emoji units. Across a
table, at most 512 combined style/link spans and 32,768 style-label/link-target
characters are accepted, independently of the text limit. A rich replacement is
still one native undo step. Creating formatted cells additionally requires
`document.format`; creating linked cells additionally requires `document.links`,
checked in the broker and before/after host preparation. The table grant alone
permits plain cells. These rights are independent from text and paragraph rights.
Host preparation uses the existing bounded background pool,
single-session admission, 16 MiB document limit and pre/post revision and
revocation checks; mutation also requires a writable document.

`readObjects(DocumentObjects.Query)` uses `document.structure` to return up to 64
ordered entries per page: native images, atomic blocks and linked text runs.
Start at zero and continue with `nextStart` at the same revision while `hasMore`
is true; restart after any revision change. Queries include entries whose exported
start is at or after the requested start, so a query inside an object skips it.
Each entry contains exported start/end, kind, image layout dimensions (-1 when
unspecified), a literal block preview and a literal link preview. Previews have at
most 512 UTF-16 units, preserve surrogate pairs and carry independent truncation
flags. A preview is display data, not a navigation request. Image sources, pixels,
paths and resource loading are outside this metadata contract; a legacy link may
itself contain a local-looking literal preview. A linked image/block has one entry
with its own link; linked text is divided by native decoration/unit boundaries.
An empty final page is valid, and read-only documents are supported. Extraction
uses the bounded preparation pool and the same pre/post scope, revision and
revocation checks as paragraph reads.

`document.links` independently permits `applyLinks(DocumentLinks)` on existing
text and images, preserving text, other character attributes and paragraph layout.
Each transaction contains 1..1,000 ordered, nonoverlapping spans. An empty target
removes a link. Nonempty targets are absolute HTTP(S) or mailto URIs with at most
2,048 UTF-16 units; local, relative, executable, credential-bearing web targets
and control-bearing URIs are rejected. Creating a link does not open it. Text and
image clicks use the host's existing confirmation dialog before external navigation.

`document.images` independently permits `applyImageEdit(DocumentImageEdit)`.
An empty range inserts; a nonempty range must identify exactly one native image
for replacement or removal (`image == null`). Its exported range covers the entire
image URI, although the native editor counts it as one internal position. Pixels
are canonical Base64 of uncompressed row-major RGBA bytes: dimensions 1..4,096
each, at most 65,536 pixels
and exactly four bytes per pixel (262,144 raw bytes at most). The host generates
the PNG; plugins supply no file paths, image URLs or compressed image input.
Images occupy their own paragraphs; insertion adds newlines around adjacent text
as needed. Removal keeps those separators; replacement preserves the existing image link.
Insertion inside tables is unsupported.
Generated PNG data URIs are stored in Markdown. Image insertion/replacement is
limited to 64 native images and 8 MiB of aggregate image-URL characters per
document; removal remains possible when an existing document exceeds this budget.

`document.blocks` independently permits `applyBlockEdit(DocumentBlockEdit)` for
native atomic mention/tag blocks. Literal content includes `@` or `#`, has 2..256
UTF-16 units, and accepts letters, numbers, punctuation and internal ASCII spaces.
Leading/trailing spaces after the prefix, controls, object markers and custom
renderers are excluded. An empty range inserts; replacement/removal must select
exactly one existing block, with `content == null` for removal. Exported text
contains the native FEFF delimiters around the block. Insertion/replacement is
limited to 1,024 blocks per document; removal remains possible above that limit.

All three rights require separate manifest, effective trust and document-host grants;
`document.edit` and `document.format` do not imply them. Generic text edits that
remove/replace an image or block additionally require its object grant. Creating
native blocks through encoded text edits is rejected; use `applyBlockEdit`. Input
rules cannot contain FEFF block delimiters. Requests bind document ID
and revision, require write access and cannot split atomic objects. Each mutation
is one native undo transaction. Preparation runs in the bounded background pool,
with single-session admission, the 16 MiB text limit and authorization/revision
checks before preparation and immediately before the FX commit.

`executeDocumentCommand(DocumentCommand)` exposes a fixed typed catalog:
`UNDO` and `REDO` require `document.history`; `SELECT_ALL`, `SELECT_RANGE`,
`CLEAR_SELECTION` and `REVEAL_POSITION` require `document.selection`. Grant each
independently in the manifest, policy and document host. History can undo earlier
user edits, not just plugin edits, and requires a writable document. Selection and
reveal also work in read-only documents. Reveal scrolls without changing the caret,
selection or focus. Ranges use exported UTF-16 positions and cannot split atomic
emoji, image or block units. Only SELECT_RANGE accepts distinct start/end;
REVEAL_POSITION requires equal positions; all other kinds require both to be zero.
Every request binds document ID and revision. Preparation uses the bounded
background pool and 16 MiB document limit; the host rechecks authorization and
revision immediately before synchronous execution on the FX thread. Results carry
ID, resulting revision and `performed`; unavailable undo/redo returns false.
Selection/reveal do not create undo entries or change the document revision.
This contract grants no clipboard, file, dialog or arbitrary host-command access.

`document.events` supplies opened, changed and successfully saved states without
filenames or text. Change observation includes native typing, same-length text
replacement, formatting, undo/redo and replacement of the active editor buffer.
It also observes host changes to editability, page format and headers/footers.
Partial native transaction events are combined on FX before invalidating diagnostic
views and render previews; metadata delivery is debounced by 100 ms. Observers
follow skin/buffer replacement and detach when the plugin host closes. They are
installed only for an explicitly opted-in plugin host and do not export a full
document on each keystroke. Rapid changes, paused and busy periods retain the newest state
per document, rather than an unbounded event log. A later revision may supersede
an earlier open/save notice. Failed operations and stale save completions do not
report the current document as saved. Disposal immediately revokes the document's
capabilities. When the last registration closes, its process is killed; an
untrusted shutdown hook cannot delay it. UI disposal starts any required process
cleanup asynchronously, retaining the global process slot until cleanup succeeds.
Trusted non-UI hosts may await `closeAsync()` or call the blocking `close()`.

See the [extension coverage matrix](PLUGIN_EXTENSION_MATRIX.md) for the complete
implementation and acceptance backlog.

### Markdown, preview and print providers

API revision **3** adds `Plugin.renderers()` and asynchronous
`Plugin.render(PluginRenderers.Request)`. A signed manifest declaring any of
`markdown.render`, `preview.render` or `print.render` must specify
`"minimumApiRevision": 3`. The registry queries the separate catalog once at
activation; older plugin implementations inherit empty/declined defaults. Each
provider has a unique ID, literal title, kind and priority from -100 to 100.
A plugin may declare at most 16 providers. Catalog kinds must match signed grants.

Every request also needs `document.read` in the signed manifest, effective trust
policy and document consent. The trusted host supplies Markdown for one exact
document revision, not a file handle or implicit access to its directory. Source
text is limited to 64 KiB of UTF-8. Preparation uses the bounded background queue;
text, decoration counts and metadata expansion are bounded before serialization.
During a render callback the broker rejects all additional document services and
mutations, even when the plugin holds those grants for commands. Only
`settings.read` remains available with separate consent for this exact document;
`settings.write` is denied. There is no render IPC during typing. Requests share the existing deadline,
single-operation admission, pause, cancellation and revocation enforcement.

Results contain at most 256 paragraph blocks, 128 runs per block, 1,024 runs in
all and 64 KiB of combined UTF-8 text including paragraph separators. Runs carry
literal text and fixed bold, italic, underline and monospace flags; blocks may
have heading levels 1–6. The host creates text decorations using fixed styles.
HTML, CSS, image-looking Markdown and paths remain text: they do not load
resources or become executable content. Plugins return no JavaFX objects,
stylesheets, URLs or print jobs. A declined result has no blocks and selects the
next provider; a handled empty result is a valid empty document.

Trusted embedding code obtains `EditorPlugins.rendering()` on the FX thread.
`render(kind)` returns attributed immutable output without changing the document;
empty plugin/provider IDs identify the built-in fallback. Providers run in
descending priority, with verified plugin ID and provider ID breaking ties.
Declines or failed operations fall through to the next provider, then the built-in
snapshot. The plugin menu restricts a chosen action to that verified plugin;
the embedding facade considers all its enabled providers. A changed revision or
closed registration invalidates pending output rather than accepting stale data.

`applyMarkdown()` requires `document.edit`, `document.format` and
`document.paragraphs` as well. It checks read-only state, revision and cancellation
again at commit, then replaces content in one native undo step. Deleting existing
images or embedded blocks additionally requires their mutation grants. With no
handling provider it returns `false` and leaves the document as it is.
`showPreview()` displays an attributed read-only host editor, with at most four
preview windows per registration group. Document changes, revocation and disposal
close these copies. Closing the registration also closes built-in previews
opened after the last provider was disabled. `print()` requires a window embedding and sends the rendered
copy through the normal host printer dialog. Completion means admission to that
host flow, not a completed print job. Printing does not replace the editor
content, and the plugin cannot initiate the print service itself.

These contracts cover literal styled paragraphs. Rich objects, arbitrary Markdown
extensions and physical printer/platform acceptance remain on the
[extension matrix](PLUGIN_EXTENSION_MATRIX.md).

### Data-only text import and export

API revision **2** adds `Plugin.fileFormats()` and asynchronous
`Plugin.convertFile(PluginFileFormats.Request)`. Declare `"minimumApiRevision": 2`
in the signed manifest. A separate catalog preserves the existing contribution
record and old plugin implementations. The runner obtains at most 16 unique
formats once after activation, only for plugins declaring `file.import` or
`file.export`. Each format has a literal title (80 UTF-16 units), safe lowercase
extension and explicit directions. Undeclared directions reject activation.

Each conversion requires its signed capability **and** document-specific host
consent: `file.import` plus `document.edit`, or `file.export` plus `document.read`.
Import does not require `document.read` and receives only selected file text.
Exports receive an immutable literal-text snapshot, without formatting metadata.
No path, stream, file handle, chooser, JavaFX node or printer crosses the wire.
Input/output are valid Unicode, without NUL, capped separately at **64 KiB UTF-8**;
JSON escaping stays within the existing frame limit. Conversion uses the normal
single-operation admission, scope, pause, deadline, cancellation and OS limits.
Malformed/oversized responses stop the process. Late results from a revoked
registration are discarded without revoking a surviving sibling solely for that
registration's closure.

The host renders attributed **Import text and append / Export text copy** format
menus. Its chooser obtains the filename. A bounded two-worker/eight-queued-job
host I/O pool reads regular files with strict UTF-8 decoding, checks the byte cap
again while reading and writes atomic UTF-8 copies. `EditorPlugins.files(id)`
exposes the same `EditorPluginFiles` actions to embedded hosts on FX:
`formats(direction)`, `importText`, `exportText`, `importFile` and `exportFile`.
Paths are trusted host inputs, never plugin output. Returned stages must be
awaited away from FX; file I/O and conversion do not run on FX.

Imports append **literal text** as one undo transaction, preserving existing
content/styles and file association. They do not interpret Markdown, HTML, image
locations or executable content. Read-only changes, intervening edits/document
replacement, revocation and cancellation reject a pending import before commit.
Native object validation and the 16-MiB document preparation limit still apply.
Exports leave saved state, selection, history and file association unchanged.
The current file and aliases are protected at export start and again when the
host admits the write after conversion; use the built-in save action for them.
After admission, the host-owned atomic write can complete despite subsequent
editor disposal or cancellation, like the built-in snapshot export.

The literal-tools example demonstrates identity conversion with revision 2.
Binary formats, rich-document conversion, Markdown/preview providers and printing
remain separate work in the [extension matrix](PLUGIN_EXTENSION_MATRIX.md).
There is no plugin invocation on editor key dispatch or automatic replacement of
built-in save/open behavior.

### Plugin settings

With the `settings` permission, a plugin declares a `PluginSettings.Schema` in
its `PluginContributions`. The host renders at most 64 literal-label fields:
booleans, bounded integers, single-line text and fixed choices. Values are
canonical strings; integers require explicit bounds within ±1,000,000,000,
text is limited to 1,024 UTF-16 units and choices to 32 items. Control characters,
format controls and malformed Unicode are rejected. Plugins cannot supply widgets,
markup, validators or settings paths. Each active plugin menu offers **Settings**
when its schema is nonempty and the host has granted `settings`.

After activation has returned the schema, bounded command/lifecycle callbacks can
call `PluginContext.readSettings()` and `writeSettings(new PluginSettings.Update(
expectedRevision, values))`. Settings services are unavailable during activation.
The replacement must contain exactly the declared keys and valid values. A stale
revision fails without overwriting current values; reload before retrying. The
host form uses the same checks, keeps unsaved edits on failure and offers reload
and local defaults. Defaults are persisted only when the user confirms the form.
Read/write work runs outside FX on the bounded broker executor. Direct registry
hosts grant consent with the five-argument `start(..., Set.of("settings"))`
overload; the existing four-argument overload grants no settings access.

Each active plugin instance shares one write budget between plugin callbacks and
host forms: at most four immediate write attempts, replenished at one per second
up to four. Excess attempts fail immediately before disk access. Revision conflicts
and storage failures consume an admitted attempt too. After a rate failure, wait,
reload and retry; do not loop immediately. This budget resets on reactivation and
does not provide an operating-system disk quota across hosts or restarts.

Persistence is scoped to the verified plugin ID and the publisher signing key,
not a plugin-supplied name. A replacement key starts a fresh scope. JSON is strict
UTF-8, files are bounded to 512 KiB per identity, writes use an OS file lock,
revision comparison, a forced temporary file and atomic replacement. Access is
rechecked before replacement; symbolic-link data and lock files are rejected.
New or incompatible fields resolve to declared defaults without rewriting storage
on read; removed keys disappear on the next successful full replacement. Package
uninstall retains preferences for a later reinstall under the same identity.
These ordinary per-user preferences are not encrypted secret storage. There is
no aggregate disk quota across all historical identities.

Example schema (return it as the third `PluginContributions` argument):

```java
var settings = new PluginSettings.Schema(List.of(
    new PluginSettings.Field("enabled", "Enabled", PluginSettings.Type.BOOLEAN,
        "true", null, null, List.of()),
    new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER,
        "2", 1L, 10L, List.of())));
```

### Build and acceptance

From the repository root with JDK 25:

```sh
mvn -pl plugin-sdk,plugin-runtime,editor -am verify
mvn -pl plugin-runtime -am -Dmardexas.sandbox.tests=true verify
```

The second command explicitly enables real Linux sandbox tests and requires the
services above; these tests fail if isolation cannot be established. Default
broker/package tests use trusted test transports. Native compilation requires a
C compiler and JDK JNI headers. The modules honor `mardexas.build.directory`.
The [Java example](../plugin-examples/literal-tools) demonstrates a revision-bound
command and a host-evaluated input rule. Build/sign instructions are in
[PLUGIN_ADMIN.md](PLUGIN_ADMIN.md).

Release acceptance still requires a feature-complete extension matrix, malicious
package and resource-abuse coverage, platform/package validation, independent
security review, and at least five counterbalanced full-editor measurements.
See [the reproducible performance procedure](PLUGIN_PERFORMANCE.md).
The planned p95 overhead gates are 3% with plugins disabled and 5% with plugins
enabled or overloaded, with at most 0.5 ms host FX work per input event. Unit tests
and a successful sandbox smoke test do not establish these performance claims.

## Deutsch

Mardexas erhält eine **experimentelle Java-25-Plugin-API**. `plugin-sdk` definiert
die öffentlichen Verträge; `plugin-runtime` prüft Pakete und vermittelt die
Kommunikation mit einer eigenen JVM je Plugin. `EditorPlugins` schaltet diese
Dienste ausdrücklich für `MarkdownEditor` oder `EditorPane` frei. Im Desktop gibt
es **Extras → Plugins verwalten**. Installation aktiviert kein Plugin. Der Manager zeigt den Aktivierungszustand
im aktuellen Editor an und schaltet die passende Aktivierungs- oder
Deaktivierungsaktion frei. Während der Aktivierung zeigt der Manager einen
Wartecursor und sperrt vorübergehend die Verwaltungsaktionen. Bei Fehlern öffnet
sich ein vergrößerbarer Dialog mit markierbaren Fehlerdetails einschließlich
Ursachenkette und verfügbaren Diagnosen des isolierten Prozesses. Die Prozessdiagnose
ist auf 65.536 Zeichen begrenzt und eine Kürzung wird ausdrücklich gekennzeichnet. Das Menü **Plugins** erscheint, sobald ein Plugin im
Editor aktiv ist, und verschwindet nach dem Entladen des letzten Plugins.
Die Plugin-Verwaltung bleibt unter **Extras** erreichbar. Bestehende
Einbettungskonstruktoren aktivieren die Schnittstelle nicht automatisch.

Doppelklick, Eingabetaste oder das Kontextmenü öffnen die Konfiguration des
ausgewählten Plugins. Dort stehen die Berechtigungen und die verfügbaren Aktionen
für Netzwerkprofile, Projektordner, Einstellungen und persönliche Freigaben.
Bearbeitbare Einstellungen und Ordnerfreigaben setzen ein aktives Plugin voraus.
Das Zurücksetzen des Netzwerkzugangs löscht alle Profile und gespeicherten Zugangsdaten
des Plugins. „Profil löschen“ betrifft nur das ausgewählte Profil. Beide Aktionen
erfordern eine Bestätigung.
Die Verwaltung prüft die Richtlinie alle fünf Sekunden. Ein Neustart entfällt.

Mardexas merkt sich die erfolgreiche manuelle Aktivierung im Benutzerprofil.
Beim Neustart prüft es Paketvertrauen und Berechtigungen erneut und startet die
Plugins im ausgewählten Tab. Die Installation allein aktiviert kein Plugin.
Deaktivieren, Entfernen, Widerrufen der persönlichen Freigabe und das Installieren
eines Updates löschen die Startauswahl für das jeweilige Plugin.

Die Mardexas-API orientiert sich an isolierter Erweiterbarkeit. Sie ist weder
binär- noch quelltextkompatibel zu Visual-Studio-Erweiterungen. Plugins sind Java-
JARs. WebAssembly, WIT und ein WIT-SDK werden nicht benötigt. Dokumentdateien,
Manifeste und Broker-Nachrichten verwenden UTF-8. Positionen in Java-Verträgen
zählen UTF-16-Codeeinheiten entsprechend Java-Strings; UTF-8 ändert deren
Indizierung nicht.

### Pakete und Vertrauen

Ein `.mpx`-ZIP enthält `manifest.json`, `plugin.jar` und `signature.ed25519`,
optional ergänzt um `publisher-public.der` mit dem öffentlichen Ed25519-Schlüssel
im X.509-DER-Format. Bestehende Pakete mit drei Einträgen werden weiterhin
unterstützt. Archivpfade werden nicht extrahiert. Die Manifestfelder sind
`id`, `version`, `apiVersion` (1), `publisher`, `entryPoint` und `permissions`.
Das optionale `minimumApiRevision` gilt ohne Angabe als 1; Anforderungen über der
Host-Revision werden vor dem Prozessstart abgewiesen. Die aktuelle Vertragsrevision
von v1 ist 10. Regeln zur Weiterentwicklung, binäre Migrationsabnahme und Grenzen älterer Hosts stehen unter
[Kompatibilität und Migration](PLUGIN_COMPATIBILITY.md).
Die strikte UTF-8-Prüfung lehnt unbekannte und doppelte Manifestfelder sowie
unbekannte Rechte ab. Das JAR darf höchstens 16 MiB, die Metadaten 64 KiB groß
sein. Ed25519 signiert die unveränderten Manifestbytes und das vollständige JAR
mit der Domänenkennung und den Big-Endian-Längen aus
`PluginPackages.signaturePayload`. Eine Signatur bestätigt die Herausgeberidentität
anhand des freigegebenen Schlüssels; sie beweist keine Unschädlichkeit des Codes.

Vor dem Entpacken gleicht die Prüfung lokale Einträge und zentrales ZIP-Verzeichnis
ab: Abschlussdatensatz, Offsets, lückenlos aufeinanderfolgende und nicht
überlappende Einträge, Größen, CRCs, Kompressionsflags und Datendeskriptoren.
Erlaubt sind die drei erforderlichen regulären Einträge und der optionale
Herausgeberschlüssel mit identischen Namen in beiden Ansichten. Unkomprimierte und
DEFLATE-Einträge, gewöhnliche Kommentare und formal
gültige Metadaten-Zusatzfelder werden unterstützt; Pfade werden nicht extrahiert.
ZIP64, mehrteilige und verschlüsselte Archive, Links/Geräte/Verzeichnisse,
alternative Unicode-Pfade, ausführbare Präfixe, angehängte Bytes und verkettete
Archive werden abgewiesen. Das Gesamtarchiv ist auf 16 MiB + 128 KiB begrenzt;
zusätzlich gelten entpackte Grenzen je Eintrag und genau 64 Signaturbytes. Das JAR
bleibt für den Host ein Datenblock und wird ausschließlich in der Sandbox geladen.
Die Signatur erlaubt dem Host nicht, Plugin-Klassen zu laden. `apiVersion` benötigt
einen ganzzahligen JSON-Token; Zeichenketten, Brüche und Exponentenschreibweise
werden nicht umgewandelt. Bereits vorhandene Pakete mit abweichender Archivhülle
muss der Herausgeber neu paketieren; es gibt keinen gelockerten Aktivierungsweg.
Die Unterscheidung lokaler/zentraler Einträge folgt dem
[JDK-ZIP-Stream-Vertrag](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/zip/ZipInputStream.html);
die unterstützte Archivhülle ist ein eingeschränktes Profil des
[ZIP-Formats](https://pkware.cachefly.net/webdocs/casestudies/APPNOTE.TXT).

Der deterministische Testkorpus in `PluginArchiveTest` umfasst abgeschnittene
Archive, widersprüchliche ZIP-Metadaten, Namensvarianten, unerwartete Einträge,
Entpackgrenzen, fehlerhafte signierte Manifeste sowie CRC- und Signaturänderungen.
`PluginPackageAdmissionTest` prüft dieselbe Grenze bei Installation und Aktivierung.
Abgewiesene Updates erhalten bisheriges Archiv, Einstellungen und aktives Dokument.
Eine gescheiterte Prüfung erreicht weder den Sandbox-Starter noch erzeugt sie ein
erfolgreiches Installationsereignis. Diese Tests ergänzen die unabhängige
Sicherheitsprüfung und ersetzen sie nicht.

Die Installation prüft vorab und ersetzt das gespeicherte Archiv atomar. Vor der
Aktivierung erfolgt eine erneute Prüfung. Richtlinienänderung, Schlüsselwechsel
oder Deinstallation widerrufen alle Dokumentrechte und beenden den Prozess.
Deaktivierung oder Editorfreigabe widerrufen die jeweilige Dokumentregistrierung;
die letzte Registrierung beendet den Prozess. Audit-Ereignisse enthalten ausschließlich geprüfte Plugin-ID,
Ereignisart und Zeitstempel, keine Dokumenttexte oder Plugin-Fehlermeldungen.

Der Desktop unterstützt zwei Vertrauensmodi.

- **Persönliche Vertrauensverwaltung.** Ist das Fehlen der systemweiten
  Administratorrichtlinie sicher feststellbar, können Benutzer signierte Plugins
  unter **Extras → Plugins verwalten** ohne Administratorrechte installieren.
  Ein Paket mit öffentlichem Schlüssel liefert einen Schlüsselkandidaten. Bei
  einem bestehenden Paket mit drei Einträgen wird der separat bezogene öffentliche
  Ed25519-Schlüssel des Herausgebers (X.509-DER) bei Bedarf ausgewählt. Die
  Verwaltung prüft die Paketsignatur und zeigt Plugin-ID, Version, Herausgeber,
  SHA-256-Fingerabdruck des Schlüssels und angeforderte Rechte an. Vor der Freigabe
  den Fingerabdruck mit Angaben aus einer vertrauenswürdigen Quelle vergleichen.
  Erforderliche Rechte müssen vollständig bestätigt werden. Optionale Rechte sind
  einzeln wählbar. Persönliche Freigaben sind an Plugin-ID, Herausgeber, Schlüssel,
  bewilligte Rechte und den SHA-256-Prüfwert der konkret geprüften MPX-Datei gebunden.
  Jede Änderung am Paket erfordert eine neue Freigabe, auch bei gleichem
  Signaturschlüssel. Die Freigaben werden im Benutzerprofil gespeichert und können
  in der Plugin-Verwaltung widerrufen werden. `net.http` benötigt eine
  Administratorrichtlinie. Ab Vertragsrevision 5 erlaubt `net.http.async` im
  persönlichen Modus einen benutzerkonfigurierten Endpunkt. Im zentral
  verwalteten Modus gilt die administrative Freigabeliste.
  In der Profil- und Parameterauswahl funktionieren die Pfeiltasten sofort.
  Profilname und Endpunkt sind beim Öffnen jeweils vollständig markiert,
  sodass die erste Eingabe den bisherigen Wert ersetzt.
- **Zentrale Administration.** Eine systemweite Richtlinie hat Vorrang vor allen
  persönlichen Freigaben. Unter Linux müssen `/etc/mardexas/plugins/policy.json`
  und alle übergeordneten Verzeichnisse root gehören, frei von symbolischen Links
  und gegen Schreibzugriff durch Gruppe/andere geschützt sein. Windows verwendet
  seinen geschützten Systemrichtlinienpfad (siehe
  [Plattformisolation](PLUGIN_PLATFORM_SANDBOXES.md)). Administratoren bestimmen
  erlaubte Herausgeberschlüssel, Plugin-IDs und die Obergrenze der Rechte. Das
  optionale JSON-Feld `"allowInstallation": false` sperrt Installation und
  Aktualisierung durch Benutzer in der Verwaltung, auch für freigegebene IDs.
  Administrativ bereitgestellte, zugelassene Pakete bleiben aktivierbar.
  Der Standardwert ist `true`. Eine gültige Richtlinie mit leeren Freigabelisten
  sperrt alle Plugins einschließlich ihrer Installation. Fehler, unzugängliche
  Pfade oder ein nicht sicher feststellbares Fehlen der Richtlinie sperren die Plugin-Nutzung. Die Verwaltung
  prüft die wirksame Richtlinie alle fünf Sekunden.

Einbettende Anwendungen liefern eigene geschützte `PluginPolicy`-Instanzen und
entsprechend freigegebene Host-Rechte. Persönliche Vertrauensverwaltung,
Paketierung und Unternehmensadministration stehen in [PLUGIN_ADMIN.md](PLUGIN_ADMIN.md).

### Ausführung und Grenzen

Der Linux-Starter benötigt cgroup v2, einen systemd-Benutzermanager und Bubblewrap
mit User-Namespaces. Sämtliche Schutzschichten sind verpflichtend. Ein Plugin sieht
sein schreibgeschütztes JAR, vertrauenswürdigen Runner, JRE und Systembibliotheken,
eigene Prozess- und Netzwerk-Namespaces sowie ein temporäres 8-MiB-Dateisystem.
Home-Verzeichnisse, Benutzerbus und beliebige Umgebungsvariablen der Anwendung
werden nicht bereitgestellt. Vor dem Laden von Plugin-Code installiert der Runner
für alle JVM-Threads einen nativen seccomp-Filter. Er sperrt Prozesserzeugung und
-ausführung, Sockets, neue Namespaces und privilegierte Kernel-Schnittstellen.
Der Runner kontrolliert die schreibgeschützt eingeblendeten Kernel-Ressourcenlimits.

Je Prozess gelten 512 MiB Gesamtspeicher, kein Swap, 64 Tasks und 20 % eines CPU-
Kerns, mit einer CPU-Quotenperiode von höchstens 5 ms, cgroup-CPU-Gewicht 1 und
vererbtem Nice-Wert 19 sowie Idle-CPU-Scheduling (`SCHED_IDLE`). Der Runner prüft diese Grenzen vor dem Laden von
Plugin-Code; seccomp sperrt Änderungen von Priorität und Scheduling auch aus
neuen Threads. Das vermindert CPU-Konkurrenz und Quoten-Lastspitzen, garantiert
aber keine zusätzliche Latenz von null. Der Java-Heap ist auf 64 MiB begrenzt. Über alle Registrierungen laufen
höchstens vier Plugin-Prozesse. Der Broker besitzt vier Worker, eine Warteschlange
für höchstens 32 Aufträge und erlaubt einen laufenden Auftrag je Plugin, höchstens
64 Dienstaufrufe je Auftrag und UTF-8-JSON-Nachrichten bis 1 MiB. Fristen sind von
100 ms bis 30 Sekunden einstellbar, im Desktop zehn Sekunden. Überlappende Aufträge
werden abgelehnt. Hosts können neue Befehle und Callbacks pausieren und später
fortsetzen. Dokumentereignisse behalten höchstens den neuesten Zustand für jedes
von maximal 64 freigegebenen Dokumenten. Ihre Zustellung erfolgt um 100 ms versetzt
über denselben einzelnen Auftragsplatz. Fristüberschreitung, Protokollfehler und Abbruch widerrufen die
Sitzung. Plugin-Prozesse bleiben auch bei längerer Inaktivität ohne zeitliche
Begrenzung aktiv. Der Host kann die Aktivierung beenden, den Prozess ausdrücklich
neu starten oder die Sitzung widerrufen. Fristen für einzelne Aufrufe gelten weiter.

Innerhalb einer Registry teilt `registerDocument` eine Aktivierung je Plugin-ID
zwischen höchstens 64 lebenden Dokumenten. Mit Desktop-Vertrauensverwaltung sind
bis zu 100 Registrierungen für ein Arbeitsfenster möglich. `EditorPlugins` verwendet diese
Registrierungen automatisch. Jeder Kontext behält seine eigenen Rechte und
lässt sich unabhängig pausieren und fortsetzen. Das Schließen einer Registrierung
widerruft sofort deren Dokumentzugriff; die letzte Registrierung beendet den
Prozess. Direkte Hosts müssen jeder Registrierung eine neue ID geben, auch bei
wieder geöffneten Dokumenten, und vor dem Übernehmen vorgemerkter Änderungen den
Widerruf erneut prüfen.
Die gemeinsame Weiterleitung prüft außerdem dieselbe lebende Registrierung erneut,
wenn ein asynchroner Host-Dienst fertig wird. Späte Snapshots, Bereiche,
Änderungsergebnisse und Ansichten entfernter oder geschlossener Registrierungen
werden abgewiesen, auch wenn andere Dokumente den Prozess weiter nutzen.
Diese Abschlussprüfung ersetzt nicht die Host-Prüfung vor dem Übernehmen einer
Änderung. Die Regressionen umfassen ausstehende Voll-/Bereichslesezugriffe und
64 von vier parallelen Aufrufern registrierte Bereiche, mit Widerruf,
Nachregistrierung und 192 dokumentbezogenen Befehls-/Leseaustauschen über einen
Transport. Breitere GUI-/Plattform-Stresstests und unabhängige Sicherheitsprüfung
bleiben ausstehend.
Einstellungsaufrufe verwenden die Zustimmung des Dokuments
des Befehls/Ereignisses; die Zustimmung eines anderen Editors gewährt keinen Zugriff.
Hosteigene Einstellungsformulare können den gemeinsamen Handle nutzen, solange
mindestens eine lebende Registrierung Einstellungen erlaubt. Fristüberschreitung,
Absturz oder Protokollfehler betreffen alle Dokumente dieses Prozesses. Die globale
Grenze von vier Prozessen bleibt bestehen.

Nicht unterstützte Systeme verweigern die Ausführung. Experimentelle Windows-
Isolation mit AppContainer/Job und eine hostvermittelte Flatpak-Sandbox sind
implementiert; Architektur, nötige Rechte und offene Zielplattformabnahme stehen
in der [Plattformdokumentation](PLUGIN_PLATFORM_SANDBOXES.md). Unabhängige
Sicherheitsprüfung und Performance-Abnahme auf den Zielplattformen stehen aus. Die Entwicklungs-API besitzt keine produktive
Sicherheitszertifizierung und garantiert weder absolute Sicherheit noch einen
Ressourcenverbrauch von null.

### Prüfung des Distributions-Runners

Die Linux-Release-Jobs für portable Pakete, FAT-JAR und Native Image bereiten ihren
temporären GitHub-Actions-Host mit `packaging/setup-linux-release-ci.sh` vor. Das
Skript installiert Bubblewrap und Benutzersitzungspakete der Distribution,
startet den systemd-Benutzermanager des Runners und prüft vor dem aufwendigen Build
die Namespace-Erstellung und wirksame cgroup-v2-Grenzen. AppArmor- und
Kernelrichtlinien werden nicht gelockert. Kann der Host die Beschränkungen nicht
bereitstellen, scheitert der Job. Auf einem bereits eingerichteten Linux-Build-Host
prüft `bash packaging/check-linux-sandbox.sh` ohne Installation oder administrative
Änderungen. Diese Vorprüfung führt nur eine fest vorgegebene vertrauenswürdige Shell
aus; die folgenden Distributionsproben bleiben für die Plugin-Abnahme erforderlich.

Linux-Builds von FAT-JAR und verknüpftem Anwendungsabbild führen
`packaging/verify-plugin-runner.py` vor der Abnahme der Distribution aus. Die
Prüfung benötigt wie die normale Plugin-Ausführung Bubblewrap, Benutzer-systemd
und cgroup v2. Sie kompiliert eine reine Test-Fixture außerhalb der Distribution
und verwendet anschließend die ausgelieferten SDK-/Broker-/JSON-Klassen und den
Java-Starter der Installation. Geprüft werden Sandbox-Beschränkungen, eine
revisionsgebundene Änderung, alle drei Datenrenderer und beide Richtungen der
Textdatei-Konvertierung sowie Rich-Text-Ausgabe mit Absätzen/Bildern/Tabellen,
Binärimport/-export, den Modellexport ab Revision 5, Feldkonfiguration ab Revision 6,
Bilddatenblöcke ab Revision 7 und Binärausgabeblöcke ab Revision 8. Die Ressourcenprobe
liest 300.001 Bildbytes und prüft über 300.001 Ausgabebytes anhand von Länge und
SHA-256. Die Modellprüfung vergleicht
alle übergebenen gespeicherten Metadaten und prüft, dass implizite Kontextabfragen
während des Export-Callbacks verweigert bleiben. Weder Administratorrichtlinie noch Anwendungsprofil des
Benutzers werden geändert. Fristüberschreitung, fehlerhafter Prozessabschluss oder
fehlende Erfolgsbestätigung lassen den Build scheitern. Die Probe beendet ihre
eigene Sandbox beim normalen Aufräumen und bei Terminierung.

Für ein separat erstelltes Artefakt jeweils eine Prüfung ausführen:

```sh
python3 packaging/verify-plugin-runner.py --java "$JAVA_HOME/bin/java" \
  --javac "$JAVA_HOME/bin/javac" --fat-jar /pfad/zu/Mardexas-fat.jar
python3 packaging/verify-plugin-runner.py --java /pfad/zu/Mardexas/lib/runtime/bin/java \
  --javac "$JAVA_HOME/bin/javac" --runner-dir /pfad/zu/Mardexas/lib/plugin-runner
```

Der Compiler muss JDK 25 sein. Die verknüpfte Probe nutzt die paketierte
Java-Laufzeit. Java-Plugins benötigen ein installiertes `bin/java`; ohne diesen
Starter wird die Ausführung verweigert, ohne im Host-`PATH` zu suchen.

Linux-Native-Image-Builds enthalten neben der ausführbaren Datei eine getrennte
Java-Begleitlaufzeit `plugin-runner/`. Nach der nativen GUI-/Schriftprüfung wird
`packaging/verify-native-plugin-runner.py` gegen diese Installation ausgeführt.
Der temporäre native Broker prüft dieselben signierten Testplugin-Operationen und
verweigert fehlende oder verlinkte Begleitverzeichnisse. Er ermittelt die
Installation über seine eigene ausführbare Datei; weder das Java-Verzeichnis des
Build-Rechners noch `PATH` dienen als Rückfall. Siehe
[Aufbau und Build-Voraussetzungen](PLUGIN_ADMIN.md#java-begleitlaufzeit-für-native-image-linux).
Die Abnahme auf Release-Runnern und weiteren Zielplattformen bleibt erforderlich.

### Editor und Oberfläche

`de.richmarkdown.demo.PluginHostDemo` ist ein ausführbares Integrationsbeispiel
mit Textfeld, schreibgeschütztem Ribbon-Pane und unabhängigem Editorfenster an
einer gemeinsamen Registry. Erforderlich sind
`--store=/pfad/zu/installierten/paketen` und `--plugin=publisher.plugin`;
`--permissions=commands,document.read,preview.render` legt optional die Zustimmung
des Hosts fest. Die geschützte Systemrichtlinie wird alle fünf Sekunden erneut
gelesen. Ist sie nicht mehr verfügbar, wird die Ausführung verweigert. Die Demo
installiert keine Pakete und erzeugt kein Herausgebervertrauen. Beim Schließen
des eingebetteten Hosts werden dessen zwei Registrierungen widerrufen; das
unabhängige Fenster kann weiterarbeiten. Aufruf siehe [Demos](API.md#run-and-verify-every-demo).

Implementierte Rechte sind `document.read`, `document.edit`, `document.format`, `document.paragraphs`, `document.structure`, `document.tables`,
`document.links`, `document.images`, `document.blocks`, `document.history`, `document.selection`, `document.caret.read`, `document.events`, `views`, `commands`, `input.rules`, `settings`, `file.import`, `file.export`,
`markdown.render`, `preview.render` und `print.render`. Signierte Paketanforderung, wirksame Vertrauensfreigabe und Zustimmung
des einbettenden Hosts gelten gemeinsam. Eine Sitzung liefert eine undurchsichtige
Dokument-ID. Lesezugriffe liefern unveränderliche Snapshots. Vollständige Snapshots
und Bereichsantworten sind auf jeweils 65.536 UTF-16-Codeeinheiten begrenzt. Der
Editor-Adapter und unabhängig davon der Broker prüfen dies vor der
JSON-Serialisierung. Größere Dokumente bleiben über `readDocumentRange` lesbar;
`(0, 0)` liefert Revision und Gesamtlänge ohne Dokumenttext. Jeder Teilbereich
enthält die Revision. Ändert sie sich, muss ein Lesen über mehrere Teilbereiche
neu beginnen. Bereichsgrenzen dürfen Surrogatpaare auch bei leeren Bereichen
nicht teilen. Eine abgelehnte Endgrenze lässt sich eine Codeeinheit früher erneut
anfragen. Antworten müssen Dokument und Koordinaten der Anfrage entsprechen.
Ein geänderter exportierter Dokumentstand erhöht
die Revision, einschließlich Formatierung und Undo. Änderungen verlangen die
aktuelle Revision und ein beschreibbares Dokument. Bis zu 1.000 sortierte,
überschneidungsfreie Ersetzungen bilden eine Undo-Transaktion. Surrogatpaare,
Emoji-Einheiten und atomare Nicht-Text-Objekte dürfen nicht geteilt werden.
Vorbereitung erfolgt außerhalb von FX, danach werden Berechtigung und Revision auf
FX erneut geprüft. Unberührte Dekorationen, Seiteneinstellungen sowie Kopf- und
Fußzeilen bleiben erhalten. Dokumente und Ergebnisse über 16 MiB Java-Codeeinheiten
werden für die Änderungsvorbereitung abgelehnt.

Die Zeichenformatierung unterstützt Fett, Kursiv, Unterstrichen und
Durchgestrichen sowie `DocumentFormatting.Style` für installierte Schriftfamilien
(höchstens 128 Codeeinheiten), endliche Schriftgrößen von 6 bis 256, neun benannte
Schriftgewichte, Text-/Hintergrundfarben als `#RRGGBB` oder `#RRGGBBAA` und
Code-Sprachmetadaten (höchstens 64 Codeeinheiten). Null erhält bestehende Werte;
eine leere Code-Sprache entfernt diese Metadaten. Ein Bereich darf nicht zugleich
`bold` und ein ausdrückliches Schriftgewicht setzen. Steuerzeichen, bidirektionale
Formatsteuerung, externes Nachladen von Schriften und beliebige Farbausdrücke sind
in diesen Stilwerten ausgeschlossen. Bestehende Links und unberührte Attribute
bleiben erhalten; über diesen Vertrag können Plugins keine Hyperlinks erzeugen.
Der bisherige `Span`-Konstruktor mit sechs Argumenten und das reine Boolean-
Transportformat bleiben zulässig.

Beispiel nach einer aktuellen Bereichsabfrage ab Position null mit `Hello` am Anfang:

```java
var style = new DocumentFormatting.Style("Noto Sans", 22.0,
        DocumentFormatting.Weight.SEMI_BOLD, "#123456", "#ffffff80", null);
var formatting = new DocumentFormatting(range.documentId(), range.revision(),
        List.of(new DocumentFormatting.Span(0, 5, null, null, null, null, style)));
context.applyFormatting(formatting); // asynchron, revisionsgeprüft, ein Undo-Schritt
```

Plugins beschreiben höchstens 32 Befehle. Host-eigene Bedienelemente präsentieren
sie in Menüs, Kontextmenüs, Toolbars, Ribbon und Befehlspalette mit geprüfter
Plugin-ID. Hosts einzelner Editoren platzieren das zurückgegebene Kontextmenü
selbst. Fensterregistrierungen ergänzen das vorhandene Editor-Kontextmenü über die
öffentliche JavaFX-Popup-API um eine entfernbare Plugin-Gruppe. Bestehende Befehle
bleiben erhalten.
Plugins erhalten weder JavaFX-Knoten noch Editorinstanz oder prozessinterne
Callbacks. Ein Widerruf entfernt die zugehörigen Registrierungen.

Literale Eingaberegeln sind deklarativ: höchstens 1.000 Regeln, Auslöser bis 32 und
Ergänzungen bis 256 Codeeinheiten. Der Host verwendet einen rückwärts durchlaufenen
Trie; der längste Auslöser gewinnt, danach die Plugin-ID. Der Abgleich ruft keinen
Plugin-Code auf und wartet auf keinen Prozess. Er verarbeitet gewöhnliche,
bestätigte Texteingaben nach den Host-Ereignisfiltern bei leerer Auswahl. Eingabe
und Ergänzung bilden einen Undo-Schritt. Auch über mehrere aktive Plugins gilt
die Grenze von insgesamt 1.000 Regeln.

`document.format` ändert ausdrücklich angegebene Fett-, Kursiv-, Unterstreichungs-
und Durchstreichungsattribute revisionsgebunden mit einem Undo-Schritt. Nicht
angegebene Attribute und Nicht-Text-Objekte bleiben erhalten. `views` veröffentlicht
bis zu vier Klartextansichten und 256 begrenzte Diagnosen für die aktuelle Revision.
Dokumentänderungen entfernen die Ansichten. Veröffentlichung ist auf einmal pro
100 ms je Sitzung begrenzt. Der Host erzeugt alle Bedienelemente, wertet kein
Markup aus und lädt keine Ressourcen. Meldungen sowie Paneltitel und -texte teilen
sich eine Gesamtgrenze von 131.072 UTF-16-Codeeinheiten, auch bei der Kombination
einzeln gültiger Elemente. Bei einzelnen Editoren platziert der Host
`getSidePanel()` selbst; Fenster- und EditorPane-Registrierungen binden es im
Seitenbereich des Editors ein. Plugins mit Beiträgen im rechten Seitenbereich
erhalten jeweils einen beschrifteten Tab. Die Trennleiste ändert die Breite
des Seitenbereichs. Das Anwendungsprofil stellt die bevorzugte Breite nach
einem Neustart wieder her.

Diagnosen erscheinen zusätzlich als vom Host erzeugte Randmarkierungen. Eine
Markierung bündelt Diagnosen mit Start im selben sichtbaren nativen Absatz, zeigt
die höchste Schwere samt Anzahl und springt bei Aktivierung zur ersten Diagnose
dieser Schwere. Jede Diagnose bleibt einzeln in der Seitenliste erreichbar:
Doppelklick auf die Zeile oder Enter auf der ausgewählten Zeile. Erst diese
Benutzeraktion wählt die aktuelle Fundstelle aus und scrollt dorthin; die
Veröffentlichung bewegt weder Auswahl noch Fokus oder Ansicht. Die Host-Aktion
verwendet die bestehende Zustimmung zu `views` und gewährt dem Plugin keinen
Auswahldienst. Programmatische Plugin-Auswahl benötigt weiterhin
`document.selection`.

Navigation prüft erneut die Identität der veröffentlichten Ansicht, die aktuelle
Revision und die gültige Registrierung; schreibgeschützte Dokumente bleiben
navigierbar. Teilbereiche nativer Emojis, Bilder oder Blöcke werden auf das ganze
atomare Objekt erweitert; ein Punkt darin wird an dessen Anfang verankert.
Ersetzung einer Ansicht, Dokumentänderung, Widerruf oder Freigabe entfernen alte
Markierungen und entkräften alte Rückrufe. Editorregistrierungen mit gemeinsamem
Plugin-Prozess behalten getrennte Ansichten. Einzelne Hosts platzieren
`getDiagnosticGutter()` neben dem Editor mit demselben vertikalen Ursprung;
Pane-/Fensterregistrierungen übernehmen Einbau und Freigabe automatisch und
unabhängig von der Sichtbarkeit der Zeilennummern. Die Geometrie sichtbarer nativer
Zellen hält die Markierungen beim Scrollen, Umbruch und Zoomen ausgerichtet.
Über alle Plugin-Beiträge der Randleiste gelten höchstens 1.024 Diagnosen.
Koordinaten werden im begrenzten Worker-Pool mit Warteschlange, einer
Dokumentgrenze von 16 MiB und Prüfungen vor/nach der Vorbereitung ermittelt.
Beim Scrollen werden nur sortierte Anker für sichtbare Zellen durchsucht;
Dokumenttext wird dabei weder exportiert noch geparst.

`document.paragraphs` stellt `PluginContext.applyParagraphFormatting` mit einer
`DocumentParagraphFormatting`-Transaktion für höchstens 1.000 sortierte,
überschneidungsfreie vollständige Absatzbereiche bereit. Abschließende Newlines
gehören zum Bereich; nur beim leeren letzten Absatz dürfen Start und Ende gleich
sein. Der Host prüft Dokument-ID, Revision, Schreibbarkeit und atomare Objektgrenzen
vor einem gemeinsamen Undo-Schritt. Die Vorbereitung erfolgt außerhalb von FX;
vor der Ersetzung prüft FX Berechtigung und Revision erneut. Tabellenabsätze
benötigen eigene Tabellenoperationen und weisen die gesamte Transaktion ohne
Dokumentänderung zurück.

Ein `null`-Attribut in `Style` erhält den bisherigen Wert. Überschriftenebenen 1..6
setzen die kanonische Überschriftengröße und Fettschrift; Ebene 0 setzt Textgröße
und normales Gewicht für Fließtext. Andere Zeichenattribute bleiben erhalten.
Listen sind NONE, BULLETED oder NUMBERED; ausdrücklicher Einzug ist auf 0..16
begrenzt, die Startnummer auf 1..1.000.000 bei ausdrücklich gewähltem NUMBERED.
NONE entfernt den Einzug, sofern kein anderer Wert angegeben ist. Ausrichtung ist
LEFT, CENTER, RIGHT oder JUSTIFY; Abstand ist 0..128, jeder Innenabstand 0..256
und Seitenumbruchattribute sind Wahrheitswerte. CSS, Ressourcenpfade, Absatz-
Callbacks und Plugin-Knoten sind ausgeschlossen. Die bisherige Freigabe für
`document.format` gewährt keinen Absatzzugriff.

`document.structure` erlaubt revisionsgebundene `readStructure`-Seiten mit 1..256
Absätzen und `readTable` an einer exportierten UTF-16-Schreibposition, auch bei
Schreibschutz. Strukturseiten enthalten vollständige Absatzgrenzen einschließlich
Newline, Überschriften-/Listen-/Ausrichtungs-/Einzugs-/Startnummer-/Seitenumbruch-
Metadaten und Tabellendimensionen. Bei 0 beginnen und mit `nextStart` fortfahren,
solange `hasMore` wahr ist; die Revision muss gleich bleiben. Ein abschließendes
Newline erzeugt einen leeren letzten Absatz. `nextStart` kann bereits die
Dokumentlänge sein, während dieser letzte Absatz noch aussteht. Strukturabfragen
benötigen eine Absatzgrenze und die aktuelle Revision; bei Revisionsänderung die
Abfragefolge neu beginnen. Eine Tabellenabfrage liefert für gewöhnliche Absätze
null. Dateinamen, native Dekorationen und Host-Knoten werden nicht offengelegt.

`document.tables` erlaubt `applyTableEdit` INSERT, REPLACE und REMOVE als jeweils
eine Undo-Transaktion. INSERT teilt einen gewöhnlichen Absatz an der Schreibposition
in vollständige Absätze um die Tabelle auf. REPLACE wählt eine vorhandene Tabelle
über die Schreibposition in ihrem Absatz und ersetzt ausdrücklich deren
Zellen durch den angegebenen wörtlichen Inhalt, die Ausrichtung, typisierte
Zeichenformatierung und Links. Der bisherige `Cell`-Konstruktor mit zwei Argumenten
erzeugt weiterhin Klartextzellen und setzt deren Formatierung beim Ersetzen zurück.
REMOVE lässt einen gewöhnlichen leeren Absatz zurück. Tabellen enthalten 1..64 Zeilen und
Spalten, höchstens 4.096 UTF-16-Einheiten je Zelle und insgesamt 32.768 für alle
Zelltexte. Zellen akzeptieren wohlgeformtes Unicode und wörtlichen Text ohne
Zeilentrenner, Editor-Objektmarker und Steuerzeichen. Native Tabellen außerhalb
dieser Grenzen, beschädigte Tabellen und eingebettete Objekte werden vor der
Konvertierung abgewiesen. `readTable` liefert weiterhin Klartext und Ausrichtung.
`readRichTable(DocumentPosition)` liefert unter `document.structure` zusätzlich
zellrelative Zeichenformatierungen und Links. Farben werden zu RGBA-Hexwerten
normalisiert. Nicht darstellbare Host-Stile und unsichere alte Linkziele werden
beim formatierten Lesen abgewiesen, statt sie unbemerkt zu verlieren; Klartextlesen
bleibt möglich. Leere Zellen haben keine Bereiche. Formatierungs- und Linkbereiche
müssen innerhalb der Zelle liegen und dürfen weder Surrogatpaare noch native
Emoji-Einheiten teilen. Je Tabelle gelten höchstens 512 Formatierungs-/Linkbereiche
zusammen und 32.768 Zeichen für Stillabels/Linkziele, unabhängig von der Textgrenze.
Auch formatiertes Ersetzen bildet einen nativen Undo-Schritt. Formatierte Zellen
benötigen zusätzlich `document.format`, verlinkte Zellen zusätzlich `document.links`.
Die Prüfung erfolgt im Broker sowie vor und nach der Host-Vorbereitung. Das
Tabellenrecht allein erlaubt Klartextzellen. Diese Rechte sind von Text- und
Absatzrechten unabhängig. Die Vorbereitung nutzt den bestehenden
begrenzten Hintergrundpool, eine Operation je Sitzung, die Dokumentgrenze von
16 MiB und Revisions-/Widerrufsprüfungen vor und nach der Vorbereitung.
Änderungen benötigen zusätzlich ein schreibbares Dokument.

`readObjects(DocumentObjects.Query)` liefert unter `document.structure` höchstens
64 geordnete Einträge je Seite: native Bilder, atomare Blöcke und verlinkte
Textabschnitte. Bei null beginnen und mit `nextStart` bei derselben Revision
fortfahren, solange `hasMore` wahr ist; nach Revisionsänderungen neu beginnen.
Erfasst werden Einträge, deren exportierter Anfang an oder nach dem Abfragestart
liegt. Ein Start innerhalb eines Objekts überspringt dieses Objekt. Einträge
enthalten exportierte Anfangs-/Endpositionen, Typ, Bildlayoutabmessungen (-1 bei
nicht vorgegebenen Werten), eine wörtliche Blockvorschau und eine wörtliche
Linkvorschau. Vorschauen umfassen höchstens 512 UTF-16-Einheiten, erhalten
Surrogatpaare und kennzeichnen Kürzungen getrennt. Sie sind Anzeigedaten und kein
Navigationsauftrag. Bildquellen, Pixel, Pfade und das Laden von Ressourcen gehören
nicht zu diesem Metadatenvertrag; alte Links können selbst eine lokal aussehende
wörtliche Vorschau enthalten. Verlinkte Bilder/Blöcke haben je einen Eintrag mit
eigenem Link; verlinkter Text wird an nativen Dekorations-/Einheitengrenzen geteilt.
Leere letzte Seiten sind gültig; schreibgeschützte Dokumente werden unterstützt.
Die Ermittlung nutzt den begrenzten Vorbereitungspool und dieselben Bereichs-,
Revisions- und Widerrufsprüfungen vor/nach der Vorbereitung wie Absatzabfragen.

`document.links` erlaubt unabhängig `applyLinks(DocumentLinks)` auf vorhandenem
Text und Bildern. Text, andere Zeichenattribute und Absatzlayout bleiben erhalten.
Eine Transaktion enthält 1..1.000 geordnete, nicht überlappende Bereiche. Ein leeres
Ziel entfernt den Link. Nichtleere Ziele sind absolute HTTP(S)- oder mailto-URIs
mit höchstens 2.048 UTF-16-Einheiten. Lokale, relative, ausführbare Ziele,
Web-Ziele mit Zugangsdaten und URIs mit Steuerzeichen werden abgewiesen.
Die Erzeugung öffnet keinen Link. Klicks auf Text- und Bildlinks verwenden vor
externer Navigation den bestehenden Bestätigungsdialog des Hosts.

`document.images` erlaubt unabhängig `applyImageEdit(DocumentImageEdit)`.
Ein leerer Bereich fügt ein; ein nichtleerer Bereich muss zum Ersetzen oder
Entfernen (`image == null`) genau ein natives Bild auswählen. Der exportierte
Bereich umfasst die vollständige Bild-URI, obwohl der native Editor intern nur
eine Position dafür zählt. Pixeldaten bestehen aus kanonischem Base64
unkomprimierter, zeilenweise angeordneter RGBA-Bytes:
je Dimension 1..4.096, höchstens 65.536 Pixel und genau vier Bytes je Pixel
(höchstens 262.144 Rohbytes). Der Host erzeugt das PNG; Plugins liefern keine
Dateipfade, Bild-URLs oder komprimierten Bildeingaben. Bilder erhalten eigene
Absätze; beim Einfügen werden um benachbarten Text nötigenfalls Newlines ergänzt.
Entfernen behält diese Trenner bei; Ersetzen erhält den bestehenden Bildlink.
Einfügen innerhalb von Tabellen wird nicht unterstützt. Erzeugte PNG-Daten-URIs
werden in Markdown gespeichert. Einfügen und
Ersetzen sind auf 64 native Bilder und insgesamt 8 MiB Bild-URL-Zeichen je Dokument
begrenzt; Entfernen bleibt bei bereits überschrittenem Budget möglich.

`document.blocks` erlaubt unabhängig `applyBlockEdit(DocumentBlockEdit)` für
native atomare Erwähnungs-/Tag-Blöcke. Der wörtliche Inhalt umfasst `@` oder `#`,
hat 2..256 UTF-16-Einheiten und erlaubt Buchstaben, Zahlen, Satzzeichen und innere
ASCII-Leerzeichen. Führende/abschließende Leerzeichen nach dem Präfix,
Steuerzeichen, Objektmarker und eigene Renderer sind ausgeschlossen. Ein leerer
Bereich fügt ein; Ersetzen/Entfernen muss genau einen vorhandenen Block auswählen.
`content == null` entfernt. Der exportierte Text enthält die nativen
FEFF-Begrenzer um den Block. Einfügen/Ersetzen ist auf 1.024 Blöcke je Dokument
begrenzt; Entfernen bleibt oberhalb dieser Grenze möglich.

Alle drei Rechte benötigen eigene Freigaben in Manifest, Vertrauensrichtlinie und
Dokument-Host; `document.edit` und `document.format` schließen sie nicht ein.
Gewöhnliche Textänderungen, die Bilder oder Blöcke entfernen/ersetzen, benötigen
zusätzlich das jeweilige Objektrecht. Native Blöcke können nicht über kodierte
Textänderungen erzeugt werden; dafür `applyBlockEdit` verwenden. Eingaberegeln
dürfen keine FEFF-Blockbegrenzer enthalten. Aufträge binden Dokument-ID und
Revision, benötigen Schreibzugriff und dürfen atomare Objekte nicht teilen.
Jede Änderung bildet eine native Undo-Transaktion.
Die Vorbereitung nutzt den begrenzten Hintergrundpool, eine Operation je Sitzung,
die Textgrenze von 16 MiB und Rechte-/Revisionsprüfungen vor der Vorbereitung
sowie unmittelbar vor der Übernahme auf FX.

`executeDocumentCommand(DocumentCommand)` bietet einen festen typisierten Katalog:
`UNDO` und `REDO` benötigen `document.history`; `SELECT_ALL`, `SELECT_RANGE`,
`CLEAR_SELECTION` und `REVEAL_POSITION` benötigen `document.selection`. Beide Rechte
werden unabhängig in Manifest, Richtlinie und Dokument-Host freigegeben. History
kann auch frühere Benutzeränderungen zurücknehmen und benötigt ein schreibbares
Dokument. Auswahl und Scrollen funktionieren auch bei Schreibschutz. Reveal scrollt,
ohne Caret, Auswahl oder Fokus zu ändern. Bereiche verwenden exportierte
UTF-16-Positionen und dürfen atomare Emoji-, Bild- oder Blockeinheiten nicht teilen.
Nur SELECT_RANGE erlaubt unterschiedliche Start-/Endpositionen; REVEAL_POSITION
benötigt gleiche Positionen; bei allen anderen Arten müssen beide null sein.
Jeder Auftrag bindet Dokument-ID und Revision. Die Vorbereitung nutzt den begrenzten
Hintergrundpool und die Dokumentgrenze von 16 MiB. Der Host prüft Rechte und Revision
unmittelbar vor der synchronen Ausführung auf dem FX-Thread erneut. Ergebnisse
enthalten ID, resultierende Revision und `performed`; nicht verfügbares Undo/Redo
liefert false. Auswahl/Scrollen erzeugen keinen Undo-Eintrag und ändern die
Dokumentrevision nicht. Zwischenablage, Dateien, Dialoge und beliebige Host-Befehle
werden dadurch nicht freigegeben.

`document.events` liefert Zustände für geöffnet, geändert und erfolgreich gespeichert,
ohne Dateinamen oder Text. Die Änderungsbeobachtung umfasst native Texteingabe,
Textersetzungen gleicher Länge, Formatierung, Undo/Redo und den Austausch des
aktiven Editorpuffers. Sie beobachtet auch Änderungen der Schreibbarkeit, des
Seitenformats und der Kopf-/Fußzeilen durch den Host. Teilereignisse nativer
Transaktionen werden auf FX zusammengefasst, bevor Diagnoseansichten und
Rendervorschauen verworfen werden; Metadaten werden nach 100 ms Ruhezeit geliefert.
Die Beobachter folgen Skin-/Pufferwechseln und werden beim Schließen des
Plugin-Hosts entfernt. Sie werden nur bei ausdrücklich aktivierter Plugin-Anbindung
installiert und exportieren kein vollständiges Dokument je Tastendruck.
Schnelle Änderungen sowie Pausen und laufende Aufträge
behalten den neuesten Zustand je Dokument anstelle eines unbegrenzten Ereignislogs.
Eine spätere Revision kann eine frühere Öffnungs- oder Speichermeldung ersetzen.
Fehlgeschlagene Vorgänge und überholte Speicherabschlüsse melden das aktuelle
Dokument nicht als gespeichert. Freigabe widerruft sofort die Dokumentrechte.
Beim Schließen der letzten Registrierung wird der Prozess beendet; ein
Plugin-Shutdown-Hook darf dies nicht verzögern. Die Oberfläche stößt die gegebenenfalls
erforderliche Prozessbereinigung asynchron an. Der globale Prozessplatz bleibt bis zur
erfolgreichen Bereinigung belegt. Vertrauenswürdige Hosts außerhalb des UI-Threads
können `closeAsync()` abwarten oder das blockierende `close()` verwenden.

Die [Erweiterungsmatrix](PLUGIN_EXTENSION_MATRIX.md) führt die vollständigen noch
offenen Implementierungs- und Abnahmeaufgaben auf.

### Provider für Markdown, Vorschau und Druck

API-Revision **3** ergänzt `Plugin.renderers()` und das asynchrone
`Plugin.render(PluginRenderers.Request)`. Ein signiertes Manifest mit
`markdown.render`, `preview.render` oder `print.render` muss
`"minimumApiRevision": 3` angeben. Die Registry erfragt den eigenen Katalog einmal
bei Aktivierung; ältere Implementierungen erben leere/ablehnende Standardmethoden.
Jeder Provider besitzt eine eindeutige ID, einen wörtlichen Titel, eine Art und
eine Priorität von -100 bis 100. Höchstens 16 Provider je Plugin sind zulässig.
Die Arten im Katalog müssen zu den signierten Rechten passen.

Jeder Auftrag benötigt zusätzlich `document.read` in Manifest,
wirksamer Vertrauensrichtlinie und Dokumentzustimmung. Der vertrauenswürdige Host
liefert Markdown für eine genaue Dokumentrevision, keinen Dateihandle und keinen
impliziten Zugriff auf das Verzeichnis. Der Quelltext umfasst höchstens 64 KiB
UTF-8. Die Vorbereitung läuft über die begrenzte Hintergrundwarteschlange;
Text, Dekorationsanzahl und Metadatenexpansion werden vor der Serialisierung
begrenzt. Während eines Render-Callbacks sperrt der Broker zusätzliche
Dokumentdienste und Änderungen, auch wenn das Plugin diese Rechte für Befehle
besitzt. Nur `settings.read` bleibt mit eigener Zustimmung für genau dieses
Dokument verfügbar; `settings.write` ist gesperrt. Beim Tippen findet kein
Render-IPC statt. Aufträge unterliegen den
bestehenden Fristen, der Zulassung einer Operation, Pause, Abbruch und Widerruf.

Ergebnisse enthalten höchstens 256 Absatzblöcke, 128 Textläufe je Block,
insgesamt 1.024 Läufe und 64 KiB gemeinsamen UTF-8-Text einschließlich
Absatztrennern. Läufe enthalten wörtlichen Text und feste Schalter für Fett,
Kursiv, Unterstreichen und Monospace; Blöcke können Überschriftenstufen 1–6
besitzen. Der Host erzeugt Textdekorationen mit festen Stilen. HTML, CSS,
bildähnliches Markdown und Pfade bleiben Text und laden keine Ressourcen.
Plugins liefern weder JavaFX-Objekte, Stylesheets, URLs noch Druckaufträge.
Ein abgelehntes Ergebnis enthält keine Blöcke und wählt den nächsten Provider;
ein verarbeitetes leeres Ergebnis ist ein gültiges leeres Dokument.

Vertrauenswürdiger Einbettungscode ruft `EditorPlugins.rendering()` im FX-Thread
auf. `render(kind)` liefert zugeordnete unveränderliche Ausgabe ohne
Dokumentänderung; leere Plugin-/Provider-IDs kennzeichnen den eingebauten Rückfall.
Provider laufen nach absteigender Priorität, bei Gleichstand nach verifizierter
Plugin-ID und Provider-ID. Ablehnung oder Fehlschlag führt zum nächsten Provider,
dann zum eingebauten Snapshot. Das Plugin-Menü beschränkt die gewählte Aktion
auf dieses verifizierte Plugin; die Einbettungsfassade berücksichtigt alle ihre
aktivierten Provider. Eine neue Revision oder geschlossene Registrierung
entkräftet ausstehende Ausgabe, statt veraltete Daten zu übernehmen.

`applyMarkdown()` benötigt zusätzlich `document.edit`, `document.format` und
`document.paragraphs`. Schreibschutz, Revision und Abbruch werden beim Übernehmen
erneut geprüft; das Ersetzen bildet einen nativen Undo-Schritt. Das Löschen
vorhandener Bilder oder eingebetteter Blöcke benötigt zusätzlich deren
Änderungsrechte. Ohne verarbeitenden Provider liefert die Methode `false` und
belässt das Dokument. `showPreview()` zeigt einen zugeordneten schreibgeschützten
Host-Editor, höchstens vier Vorschaufenster je Registrierungsgruppe.
Dokumentänderung, Widerruf und Freigabe schließen diese Kopien. Das Schließen
der Registrierung erfasst auch eingebaute Vorschauen, die nach der Deaktivierung
des letzten Providers geöffnet wurden. `print()` benötigt
eine Fenstereinbettung und führt die Druckkopie durch den normalen Host-Druckdialog.
Der Abschluss bestätigt die Übergabe an diesen Ablauf, keinen abgeschlossenen
Druckauftrag. Drucken ersetzt den Editorinhalt nicht; das Plugin selbst kann den
Druckdienst nicht aufrufen.

Diese Verträge umfassen wörtliche formatierte Absätze. Umfangreichere Objekte,
beliebige Markdown-Erweiterungen und die Abnahme physischer Drucker/Zielplattformen
stehen weiterhin in der [Erweiterungsmatrix](PLUGIN_EXTENSION_MATRIX.md).

### Import und Export reiner Textdaten

API-Revision **2** ergänzt `Plugin.fileFormats()` und das asynchrone
`Plugin.convertFile(PluginFileFormats.Request)`. Im signierten Manifest
`"minimumApiRevision": 2` angeben. Ein eigener Katalog erhält den bestehenden
Beitrags-Record und ältere Plugin-Implementierungen. Nach Aktivierung erfragt der
Runner einmal höchstens 16 eindeutige Formate, nur bei deklariertem `file.import`
oder `file.export`. Jedes Format besitzt einen wörtlichen Titel (80 UTF-16-Einheiten),
eine sichere kleingeschriebene Erweiterung und ausdrückliche Richtungen.
Nicht deklarierte Richtungen verhindern die Aktivierung.

Jede Konvertierung verlangt signierte Rechte **und** dokumentbezogene
Host-Zustimmung: `file.import` mit `document.edit` bzw. `file.export` mit
`document.read`. Import benötigt kein `document.read` und erhält nur den Text der
gewählten Datei. Export erhält einen unveränderlichen Klartext-Snapshot ohne
Formatierungsmetadaten. Pfade, Streams, Dateihandles, Auswahldialoge, JavaFX-Knoten
und Drucker werden nicht übertragen. Ein-/Ausgabe sind gültiger Unicode ohne NUL,
getrennt auf **64 KiB UTF-8** begrenzt; JSON-Escaping bleibt innerhalb der bisherigen
Frame-Grenze. Es gelten dieselbe Einzeloperationszulassung, Dokumentbindung,
Pause, Fristen, Abbruch- und Betriebssystemlimits. Fehlerhafte/übergroße Antworten
stoppen den Prozess. Späte Ergebnisse widerrufener Registrierungen werden
verworfen; allein deren Schließung entzieht verbleibenden Geschwistern keine Rechte.

Der Host erzeugt zugeordnete Formatmenüs **Text importieren und anhängen /
Textkopie exportieren** und wählt den Dateinamen mit seinem eigenen Dialog.
Ein Host-I/O-Pool mit zwei Workern und acht Warteschlangenplätzen liest reguläre
Dateien mit strikter UTF-8-Dekodierung, prüft die Bytegrenze erneut beim Lesen und
schreibt atomare UTF-8-Kopien. `EditorPlugins.files(id)` stellt eingebetteten Hosts
auf FX dieselben Aktionen von `EditorPluginFiles` bereit: `formats(direction)`,
`importText`, `exportText`, `importFile` und `exportFile`. Pfade sind vertrauenswürdige
Host-Eingaben, niemals Plugin-Ausgaben. Zurückgegebene Stages außerhalb von FX
abwarten; Dateioperationen und Konvertierung laufen nicht auf FX.

Imports hängen **wörtlichen Text** als einen Undo-Schritt an und erhalten bisherigen
Inhalt/Stile und Dateizuordnung. Markdown, HTML, Bildpfade oder ausführbare Inhalte
werden nicht interpretiert. Schreibschutzänderungen, zwischenzeitliche Bearbeitung
oder Dokumentersetzung, Widerruf und Abbruch verwerfen ausstehende Imports vor dem
Commit. Native Objektprüfungen und das Dokumentlimit von 16 MiB gelten weiterhin.
Export verändert weder Gespeichert-Zustand, Auswahl, Verlauf noch Dateizuordnung.
Die zugeordnete Datei und ihre Aliase sind zu Exportbeginn sowie erneut bei
Host-Zulassung des Schreibens nach Konvertierung geschützt; dafür den eingebauten
Speicherbefehl verwenden. Nach dieser Zulassung darf die atomare Host-Schreibaktion
auch nach späterem Schließen oder Abbruch fertiglaufen, wie der eingebaute
Snapshot-Export.

Das Beispiel literal-tools zeigt eine Identitätskonvertierung mit Revision 2.
Binärformate, formatierte Dokumentkonvertierung, Markdown-/Vorschauprovider und
Druck bleiben eigene Aufgaben der [Erweiterungsmatrix](PLUGIN_EXTENSION_MATRIX.md).
Es gibt keinen Plugin-Aufruf bei Tasteneingaben und keine automatische Ersetzung
der eingebauten Speicher-/Öffnen-Funktionen.

### Plugin-Einstellungen

Mit dem Recht `settings` deklariert ein Plugin ein `PluginSettings.Schema` in
seinen `PluginContributions`. Der Host erzeugt höchstens 64 Felder mit wörtlichen
Beschriftungen: Wahrheitswerte, begrenzte ganze Zahlen, einzeiligen Text und feste
Auswahllisten. Werte sind kanonische Zeichenketten. Zahlen benötigen ausdrückliche
Grenzen innerhalb ±1.000.000.000, Text ist auf 1.024 UTF-16-Codeeinheiten und
Auswahllisten auf 32 Einträge begrenzt. Steuerzeichen, Formatsteuerzeichen und
ungültiges Unicode sind ausgeschlossen. Plugins liefern weder eigene Widgets,
Markup, Validatoren noch Einstellungspfade. Bei nichtleerem Schema und Hostfreigabe
für `settings` bietet das Menü des aktiven Plugins **Einstellungen** an.

Nachdem die Aktivierung das Schema zurückgeliefert hat, können begrenzte Befehls-
und Lebenszyklus-Callbacks `PluginContext.readSettings()` und
`writeSettings(new PluginSettings.Update(expectedRevision, values))` aufrufen.
Während der Aktivierung stehen diese Dienste nicht zur Verfügung. Eine Ersetzung
muss genau die deklarierten Schlüssel mit gültigen Werten enthalten. Eine veraltete
Revision schlägt fehl, ohne aktuelle Werte zu überschreiben. Vor einem erneuten
Versuch muss neu geladen werden. Das Hostformular prüft ebenso, erhält ungespeicherte
Eingaben bei Fehlern und bietet Neuladen und lokale Standardwerte an. Erst die
Bestätigung des Formulars speichert die Standardwerte. Lesen und Schreiben erfolgen
außerhalb von FX im begrenzten Broker-Executor. Direkte Registry-Hosts erteilen die
Freigabe über `start(..., Set.of("settings"))` mit fünf Argumenten; die bestehende
Überladung mit vier Argumenten gewährt keinen Einstellungszugriff.

Jede aktive Plugin-Instanz teilt ein Schreibbudget zwischen Plugin-Callbacks und
Hostformular: höchstens vier sofortige Schreibversuche, danach ein weiterer pro
Sekunde bis zum Vorrat von vier. Überzählige Versuche scheitern sofort vor dem
Dateizugriff. Auch Revisionskonflikte und Speicherfehler verbrauchen einen
zugelassenen Versuch. Bei Ratenbegrenzung warten, neu laden und erneut versuchen;
keine sofortige Wiederholungsschleife verwenden. Bei erneuter Aktivierung beginnt
das Budget neu; es ist keine Betriebssystem-Datenträgerquote über Hosts oder
Neustarts hinweg.

Die Speicherung ist an die verifizierte Plugin-ID und den Signaturschlüssel des
Herausgebers gebunden. Ein anderer Schlüssel erhält einen neuen Bereich. JSON
verwendet striktes UTF-8, Dateien sind je Identität auf 512 KiB begrenzt. Schreibzugriffe
verwenden eine Betriebssystem-Dateisperre, Revisionsvergleich, eine synchronisierte
temporäre Datei und atomare Ersetzung. Vor der Ersetzung wird die Berechtigung erneut
geprüft; symbolische Links als Daten- oder Sperrdateien sind ausgeschlossen. Neue
oder inkompatible Felder erhalten ihre deklarierten Standardwerte, ohne beim Lesen
die Speicherung umzuschreiben. Entfernte Schlüssel entfallen bei der nächsten
erfolgreichen vollständigen Ersetzung. Deinstallation behält die Einstellungen für
eine spätere Installation derselben Identität. Dies sind gewöhnliche Einstellungen
im Benutzerprofil, kein verschlüsselter Geheimnisspeicher. Eine gemeinsame
Speicherplatzquote für alle historischen Identitäten besteht nicht.

Das obige Java-Beispiel deklariert ein Wahrheitsfeld und ein Zahlenfeld. Das Schema
wird als drittes Argument an `PluginContributions` übergeben.

### Build und Abnahme

Mit JDK 25 aus dem Repository-Hauptverzeichnis:

```sh
mvn -pl plugin-sdk,plugin-runtime,editor -am verify
mvn -pl plugin-runtime -am -Dmardexas.sandbox.tests=true verify
```

Der zweite Aufruf aktiviert echte Linux-Sandbox-Tests und benötigt die oben
genannten Dienste. Fehlende Isolation lässt diese Tests scheitern. Reguläre Broker-
und Pakettests verwenden vertrauenswürdige Testtransporte. Native Übersetzung
benötigt einen C-Compiler und JNI-Header des JDK. Die Module unterstützen
`mardexas.build.directory`. Das [Java-Beispiel](../plugin-examples/literal-tools)
zeigt einen revisionsgebundenen Befehl und eine Host-Eingaberegel. Build und
Signierung beschreibt [PLUGIN_ADMIN.md](PLUGIN_ADMIN.md).

Die Freigabe verlangt weiterhin eine vollständige Erweiterungsmatrix, Tests gegen
manipulierte Pakete und Ressourcenmissbrauch, Plattform- und Paketprüfung,
unabhängige Sicherheitsprüfung sowie mindestens fünf gegenbalancierte Messungen
mit dem vollständigen Editor. Das [reproduzierbare Messverfahren](PLUGIN_PERFORMANCE.md)
beschreibt Ablauf und Auswertung. Geplant sind höchstens 3 % p95-Mehraufwand bei
deaktivierten und 5 % bei aktiven oder überlasteten Plugins sowie höchstens 0,5 ms
FX-Arbeit je Eingabeereignis. Unit-Tests und ein Sandbox-Smoke-Test belegen diese
Performanceziele nicht.

## Revision 4 rich providers

With signed `"minimumApiRevision": 4` and the independent `content.rich` grant,
render catalogs use `Plugin.renderDocument` instead of `Plugin.render`.
`PluginDocument` is a data-only tree of at most 256 blocks: literal paragraphs
with the original run styles, raw RGBA images, or typed rectangular tables with
character formatting. Aggregate bounds are 64 KiB of UTF-8 text/style metadata,
65,536 pixels, 1,024 runs/spans and 4,096 table cells. Each existing object bound
also applies. There are no plugin nodes, HTML, CSS, image decoder inputs or
resource links. The host generates image data from validated pixels.

The same grant selects `Plugin.convertBinaryFile` for host file-dialog actions.
The original format catalog remains in use. Imports receive up to 64 KiB of exact
binary bytes in canonical Base64 and return a `PluginDocument`. Exports receive
bounded Markdown source and return up to 64 KiB of binary bytes. This is not a
lossless editor-model export contract; oversized Markdown sources are rejected.
`EditorPluginFiles.importBytes`/`exportBytes` expose the same actions to embedding
hosts. Explicit `importText`/`exportText` retain the revision 2 contract.

Every callback checks the selected service, document scope and rich consent;
only consented settings reads are allowed as additional context calls. Rich
imports and Markdown replacement additionally require edit/format/paragraph
rights and image/table rights for the objects inserted. Imports append through
one revision-bound native undo transaction. Preview/print copies do not modify
the source. Revocation, read-only status, cancellation and intervening edits are
checked before committing. File paths and atomic binary writes belong to the host.

## Rich-Text-Provider ab Revision 4

Mit signierter Angabe `"minimumApiRevision": 4` und dem zusätzlichen Recht
`content.rich` verwenden Render-Kataloge `Plugin.renderDocument` anstelle von
`Plugin.render`. `PluginDocument` besteht ausschließlich aus Daten: höchstens
256 wörtlichen formatierten Absätzen, RGBA-Bildblöcken oder typisierten Tabellen
mit Zeichenformatierung. Gemeinsam gelten höchstens 64 KiB UTF-8-Text und
Stilmetadaten, 65.536 Pixel, 1.024 Text-/Formatbereiche und 4.096 Tabellenzellen.
Zusätzlich gelten die bestehenden Objektgrenzen. Plugin-Nodes, HTML, CSS,
Bilddecoder-Eingaben und Ressourcenlinks sind nicht Bestandteil dieses Vertrags.
Der Host erzeugt Bilddaten aus geprüften Pixeln.

Bei Dateiaktionen des Hosts wählt dieses Recht `Plugin.convertBinaryFile` mit dem
bisherigen Formatkatalog. Importe erhalten bis zu 64 KiB unveränderter Binärbytes
als kanonisches Base64 und liefern ein `PluginDocument`. Exporte erhalten
begrenzten Markdown-Quelltext und liefern bis zu 64 KiB Binärbytes. Der Vertrag
verspricht keinen verlustfreien Export des vollständigen Editormodells; zu große
Markdown-Quellen werden abgewiesen. Einbettende Hosts nutzen auch
`EditorPluginFiles.importBytes`/`exportBytes`. Explizite Textmethoden behalten den
Vertrag aus Revision 2.

Jeder Aufruf prüft Dienst, Dokumentbereich und Rich-Text-Freigabe. Weitere
Kontextaufrufe sind auf freigegebene Einstellungslesezugriffe begrenzt. Rich-Text-
Importe und Markdown-Ersetzungen benötigen außerdem Bearbeitungs-, Format- und
Absatzrechte sowie Bild-/Tabellenrechte für eingefügte Objekte. Importe werden
revisionsgebunden mit einem nativen Undo-Schritt angehängt. Vorschau-/Druckkopien
verändern die Quelle nicht. Widerruf, Schreibschutz, Abbruch und zwischenzeitliche
Änderungen werden vor der Übernahme geprüft. Dateipfade und atomare binäre
Schreibvorgänge verbleiben beim Host.

## Revision 5 stored-model export

`Plugin.exportModel(PluginModelExport.Request)` receives an immutable copy of the
supported stored editor model, avoiding Markdown normalization. It includes raw
UTF-16 text and ordered decoration ranges; complete text properties (font,
weight, posture, colors, underline, strike, links and code language); image
references and dimensions; paragraph spacing, alignment, insets, lists, page
breaks and table dimensions/cell alignments; caret, page format and literal
headers/footers. Raw model offsets are not editing API positions. Table cell
content and embedded-object encodings remain in raw text and decoration runs.

Publishers sign `"minimumApiRevision": 5` and request `content.model`, `file.export`
and `document.read`. All three require effective trust approval and document-specific
host consent. This model grant is independent of `content.rich`. Host file-dialog
exports prefer the model callback when the manifest declares `content.model`;
missing model consent hides those export formats rather than selecting another
contract. Import selection is unchanged. Embedding hosts can call
`files(pluginId).exportModelBytes(formatId)` on FX. `exportBytes` retains its
Markdown-to-binary contract and explicit text methods retain their original contract.

Limits are 64 KiB aggregate UTF-8 raw text/string metadata, 512 decoration runs,
4,096 aggregate table cells (at most 64 rows/columns per table), eight headers/footers
and 64 KiB decoded output bytes. The broker validates every nested field and
rechecks the exact document lease before accepting output. A callback uses only
the supplied immutable revision; later edits do not change that snapshot. As with
other explicit copy exports, the current document and its aliases cannot be file
targets, host writes are atomic, and exports work on read-only documents without
changing their content, undo history or association. Cancellation and scope
revocation invalidate pending results.

Resource references (including existing local references and inline image data)
are exported literally under the additional model consent. The host never resolves
or loads them during capture and never opens a plugin-returned path. Additional
context services are denied except consented settings reads. The copy preserves
the supported stored model; it does not bundle bytes from external resources.
Oversized models and unsupported decoration subclasses, including dynamic field
decorations, fail explicitly instead of dropping data or evaluating fields.

## Export des gespeicherten Modells ab Revision 5

`Plugin.exportModel(PluginModelExport.Request)` erhält eine unveränderliche Kopie
des unterstützten gespeicherten Editormodells ohne Markdown-Normalisierung:
UTF-16-Rohtext und geordnete Dekorationsbereiche; sämtliche Textattribute
(Schrift, Gewicht, Neigung, Farben, Unterstreichen, Durchstreichen, Links und
Code-Sprache); Bildreferenzen und Abmessungen; Absatzabstände, Ausrichtung,
Einzüge, Listen, Seitenumbrüche und Tabellengröße/Zellausrichtung; Cursor,
Seitenformat und wörtliche Kopf-/Fußzeilen. Rohdatenpositionen sind keine
Koordinaten der Bearbeitungs-API. Zellinhalte und Kodierungen eingebetteter
Objekte bleiben in Rohtext und Dekorationsbereichen erhalten.

Herausgeber signieren `"minimumApiRevision": 5` und beantragen `content.model`,
`file.export` und `document.read`. Alle drei benötigen eine wirksame Vertrauensfreigabe und
dokumentbezogene Host-Zustimmung. Das Modellrecht ist unabhängig von
`content.rich`. Bei deklariertem `content.model` wählen Datei-Exporte des Hosts
den Modell-Callback. Fehlende Modellzustimmung blendet diese Exportformate aus,
statt einen anderen Vertrag zu wählen. Die Importauswahl bleibt erhalten.
Einbettende Hosts rufen `files(pluginId).exportModelBytes(formatId)` auf dem
FX-Thread auf. `exportBytes` behält Markdown-zu-Binärdaten bei; explizite
Textmethoden behalten ihren ursprünglichen Vertrag.

Gemeinsam gelten höchstens 64 KiB UTF-8-Rohtext/Stringmetadaten, 512
Dekorationsbereiche, 4.096 Tabellenzellen (je Tabelle maximal 64 Zeilen/Spalten),
acht Kopf-/Fußzeilen und 64 KiB dekodierte Ausgabebytes. Der Broker prüft alle
verschachtelten Felder und die unverändert gültige Dokumentregistrierung vor
Annahme der Ausgabe. Der Callback verwendet nur die übergebene unveränderliche
Revision; spätere Änderungen verändern diese Kopie nicht. Wie bei anderen
Kopie-Exporten sind das aktuelle Dokument und seine Aliasse keine zulässigen
Zieldateien; der Host schreibt atomar. Auch schreibgeschützte Dokumente können
exportiert werden, ohne Inhalt, Undo-Historie oder Dateizuordnung zu ändern.
Abbruch und Widerruf entkräften ausstehende Ergebnisse.

Ressourcenreferenzen einschließlich vorhandener lokaler Referenzen und Inline-
Bilddaten werden unter dem zusätzlichen Modellrecht wörtlich übertragen. Der
Host löst sie bei der Erfassung nicht auf und öffnet keinen vom Plugin gelieferten
Pfad. Weitere Kontextdienste bleiben bis auf freigegebene Einstellungslesezugriffe
gesperrt. Die Kopie erhält das unterstützte gespeicherte Modell; externe
Ressourcenbytes werden nicht mitgeliefert. Zu große Modelle und nicht unterstützte
Dekorationsunterklassen einschließlich dynamischer Felddekorationen werden
ausdrücklich abgewiesen, statt Daten zu verwerfen oder Felder auszuwerten.

## Revision 6 stored-field model export

`Plugin.exportFieldModel(PluginFieldModelExport.Request)` exports built-in dynamic
field configuration without evaluating fields. `source` is the unchanged revision
5 request; `fields` is an immutable ordered list referencing its text-decoration
runs by `runIndex`. Each descriptor preserves the field type and literal name,
the original date/time pattern and captured formatter locale for
DATE/TIME/DATE_TIME, or the stored value for
VARIABLE/DOCUMENT_TITLE/DOCUMENT_AUTHOR/DOCUMENT_SUBJECT. A null stored value is
preserved. PAGE_NUMBER/PAGE_COUNT/FILENAME/USER_NAME carry no evaluated value.
Text styling, paragraph data, raw content and layout remain in `source.model`.
Host formatting preserves field identity and code-language metadata through
copying, style changes and undo/redo; adjacent distinct fields remain distinct.

Sign `"minimumApiRevision": 6` and obtain `content.fields`, `content.model`,
`file.export` and `document.read` independently from the effective trust policy and host.
The signed field grant requires the signed model grant. Host export dialogs use
this callback when `content.fields` is declared; missing consent hides the export
format without falling back to an older contract. Embedding hosts use
`files(pluginId).exportFieldModelBytes(formatId)` on FX. Import behavior and all
explicit older export methods retain their contracts.

Field strings share the model's total 64 KiB UTF-8 budget; at most 512 ordered,
unique, in-range text-run references are permitted. Image-run references, unknown
types, unexpected properties and coerced JSON types are rejected. Only exact
built-in host field classes are copied, through their stored configuration;
custom subclasses fail before any overridable field method is invoked. No
`getValue`, update, formatter execution, clock, system property or document
context is used. Patterns and names remain data in the sandbox. Later edits to
stored values do not change the supplied copy. The broker retains the same
admission, deadline, cancellation, exact-lease revocation and data-only context
restrictions as revision 5. Output remains bounded binary data and host writes
remain atomic. This contract does not instantiate fields from plugin input,
bundle external resources or expose evaluated host identity/context.

## Modellexport mit gespeicherten Feldern ab Revision 6

`Plugin.exportFieldModel(PluginFieldModelExport.Request)` exportiert die gespeicherte
Konfiguration eingebauter dynamischer Felder ohne Auswertung. `source` ist der
unveränderte Request ab Revision 5; `fields` enthält eine unveränderliche geordnete
Liste mit `runIndex`-Referenzen auf dessen Textdekorationen. Jede Beschreibung erhält
Typ und wörtlichen Namen, das ursprüngliche Datums-/Zeitmuster samt gespeichertem
Formatter-Gebietsschema bei DATE/TIME/DATE_TIME
oder den gespeicherten Wert bei VARIABLE/DOCUMENT_TITLE/DOCUMENT_AUTHOR/DOCUMENT_SUBJECT.
Gespeicherte Nullwerte bleiben erhalten. PAGE_NUMBER/PAGE_COUNT/FILENAME/USER_NAME
enthalten keinen ausgewerteten Wert. Textformatierung, Absatzdaten, Rohinhalt und
Layout verbleiben in `source.model`.
Die Host-Formatierung erhält Feldidentität und Code-Sprachmetadaten beim Kopieren,
bei Stiländerungen und bei Undo/Redo; benachbarte unterschiedliche Felder bleiben
getrennt.

Erforderlich sind die signierte Angabe `"minimumApiRevision": 6` und die getrennten
Vertrauens-/Host-Freigaben `content.fields`, `content.model`, `file.export` und
`document.read`. Das signierte Feldrecht setzt das signierte Modellrecht voraus.
Bei deklariertem `content.fields` wählen Host-Exportdialoge diesen Callback; fehlende
Zustimmung blendet Exportformate aus, ohne auf einen älteren Vertrag zurückzufallen.
Einbettende Hosts verwenden `files(pluginId).exportFieldModelBytes(formatId)` auf FX.
Importe und explizite frühere Exportmethoden behalten ihre Verträge.

Feldzeichenketten teilen das gesamte UTF-8-Modellbudget von 64 KiB. Erlaubt sind
höchstens 512 geordnete, eindeutige Referenzen auf vorhandene Textbereiche.
Bildreferenzen, unbekannte Typen, unerwartete Eigenschaften und umgedeutete JSON-Typen
werden abgewiesen. Ausschließlich exakte eingebaute Host-Feldklassen werden anhand
ihrer gespeicherten Konfiguration kopiert. Benutzerdefinierte Unterklassen scheitern
vor dem Aufruf überschreibbarer Feldmethoden. `getValue`, Update, Formatausführung,
Uhr, Systemeigenschaften und Dokumentkontext werden nicht verwendet. Muster und Namen
bleiben Daten in der Sandbox. Spätere Änderungen gespeicherter Werte verändern die
Kopie nicht. Broker-Zulassung, Fristen, Abbruch, dokumentgenauer Widerruf und reine
Daten-Callbacks entsprechen Revision 5. Die Ausgabe bleibt begrenzte Binärdaten;
der Host schreibt atomar. Der Vertrag erzeugt keine Felder aus Plugin-Eingaben,
bündelt keine externen Ressourcen und legt keine ausgewertete Host-Identität offen.

## Revision 7: export image resources / Bildressourcen beim Export

**English.** Implement `Plugin.exportResources(PluginResources.Export)` and declare
signed `"minimumApiRevision": 7`, `content.resources`, `content.fields`,
`content.model`, `file.export` and `document.read`. Effective trust and exact document
host consent are also required. This additive contract contains the revision 6
source, an export token and image descriptors in run order. Image URLs in the
source become `resource:ID`; descriptors retain non-inline references as literal
metadata. Inline references are omitted to avoid sending base64 data twice.

Read bytes using `PluginContext.readExportResource(new PluginResources.Read(
 documentId, revision, exportId, resourceId, offset, length))`. Offsets and lengths
are **bytes**, unrelated to UTF-16 document positions. Each reply contains canonical
base64 for exactly the requested slice, shortened at EOF. The source and fields
share the existing 64 KiB metadata budget. Assets share 16 MiB per export, chunks
are at most 256 KiB, descriptors at most 512, and all service calls at most 640.
The sum of requested chunk lengths may not exceed 16 MiB, including retries and
denied requests. The existing operation deadline and process limits remain active.
Return `PluginModelExport.Content`; output is still limited to 64 KiB.

The host captures inline PNG/JPEG/GIF/BMP data or explicitly supplied image bytes.
A signature check identifies the supported container; it is not an image decoder
or proof that every image payload is valid. Plugins receive no filesystem or
network service. A stored path/URL does not cause a resource read. Trusted hosts
can call `EditorPlugins.setExportResources(Map<String, byte[]>)` on FX before
export; keys must match stored image references exactly. The API makes defensive
copies with an aggregate 16 MiB limit. Supplying an empty map removes them;
replacing the map revokes captured, preparing and active resource exports. Automatic
discovery, downloading and filesystem loading of external resources are outside this contract.

`files(pluginId).exportResourceBytes(formatId)` captures on FX and prepares bytes
on a bounded worker pool. Host export dialogs prefer this callback when
`content.resources` is declared; missing consent hides the format without a
fallback to older callbacks. Reads are confined to the exact export, revision,
resource and document lease. Completion, cancellation, disposal and revocation
close access. Settings reads retain their separate permission checks; other
context services remain denied during this callback. Older data-only callbacks
cannot use the new resource service, even with a separate resource grant.

**Deutsch.** `Plugin.exportResources(PluginResources.Export)` benötigt die signierte
Mindestvertragsrevision 7 und `content.resources`, `content.fields`, `content.model`,
`file.export`, `document.read` sowie Vertrauens- und dokumentbezogene
Host-Zustimmung. Das additive Objekt enthält die Quelle aus Revision 6, eine
Exportkennung und Bildbeschreibungen in Run-Reihenfolge. Bildadressen in der Quelle
werden durch `resource:ID` ersetzt. Ursprüngliche externe Referenzen bleiben
wörtliche Metadaten; Inline-Adressen entfallen, damit Base64-Daten nicht doppelt
übertragen werden.

`PluginContext.readExportResource(PluginResources.Read)` liest ausschließlich den
angegebenen Bytebereich dieser Ressource, gebunden an Dokument, Revision und
Exportkennung. Die Antwort enthält kanonisches Base64 und wird nur am Dateiende
verkürzt. Metadaten einschließlich Feldern teilen weiterhin 64 KiB. Bilddaten
teilen 16 MiB je Export; ein Block umfasst höchstens 256 KiB, ein Export höchstens
512 Bildbeschreibungen und 640 Dienstaufrufe. Die Summe angeforderter Blocklängen
darf einschließlich Wiederholungen und abgewiesener Anfragen 16 MiB nicht
überschreiten. Zeit- und Prozessgrenzen bleiben erhalten. Die Ausgabe verwendet
weiter `PluginModelExport.Content` und ist auf 64 KiB begrenzt.

Der Host übernimmt Inline-Daten für PNG/JPEG/GIF/BMP oder ausdrücklich
bereitgestellte Bildbytes. Die Signaturprüfung erkennt den unterstützten
Container; sie dekodiert das Bild nicht und bestätigt keine vollständige
Dateigültigkeit. Ein Plugin erhält keinen Dateisystem- oder Netzwerkdienst.
Gespeicherte Pfade/URLs lösen keinen Lesezugriff aus. Vertrauenswürdige Hosts
können auf FX `EditorPlugins.setExportResources(Map<String, byte[]>)` aufrufen;
Schlüssel müssen gespeicherten Bildreferenzen exakt entsprechen. Die API kopiert
die Daten mit insgesamt höchstens 16 MiB. Eine leere Map entfernt die Daten;
Ersetzen der Map entkräftet erfasste, vorbereitete und aktive Ressourcenexporte.
Automatische Suche, Downloads und Dateizugriffe für externe Ressourcen gehören nicht zu diesem Vertrag.

`files(pluginId).exportResourceBytes(formatId)` erfasst das Modell auf FX und
bereitet Bytes im begrenzten Hintergrundpool vor. Host-Exportdialoge wählen bei
deklariertem `content.resources` diesen Callback; ohne Zustimmung wird das Format
ausgeblendet. Ressourcenlesezugriffe enden bei Abschluss, Abbruch, Schließen und
Widerruf und sind an die konkrete Dokumentregistrierung gebunden. Andere
Kontextdienste bleiben während dieses Callbacks gesperrt; Einstellungslesezugriffe
behalten ihre gesonderte Prüfung. Ältere reine Daten-Callbacks dürfen auch mit
Ressourcenrecht nicht auf den neuen Dienst zugreifen.

## Revision 8: bounded binary output / Begrenzte Binärausgabe

**English.** A signed `minimumApiRevision: 8` and the separate `file.stream`
permission enable `Plugin.exportStream(PluginResources.Export)`. The manifest and
host consent must also grant `file.export`, `document.read`, `content.model`,
`content.fields` and `content.resources`. The resource source and its 64 KiB
metadata limit remain unchanged. `PluginContext.writeExportChunk(Write)` accepts
canonical Base64 blocks of 1 byte to 256 KiB and acknowledges the exact next byte offset.
Every block must match the export's document, revision, random export ID and
sequential offset. Total output and attempted output transfers, including denied
requests, are limited to 16 MiB. Input-resource transfers have an independent
16 MiB budget. At most 1,280 service calls are accepted during this callback;
existing process, deadline and admission limits still apply. Only resource reads,
output blocks and independently consented settings reads are allowed.

Return `PluginStreamExport.Result(length, lowercaseSha256)` after all writes
complete. Broker and editor check output size and SHA-256; zero-byte output uses
the SHA-256 of empty input. Cancellation, disposal, consent revocation or replacing
the host resource selection discards output. Access is closed before the public
result completes. The host collects at most 16 MiB of output plus bounded chunk,
serialization and final-copy overhead; this is bounded IPC streaming, not an
unbounded disk writer. No destination path is exposed to the plugin.
`EditorPluginFiles.exportStreamBytes` returns the verified bytes. `exportFile`
prefers the declared stream callback, then resources/fields/model/rich/text as
before. Missing stream consent does not fall back silently. Host-selected file
writes remain atomic and protect the associated document and its aliases.
Older callbacks keep their existing output limits, including 64 KiB for model,
field and resource exports.

**Deutsch.** Eine signierte `minimumApiRevision: 8` und das eigene Recht
`file.stream` schalten `Plugin.exportStream(PluginResources.Export)` frei.
Manifest und Host-Zustimmung müssen zusätzlich `file.export`, `document.read`,
`content.model`, `content.fields` und `content.resources` erlauben. Die
Ressourcenquelle einschließlich ihrer Metadatengrenze von 64 KiB bleibt gleich.
`PluginContext.writeExportChunk(Write)` akzeptiert kanonische Base64-Blöcke von
1 Byte bis 256 KiB und bestätigt den genauen nächsten Byte-Offset. Dokument, Revision,
zufällige Export-ID und fortlaufender Offset müssen übereinstimmen. Ausgabe und
versuchte Ausgabetransfers einschließlich verweigerter Anfragen sind auf 16 MiB
begrenzt; für Eingaberessourcen gilt ein unabhängiges 16-MiB-Budget. Höchstens
1.280 Dienstaufrufe sind je Callback erlaubt. Prozess-, Frist- und
Zulassungsgrenzen bleiben bestehen. Zulässig sind nur Ressourcenlesen,
Ausgabeblöcke und getrennt erlaubtes Lesen der Einstellungen.

Nach Abschluss aller Schreibvorgänge liefert das Plugin
`PluginStreamExport.Result(length, lowercaseSha256)`. Broker und Editor prüfen
Länge und SHA-256; leere Ausgabe verwendet den Hash der leeren Eingabe. Abbruch,
Freigabeentzug, Schließen oder Ersetzen der Host-Ressourcenauswahl verwerfen die
Ausgabe. Der Zugriff endet vor Abschluss des öffentlichen Ergebnisses. Der Host
sammelt höchstens 16 MiB Ausgabedaten zuzüglich begrenzter Block-,
Serialisierungs- und Kopierkosten. Dies ist begrenzter IPC-Transfer, kein
unbegrenzter Dateischreiber. Das Plugin erhält keinen Zielpfad.
`EditorPluginFiles.exportStreamBytes` liefert die geprüften Bytes. `exportFile`
bevorzugt den deklarierten Stream-Callback vor Ressourcen/Feldern/Modell/Rich-Text/
Text; fehlende Zustimmung führt nicht still zu einem anderen Vertrag.
Host-Dateiausgabe bleibt atomar und schützt das zugehörige Dokument und seine
Aliase. Ältere Callbacks behalten ihre bisherigen Ausgabegrenzen einschließlich
64 KiB für Modell-, Feld- und Ressourcenexport.


## Workspace and services / Workspace und Dienste

API v2 [contracts, limits and reference / Verträge, Grenzen und Referenz](PLUGIN_V2_WORKSPACE_SERVICES.md) (2, 5, 6, 7, 8).
