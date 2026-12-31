# Plugin platform isolation / Plattformisolation

## English

`SandboxLaunchers.fromInstallation(workDirectory)` selects the installed OS backend.
Desktop plugin management, the integration demo and the v1/v2 distribution probe
use this entry point. Missing guards, missing OS services and unsupported systems
refuse activation; there is no ordinary-JVM fallback. These backends are
experimental. Implementation, compilation and platform acceptance are separate
claims; Windows/Flatpak release readiness requires the target-system evidence and
independent security review below.

### Linux and Flatpak

Linux requires the existing systemd user manager, cgroup v2 controllers and
Bubblewrap. Each plugin gets a separate unit: 512 MiB memory, no swap, 64 tasks,
20% of one CPU, low CPU weight/background priority and control-group
termination. The unit runs without a time limit (`RuntimeMaxSec=infinity`).
On stop, systemd allows two seconds for shutdown before forcing termination.
The broker checks that the process group is empty before cleaning up.
Bubblewrap exposes only selected read-only JRE/runner/
package files and an 8 MiB temporary filesystem. The JNI guard installs the
mandatory seccomp filter on all JVM threads before loading plugin bytecode.
Sockets, child processes, namespace changes and scheduler changes remain denied.

Inside Flatpak, the trusted editor broker uses `flatpak-spawn --host --watch-bus`
to start that same systemd/Bubblewrap sandbox on the host. This deliberately uses
a host-mediated plugin sandbox rather than `flatpak-spawn --sandbox`, which alone
does not establish the required per-plugin resource cgroup. The editor manifest
therefore grants `org.freedesktop.Flatpak` host-spawn access and read-only access
to `/etc/mardexas`. This permission belongs to the trusted editor and is not a
plugin grant. An administrator who does not allow this host bridge cannot enable
plugins in the Flatpak build. The central policy must be checked on the host. A
missing or hidden container mount cannot establish the absence of the central
policy. Personal trust requires verified absence on the host.

The broker maps `/app` and `/usr` using the running instance's `app-path` and
`runtime-path` in `/.flatpak-info`. Work files must live in persistent user-home
storage visible at the same host path, normally the app's private `.var/app`
directory. Container-private `/tmp`, bus paths and unrelated mount paths are
refused. Start/state/stop operations all use the host transport. Host tools and
libraries must be installed independently; packaging the editor does not install
host systemd or Bubblewrap. The isolated plugin does not inherit the portal,
session bus, display, home directory or editor environment. Loss of the broker's
portal connection stops the watched host command; normal closure additionally
stops the unit and confirms that its cgroup has no live processes.

### Windows

The Windows Maven profile compiles a native supervisor EXE and JNI guard DLL with
an installed Visual Studio C compiler and Windows JDK 25 headers. The build script
can locate installed Visual Studio C++ tools; it does not download tools. Both
artifacts are resources of the runtime JAR. FAT-JAR and linked installations
resolve their own trusted SDK/runtime/Gson files; Native Image uses its fixed
companion runtime, without searching `PATH`.

The supervisor registers a temporary AppContainer profile for each random
runner directory and opts out of `ALL APPLICATION PACKAGES` (LPAC). Windows
needs the `registryRead` capability to activate the JVM's assembly manifest via
the SideBySide registry key. This capability also allows reads of other keys
whose Windows ACLs permit this access. No network capability is granted.
The supervisor applies protected DACLs to the profile directory and private JRE,
runner and plugin snapshots. It removes the profile when the job ends.
SYSTEM and the host user keep control, the fresh SID gets read/execute only, and
OWNER RIGHTS restrict implicit owner access. Installation ACLs are not broadened.
Reparse points are refused. Normal Windows system resources exposed to LPACs are
still OS-managed; the snapshot grant is not a claim that the JVM reads no system
libraries or registry data.

The Java process starts suspended. Before its first instruction, the supervisor
assigns a Job Object and checks its token. Job limits include one process, 512 MiB
process/job memory, idle priority, one-processor affinity, a hard CPU-rate cap,
all job UI restrictions and kill-on-close, without breakaway. The rate is divided
by the system processor count to bound aggregate CPU use to at most 20% of one
processor. The supervisor monitors the processes without a lifetime limit and terminates
the job when a sampled thread count exceeds 64. Unlike Linux's kernel task limit,
this thread check is a 100 ms supervisory check, not an atomic thread-creation
limit. Before loading plugin classes, the JNI guard rechecks LPAC isolation,
the exact single capability and the job limits. No writable temporary directory is granted.

Only three standard pipe handles are inherited by the child. The job handle
remains with the supervisor. Broker death, supervisor exit, timeout and normal
closure terminate the job. A separate stop invocation confirms zero active job
processes, waits for the supervisor to exit and removes any remaining profile.
Only then does Java release the sandbox slot and remove the private snapshot.
Unconfirmed cleanup is an error, not permission to reuse a live slot.

The central desktop policy is stored under the system Program Files directory,
`Mardexas\plugins\policy.json`. The native policy reader resolves the system
Program Files location through the Windows Known Folder API and rejects reparse
points, noncanonical/remote paths, non-administrator owners and effective
write/delete/ACL grants to untrusted principals. SYSTEM, Administrators and
Windows TrustedInstaller are recognized as administrators for this check. A
user-owned file placed at the central policy path is invalid and blocks plugin
use. Personal trust in the user's configuration profile requires securely
established absence of the central policy. Embedded hosts may continue to supply
a protected policy source explicitly. See [plugin administration](PLUGIN_ADMIN.md)
for both desktop trust modes.

### Acceptance and independent review

Run one Maven invocation at a time, checking resources first. Use one fork when
container resources are unknown. The existing GUI fork memory/CPU/cache limits
apply to the demo tests. On Windows, use JDK 25 and installed Visual Studio C++
tools:

```powershell
mvn -B -ntp -pl integration-demos -am '-Pfork-tests,fatjar' '-Dtest.forkCount=1' '-Dmardexas.sandbox.tests=true' install
```

Add `-Dmardexas.sandbox.lifetime.tests=true` to include the idle lifetime test.
It leaves a v2 runner idle for 310 seconds, checks that the same generation
can process a command, then verifies explicit restart and shutdown.

`PlatformSandboxTest` exercises the installed v1/v2 runner; its Windows cases also
check private host-file denial, denied loopback access to a listening host socket,
temporary profile creation and cleanup after thread exhaustion
and rejection of user-owned policy files.
The v2 tools/services and legacy binary migration tests use the same OS selector.
The checklist reference exercises actual UI actions in the selected sandbox.
Linux-specific namespace/cgroup exhaustion tests remain Linux-specific.
The [platform acceptance workflow](../.github/workflows/plugin-platform-acceptance.yml)
runs on pushes to `main` / `feature/java-plugin-api` / `feature/plugin-enhancement-v2-publication` and can also be started manually. It
collects these Windows integration results and the FAT-JAR probe. A configured
workflow is not an executed acceptance result.

For FAT-JAR/linked distribution probes, use `packaging/verify-plugin-runner.py`
with the shipped Java runtime and require both v1 and v2 markers. Inside Flatpak,
place generated probe files in persistent home storage (`TMPDIR`), not its private
`/tmp`. The release workflow installs its freshly built user bundle and runs:

```sh
python3 packaging/verify-plugin-runner.py --java /app/opt/mardexas/lib/runtime/bin/java \
  --javac "$JAVA_HOME/bin/javac" --runner-dir dist/linux/Mardexas/lib/plugin-runner \
  --flatpak-app io.github.rainerga.Mardexas
```

This mode uses persistent app-home probe files without adding filesystem or bus
grants to `flatpak run`. Test the installed application, not only a build sandbox; the Flatpak
host-spawn permission must be effective. Native acceptance additionally uses
`verify-native-plugin-runner.py` against the actual companion installation. Its
`--installation` mode builds a small native broker beside a companion directory;
`--executable` retains the application-distribution check. Neither mode establishes
JavaFX GUI acceptance on its own.

Collect v1/v2 compatibility, adversarial sandbox, demo and five-group/four-mode
performance results on each target platform. A Linux cross-compile does not
establish Windows enforcement. Host-transport unit tests do not establish Flatpak
portal behavior. A small native broker probe verifies companion discovery and
plugin execution, not JavaFX Native Image GUI packaging.

An independent security review must examine the native supervisors and guards,
LPAC/token and filesystem/registry grants, Windows ACL/policy trust, job inheritance
and termination races, Flatpak host-path translation and portal privileges,
protocol/capability revocation, HTTP deadlines/redirects/DNS trust and peer-service
cycle/depth budgets. Record reviewer independence, exact source revision/hashes,
platform/build versions, findings, fixes and retests. Automated checks and the
implementer's own tests do not substitute for that review. Do not mark the AP-6
release acceptance complete without this evidence.

## Deutsch

`SandboxLaunchers.fromInstallation(workDirectory)` wählt das installierte
Betriebssystem-Backend für Desktop, Demo und v1-/v2-Distributionsprobe. Fehlende
Guards, Betriebssystemdienste oder unterstützte Plattformen verhindern die
Aktivierung; es gibt keinen gewöhnlichen JVM-Ersatzstart. Die Backends sind
experimentell. Implementierung und Kompilierung ersetzen weder Zielplattform-
Abnahme noch unabhängiges Sicherheitsreview.

### Linux und Flatpak

Linux verwendet weiterhin je Plugin eine systemd-Benutzereinheit mit cgroup v2:
512 MiB Speicher, kein Swap, 64 Tasks, 20 % eines Prozessors, geringe CPU-Gewichtung/
Hintergrundpriorität und Beendigung der gesamten Gruppe. Die Einheit läuft
zeitlich unbegrenzt (`RuntimeMaxSec=infinity`).
Beim Stopp lässt systemd zwei Sekunden für das Beenden, bevor es die
Terminierung erzwingt. Der Broker prüft vor dem Aufräumen, ob die
Prozessgruppe leer ist.
Bubblewrap stellt ausgewählte JRE-/Runner-/Paketdateien nur lesbar sowie 8 MiB
flüchtigen Speicher bereit. Der native Guard installiert vor Plugin-Classloading
seccomp auf allen JVM-Threads. Sockets, Kindprozesse, Namespace- und
Scheduleränderungen bleiben gesperrt.

Innerhalb Flatpaks startet der vertrauenswürdige Editor über
`flatpak-spawn --host --watch-bus` dieselbe verpflichtende Sandbox auf dem Host.
Dies ist eine hostvermittelte Plugin-Sandbox; `flatpak-spawn --sandbox` allein
stellt die benötigten individuellen Ressourcen-cgroups nicht her. Das Manifest
gibt deshalb dem Editor die Host-Spawn-Schnittstelle `org.freedesktop.Flatpak`
und Lesezugriff auf `/etc/mardexas` frei. Diese Editor-Berechtigung ist kein
Plugin-Recht. Ohne administrativ erlaubte Host-Brücke bleiben Plugins deaktiviert.
Die zentrale Richtlinie muss auf dem Host geprüft werden. Ein fehlender oder
verborgener Mount im Container kann ihr Fehlen nicht belegen. Persönliche
Vertrauensverwaltung erfordert sicher festgestelltes Fehlen der Richtlinie auf dem Host.

`/.flatpak-info` liefert die Deployment-Pfade für `/app` und `/usr`. Arbeitsdateien
müssen im persistenten Benutzerverzeichnis unter demselben Hostpfad liegen,
normalerweise im privaten `.var/app`-Verzeichnis. Containerprivates `/tmp`,
Buspfade und fremde Mountpfade werden abgewiesen. Start, Zustand und Stopp laufen
über denselben Hosttransport. systemd und Bubblewrap müssen auf dem Host vorhanden
sein; das Editorpaket installiert sie dort nicht. Das Plugin erbt weder Portal,
Hostbus, Anzeige, Home-Verzeichnis noch Editor-Umgebung. Verlust der Portal-
Verbindung beendet den überwachten Hostbefehl; reguläres Schließen stoppt zusätzlich
die Einheit und bestätigt eine leere cgroup.

### Windows

Das Windows-Maven-Profil baut Supervisor-EXE und JNI-DLL mit installiertem Visual
Studio C++ und Windows-JDK-25-Headern. Das Skript findet vorhandene Buildwerkzeuge,
lädt aber keine herunter. Beide Artefakte liegen im Runtime-JAR. FAT-JAR und
verknüpfte Installation verwenden ihre eigenen SDK-/Runtime-/Gson-Dateien; Native
Image verwendet seine feste Begleitlaufzeit ohne `PATH`-Suche.

Der Supervisor registriert für jedes zufällig benannte Runner-Verzeichnis ein
temporäres AppContainer-Profil und verwendet LPAC ohne `ALL APPLICATION PACKAGES`.
Windows benötigt für die Aktivierung des JVM-Manifests über den Registry-Schlüssel
SideBySide die Berechtigung `registryRead`. Sie gestattet auch das Lesen weiterer
Schlüssel, deren Windows-ACLs diesen Zugriff erlauben. Eine Netzwerkberechtigung
wird nicht erteilt. Der Supervisor schützt das Profilverzeichnis und die privaten
JRE-, Runner- und Paketkopien mit expliziten DACLs. Er entfernt das Profil beim
Beenden des Jobs. Die neue AppContainer-SID erhält nur Lese- und Ausführungsrechte.
SYSTEM und Hostbenutzer behalten die Kontrolle.
OWNER RIGHTS begrenzt implizite Eigentümerrechte. Installations-ACLs werden nicht
erweitert; Reparse-Points werden abgewiesen. Vom Betriebssystem für LPAC freigegebene
Systembibliotheken und Registrydaten bleiben davon getrennte Windows-Ressourcen.

Java startet suspendiert. Vor der ersten Anweisung werden Token und Job-Zuordnung
geprüft. Der Job begrenzt auf einen Prozess, 512 MiB Prozess-/Jobspeicher,
Idle-Priorität, einen Prozessor, harten CPU-Anteil und vollständige Job-UI-Sperren;
Kill-on-close ist gesetzt, Breakaway nicht erlaubt. Der CPU-Anteil wird durch die
Systemprozessorzahl geteilt, um insgesamt höchstens 20 % eines Prozessors zuzulassen.
Der Supervisor überwacht die Prozesse ohne Laufzeitbegrenzung und beendet den Job bei mehr
als 64 beobachteten Threads. Dies ist eine Prüfung alle 100 ms, keine atomare
Kernel-Grenze beim Erzeugen eines Threads wie unter Linux. Der JNI-Guard prüft
LPAC, die einzige zugelassene Berechtigung und die Joblimits vor dem Laden des Plugins erneut.
Ein beschreibbares temporäres Verzeichnis wird nicht freigegeben.

Nur die drei Standard-Pipehandles gehen an das Kind; der Jobhandle bleibt beim
Supervisor. Brokerende, Supervisorende, Timeout und reguläres Schließen beenden
den Job. Ein gesonderter Stoppprozess bestätigt null aktive Jobprozesse, wartet
auf das Ende des Supervisors und entfernt ein eventuell verbliebenes Profil.
Erst danach gibt der Broker den Sandboxplatz frei und entfernt die private Kopie.
Eine unbestätigte Bereinigung ist ein Fehler.

Die zentrale Desktop-Richtlinie liegt unter `Mardexas\plugins\policy.json` im
systemweiten Programmverzeichnis. Der native Leser ermittelt dieses Verzeichnis
über die Windows-Known-Folder-API und verweigert Reparse-Points,
nichtkanonische/entfernte Pfade, nichtadministrative Eigentümer und wirksame
Schreib-/Lösch-/ACL-Rechte unzuverlässiger Principals. SYSTEM, Administratoren und
TrustedInstaller sind für diese Prüfung als Administratoren anerkannt. Eine
benutzereigene Datei am zentralen Richtlinienpfad ist ungültig und sperrt die
Plugin-Nutzung. Die persönliche Vertrauensverwaltung im Benutzerprofil setzt
sicher festgestelltes Fehlen der zentralen Richtlinie voraus. Eingebettete Hosts
können weiterhin ausdrücklich eigene geschützte Richtlinienquellen verwenden.
Beide Desktop-Vertrauensmodi beschreibt [PLUGIN_ADMIN.md](PLUGIN_ADMIN.md).

### Abnahme und unabhängiges Review

Das obige Maven-Kommando prüft mit einem Fork SDK, Runtime, Editor und Demos unter
JDK 25; Ressourcen vorher prüfen und keine weiteren Maven-/Validierungsläufe
parallel starten. Die bestehenden GUI-Speicher-/CPU-/Cachegrenzen bleiben gültig.
Mit `-Dmardexas.sandbox.lifetime.tests=true` wartet der zusätzliche Langzeittest
310 Sekunden ohne Aktivität. Er prüft, dass dieselbe v2-Prozessgeneration noch
einen Befehl ausführt, und testet anschließend Neustart und Beendigung.

`PlatformSandboxTest` prüft den installierten v1-/v2-Runner und unter Windows
zusätzlich Hostdatei-/Loopbacksperre gegen einen lauschenden Hostsocket,
Anlage und Bereinigung des temporären Profils bei Threadüberlast
und Ablehnung benutzereigener Policies.
Die v2-Werkzeug-/Dienst-, Binärmigrations- und Referenzdemotests verwenden ebenfalls
die Plattformauswahl. Linux-spezifische Erschöpfungsprüfungen bleiben Linux vorbehalten.

Distributionsproben benötigen beide Erfolgsmarker. In Flatpak `TMPDIR` auf
persistenten Homespeicher setzen und eine installierte Anwendung mit wirksamer
Host-Spawn-Berechtigung prüfen. Der Release-Workflow installiert sein gerade
gebautes Benutzer-Bundle und verwendet die obige `--flatpak-app`-Probe. Diese
legt Arbeitsdateien im persistenten App-Home an und ergänzt beim Start keine
Dateisystem-/Busrechte. Für Native Image zusätzlich die echte
Begleitinstallation mit `verify-native-plugin-runner.py` prüfen. Ein kleiner
nativer Brokernachweis ersetzt keine JavaFX-Native-Image-GUI-Paketabnahme.

Kompatibilität, adversariale Sandbox-/Demotests und vollständige Performance-Reihe
müssen auf jeder Zielplattform nachgewiesen werden. Cross-Kompilierung belegt keine
Windows-Isolation, Transport-Unittests kein Flatpak-Portalverhalten. Das unabhängige
Review muss native Guards/Supervisoren, LPAC-/Datei-/Registryrechte, Policy-ACLs,
Jobvererbung/Stopprennen, Flatpak-Pfadübersetzung/Portalrechte, Protokoll und Widerruf,
HTTP-Fristen/Weiterleitungen/DNS-Vertrauen sowie IPC-Zyklen-/Tiefenbudgets untersuchen.
Unabhängigkeit, genauer Quellstand/Hashes, Plattform-/Buildversionen, Befunde,
Korrekturen und Nachtests dokumentieren. Eigene Tests oder automatische Analysen
ersetzen diesen Nachweis nicht; ohne ihn ist die AP-6-Releaseabnahme offen.

Der [Plattform-Abnahme-Workflow](../.github/workflows/plugin-platform-acceptance.yml)
startet bei Pushes auf `main` / `feature/java-plugin-api` / `feature/plugin-enhancement-v2-publication` sowie auf manuellen Aufruf und
sammelt Windows-Integrationsprüfungen und die FAT-JAR-Probe. Ein vorbereiteter
Workflow ist noch kein Abnahmenachweis. Die Native-Probe unterstützt zusätzlich
`--installation` für einen tatsächlichen kleinen Native-Broker neben einem
Java-Begleitverzeichnis; `--executable` prüft weiterhin eine vorhandene
Anwendungsdistribution. Beide Varianten ersetzen keine JavaFX-GUI-Abnahme.

## Platform specifications / Plattformspezifikationen

- [Microsoft: Launch an AppContainer](https://learn.microsoft.com/en-us/windows/win32/secauthz/implementing-an-appcontainer)
- [Microsoft: Job Objects](https://learn.microsoft.com/en-us/windows/win32/procthread/job-objects)
- [Flatpak command and instance metadata reference](https://docs.flatpak.org/en/latest/flatpak-command-reference.html)
