# JX development service

Run → JX Development provides Start, Stop, Preview Unsaved Buffers and Stop
Preview. Start requires Maven execution trust, saves the project and launches
its Maven development goal. A generated contract/web/server project launches
the coordinating root. Stop cancels the owned launch, including a launch still
waiting for project resolution or trust.

Preview explicitly claims the running JX service. Java, JX and CSS buffers are
sent as one versioned snapshot without writing their contents to source files.
Preview diagnostics belong to that snapshot and disappear when its document
versions change. Stop Preview releases the lease and restores current saved
files. Closing the frame cancels its transport and owned development process.
The service bounds requests and expires abandoned ownership leases.

This integration uses JX's shared Java development SDK. It does not add native
Java completion or refactoring inside mixed `.jx` markup, mixed-language syntax
highlighting, or browser debugging to TurboJ. Those capabilities remain open.

## Building this candidate

The SDK is a development candidate, not a publicly published Maven release.
CI checks out the following immutable public JX revision and builds just its
SDK and required parent into TurboJ's Maven cache. To reproduce from the TurboJ
root:

```sh
git clone https://github.com/lmrrcc/jx.git .cache/jx-development-sdk
git -C .cache/jx-development-sdk checkout 0298a7058ff1d53a643accda437b298980b3511a
./.cache/jx-development-sdk/mvnw -f .cache/jx-development-sdk/pom.xml -pl jx-development -am -Dmaven.repo.local=.cache/m2 install
./mvnw package
```

JDK 25 is required. The SDK has no browser runtime dependency. The pin gives CI
an explicit source acquisition boundary until a released artifact is available.

## Verification

`JxPreviewControllerTest` covers immutable snapshots, current diagnostics and
release. Existing Maven controller tests cover execution settings and cancellation.
The keyboard inventory audit verifies every new command is reachable without
reassigning existing shortcuts.

`dev.turboj.app.JxDevelopmentSmoke` opens the actual Swing frame and exercises
trust cancellation and approval, unsaved JX preview, release, coordinator
selection, save-before-launch and Stop both before and after process launch.
Its Maven child is a controlled long-running process; the preview service is
real. JX's own browser suite separately qualifies compilation, React updates and
Spring coordination. The native smoke passed locally on macOS and is included
in the Linux virtual-display CI checks.
