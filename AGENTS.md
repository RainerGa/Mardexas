# Rich Text Area development

Make all library changes exclusively in the standalone `rich-text-area`
repository. This includes source code, tests, documentation, build files and
CI. Create branches and commits there, including fixes prompted by editor tests.

Use the `rich-text-area` submodule here only to build and test Mardexas and
to select a verified, published library commit. Before updating the submodule,
check for local changes. Preserve any existing work and reconcile it in the
standalone repository first. Commit the updated submodule pointer in Mardexas.

# Public documentation and releases

Follow the release documentation rules in [CONTRIBUTING.md](CONTRIBUTING.md).
Public documentation must describe Mardexas / RichMarkDownEditor itself.
Do not include private consumer projects, customer names, workspace context or
their validation results without explicit authorization for public disclosure.
Use generic host applications or this repository's integration demos as examples.
AI functionality and AI services are not part of this editor; do not introduce
them into release notes, including as unrelated testing exclusions.
Before publication, review both language versions, linked reports and documentation
inside release archives for these boundaries.

# Work packages

- Before starting a package, state its functional outcome and acceptance criteria
  briefly. Carry the package through these criteria autonomously; routine
  implementation choices do not require intermediate user confirmation.
- Work in large, coherent packages that complete a functional area across all
  affected layers, including implementation, integration, documentation and
  regression coverage. For plugin work, include the SDK, broker/runtime and editor
  integration together when the capability spans these layers.
- Group related open requirements into a meaningful milestone. Do not treat
  individual methods, files, commands or small subfeatures as separate work
  packages or turn-ending deliverables. Continue through the agreed scope;
  progress reports and a passing partial test batch do not close the work package.
- Choose package boundaries by a usable, reviewable functional result. When a
  larger scope is already authorized, continue with the next coherent package
  without ending the turn merely because an intermediate milestone is complete.
- Validate the coherent package in one relevant test batch, followed by required
  compiler and quality checks. Avoid repeated builds/tests after each small edit.
  Re-run only when changes, failures or unresolved concerns justify it, keeping
  the resource budget below. Use targeted diagnosis when a failure requires it.
- Keep progress updates concise and focused on completed behavior, findings and
  remaining acceptance work. Report completion only against the full agreed
  requirements and collected evidence.
- Plan and report at package level: bundle related implementation steps and
  validation results in one assessment of the functional outcome. Do not send a
  separate update for every file edit, command or successful individual test.
  Package size follows functional coherence, not an arbitrary file count or
  elapsed time; necessary progress updates and failure diagnosis still apply.

# GraalVM Native Image

For Mardexas native desktop builds and startup failures, use the repository
skill [mardexas-graalvm](.agents/skills/mardexas-graalvm/SKILL.md).
The desktop build must pass the normal startup and plugin checks on the target
OS before reporting a verified native package.

# Test resource budget

Use parallel tests when resources permit, within a predictable resource budget:

- Run only one Maven build/test invocation at a time; do not use Maven `-T`.
- GUI tests may use at most two JVM forks concurrently, with a fresh JVM
  per test class and sequential JUnit execution inside each fork. Keep the
  configured limits of 64 MiB initial heap, 768 MiB maximum Java heap,
  128 MiB maximum direct-buffer memory and two JVM-visible processors per GUI
  fork. Do not increase these limits automatically to work around a failing test.
- The two-fork limit applies across all modules and validation processes
  together. Do not scale fork counts with the number of CPU cores or start
  additional test runs from the IDE while a Maven test batch is running.
- Before starting a test batch, check available memory and running validation
  processes. Use two GUI forks only when at least 4 GiB of memory is available
  within the machine/container budget and at least two CPUs are available.
  Otherwise use `-Dtest.forkCount=1`. If available resources cannot be determined,
  use one fork. Include Maven, IDE processes and sandbox child processes in the
  assessment; the test heap budget alone is insufficient.
  Prefer two forks when these conditions are met; use one fork when resource
  pressure requires it. Serial fallback does not remove the resource checks.
- If a run causes sustained swapping, resource exhaustion or an unexpected JVM
  termination, stop owned validation processes and inspect available diagnostics
  before retrying. Reduce concurrency before the next run; do not automatically
  repeat the same workload or increase memory limits.
- Release shown test windows on the FX thread after each test, or after the
  class when tests share a window. Do not rely on process exit for cleanup.
- Give every GUI fork its own JavaFX native-library cache, preferences and
  configuration directory. Never share extracted native libraries across forks.
- Do not run benchmarks, packaging builds or other resource-intensive validation
  (including separate compiler checks) concurrently with tests. Performance
  measurements run serially.
- Prefer one relevant test batch after a coherent change. Repeat or broaden it
  only for new changes, failures or unresolved concerns; stop owned background
  validation processes when the user pauses the work.

These are concurrency and Java-heap budgets, not a hard operating-system limit
on total memory or CPU usage. Allow additional memory for Maven, native JavaFX
allocations, thread stacks and any sandbox processes started by runtime tests.
