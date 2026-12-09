# TurboJ

<img src="branding/turboj-icon.svg" alt="TurboJ icon: a cyan T and a yellow J on blue" width="96">

A small, keyboard-first Java 25 desktop editor for macOS. DOS blue, a source buffer, real compiler diagnostics and one command to run. Swing/Java2D, no browser shell or telemetry.

**Official website: [turboj.dev](https://turboj.dev)**

![TurboJ running Hello World in its native Swing interface](docs/images/turboj-classic.png)

## Run

```sh
./mvnw package
./turboj
./turboj examples/Hello.java
```

Development requires **JDK 25**; Maven Wrapper downloads pinned Maven/dependencies on the first build into `.cache/`. The packaged desktop includes its runtime and compiler.

The initial buffer is a working Hello World. New installations use the TurboJ macOS keymap, Turbo C's grammar on the Mac ([study](docs/keymap-turboj-macos.md)): **Cmd+Enter** completes, imports or runs, **Cmd+R / Ctrl+F9** runs, **Cmd+B / F9** makes, **Cmd+U** tests, and **Shift+Cmd+A** finds an action. Options → Keymap selects or customizes TurboJ, Eclipse, IntelliJ or VS Code bindings independently from the visual theme. Menus show the active shortcuts, and Help → Print Keyboard Cheat Sheet prints all commands on four A4 pages (two sheets, double-sided).

Launching without a file opens workspace selection unless a default workspace was remembered. **File → New** creates Java or Maven projects and Java classes. In the Eclipse profile, **Cmd+1** offers contextual Quick Fixes and Quick Assists: create an unresolved class or method, generate a JUnit test from its class, and continue editing generated code with Tab. Run recognizes test classes; from a supporting class without a main, Eclipse Run can repeat the previous JUnit launch in the same project/module. See the [interaction contract](docs/quick-fix-quick-assist.md) and [native keyboard acceptance](docs/first-launch-keyboard-acceptance.md).

[Java live templates](docs/live-templates.md) expand abbreviations such as `sout` with Tab. Built-in definitions and user overrides are available in **Live Templates…**; linked fields use Tab/Shift+Tab, Enter and Escape.

Run works from unsaved buffers. Open Run → Java REPL for expressions and declarations without a main method. For `Scanner(System.in)`, type directly after the program prompt in the output pane and press Enter. The execution timeout pauses while the program waits for stdin. Use Run → Stop to terminate a program.

Select text in the output pane and use **Cmd+C** or **Edit → Copy** to copy it.
Clipboard commands follow the focused text area; arriving output preserves the selection.

[Example projects](examples/README.md) include the same small calculator with and
without Maven, each with two runnable JUnit tests.

Open a Maven folder or `pom.xml`, wait for **Dependencies Resolved**, then use
**Run → Run** and **Test → Run All Tests** directly. New imports download from
Maven Central or user-configured mirrors; explicit offline preferences remain
respected. Run discovers the project's main class and offers a choice if needed.

Options → **Auto Run on Save** and **Auto Test on Save** are independent, off by
default, and remembered. Saving Java source first writes the file, then compiles
the workspace. Only a successful, still-current compilation can launch the
enabled actions. Maven projects must have resolved dependencies and execution
trust. **Auto Test on Changes** remains a separate Test-menu option.

Options → **Show Pressed Shortcuts** briefly displays the executed shortcut in
the editor's bottom-right corner using the current theme's accent. It is off by
default. **Smaller Font / Larger Font** scale the whole interface, including
menus, output and embedded dialogs. Workspace and activity information share one
compact status line at the bottom; details remain available in its tooltip.

## Implemented

- A custom Java2D editor backed by a piece table, incremental line index and immutable snapshots; selection, Unicode/UTF-8, CRLF, clipboard, undo/redo, indentation, search, comments, bracket matching and input-method composition.
- Keyboard menus and command palette, a compact searchable catalog with 100 curated editor themes plus Turbo Classic, Modern Dark and Modern Light, six live previews and an ASCII random-theme drum. Shared native/site JSON palettes, font sizes, save protection for external file changes, atomic writes and recoverable buffers.
- Independent [CommandJ](commandj/README.md) registry, four macOS keymaps, chord shortcuts, conflict-aware customization and a local command palette. Dialogs, previews and auxiliary editor surfaces stay inside the main frame.
- Native [RefactorJ](refactorj/README.md): semantic previews, source-version checks, cross-file edits and workspace undo/redo. The editor and refactoring engine share the same semantic workspace.
- [TurboTest](turbotest/README.md): current-method/class/project JUnit execution, failed-test reruns, theme-colored results and optional automatic testing on changes or saves, using the existing resident worker.
- Native in-process [javafmt](javafmt/README.md): Code → Format Document / Selection, optional Format on Save, versioned minimal edits and one-step undo.
- Optional native AI completion: multiline ghost text, semantic-completion priority, cancellation and insertion-only acceptance. Local Ollama/llama.cpp FIM and opt-in OpenAI Responses adapters; endpoint-bound macOS Keychain credentials. Disabled by default. See [setup and validation boundaries](docs/ai-completion.md).
- Offline JDT semantic assistance: inline ghost text, completion alternatives, declaration navigation, real Javadoc, argument hints and source history. Menus show the selected keymap's bindings. Navigation retains unsaved buffers and undo. Attached JDK/library sources open read-only; see [Java intelligence](docs/java-intelligence.md) for local project classpaths and limits.
- Background JDT Java 25 recovery analysis and in-memory javac compilation, version checks, coalescing and bounded successful-source cache. Diagnostics navigate through **Compile → Go to first error**.
- Persistent independent JVM for Fast Run, fresh class loader per run, Isolated Run, streaming stdout/stderr and stdin, timeout, Stop, crash recovery and bounded output. Java 25 compact sources and instance main methods are supported.
- An integrated remote JShell console with multiline submission, history, completion, selection/statement evaluation, Stop/reset, plus standalone `tj` commands; see [CLI documentation](docs/cli.md).
- Unit/integration tests, desktop smoke harness, JMH and end-to-end benchmarks, and macOS packaging scripts.

Maven projects use the independent [MavenJ library](mavenj/README.md) for effective POMs, dependency resolution, profiles, toolchains and reactor graphs. Fast Compile uses current native module outputs; explicit Maven Build runs the real lifecycle. Gradle import and the debugger remain open. Refactoring eligibility, plugin parity and external-host limitations are documented per operation. Read [limitations](docs/limitations.md) before using it on a larger project. Fast Run executes trusted local code and is **not a sandbox**.

## Verify

Tests launch child JVMs and local JShell/JDI sockets. Restricted execution sandboxes must permit those operations; normal local macOS execution was verified. See the [implementation session report](docs/session-2026-10-23.md).

The [1.0.3 Java intelligence verification report](docs/java-intelligence-release-1.0.3.md) records the 98 automated tests, real-window acceptance checks, packaged-runtime validation and measured semantic latency.

The [1.0.4 theme catalog report](docs/themes-release-1.0.4.md) records the shared 103-theme catalog, vertical browsing, fast random-theme drum, 116 automated Java tests and packaged-runtime validation.

The [1.0.5 AI completion report](docs/ai-release-1.0.5.md) separates automated
protocol tests, native editor checks, real local inference and unverified live
cloud access. AI remains disabled until configured in Options.

The [1.0.9 Maven first-open and clipboard report](docs/maven-open-copy-release-1.0.9.md)
records fresh dependency downloads, project Run/Test and output clipboard checks.

The [1.0.10 interaction report](docs/interaction-release-1.0.10.md) records save
automation, themed test output, shortcut feedback and consistent interface sizing.

The [1.0.8 Maven and ASCII interface report](docs/maven-ascii-release-1.0.8.md)
records native Maven project integration, independent MavenJ artifacts and the
unified terminal-style interface.

The [1.0.7 ecosystem report](docs/ecosystem-release-1.0.7.md) records the native
RefactorJ/CommandJ/TurboTest integration, unified window, theme contrast and
`dev.turboj` namespace migration, with executed tests and measured limits.

```sh
./scripts/test.sh
./scripts/benchmark.sh
./tj doctor
./tj run examples/Hello.java
./tj eval '1 + 2'
```

The desktop smoke harness exercises new buffer → compile → run → edit → run, actual diagnostics, themes, Stop, stdin and typing during compilation. After building:

```sh
SMOKE_OPTIONS="--enable-native-access=ALL-UNNAMED"
for package in api code file parser tree util; do
  SMOKE_OPTIONS="$SMOKE_OPTIONS --add-exports=jdk.compiler/com.sun.tools.javac.$package=ALL-UNNAMED"
done
java $SMOKE_OPTIONS -cp 'app/target/test-classes:app/src/test/resources:app/target/turboj-app.jar' dev.turboj.app.GuiSmoke
java $SMOKE_OPTIONS -cp 'app/target/test-classes:app/src/test/resources:app/target/turboj-app.jar' dev.turboj.app.IntelligenceSmoke
```

Classpath entry points do not inherit the `Add-Exports` of the application JAR's manifest; without these options google-java-format is skipped and formatter checks fail. `scripts/verify-keyboard-effects.sh` uses the same options.

It opens a real window, emits `app/target/gui-smoke.txt` and paints the frame to `app/target/turboj-smoke.png`. This uses synthetic key events; it does not measure the operating system input queue or display scanout.

## Package

```sh
./scripts/package-macos.sh       # dist/TurboJ.app
./scripts/package-macos.sh dmg path/to/new-output-directory
```

Run packaging on the target architecture. The macOS bundle version is `1.0.10` because jpackage requires a positive first component; this remains the `0.1.0-SNAPSHOT` development preview. `TURBOJ_APP_VERSION` may override that bundle label; the bundled `Contents/Resources/build-receipt.json` identifies the actual source inputs, commit/worktree and JAR SHA-256. `TURBOJ_SKIP_BUILD=1` now requires a matching build receipt: run `python3 scripts/build-receipt.py begin`, build, then `python3 scripts/build-receipt.py create`. Packaging refuses a changed JAR or changed production inputs. The adjacent `TurboJ.package-receipt.json` identifies every sealed application file; verify an installed copy with `python3 scripts/build-receipt.py verify-package --package /path/to/TurboJ.app --package-receipt /path/to/TurboJ.package-receipt.json`. The DMG preserves that exact app and includes the receipt. Builds use a local ad-hoc signature, without Developer ID signing or notarization. A bundled `jlink` runtime includes compiler, JShell, desktop and debugger API modules; the worker launches its included `bin/java`.

[Architecture](docs/architecture.md) · [Compiler](docs/compiler.md) · [Performance](docs/performance.md) · [Shortcuts](docs/shortcuts.md) · [Themes](docs/themes.md) · [Worker protocol](worker/docs/protocol.md) · [Licenses](docs/licenses.md)

Planned work: [TODO](TODO.md).

JX applications can use the explicit [development and unsaved-preview commands](docs/jx-development.md).

## Website

The official static website lives in [`website/`](website/README.md), separately from the desktop build. It uses Astro, TypeScript and local assets. Build and browser/accessibility verification instructions are included there. Historical screenshots are preserved. Displayed timings belong to the identified recorded sessions: the original chapters and the separately captured native-command-line finale. They are not guaranteed performance.
