# Contributing to Mardexas (RichMarkDownEditor)

Thank you for considering a contribution to Mardexas! This project is
licensed under the GNU General Public License v3.0 (GPL-3.0).

## Getting started

For a complete Linux setup, including the standalone checkout script, project
layout, prerequisites, and IDE checks, see [DEVELOPMENT.md](docs/DEVELOPMENT.md).
Use JDK 25 for verified builds. The portable `RichMarkDownEditor.code-workspace`
opens the project without any machine-specific external source folders.

1. Fork the repository on GitHub.
2. Clone your fork recursively (includes the `rich-text-area` submodule):
   ```sh
   git clone --recurse-submodules https://github.com/<your-fork>/Mardexas.git
   cd Mardexas
   ```
3. Install JDK 25 and Maven.
4. Build and run:
   ```sh
   ./editor/start.sh
   ```
   The launch script builds and runs from `target/standalone` in each module,
   separate from the IDE compiler's `target/classes` and `target/test-classes`.
   Each launch uses a private JavaFX native-library cache under local `/tmp`,
   outside shared checkout filesystems. It is removed after the application
   exits normally or reports a failure; interrupted scripts may leave a cache.
   Direct `mvn javafx:run` uses the user-home cache; override its location with
   `-Dmardexas.javafx.cachedir=/path/on/a/local/filesystem` when needed.
   It skips tests; verify Ribbon interaction in document tabs and the modular
   application launch separately, with a fresh native-library cache and the
   default graphics pipeline. Headless software-rendering tests do not cover
   this platform startup path. Compiler error placeholders such as
   `Unresolved compilation problems` are not a valid build.
5. Run the test suite:
   ```sh
   mvn test
   ```

## Making changes

Briefly define the functional outcome and acceptance criteria before starting a
work package, then carry it through without pausing for routine implementation
decisions.

Work in large, coherent packages that complete a functional area across affected
layers, including implementation, integration, documentation and regression
coverage. Group related requirements into a meaningful milestone rather than
closing work after individual methods, files or small subfeatures. Run one
relevant test batch for the package, followed by required compiler and quality
checks; repeat only for changes, failures or unresolved concerns. Progress updates
and partial test results do not replace completion of the agreed scope. See the
[work package rules](AGENTS.md#work-packages).

Choose package boundaries by a usable, reviewable functional result. When a larger
scope is already authorized, continue with the next coherent package without
ending the turn merely because an intermediate milestone is complete.

Plan and report at package level. Bundle related implementation steps and test
results in an assessment of the functional outcome; avoid separate updates for
every file edit, command or individual test. Choose package size by functional
coherence rather than file counts or elapsed time. Keep necessary progress
updates and failure diagnosis.

For plugin contract changes, follow [API compatibility and migration](docs/PLUGIN_COMPATIBILITY.md).
Preserve the frozen API baseline and run the binary migration test in the isolated
runner; do not regenerate fixtures merely to accept an incompatible change.

Run only one Maven build/test invocation at a time, without Maven `-T`.
Prefer parallel tests when the resource checks below permit them. The two-fork
limit is shared across modules and validation processes; do not scale it with
CPU core count or launch additional IDE test runs during a Maven test batch.
The editor and integration demos run at most two test JVMs concurrently, each
class in a fresh JVM with a 768 MiB maximum Java heap, 128 MiB maximum
direct-buffer memory and two JVM-visible processors. Use two forks only when at
least 4 GiB of memory and two CPUs are available within the machine/container
budget. Otherwise, or when available resources are unknown, pass
`-Dtest.forkCount=1`. Check running validation processes before each batch.
JUnit runs sequentially inside each JVM. Each fork has separate
JavaFX native-library, preferences and configuration directories. Hide test windows
on the FX thread after each test (or class for shared fixtures), so tests
do not accumulate rendering surfaces. Keep benchmarks
and other resource-intensive validation, including separate compiler checks,
separate from test runs. After resource exhaustion or an unexpected JVM exit,
stop owned validation processes, inspect diagnostics and reduce concurrency
before retrying. These settings
do not cap total process memory or enforce an operating-system CPU quota; see
the [test resource budget](docs/DEVELOPMENT.md#ressourcenbudget-für-tests).

1. Create a feature branch from `main`:
   ```sh
   git checkout -b feature/your-feature-name
   ```
2. Make your changes. All Java source files must carry the GPL-3.0 copyright
   header (see existing files for the format).
3. Add or update unit tests in `editor/src/test/java/` as appropriate.
4. Run the full build and test suite:
   ```sh
   mvn clean verify
   ```
   Verification includes SpotBugs for the plugin SDK, runtime and editor; findings
   at medium priority or higher fail the build. Runtime exceptions are restricted
   to documented host-object sharing and fixed sandbox paths.
   Also check IDE diagnostics for main and test sources in every module. Resolve
   compiler errors and warnings in source; Maven success alone does not verify
   Eclipse/VS Code diagnostics. For checkout script changes, run
   `python3 -B -m unittest discover -s scripts -p 'test_*.py'` on Linux.
   Publish submodule commits before updating the parent repository's pointer;
   see the submodule workflow in [DEVELOPMENT.md](docs/DEVELOPMENT.md).
5. Commit with a clear message and push to your fork.
6. Open a pull request against the `main` branch.

## Release documentation

- Release notes describe changes and user benefits of Mardexas / RichMarkDownEditor.
  English and German versions must carry equivalent, project-specific information.
- Private consumer projects, customer names and development-workspace details must
  not appear in public documentation or release archives without explicit permission
  to disclose them. Use generic host examples or the repository's integration demos.
- Report only this project's verification results. Keep downstream application
  acceptance reports in those applications' own repositories.
- AI functionality and AI services are not part of RichMarkDownEditor. Do not add
  claims or unrelated testing disclaimers about them to its release documentation.
- Before publishing, review both language versions, linked validation reports and
  documentation bundled in source/library archives. Verify that every feature and
  test statement belongs to this project and is supported by recorded evidence.

## Code style

- Follow the existing Java code conventions in the project.
- Every `.java` file must start with the GPL-3.0 copyright header block.
- Keep methods small and focused; add Javadoc for public APIs.
- UI code runs on the JavaFX Application Thread; use `Platform.runLater` where
  needed.

## License

By contributing, you agree that your contributions will be licensed under the
GPL-3.0 license, as published in the `LICENSE` file.

## Project website

GitHub Pages publishes the English and German homepages from `docs/index.html`
and `docs/de/index.html`. When publishing a new release, update the version
references and direct download links on both pages using the published asset names.
Check at least one Windows and one Linux link after deployment and keep the
link to the latest release available for all formats and checksums.
