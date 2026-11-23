# Editor consolidation — 23 November 2026

Baseline: `30de374e97e574b6803021a6ef99255c377ef486` plus the source changes in this delivery. The build receipt describes actual working-tree inputs; it does not claim the baseline commit already contains them.

## Verified changes

Automatic Java completion independently of AI, local/scope and type-derived variable names; diagnostic hover and raw/unchecked warning underlines; safe adjacent-statement Inline Variable; ambiguity selection for Organize Imports; semantic movement of enclosing methods, enums and other eligible declarations. Existing safe refusal rules remain applicable.

## Validation

| Check | Result |
| --- | --- |
| `./mvnw -B -ntp install` | PASS: 996 tests, 142 suites, 0 failures/errors, 2 skipped |
| JDK 17 follow-up (`jdk17-followup.json`) | PASS: both skipped tests executed with real Corretto 17; not additional distinct tests |
| DiagnosticHoverSmoke | PASS: real Swing tooltip, diagnostic text, Monokai readability |
| AutomaticCompletionSmoke | PASS three consecutive runs after driver foreground fix: members/prefix, locals, names, Enter/Tab, Undo, dismissal, disabled automatic/manual completion |
| OrganizeImportsSmoke | PASS: ambiguity chooser, keyboard confirmation, preview, Apply and Undo |
| CodeBlockMovementSmoke | PASS: semantic declaration movement, comments/caret/Undo |
| LiveTemplatePrecedenceSmoke | PASS: four profiles, template precedence over fixture ghost completion |
| QuickFixPopupSmoke | PASS: contextual popup and keyboard/focus behavior |
| Packaged AutomaticCompletionSmoke | PASS: package's own runtime and JAR |
| macOS packaging | PASS: build receipt, ad-hoc signature and package receipt verification |

Commands and exit codes: `reactor.json`, `jdk17-followup.json`, `native/results.json` (initial controls), `native/final-results.json`. Full reactor log retained as deterministic gzip. Other logs and package/build receipts are adjacent. Native GUI execution requires an unlocked macOS session; these are injected Swing events, not physical keyboard/IME/VoiceOver qualification.

JAR SHA-256: `eed41adaeef8082490ec5c9666745f3e9b8b5c6d9056636167103558410aa682`.

Package: `target/editor-consolidation-2026-11-23/TurboJ.app`. Start with:

```sh
open target/editor-consolidation-2026-11-23/TurboJ.app
```

To reproduce the package from the identified built JAR:

```sh
TURBOJ_SKIP_BUILD=1 ./scripts/package-macos.sh app target/editor-consolidation-2026-11-23
```

Choose a fresh destination if it already exists. This is a local ad-hoc signed build, not a notarized distribution.

## Failed controls and correction

Initial AutomaticCompletionSmoke attempts intermittently failed at different proposal assertions. The diagnostic attempt recorded `focus=false`, `result=null`, no completion sample: the worker response correctly refused to show a popup for an unfocused editor. Preserve those controls under `native/controls` and the original native result files.

The new test now uses existing NativeWindowTestSupport foreground recovery and checks the owned window before key dispatch, matching other macOS native harnesses. It does not assign component focus, select proposals, reissue completion requests or alter production behavior to pass the test. Three consecutive final runs and a packaged-runtime run passed. Earlier failures without focus diagnostics do not individually prove the same cause.

## Worktree boundaries

`working-tree-classification.json` lists 13 preexisting local files excluded from this delivery and 64 missing historical Cherry artifacts. Their deletions are excluded from staging. Their original bytes remain in Git, with recorded hashes; no evidence was recreated. Personal examples and legacy harnesses remain untouched.

## Scope and delivery

Physical keyboard layouts, IME and VoiceOver remain postponed. Live paid-cloud inference was not exercised. No website deployment, unrelated example edits or production publication is part of this consolidation. Source commit `263e53fa2f26dd47c14c477d1df46a3f2ce952fd` pushed to `origin/main`. Hosted source run: [45141890637](https://github.com/turboj-dev/turboj/actions/runs/45141890637). Later documentation-only pushes may supersede that run through workflow concurrency; consult the run tied to the final delivery SHA. Remote results are not inferred from local checks. JDK17 and package command logs are retained as `jdk17-followup-output.txt` and `package-output.txt`.

## Hosted-CI correction: generated reference freshness

The initial hosted website build rejected a stale keyboard-source manifest after MenuLayout changed. Regenerated with real `KeyboardRegistryAudit docs`: 312 commands, 29 aliases, no callback-less bindings. Generated command tables were unchanged; only source/artifact hashes changed. No shortcut definitions or PDFs needed modification. Local Node 26 production build and all 53 website tests PASS; hosted CI uses Node 22. See `ci-initial-website-failure.txt`, `keyboard-registry.txt`, `website-build.txt`, `website-tests.txt`. No deployment performed.
