# Running simul continuously

How to run simul every night and on feature branches, what the runner needs, and how to read what comes out.

The workflow file belongs to **your app's repository**. simul provides the commands; this page is the order to
assemble them in.

- [The nightly run](#the-nightly-run)
- [A feature branch](#a-feature-branch)
- [Trying out one scenario](#trying-out-one-scenario)
- [What the runner needs](#what-the-runner-needs)
- [Several devices](#several-devices)
- [Real devices](#real-devices)
- [Reading the report](#reading-the-report)

## The nightly run

The nightly run is one command:

```bash
simul report
```

It records every scenario again with the model (the product is the traces), then replays those traces without the
model while recording the screen (which is why it is fast), and writes the HTML report to
`.simul/reports/<stamp>/`. That directory is the artifact: `index.html`, `record.json`, `record/`, `run.json` and a
directory per scenario.

A scenario whose recording failed — the agent could not do it on today's build, or the model endpoint returned an
error — is reported as **failed** even when its committed trace still replays. Its page shows the recording's own
timeline (the steps that passed, the actions the agent took on the step it stopped on with the screen after each,
the rest skipped) and the recording's video; the replay of the committed trace is folded underneath.

`simul report` exits `1` when anything failed and still writes the report, so let the step continue
(`continue-on-error: true` on GitHub Actions) and gate afterwards:

```bash
simul report                                   # record → replay → .simul/reports/<stamp>/
V=$(ls -d .simul/reports/[0-9]*/ | sort | tail -1)

# a summary for $GITHUB_STEP_SUMMARY or the body of the trace pull request
simul report $V/record.json $V/run.json --title "simul nightly $(date +%F)" --link "Run=$RUN_URL" --format md --out $V/report.md

# for test reporters
simul report $V/record.json $V/run.json --format junit --out $V/junit.xml

# the gate: a regression, a flaky trace or a crash exits 1
simul report $V/record.json $V/run.json --check >/dev/null
```

`--format slack` writes Slack message blocks from the same two files.

The recording rewrites the traces (under `.simul/traces/`, and under `src/simulTest/traces/` of a module that has
its own scenarios). Have the workflow open those as a pull request, with
`report.md` as its body: a person reads the diff and merges it. A trace that changed is a scenario whose path
through the app changed.

## A feature branch

To check only the scenarios a branch changed, on that branch's build, give `simul report` trace files:

```bash
simul report auth/login.trace.json "Edit profile/save@member.trace.json"
```

Nothing is recorded and no model is called (the one exception: a scenario with a `setup: ensure` block has its
starting state looked at by the model). The traces are replayed as committed and the same report structure is
written to `.simul/reports/<stamp>/`, without `record.json` and `record/`. The last line printed is the path of
`index.html`. One trace is one run; `<name>@<state>.trace.json` is that state only. A trace is named as git lists
it (`.simul/traces/auth/login.trace.json`) or by its path under its `traces/` (`auth/login.trace.json`).

Which traces differ from the base branch is the workflow's to decide:

```bash
git -c core.quotePath=false diff --name-only --no-renames --diff-filter=AM origin/main...HEAD -- '*.trace.json'
```

- Three dots: traces that changed on the base branch after the branch point must not be included, so check out
  deep enough for the merge base to be visible.
- `core.quotePath=false`: without it, non-ASCII directory names are printed escaped and simul does not find the
  files. Read the output one path per line; do not split it on spaces.

The verdict and the Slack blocks come from `simul report <stamp>/run.json --format md|slack [--check]`.

## Where the traces are

`.simul/scenarios/<screen>/<name>.md` has its trace at `.simul/traces/<screen>/<name>.trace.json`: the scenarios are
read and reviewed by people, the traces are rewritten by every recording, and the two are kept apart. They are in
two trees, so a scenario that is renamed or moved takes its trace along only if the trace is moved too;
`simul list` names the traces left with no scenario at their path.

The traces are committed. If the repository's `.gitignore` has a bare `traces/` line for something else, it hides
these too: check with `git check-ignore -v .simul/traces/x.trace.json`, and add `!**/.simul/traces/` (and
`!**/src/simulTest/traces/`, for the modules') under it.

Until December 2026 a trace sat next to its scenario. A project laid out that way keeps working as it is: simul
reads the traces where they are and records new ones beside them. To move, move them all in one commit, and change
the two paths above in the workflow with it:

```bash
cd .simul && find scenarios -name '*.trace.json' | while IFS= read -r f; do d="traces/${f#scenarios/}"; mkdir -p "$(dirname "$d")"; git mv "$f" "$d"; done
```

A branch cut before the move may bring a trace in beside its scenario afterwards. It is read there, and the next
recording of that scenario puts it under `traces/`.

## Scenarios beside the code

A screen's directory may be under `src/simulTest/` of a Gradle module instead of `.simul/scenarios/`:

```
.simul/config.yaml
.simul/scenarios/Settings/…                                       a screen no module owns
.simul/traces/Settings/…                                          and its traces
feature/profile/src/simulTest/Profile/_entry.md
feature/profile/src/simulTest/Profile/Home/header.md
feature/profile/src/simulTest/traces/Profile/Home/header.trace.json   the module's traces, by screen
```

simul looks for `src/simulTest/` in the directories under the repository's root (not in hidden directories or
`build/`, and not deeper than four levels) and reads what it finds with `.simul/scenarios/` as one tree. A scenario
is still called by its path from the screen (`Profile/Home/header.md`) in a run's arguments, the summaries and the
report. A screen is in one place with everything under it: the same top directory in two trees stops the run with
both named.

The traces of a module's scenarios are in the module: `src/simulTest/traces/`, at the scenario's path. They are
committed there — `build/` is for what a run leaves, and a trace is what a replay reads. `traces` at the top of a
module's tree is that directory and never a screen. Moving a screen into a module, or from one module to another,
moves two directories: the screen's, and the one of the same path under `traces/`. A trace still under
`.simul/traces/` is read from there, and the next recording of its scenario writes it in the module; a workflow that
commits what a recording wrote, or picks the traces a branch changed, has to look in both (`'*.trace.json'`).

## As a JUnit engine

simul is also a JUnit Platform test engine, `simul`: each scenario is a test, replayed from its committed trace as
`simul report <trace>…` replays it — nothing is recorded — and the same report is written. A scenario that fails is
a failed test with the step it stopped at; one with no trace, or whose way in failed, is skipped. It runs on the
devices attached, with `adb` and `android` on the `PATH` of the build. Writing and recording a scenario stay the
CLI's (`simul run … --mode both`): keep the two at the same version.

The engine is in the same artifact as the CLI and is not on a public repository yet. Publish it to the local Maven
repository from a checkout of simul, and let the app's build look there for it — and only for it:

```bash
./gradlew publishToMavenLocal        # ~/.m2/repository/com/song/simul/
```

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { mavenLocal() }
            filter { includeGroup("com.song") }
        }
        // google(), mavenCentral(), …
    }
}
```

Under the Android Gradle plugin it is the engine of a test suite whose directory is the module's `src/simulTest/`
(needs `android.experimental.testSuiteSupport=true`; seen working with AGP 9.5.0):

```kotlin
android {
    testOptions {
        customSuites {
            create("simulTest") {
                targetVariants += listOf("debug")
                assets {}
                useJunitEngine {
                    includeEngines += listOf("simul")
                    enginesDependencies.add("com.song:simul:0.4.0")
                    enginesDependencies.add("org.junit.platform:junit-platform-launcher:1.13.3")
                }
                targets { create("default") }
            }
        }
    }
}
```

`./gradlew :feature:profile:testDebugSimulTestDefaultTestSuite` then replays that module's scenarios. The app under
test is still the `app` of `.simul/config.yaml`, installed beforehand: the suite of a library module does not build
or install it.

The suite's report is an output of that build: `feature/profile/build/reports/simul/<task>/index.html`, beside what
Gradle reports of the same task under `build/reports/tests/`. The next run replaces it, and `clean` removes it. The
traces it replays are not an output: they are recorded and committed, in the module's `src/simulTest/traces/`.

In any Gradle build (9.4 or newer) a `Test` task can hand it a directory of scenarios:

```kotlin
dependencies {
    testRuntimeOnly("com.song:simul:0.4.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.3")
}
tasks.test {
    useJUnitPlatform { includeEngines("simul") }
    testDefinitionDirs.from(rootDir.resolve(".simul/scenarios"))   // or a module's src/simulTest, or one screen's directory
}
```

A launcher that selects neither a directory nor a file points it with the configuration parameter `simul.scenarios`.
Pointed at nothing, the engine has no tests. Run this way the report is written under `.simul/reports/<stamp>/`, as
the CLI writes it.

## Trying out one scenario

Before a newly written scenario joins the nightly run:

```bash
simul report auth/login.md
```

records and replays that file only, and prints the path of the scenario's own page
(`.simul/reports/<stamp>/auth/login.html`; one per state when the scenario declares `states:`). That page, with the
`replay.mp4` and the step screenshots beside it, is the feedback to give whoever asked for the scenario.

The argument decides what happens: a `.md` is recorded first, a `.trace.json` is only replayed. They cannot be mixed.

## What the runner needs

A self-hosted runner: hosted runners have neither an emulator with hardware acceleration nor your model.

- On the `PATH`: `simul` (this repository's `./gradlew installDist` and `scripts/simul`), `adb`, `emulator`, the
  Android CLI (`android`), and optionally `ffprobe`/`ffmpeg` (used to align the video with the steps and to join the
  180-second segments the screen recorder produces).
- **The emulator** is cold-booted each time and its snapshot is not saved, so that drift in the device does not
  show up as a regression in the app.
- **The network is the runner's job.** Before each scenario simul checks that the device reaches the internet,
  turns airplane mode off if it is on, and toggles it once if the device still has no connection. A device that
  stays offline is dropped from the run and its scenarios go to another device; with a single device the remaining
  scenarios are reported as `not run — device has no network`. A scenario about the offline screen says
  `setup.device.network: off`.
- **The screen, settings and language are pinned by config**, so the AVD's resolution, settings and system language
  do not matter: `display:` forces the screen size, `device.settings` the emulator settings (credential provider,
  autofill, …) and `device.locale` the app's language, for the duration of the run. One exception: a scenario that
  relies on data in a Google account (a "saved passwords" sheet) needs that data in the AVD image.
- **A debug build of the app** installed on each device. WebView content is only readable in a debuggable build,
  and account snapshots are restored with `run-as`.
- **A model** at `llm.url`. For a hosted endpoint put `llm.apiKey: ${VAR}` in config.yaml and the key in the
  runner's secrets.
- **`reportFullyDrawn()`** in the app: the activity a launch or a deeplink arrives at should call it on its first
  frame (for example from `doOnPreDraw` in `onCreate`, or Compose's `ReportDrawn`). simul waits for that signal
  before the first step, so it does not start reading a splash screen or an interstitial. Only the first call per
  launch counts. Without the signal simul waits 15 seconds, prints a warning and goes on.
- **Account snapshots** (`.simul/states/*.tar`) are not committed — they hold a signed-in account. Keep them in a
  directory on the runner and copy them in after checkout.
- When the run is over: `adb emu kill`, and upload `.simul/reports/<stamp>/` whole.

## Several devices

simul runs on as many devices as are attached; there is no option for it.

When several devices are online, a replay is spread over every one that **has the app under test installed**
(config `app:`). An emulator that is up on the same host for another app is left alone: installing the build is
what makes a device part of the run. With one device, or with `ANDROID_SERIAL` set, everything runs on that device.

Recording is spread the same way. Then one model request per device is in flight at a time, so the endpoint must
allow **at least as many concurrent requests as there are devices**; simul does not queue them.

The order: every screen's way in (`_entry.md`) first, then screen by screen. The scenarios of one screen run in
turn on one device, because they change the same data of the same account.

To start the same AVD several times: `emulator -read-only -port 5554` (5556, 5558, …), and install the app on each
(`adb -s <serial> install`). Devices share the host's CPU, so the gain stops where the host does: on an 8-core
2019 Mac Pro, four emulators with `-gpu host` were about 2.2–2.8× faster than one, and `swiftshader` saturated at
three.

## Real devices

Mark the device **once**:

```bash
adb shell settings put global simul_device 1
```

Only a device with this mark is treated like an emulator: `display:` and `device.settings` are applied to it and
it is included when there are several. A phone without the mark is someone's phone, and simul changes neither its
screen nor its settings.

Set up by hand when you put the device in place: USB debugging "always allow", screen lock "none" (a PIN or pattern
cannot be opened over adb; simul only wakes the screen), automatic system updates off, charging limited to 80%,
as few accounts and apps as possible. Pool only devices of the same model.

## Reading the report

The report has three layers.

**`index.html` — the checklist.** The verdict; what needs attention (for each failure: screen › scenario › section,
the step it stopped on and why, the screen at that moment); and the whole run folded to one line per **screen**.
A screen is a scenario group directory. Opening a screen's line shows its scenarios and what each one **checks**,
as sentences. A check is one `##` section of a scenario, or the scenario itself when it has no sections — the unit
that pass and fail are counted in.

**`<screen>/_screen.html` — the screen's specification.** The screen right after entry (a frame cut from a
recording, when ffmpeg is installed), the ways in, what other screens changed and this screen showed
(**Change checks**), and the screen's scenarios one line each, opening to their prose, their checks and their steps.

**`<screen>/<name>.html` — a scenario.** Its steps beside the video. Clicking a step plays it; a step that only
looked at the screen stops on the frame it read, with what it was held by outlined.

A report of one scenario, of a feature branch or of the nightly run has the same structure; only the number of
screens in it differs.

The report's own words are English, or Korean with `report: lang: ko` in config.yaml. Scenario names, prose and
steps are shown as written.

How screens relate — a screen's way in (`_entry.md`), mentions of another screen (`@Screen`), a change on one
screen checked on another (`shows:` blocks), a screen's parts and tabs (`_screen.md`), and one screen behaving in
several modes — is written in the scenarios and described in the
[authoring guide](../src/main/resources/simul/SKILL.md). The report follows that structure: parts down the page in
the order they are drawn, tabs as tabs, screens opened from a screen as cards with pages of their own, and the tree
of screens in the list on the left.
