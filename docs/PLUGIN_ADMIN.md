# Plugin administration / Plugin-Verwaltung

## English

The desktop offers a personal trust manager and a system-wide administration
policy. Personal trust is available when Mardexas can securely establish that no
central policy exists. A centrally managed installation always uses the
administrator's policy. All personal grants remain ineffective while that policy
is present. An invalid or inaccessible policy blocks plugin use.

When a signed package is rejected by the effective central policy, the plugin
manager reports the administrator-policy rejection and displays the policy
location. The administrator must approve its plugin ID, publisher key and
required permissions. A separate security error indicates a failed signature or
another denied security check. Once a package is installed, enable it explicitly
in the current editor window.

Revision 5 `content.model` is separate consent to disclose the supported stored
editor model, including formatting, page/header/footer metadata and literal
resource references. Review it together with `file.export` and `document.read`;
`content.rich` alone does not grant model export. The publisher must sign
`"minimumApiRevision": 5`. See [model export](PLUGINS.md#revision-5-stored-model-export).

Review `markdown.render`, `preview.render` and `print.render` separately. Each
requires document read consent; applying Markdown also requires edit, formatting
and paragraph grants. Print providers only supply bounded data to an explicit
host action, never an automatic print job. See [rendering contracts](PLUGINS.md#markdown-preview-and-print-providers).

This setup is for development evaluation of the Linux implementation described
in [PLUGINS.md](PLUGINS.md). It does not replace the pending security review.
Use JDK 25, Maven, a C compiler, cgroup v2, Bubblewrap and a systemd user session.
Do not disable isolation flags or substitute a plain `java -jar` launcher when a
machine cannot meet these prerequisites.

Before SDK/runner or package upgrades, follow the
[compatibility and migration procedure](PLUGIN_COMPATIBILITY.md), including
minimum contract revisions, signed rollback packages and separate settings review.

Build and install SDK/runtime artifacts, then build the example:

```sh
mvn -pl plugin-sdk,plugin-runtime -am install
mvn -f plugin-examples/literal-tools/pom.xml package
```

The example requires API revision 3 and demonstrates literal UTF-8 import/export
and data-only preview/print providers.
Review the new `file.import`/`file.export` permissions separately from document
editing; files are chosen and accessed by the host.

The publisher creates an Ed25519 key offline. Store the private key outside the
repository, release archives and plugin store. The following commands assume an
existing private directory, and create DER files for Java's PKCS#8/X.509 readers:

```sh
umask 077
openssl genpkey -algorithm ED25519 -out publisher-private.pem
openssl pkey -in publisher-private.pem -outform DER -out publisher-private.pk8
openssl pkey -in publisher-private.pem -pubout -outform DER -out publisher-public.der
```

Run the SDK packager using Java's module path (replace `GSON_JAR` with the Gson
2.14.0 artifact path). It refuses to overwrite an existing destination. The JAR
contains only the plugin; SDK and runtime libraries are supplied by the runner.

```sh
java --module-path "plugin-sdk/target/plugin-sdk-1.5.0.jar:$GSON_JAR" \
  --module de.richmarkdown.plugins/de.richmarkdown.plugins.PluginPackager \
  plugin-examples/literal-tools/manifest.json \
  plugin-examples/literal-tools/target/literal-tools-1.0.0.jar \
  publisher-private.pk8 literal-tools-1.0.0.mpx publisher-public.der
```

The optional fifth argument adds `publisher-public.der` to the archive. Omitting
it produces the existing three-entry MPX format, which also works with older
hosts supporting the signed API contract. Distribute the public key separately
when omitting it. In either case, publish the SHA-256 fingerprint of the DER
public key through a trusted channel so users and administrators can check the
publisher's identity. For example, compute the fingerprint with
`openssl dgst -sha256 publisher-public.der`.

### Personal installation without administrator privileges

1. Open **Extras → Manage plugins** and choose the package to install.
2. If the package uses the three-entry format, select the independently obtained
   Ed25519 public key (X.509 DER) when prompted. The manager verifies the
   signature with the supplied key before asking for approval.
3. Review the plugin ID, version, publisher, SHA-256 key fingerprint and requested
   capabilities. Compare the fingerprint with the publisher's fingerprint from
   a trusted source. Accept all required permissions and select any optional
   permissions you want to grant. Cancel if you do not trust the publisher or
   the requested rights.
4. Install and explicitly enable the plugin in the current editor. Installation
   and trust approval do not need `sudo`. The personal trust grants are stored
   in `mardexas/plugins/user-trust.json` under the user's configuration profile.

Personal grants apply to the individual plugin ID with its approved publisher,
key, permissions and SHA-256 digest of the exact verified MPX bytes. Any change to
those bytes requires fresh approval in the manager, even when the version,
signing key and requested permissions are identical. Revoke a personal grant in
the plugin manager whenever you wish
to withdraw trust. The package still needs a working platform sandbox and the
explicit consent of its editor registration. The legacy `net.http` grant requires
an administrator endpoint policy. With revision 5, `net.http.async` allows the
user to explicitly configure an endpoint for its own desktop profile
in personal mode. Under central management the administrator's endpoint
allowlist and permission grants remain authoritative. The network configuration
button is available for installed, authorized plugins with the `net.http.async`
capability and, in managed mode, at least one approved endpoint. The dialog
shows the saved URL, whether a credential is stored, and the
administrator-approved addresses and paths. A single approved address is
preselected for a new configuration. Enter a complete service URL and confirm it;
private IPv4 LAN HTTP requires an empty credential field. Existing credentials
stay in the host and are retained only for an unchanged URL when the credential
field is left empty. The reset button deletes the saved configuration.
Configuration is restored after restart, scoped to the verified plugin ID and
publisher signing key. The URL and optional credential are stored locally in the
broker-owned profile directory. The credential is stored in plaintext. On POSIX
systems the file is restricted to the user. The host revalidates the configuration
against current grants and administrator endpoint rules. Signed revision 7
metadata may supply a service-specific dialog title, an example URL and a
required nonsecret service parameter with its own example.

### System-wide administration and enterprise deployment

An administrator reviews the publisher, plugin and requested permissions before
creating the protected system policy. On Linux, deploy it to
`/etc/mardexas/plugins/policy.json`. On Windows, the corresponding location is
`Mardexas\plugins\policy.json` under the system Program Files directory. See
[platform isolation](PLUGIN_PLATFORM_SANDBOXES.md) for path protection.
Replace `BASE64_X509_PUBLIC_KEY` with the single-line Base64 of
`publisher-public.der` in the following example. Keep the private key outside the
policy.

```json
{
  "publishers": { "example-publisher": "BASE64_X509_PUBLIC_KEY" },
  "allowedIds": ["example.literal-tools"],
  "blockedIds": [],
  "permissions": ["document.read", "document.edit", "commands", "input.rules", "file.import", "file.export", "preview.render", "print.render"]
}
```

On Linux, the policy file and every ancestor must be owned by root, free of
symbolic links and protected from group/other write access (for example
directories 0755 and file 0644). On Windows, the corresponding system directory
and ACL protections apply. An administrator deploys the policy through the
system deployment process. The editor runs with ordinary user privileges.
Replace the policy atomically when updating it.
Capabilities listed here are a global ceiling; each signed manifest still requests
its own subset, and embedding host consent imposes an additional ceiling.

For an enterprise deployment with an administrator-maintained plugin catalog,
add the optional Boolean field `"allowInstallation": false` to the policy. For
example, the following policy allows the approved example plugin to be enabled,
while disabling package installation and updates by users, even for its allowed ID.

```json
{
  "publishers": { "example-publisher": "BASE64_X509_PUBLIC_KEY" },
  "allowedIds": ["example.literal-tools"],
  "blockedIds": [],
  "permissions": ["document.read", "document.edit", "commands", "input.rules", "file.import", "file.export", "preview.render", "print.render"],
  "allowInstallation": false
}
```

The default value is `true` when the field is omitted. With `false`, administrators
can still deploy signed MPX packages before first use or through a controlled
rollout into `mardexas/plugins/packages` in the user's managed configuration
profile. Each stored package uses its plugin ID as filename with the `.mpx`
extension, for example `example.literal-tools.mpx`. Keep the deployed package
files and the package directory protected against uncontrolled user writes. To
control the catalog outside the plugin manager, also restrict replacement of the
package path and changes to the configuration-profile location through the
operating system and deployment process. Pre-create the `packages/.settings`
subdirectory with ordinary user write access for plugin preferences. Activation
still checks signatures, allowed IDs and rights and requires the normal sandbox
and editor consent.

To prohibit all plugin installations and activations in an enterprise deployment,
install the following valid, protected policy using the same system path.

```json
{
  "publishers": {},
  "allowedIds": [],
  "blockedIds": [],
  "permissions": [],
  "allowInstallation": false
}
```

The empty allowlists already deny activation and installation of every plugin.
The optional explicit installation prohibition also expresses the deployment
policy. Keep this file present and protected for as long as the restriction is required.
Removing it restores eligibility for the personal trust mode when its absence can
be verified. For a managed installation with an approved plugin catalog, list only
vetted keys, IDs and permission ceilings in the policy. Users cannot bypass the
policy with their personal grants. Deploy the policy centrally and leave the
installation files, system policy path and operating-system restrictions under
administrator control. The desktop rechecks effective policy and revokes sessions
whose permissions or signing keys are no longer authorized.

When several editors share a registry, one process per plugin serves up to
64 document registrations. A desktop trust registry covers all 100 documents
of one workspace. Each editor retains its own consent. Disabling one
editor registration revokes only that document; the final registration closes
the process. Policy revocation, package updates, uninstall and process failure
revoke all registrations of that plugin. Settings remain publisher-scoped shared
preferences, with revision conflicts checked across editors. Plugin settings
requests require consent from their command/event document, even when another
editor grants settings access.

Grant `document.history` explicitly for typed undo/redo: it can undo earlier user
changes and is independent of `document.edit`. `document.selection` independently
grants typed selection and reveal, including in read-only documents. Both require
matching manifest, policy and document-host consent. Neither grants arbitrary
host-command, clipboard, file or dialog access.

Grant `document.links`, `document.images` and `document.blocks` individually for
link editing, bounded raw-pixel images and literal atomic mentions/tags. Text and
formatting consent does not grant them. All require current writable document
scope. Generic text edits also need the object grant to delete/replace an image
or block; encoded text and input rules cannot create native blocks. Link clicks keep the host confirmation; there is no automatic navigation.
Images use at most 65,536 pixels per request and 64 images/8 MiB of image-URL
characters per document; plugins cannot supply image paths or resource URLs.
See [content contracts](PLUGINS.md) for placement, replacement and removal limits.

The separate `document.structure` grant exposes bounded paragraph and paginated
object metadata, plain table text and typed rich-cell reads. Object previews are
literal, at most 512 UTF-16 units each, and do not load image resources.
`document.tables` permits bounded table insertion, full replacement and removal.
Plain-cell replacement resets formatting; typed cell styles and links additionally
require `document.format` and `document.links`, respectively, in the package and
host. Across a table, at most 512 combined style/link spans and 32,768 metadata
characters are accepted. These grants are independent of text and paragraph
editing. All queries remain revision-bound; mutation requires write access.
The separate `document.paragraphs` capability permits bounded paragraph, list,
heading and layout changes. Grant it explicitly in the signed package, policy
and host; `document.format` alone does not authorize these operations.

With `views` consent, host-owned diagnostic margins and the sidebar can navigate
to a range only after a user gesture. This does not grant plugin selection calls.
Views have a shared 131,072-UTF-16-unit text budget; the margin retains at most
1,024 diagnostics across plugins. Coordinate preparation runs off FX with a
16-MiB document cap. Replacing/changing/revoking a view invalidates old actions.

The additional `settings` capability authorizes bounded preferences and a
host-rendered form when the plugin declares a schema. Grant it only when requested
by the signed package. Preferences remain after uninstall and are scoped to the
plugin ID and signing key; key replacement starts a fresh settings scope. They
are ordinary user preferences, not a secret store. See the settings contract in
[PLUGINS.md](PLUGINS.md#plugin-settings).

Open **Extras → Manage plugins**, install the `.mpx` and enable it for the current
editor. The example's **Append greeting** command adds ` Hello!` as one undoable
edit. Typing `:hello:` adds the literal suffix ` Hello!` without calling plugin code
on the input path.

The desktop remembers successful manual activation in the user profile. On restart
it rechecks package trust and permissions and starts the same plugins in the
selected tab. Installation alone does not enable a plugin. Disabling, removing,
revoking personal approval or installing an update clears the startup choice.

Enabled plugins can run for the entire editor session, including idle periods.
The editor does not periodically restart them. Per-operation deadlines and
sandbox resource limits remain in force.

To revoke trust in a managed installation, put the ID in `blockedIds`, remove it
from `allowedIds`, remove the publisher key or remove a required permission.
In personal mode, revoke the grant in the plugin manager. The desktop notices policy changes
within its five-second refresh interval; embedded hosts call `updatePolicy`
explicitly. Disable is immediate at the capability boundary. Replacing a publisher
key revokes existing sessions and requires packages signed by the replacement key.
An accepted package update stops the previous running version and requires explicit
enable. A malformed, incompatible or unauthenticated update is rejected before
replacement; the previous package, settings and running registration remain usable.
If a stored archive is changed afterwards, activation re-verifies the complete ZIP
and signature before starting a process. Publish with `PluginPackager`; third-party
ZIP tools must follow the bounded MPX profile in [PLUGINS.md](PLUGINS.md).
Uninstall disables and removes the archive. Host audit records never include
source text. Keep audit collection and policy deployment under administrator
control; the current desktop logger is not a tamper-proof audit retention service.

For embedding, construct `PluginRegistry` from a protected policy, `PluginStore`,
trusted `SandboxLauncher`, audit sink and deadline. On FX construct `EditorPlugins`
for an `EditorPane` or bare `MarkdownEditor`, with an explicit permission set.
Use `enable(id)` and dispose registration with the editor. The caller owns the
registry. Bare hosts place `getMenu()`, `getToolBar()` and `getContextMenu()` in
their own UI. Never implement `SandboxLauncher` by starting an unrestricted JVM
for untrusted plugin code.

## Deutsch

Der Desktop bietet eine persönliche Vertrauensverwaltung und eine systemweite
Administrationsrichtlinie. Die persönliche Verwaltung steht zur Verfügung, wenn
Mardexas das Fehlen einer zentralen Richtlinie sicher feststellen kann. Bei einer
zentral verwalteten Installation gilt ausschließlich die Administratorrichtlinie.
Persönliche Freigaben sind unwirksam, solange diese Richtlinie vorhanden ist.
Eine ungültige oder unzugängliche Richtlinie sperrt die Plugin-Nutzung.

Lehnt die zentrale Richtlinie ein signiertes Paket ab, zeigt der Plugin-Manager
die Ablehnung und den Speicherort der Administratorrichtlinie an. Der
Administrator muss Plugin-ID, Herausgeberschlüssel und benötigte Rechte
freigeben. Ein separater Sicherheitsfehler weist auf eine fehlgeschlagene
Signaturprüfung oder eine andere verweigerte Sicherheitsprüfung hin. Nach der
Installation muss das Paket im aktuellen Editorfenster aktiviert werden.

`markdown.render`, `preview.render` und `print.render` getrennt prüfen. Jedes
Recht benötigt Dokument-Lesezustimmung; Markdown-Übernahme zusätzlich Änderungs-,
Formatierungs- und Absatzrechte. Druckprovider liefern nur begrenzte Daten für
eine ausdrückliche Host-Aktion, keinen automatischen Druckauftrag. Siehe
[Render-Verträge](PLUGINS.md#provider-für-markdown-vorschau-und-druck).

Das Recht `content.model` ab Revision 5 gibt das unterstützte gespeicherte
Editormodell einschließlich Formatierung, Seiten-/Kopf-/Fußzeilenmetadaten und
wörtlicher Ressourcenreferenzen frei. Es ist zusammen mit `file.export` und
`document.read` zu prüfen; `content.rich` allein erlaubt keinen Modellexport.
Der Herausgeber muss `"minimumApiRevision": 5` signieren. Siehe
[Modellexport](PLUGINS.md#export-des-gespeicherten-modells-ab-revision-5).

Diese Einrichtung dient der Entwicklungsprüfung der Linux-Implementierung aus
[PLUGINS.md](PLUGINS.md). Die ausstehende Sicherheitsprüfung ersetzt sie nicht.
Voraussetzungen sind JDK 25, Maven, C-Compiler, cgroup v2, Bubblewrap und eine
systemd-Benutzersitzung. Fehlende Voraussetzungen dürfen nicht durch abgeschaltete
Isolation oder einen ungeschützten `java -jar`-Starter umgangen werden.

Vor SDK-/Runner- oder Paket-Upgrades das
[Kompatibilitäts- und Migrationsverfahren](PLUGIN_COMPATIBILITY.md) beachten:
Mindestvertragsrevision, signierte Rückfallpakete und getrennte Einstellungsprüfung.

Das Beispiel benötigt API-Revision 3 und zeigt Import/Export wörtlicher
UTF-8-Texte sowie reine Datenprovider für Vorschau/Druck. Die neuen Rechte `file.import`/`file.export` getrennt von
Dokumentbearbeitung prüfen; der Host wählt Dateien aus und greift darauf zu.

Zuerst SDK und Runtime mit `mvn -pl plugin-sdk,plugin-runtime -am install`
bauen und lokal installieren, danach das Beispiel mit
`mvn -f plugin-examples/literal-tools/pom.xml package` bauen. Die oben gezeigten
OpenSSL-Befehle erzeugen einen privaten Ed25519-Schlüssel sowie DER-Dateien im
PKCS#8-/X.509-Format. Sie sind in einem vorhandenen privaten Verzeichnis auszuführen.
Der private Schlüssel gehört weder ins Repository noch in Release-Archive oder
Plugin-Speicher. Der öffentliche Schlüssel allein begründet noch kein Vertrauen.

Der oben gezeigte Java-Aufruf startet `PluginPackager` aus dem SDK. `GSON_JAR`
muss auf Gson 2.14.0 zeigen. Das Zielpaket darf noch nicht existieren. Das Plugin-
JAR enthält nur den Plugin-Code; SDK und Runtime stellt der Runner bereit.

Das optionale fünfte Argument fügt `publisher-public.der` ins Paket ein. Ohne
es entsteht das bereits unterstützte MPX-Format mit drei Einträgen, das auch mit
älteren Hosts für den signierten API-Vertrag funktioniert. In diesem Fall den
öffentlichen Schlüssel separat bereitstellen. In beiden Fällen den SHA-256-
Fingerabdruck des öffentlichen DER-Schlüssels über einen vertrauenswürdigen
Kanal veröffentlichen, damit Benutzer und Administratoren den Herausgeber prüfen
können. Der Befehl `openssl dgst -sha256 publisher-public.der` berechnet den
Fingerabdruck.

### Persönliche Installation ohne Administratorrechte

1. **Extras → Plugins verwalten** öffnen und das zu installierende Paket auswählen.
2. Bei einem Paket mit drei Einträgen den unabhängig bezogenen öffentlichen
   Ed25519-Schlüssel (X.509-DER) auswählen, wenn die Verwaltung danach fragt.
   Die Paketsignatur wird vor der Freigabe mit dem bereitgestellten Schlüssel geprüft.
3. Plugin-ID, Version, Herausgeber, SHA-256-Schlüsselfingerabdruck und angeforderte
   Rechte prüfen. Den Fingerabdruck mit vertrauenswürdig bezogenen Angaben des
   Herausgebers vergleichen. Alle erforderlichen Rechte bestätigen und gewünschte
   optionale Rechte auswählen. Bei Zweifeln an Herausgeber oder Rechten abbrechen.
4. Das Plugin installieren und ausdrücklich für den aktuellen Editor aktivieren.
   Installation und Vertrauensfreigabe erfordern kein `sudo`. Die persönlichen
   Freigaben werden unter `mardexas/plugins/user-trust.json` im jeweiligen
   Benutzerkonfigurationsprofil gespeichert.

Persönliche Freigaben gelten jeweils für die Plugin-ID mit bewilligtem Herausgeber,
Schlüssel, bewilligten Rechten und dem SHA-256-Prüfwert der konkret geprüften
MPX-Datei. Jede Änderung ihrer Bytes erfordert eine erneute Freigabe in der
Verwaltung, auch bei identischer Version, gleichem Signaturschlüssel und identischen
angeforderten Rechten. Dort kann auch eine persönliche Vertrauensfreigabe
widerrufen werden. Das Paket benötigt weiterhin eine funktionierende
Plattform-Sandbox und die ausdrückliche Zustimmung seiner Editorregistrierung.
Das bisherige Recht `net.http` benötigt eine zentrale Endpunktrichtlinie.
Ab Vertragsrevision 5 erlaubt `net.http.async` in der persönlichen Verwaltung
die explizite Konfiguration eines Endpunkts im eigenen Benutzerprofil. Bei
zentraler Verwaltung sind die Endpunkt- und Berechtigungsfreigaben des
Administrators verbindlich. Die Netzwerkkonfiguration ist für installierte,
freigegebene Plugins mit der Fähigkeit `net.http.async` verfügbar. Bei zentraler
Verwaltung muss mindestens ein Endpunkt erlaubt sein. Der Dialog zeigt die
gespeicherte Adresse, den Status des Zugangsschlüssels und die administrativ
zugelassenen Adressen und Pfade. Ist genau eine Adresse freigegeben, wird sie in
einer neuen Konfiguration vorausgefüllt. Die vollständige Dienstadresse muss bestätigt
werden. HTTP im privaten IPv4-LAN erfordert ein leeres Schlüsselfeld.
Hinterlegte Schlüssel verbleiben im Host und werden bei unveränderter Adresse
und leerem Schlüsselfeld beibehalten. Über „Netzwerkzugang zurücksetzen“ wird
die gespeicherte Konfiguration entfernt. Die Einstellungen bleiben über
Neustarts hinweg im Broker gespeichert, gebunden an die geprüfte Plugin-ID und
den Signaturschlüssel des Herausgebers. Ein optionaler Zugangsschlüssel wird
lokal im Klartext gespeichert. Unter POSIX ist die Datei auf den Benutzer
beschränkt. Der Host prüft die Werte erneut gegen aktuelle Freigaben und zentrale
Endpunktrichtlinien. Signierte Metadaten ab Vertragsrevision 7 können einen
dienstspezifischen Dialogtitel, eine Beispiel-URL sowie einen erforderlichen,
nicht vertraulichen Dienstparameter mit Beispiel vorgeben.

### Systemweite Administration und Unternehmensinstallation

Nach Prüfung von Herausgeber, Plugin und Rechten erstellt ein Administrator die
zentrale geschützte Richtlinie entsprechend dem ersten JSON-Beispiel oben.
Unter Linux lautet der Pfad `/etc/mardexas/plugins/policy.json`. Unter Windows
liegt die Richtlinie unter `Mardexas\plugins\policy.json` im systemweiten
Programmverzeichnis. Siehe [Plattformisolation](PLUGIN_PLATFORM_SANDBOXES.md)
für den Pfadschutz. `BASE64_X509_PUBLIC_KEY` wird durch den einzeiligen Base64-Inhalt
von `publisher-public.der` ersetzt. Private Schlüssel dürfen nicht in die Richtlinie.
Unter Linux müssen Datei und sämtliche übergeordneten Verzeichnisse root gehören,
frei von symbolischen Links und vor Schreibzugriff durch Gruppe/andere geschützt
sein, beispielsweise Verzeichnisse 0755 und Datei 0644. Unter Windows gelten die
entsprechenden Systemverzeichnis- und ACL-Schutzvorgaben. Die Einrichtung erfolgt
durch den administrativen Deployment-Prozess. Der Editor arbeitet mit normalen
Benutzerrechten. Aktualisierungen der Richtliniendatei sollten atomar erfolgen. Die Rechte bilden eine globale
Obergrenze. Das signierte Manifest verlangt eine Teilmenge; einbettende Hosts
begrenzen die Rechte zusätzlich.

Für einen administrativ gepflegten Plugin-Katalog im Unternehmen wird die
Richtlinie um das optionale boolesche Feld `"allowInstallation": false` ergänzt,
wie im zweiten JSON-Beispiel oben. Damit dürfen die Benutzer keine Pakete
installieren oder aktualisieren, auch für freigegebene IDs. Erlaubte und bereits
administrativ bereitgestellte Pakete können weiterhin aktiviert werden. Ohne das
Feld gilt der Standardwert `true`.

Bei gesperrter Installation können Administratoren signierte MPX-Pakete vor der
Erstnutzung oder über einen kontrollierten Rollout im Verzeichnis
`mardexas/plugins/packages` des verwalteten Benutzerkonfigurationsprofils
bereitstellen. Der Dateiname entspricht der Plugin-ID mit Erweiterung `.mpx`,
zum Beispiel `example.literal-tools.mpx`. Die bereitgestellten Pakete und das
Paketverzeichnis gegen unkontrollierten Schreibzugriff durch Benutzer schützen.
Um den Katalog auch außerhalb der Plugin-Verwaltung zu kontrollieren, muss der
Betriebssystemschutz über den Deployment-Prozess auch den Austausch des Paketpfads
und Änderungen am Pfad des Benutzerkonfigurationsprofils beschränken. Das
Unterverzeichnis `packages/.settings` mit normalen Benutzerschreibrechten für
Plugin-Einstellungen vorab anlegen. Die Aktivierung prüft weiterhin Signaturen,
zugelassene IDs und Rechte und setzt die normale Sandbox sowie die Zustimmung
der Editorregistrierung voraus.

Soll eine Unternehmensinstallation jede Installation und Aktivierung von Plugins
verbieten, wird am selben Systempfad eine gültige geschützte Richtlinie mit leeren
`publishers`, `allowedIds`, `blockedIds` und `permissions` hinterlegt, wie im dritten
JSON-Beispiel oben gezeigt. Die leeren Freigabelisten sperren bereits sämtliche
Plugins. Das optionale Feld `"allowInstallation": false` drückt zusätzlich die
gewünschte Installationssperre aus. Diese Datei muss für die Dauer der Sperre vorhanden
und geschützt bleiben. Wird sie entfernt, ist persönliche Vertrauensverwaltung
wieder möglich, sobald ihr Fehlen sicher feststellbar ist. Für einen verwalteten
Plugin-Katalog werden nur geprüfte Schlüssel, IDs und Berechtigungsobergrenzen in
der Richtlinie angegeben. Persönliche Freigaben der Benutzer können die Vorgaben
nicht umgehen. Die Richtlinie zentral verteilen und Installationsdateien,
Systemrichtlinienpfad und Betriebssystemschutz administrativ verwalten. Der Desktop
prüft wirksame Richtlinien erneut und widerruft Sitzungen, deren Rechte oder
Signaturschlüssel nicht mehr freigegeben sind.

Teilen mehrere Editoren eine Registry, bedient ein Prozess je Plugin höchstens
64 Dokumentregistrierungen. Eine Registry mit Desktop-Vertrauensverwaltung deckt
alle 100 Dokumente eines Arbeitsfensters ab. Jeder Editor behält seine eigene Zustimmung.
Deaktivierung einer Editorregistrierung widerruft nur deren Dokument; die letzte
Registrierung beendet den Prozess. Richtlinienwiderruf, Paketupdate,
Deinstallation und Prozessfehler widerrufen alle Registrierungen dieses Plugins.
Einstellungen bleiben gemeinsame, herausgebergebundene Präferenzen mit
Revisionsprüfung über alle Editoren hinweg. Einstellungsaufrufe des Plugins
benötigen die Zustimmung des Dokuments des Befehls/Ereignisses, auch wenn ein
anderer Editor Einstellungszugriff gewährt.

Unter **Extras → Plugins verwalten** das `.mpx` installieren und für den aktuellen
Editor aktivieren. Der Beispielbefehl **Append greeting** ergänzt ` Hello!` als
einen Undo-Schritt. Die Eingabe `:hello:` ergänzt denselben literalen Text ohne
Plugin-Aufruf im Eingabepfad.

Mardexas merkt sich die erfolgreiche manuelle Aktivierung im Benutzerprofil.
Beim Neustart prüft es Paketvertrauen und Berechtigungen erneut und startet die
Plugins im ausgewählten Tab. Die Installation allein aktiviert kein Plugin.
Deaktivieren, Entfernen, Widerrufen der persönlichen Freigabe und das Installieren
eines Updates löschen die Startauswahl für das jeweilige Plugin.

Aktivierte Plugins können während der gesamten Editorsitzung laufen, auch
bei längerer Inaktivität. Der Editor startet sie nicht regelmäßig neu.
Die Fristen einzelner Aufrufe und die Ressourcengrenzen der Sandbox bleiben bestehen.

Zum Widerruf in einer zentral verwalteten Installation die ID in `blockedIds`
eintragen, aus `allowedIds` entfernen, den Herausgeberschlüssel oder ein erforderliches
Recht entfernen. Im persönlichen Modus die Freigabe in der Plugin-Verwaltung
widerrufen. Der Desktop erkennt die
Änderung innerhalb des fünfsekündigen Prüfintervalls; einbettende Hosts rufen
`updatePolicy` auf. Deaktivierung entzieht Dokumentrechte sofort. Ein Schlüsselwechsel
widerruft bestehende Sitzungen und verlangt Pakete mit neuer Signatur. Paketupdates
beenden bei erfolgreicher Prüfung die vorherige laufende Version; erneute
Aktivierung erfolgt ausdrücklich. Fehlerhafte, inkompatible oder nicht authentische
Updates werden vor dem Ersetzen abgewiesen; bisheriges Paket, Einstellungen und
laufende Registrierung bleiben nutzbar. Nachträglich veränderte gespeicherte
Archive werden bei Aktivierung erneut vollständig einschließlich ZIP und Signatur
geprüft, bevor ein Prozess startet. Für die Veröffentlichung `PluginPackager`
verwenden; andere ZIP-Werkzeuge müssen das begrenzte MPX-Profil aus
[PLUGINS.md](PLUGINS.md) einhalten.
Deinstallation deaktiviert und entfernt das Archiv. Audit-Ereignisse enthalten
keine Dokumenttexte. Richtlinienverteilung und Audit-Sammlung benötigen
Administratorverwaltung. Der bisherige Desktop-Logger ist kein manipulationssicherer
Audit-Archivierungsdienst.

Zur Einbettung `PluginRegistry` mit geschützter Richtlinie, `PluginStore`,
vertrauenswürdigem `SandboxLauncher`, Audit-Ziel und Frist erzeugen. Auf FX
`EditorPlugins` für `EditorPane` oder `MarkdownEditor` mit ausdrücklich freigegebenen
Rechten erstellen. `enable(id)` aktiviert; die Registrierung wird zusammen mit
dem Editor geschlossen. Die Registry bleibt Eigentum des Aufrufers. Bei einem
einzelnen Editor platziert der Host `getMenu()`, `getToolBar()` und
`getContextMenu()` selbst. Ein `SandboxLauncher` darf unvertrauenswürdige Plugins
niemals in einer ungeschützten JVM starten.

`document.history` muss ausdrücklich freigegeben werden: Typisiertes Undo/Redo
kann frühere Benutzeränderungen zurücknehmen und ist von `document.edit`
unabhängig. `document.selection` erlaubt unabhängig davon Auswahl und Scrollen,
auch bei Schreibschutz. Beide Rechte benötigen passende Zustimmung in Manifest,
Richtlinie und Dokument-Host. Beliebige Host-Befehle, Zwischenablage, Dateien und
Dialoge werden dadurch nicht freigegeben.

`document.links`, `document.images` und `document.blocks` einzeln für
Linkbearbeitung, begrenzte Rohpixelbilder und wörtliche atomare Erwähnungen/Tags
freigeben. Text- und Formatierungsrechte schließen sie nicht ein. Alle benötigen
einen aktuellen schreibbaren Dokumentbereich. Auch gewöhnliche Textänderungen
benötigen das Objektrecht zum Löschen/Ersetzen eines Bilds oder Blocks. Kodierter
Text und Eingaberegeln können keine nativen Blöcke erzeugen. Linkklicks behalten die Bestätigung
des Hosts; es gibt keine automatische Navigation. Bilder umfassen höchstens
65.536 Pixel je Auftrag und 64 Bilder/8 MiB Bild-URL-Zeichen je Dokument; Plugins
können keine Bildpfade oder Ressourcen-URLs liefern. Platzierung, Ersetzen und
Entfernen sind in den [Inhaltsverträgen](PLUGINS.md) beschrieben.

Das eigene Recht `document.structure` legt begrenzte Absatz- und seitenweise
Objektmetadaten, Klartextzellen und typisierte formatierte Tabellenzellen offen.
Objektvorschauen sind wörtlich, je höchstens 512 UTF-16-Einheiten lang und laden
keine Bildressourcen. `document.tables` erlaubt begrenztes Einfügen, vollständiges
Ersetzen und Entfernen von Tabellen. Klartextzellen setzen die Formatierung beim
Ersetzen zurück; typisierte Zellformatierungen und Links benötigen zusätzlich
`document.format` beziehungsweise `document.links` in Paket und Host. Je Tabelle
gelten höchstens 512 Formatierungs-/Linkbereiche zusammen und 32.768
Metadatenzeichen. Diese Rechte sind von Text- und Absatzbearbeitung unabhängig.
Alle Abfragen bleiben revisionsgebunden; Änderungen benötigen Schreibzugriff.
Das eigene Recht `document.paragraphs` erlaubt begrenzte Absatz-, Listen-,
Überschriften- und Layoutänderungen. Es benötigt ausdrückliche Freigaben im
signierten Paket, in der Richtlinie und im Host; `document.format` allein genügt
dafür nicht.

Mit Zustimmung zu `views` können vom Host erzeugte Diagnosemarkierungen und die
Seitenliste nach einer Benutzeraktion zur Fundstelle navigieren. Dadurch erhält
das Plugin keine Auswahlaufrufe. Ansichten teilen sich ein Textbudget von
131.072 UTF-16-Codeeinheiten; die Randleiste hält insgesamt höchstens 1.024
Diagnosen. Koordinaten werden außerhalb des FX-Threads mit einer Dokumentgrenze
von 16 MiB vorbereitet. Ersetzen, Ändern oder Widerrufen entkräftet alte Aktionen.

Das zusätzliche Recht `settings` erlaubt begrenzte Einstellungen und ein vom Host
erzeugtes Formular bei vorhandenem Plugin-Schema. Es ist nur bei entsprechender
Anforderung im signierten Paket freizugeben. Einstellungen bleiben nach der
Deinstallation erhalten und sind an Plugin-ID und Signaturschlüssel gebunden.
Ein Schlüsselwechsel beginnt einen neuen Einstellungsbereich. Sie sind gewöhnliche
Benutzereinstellungen, kein Geheimnisspeicher. Der Vertrag steht in
[PLUGINS.md](PLUGINS.md#plugin-einstellungen).

## Native Image Java companion (Linux)

A native editor still runs Java plugins in separate, sandboxed JVM processes.
The Linux Native Image build places `plugin-runner/` beside `Mardexas`, containing
`java/bin/java`, its linked Java SE runtime, and the unchanged trusted libraries
`plugin-sdk.jar`, `plugin-runtime.jar` and `gson.jar`. Keep this directory with the
executable. The broker resolves the real executable location, including launches
through a symbolic link; it does not search the working directory or `PATH`.
The companion, Java and `bin` directories, launcher and three runner JARs must
exist without symbolic links; the Java launcher must be executable. An incomplete companion does not enable an
in-process fallback. Protect the entire application installation against writes
by untrusted users, as for the editor executable itself.
The companion's runtime license notices are preserved as regular files, including
on destination filesystems that cannot create symbolic links.

`packaging/build-native-image.sh` builds this companion on Linux and requires
`verify-native-plugin-runner.py` to compile a temporary native broker probe and
run a signed Java fixture through the installed sandbox. This checks denied file,
network and process operations, an editor edit, the three renderer kinds and text
file conversion. The probe and signing key are temporary; administrator policy
and application profiles are untouched. Native Image compilation runs serially
with a 4 GiB Java heap and two builder threads. Other platforms need their own
sandbox backend and runner acceptance.

Linux builders need a C compiler and zlib development files (`libz-dev`). If
these libraries are supplied by a separate SDK, set `NATIVE_LIBRARY_DIR` to its
library directory. The build passes that directory explicitly to both the C
prerequisite check and Native Image, including the broker probe. `LIBRARY_PATH`
alone is insufficient because Native Image sanitizes the linker environment.

## Java-Begleitlaufzeit für Native Image (Linux)

Auch der native Editor führt Java-Plugins in getrennten JVM-Prozessen innerhalb
der Sandbox aus. Der Linux-Native-Image-Build legt neben `Mardexas` das Verzeichnis
`plugin-runner/` an. Es enthält `java/bin/java`, die verknüpfte Java-SE-Laufzeit und
die unveränderten vertrauenswürdigen Bibliotheken `plugin-sdk.jar`,
`plugin-runtime.jar` und `gson.jar`. Dieses Verzeichnis muss bei der ausführbaren
Datei bleiben. Der Broker ermittelt deren tatsächlichen Ort, auch bei einem Start
über einen symbolischen Link; Arbeitsverzeichnis und `PATH` werden nicht durchsucht.
Begleit-, Java- und `bin`-Verzeichnis, Starter und drei Runner-JARs müssen ohne
symbolische Links vorhanden sein; der Java-Starter muss ausführbar sein.
Eine unvollständige Installation erlaubt
keinen Rückfall auf eine Ausführung im Editorprozess. Das gesamte
Anwendungsverzeichnis muss wie die ausführbare Datei vor Schreibzugriffen durch
nicht vertrauenswürdige Benutzer geschützt sein.
Die Lizenzhinweise der Begleitlaufzeit bleiben als reguläre Dateien erhalten,
auch auf Ziellaufwerken, die keine symbolischen Links anlegen können.

`packaging/build-native-image.sh` baut diese Begleitlaufzeit unter Linux und
verlangt eine Prüfung mit `verify-native-plugin-runner.py`. Diese übersetzt einen
temporären nativen Broker und führt ein signiertes Java-Testplugin in der
installierten Sandbox aus. Geprüft werden verweigerte Datei-, Netzwerk- und
Prozessoperationen, eine Editoränderung, alle drei Renderer-Arten sowie
Textdatei-Konvertierung. Prüfprogramm und Signaturschlüssel sind temporär;
Administratorrichtlinie und Anwendungsprofile werden nicht geändert. Die
Native-Image-Übersetzung läuft seriell mit 4 GiB Java-Heap und zwei Builder-Threads.
Andere Plattformen benötigen ihre eigene Sandbox und Runner-Abnahme.

Linux-Builds benötigen einen C-Compiler und die zlib-Entwicklungsdateien
(`libz-dev`). Liegen diese Bibliotheken in einem separaten SDK, wird dessen
Bibliotheksverzeichnis über `NATIVE_LIBRARY_DIR` angegeben. Der Build übergibt es
ausdrücklich sowohl an die C-Vorprüfung als auch an Native Image einschließlich
der Broker-Prüfung. `LIBRARY_PATH` allein reicht nicht aus, da Native Image die
Umgebung des Linkers bereinigt.

## Stored field consent / Zustimmung zu gespeicherten Feldern

**English.** Revision 6 `content.fields` discloses literal field names, original
date/time patterns and formatter locales, and stored variable/document metadata values. Review these
contents as document data. It requires `content.model` plus the export/read grants;
it does not disclose evaluated user identity, current time or file-system context.
Both the effective trust policy and each document registration must grant it explicitly.

**Deutsch.** `content.fields` ab Revision 6 legt wörtliche Feldnamen, ursprüngliche
Datums-/Zeitmuster samt Formatter-Gebietsschema und gespeicherte Variablen-/Dokumentmetadatenwerte offen.
Diese Inhalte als Dokumentdaten prüfen. Erforderlich sind zusätzlich `content.model`
und Export-/Leserechte. Ausgewertete Benutzeridentität, aktuelle Zeit und
Dateisystemkontext werden nicht offengelegt. Wirksame Vertrauensrichtlinie und jede
Dokumentregistrierung müssen das Recht ausdrücklich freigeben.

## Image resource consent / Zustimmung für Bildressourcen

**English.** Revision 7 `content.resources` adds access to copied image bytes only
inside an explicitly requested resource export. It also requires `content.fields`,
`content.model`, `file.export`, `document.read` and exact document consent. Review
inline image contents and any assets explicitly supplied by the host. A stored
external reference alone grants no filesystem/network access. Up to 16 MiB of
input assets can cross the sandbox in bounded 256 KiB chunks; output remains
64 KiB. Replacing host assets, export termination or lease revocation blocks
further reads. No grant provides arbitrary Java execution in the host process.

**Deutsch.** `content.resources` ab Revision 7 erlaubt kopierte Bildbytes nur während
eines ausdrücklich angeforderten Ressourcenexports. Zusätzlich sind
`content.fields`, `content.model`, `file.export`, `document.read` und Zustimmung für
die konkrete Dokumentregistrierung erforderlich. Prüfen Sie Inline-Bildinhalte und
vom Host ausdrücklich bereitgestellte Ressourcen. Eine gespeicherte externe
Referenz gewährt allein keinen Dateisystem-/Netzwerkzugriff. Höchstens 16 MiB
Eingabedaten werden in Blöcken bis 256 KiB übertragen; die Ausgabe bleibt auf
64 KiB begrenzt. Ersetzen der Host-Ressourcen, Exportende und Widerruf sperren
weitere Lesezugriffe. Kein Recht erlaubt beliebige Java-Ausführung im Hostprozess.

**English.** The Linux runner materializes only the selected JDK's security
configuration as a read-only sandbox directory. This supports distribution JDKs
whose configuration files are aliases into `/etc`, without exposing that host
directory. Directory aliases and non-regular entries are refused; the copy is
limited to 128 entries, depth 8, 1 MiB per file and 4 MiB total. Additional files
referenced by custom security-property includes are not discovered or granted
automatically. The installation probe exercises SHA-256 inside the sandbox.

**Deutsch.** Der Linux-Runner stellt ausschließlich die Sicherheitskonfiguration
des ausgewählten JDK als schreibgeschütztes Sandbox-Verzeichnis bereit. Damit
funktionieren Distributions-JDKs mit Konfigurationsdateien als Verweise nach `/etc`,
ohne dieses Host-Verzeichnis freizugeben. Verzeichnisverweise und nicht reguläre
Einträge werden abgewiesen. Die Kopie ist auf 128 Einträge, Tiefe 8, 1 MiB je Datei
und 4 MiB insgesamt begrenzt. Weitere Dateien aus benutzerdefinierten Includes der
Sicherheitseigenschaften werden nicht automatisch gesucht oder freigegeben. Die
Installationsprobe führt SHA-256 im isolierten Prozess aus.

## Binary output grant / Recht für Binärausgabe

**English.** `file.stream` (signed minimum revision 8) additionally requires
`file.export`, `document.read`, `content.model`, `content.fields` and
`content.resources` in the package, effective trust policy and document consent.
It permits only export-scoped output blocks, not file access. Output and
attempted output transfer are capped at 16 MiB, blocks at 256 KiB; the independent
input-resource budget is unchanged. The callback admits at most 1,280 services,
with the existing process/deadline limits. Cancellation and revocation discard
pending data. The host verifies size/hash before atomically writing its selected
file. Old callbacks cannot use this output service even when the grant exists.

**Deutsch.** `file.stream` (signierte Mindestrevision 8) benötigt zusätzlich
`file.export`, `document.read`, `content.model`, `content.fields` und
`content.resources` in Paket, wirksamer Vertrauensrichtlinie und Dokumentzustimmung.
Das Recht erlaubt ausschließlich exportgebundene Ausgabeblöcke, keinen
Dateizugriff. Ausgabe und versuchter Ausgabetransfer sind auf 16 MiB, Blöcke auf
256 KiB begrenzt; das unabhängige Budget für Eingaberessourcen bleibt gleich.
Höchstens 1.280 Dienste sind je Callback erlaubt, Prozess-/Fristgrenzen gelten
weiter. Abbruch und Widerruf verwerfen ausstehende Daten. Vor atomarer Ausgabe
in die gewählte Datei prüft der Host Länge/Hash. Ältere Callbacks dürfen den
Ausgabedienst auch mit vorhandener Berechtigung nicht nutzen.

## Optional grants / Optionale Freigaben

In personal mode, open the installed package in **Manage plugins** and change
its declared optional permissions in the configuration dialog. The host checks
the installed bytes, signature, approved key and current grant. A change restarts
an active plugin and discards its volatile data. Local settings remain on disk.
Central policy takes priority and disables personal changes.

In der persönlichen Vertrauensverwaltung lassen sich die deklarierten optionalen
Rechte eines installierten Pakets unter **Plugins verwalten** im Konfigurationsdialog
ändern. Der Host prüft Paketbytes, Signatur, freigegebenen Schlüssel und aktuelle
Freigabe. Die Änderung startet ein aktives Plugin neu und verwirft dessen flüchtige
Daten. Lokale Einstellungen bleiben gespeichert. Zentrale Vorgaben haben Vorrang
und sperren persönliche Änderungen.

## GitHub catalog / GitHub-Katalog

Open **Tools → Manage plugins → Plugins on GitHub** to reload the official
catalog. Select a package and review its permissions. A separate local file
chooser remains available. The editor retrieves signed releases on demand.
Flatpak grants network access to the editor. Plugin processes remain isolated.

The protected system policy accepts `{"allowGitHub":false}` on its own to
disable the catalog while retaining personal local approvals. With a central
policy add the same field alongside the existing trust rules. The default is
true. `allowInstallation:false` disables both sources. Existing installations
remain usable subject to their normal permissions.

Unter **Extras → Plugins verwalten → Plugins auf GitHub** wird der offizielle
Katalog neu geladen. Wähle ein Paket und prüfe seine Berechtigungen. Die
Dateiauswahl bleibt verfügbar. Der Editor lädt signierte Releases auf Wunsch.
Flatpak gewährt dem Editor Netzwerkzugriff. Plugin-Prozesse bleiben isoliert.

Die geschützte Systemrichtlinie kann allein `{"allowGitHub":false}` enthalten.
Damit bleiben persönliche Freigaben lokaler Pakete möglich. Bei zentraler
Verwaltung ergänzt das Feld die bestehenden Regeln. Der Standardwert ist
true. `allowInstallation:false` sperrt beide Quellen. Installierte Plugins
bleiben gemäß ihren Berechtigungen verwendbar.
