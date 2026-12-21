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
`build/reports/simul/mobile/` of the repository. That directory is the artifact: `index.html`, `record.json`,
`record/`, `run.json` and a directory per scenario. It is an output of the build like any other under `build/`: the
next `simul report` replaces it, and `clean` removes it.

The screens of a TV (`src/simulTestTv/`) have a report of their own, `build/reports/simul/tv/`, with the same files.
The two are written apart and neither knows of the other: each has its own tally, its own `record.json` and
`run.json`, and so its own summary and gate. A report is written for the kind of device that is attached — with no
TV attached there is no `tv/`, and the run says so in a line.

A scenario whose recording failed — the agent could not do it on today's build, or the model endpoint returned an
error — is reported as **failed** even when its committed trace still replays. Its page shows the recording's own
timeline (the steps that passed, the actions the agent took on the step it stopped on with the screen after each,
the rest skipped) and the recording's video; the replay of the committed trace is folded underneath.

`simul report` exits `1` when anything failed and still writes the report, so let the step continue
(`continue-on-error: true` on GitHub Actions) and gate afterwards:

```bash
simul report                                   # record → replay → build/reports/simul/mobile/
V=build/reports/simul/mobile                   # a TV's: build/reports/simul/tv

# a summary for $GITHUB_STEP_SUMMARY or the body of the trace pull request
simul report $V/record.json $V/run.json --title "simul nightly $(date +%F)" --link "Run=$RUN_URL" --format md --out $V/report.md

# for test reporters
simul report $V/record.json $V/run.json --format junit --out $V/junit.xml

# the gate: a regression, a flaky trace, a crash or a screen not restored after a kill exits 1
simul report $V/record.json $V/run.json --check >/dev/null
```

`--format slack` writes Slack message blocks from the same two files.

The recording rewrites the traces (under `src/simulTest/traces/` of every module that has scenarios). Where they are
committed, have the workflow open those as a pull request, with `report.md` as its body: a person reads the diff and
merges it. A trace that changed is a scenario whose path through the app changed. Where they are kept
[out of the code branches](#traces-out-of-the-code-branches) there is no pull request: `traces.after` keeps them.

## A feature branch

To check only the scenarios a branch changed, on that branch's build, give `simul report` trace files:

```bash
simul report auth/login.trace.json "Edit profile/save@member.trace.json"
```

Nothing is recorded and no model is called (the one exception: a scenario with a `setup: ensure` block has its
starting state looked at by the model). The traces are replayed as committed and the same report structure is
written to `build/reports/simul/mobile/` (`…/tv/` for the traces of a TV), without `record.json` and `record/`. The
last line printed for each is the path of its `index.html`. One trace is one run; `<name>@<state>.trace.json` is that state only. A trace is named as git lists
it (`feature/auth/src/simulTest/traces/auth/login.trace.json`) or by its path under its `traces/`
(`auth/login.trace.json`).

Which traces differ from the base branch is the workflow's to decide:

```bash
git -c core.quotePath=false diff --name-only --no-renames --diff-filter=AM origin/main...HEAD -- '*.trace.json'
```

- Three dots: traces that changed on the base branch after the branch point must not be included, so check out
  deep enough for the merge base to be visible.
- `core.quotePath=false`: without it, non-ASCII directory names are printed escaped and simul does not find the
  files. Read the output one path per line; do not split it on spaces.

Where the traces are kept in a trace branch for each code branch (below), the traces a branch recorded are what its
trace branch changed over the base's:

```bash
git fetch -q origin "+refs/heads/simul-traces/*:refs/remotes/origin/simul-traces/*"
git diff -z --name-only --diff-filter=AM "origin/simul-traces/$BASE...origin/simul-traces/$BRANCH" | xargs -0 simul report
```

A trace is named there by its path under `traces.dir` (`app/simulTest/auth/login.trace.json`), and simul takes it
so. A branch that recorded nothing has no trace branch: there is nothing to replay.

The verdict and the Slack blocks come from `simul report build/reports/simul/mobile/run.json --format md|slack [--check]`.

## Where the scenarios and the traces are

A screen's directory is under `src/simulTest/` of the Gradle module that has the screen's code, and what belongs to
no one module is in the app module's. The traces are in the same module, under `src/simulTest/traces/`:

```
.simul/config.yaml
.simul/states/…                                                       the account snapshots
app/src/simulTest/Settings/…                                          what no other module owns
app/src/simulTest/traces/Settings/…                                   and its traces
feature/profile/src/simulTest/Profile/_entry.md
feature/profile/src/simulTest/Profile/Home/header.md
feature/profile/src/simulTest/traces/Profile/Home/header.trace.json   the module's traces, by screen
```

simul looks for `src/simulTest/` in the directories under the repository's root (not in hidden directories or
`build/`, and not deeper than four levels) and reads what it finds as one tree. A scenario is called by its path
from the screen (`Profile/Home/header.md`) in a run's arguments, the summaries and the report, whichever module it
is in. A screen is in one place with everything under it: the same top directory in two modules stops the run with
both named.

An app that also runs on a TV keeps the TV's screens under `src/simulTestTv/` of the same modules, with `src/simulTestTv/traces/` for
their traces. They are found the same way and run only on a TV: with no TV attached `simul report` leaves them out and writes no
report for them, and so with the phone's when no phone is attached. A job that reports both starts an emulator of each kind, and
has two reports to publish and two gates.

`<module>/src/simulTest/<screen>/<name>.md` has its trace at
`<module>/src/simulTest/traces/<screen>/<name>.trace.json`: the scenarios are read and reviewed by people, the traces
are rewritten by every recording, and the two are kept apart. The traces are committed — `build/` is for what a run
leaves, and a trace is what a replay reads. `traces` at the top of a module's tree is that directory and never a
screen. Moving or renaming a screen moves two directories: the screen's, and the one of the same path under
`traces/`; `simul list` names the traces left with no scenario at their path. A workflow that commits what a
recording wrote, or picks the traces a branch changed, takes them wherever they are (`'*.trace.json'`).

If the repository's `.gitignore` has a bare `traces/` line for something else, it hides these too: check with
`git check-ignore -v app/src/simulTest/traces/x.trace.json`, and add `!**/src/simulTest/traces/` under it — unless
hiding them is what you want:

### Traces out of the code branches

A trace is long, nobody reads it, and every recording rewrites it: committed beside the code it fills every pull
request. A repository can keep its traces in one directory outside its source trees, and say by commands of its own
where that directory's contents come from and go to. simul reads and writes the files there and runs the two
commands; it knows nothing of what they do.

```yaml
traces:
  dir: build/simul/traces                  # every module's traces, in one directory
  before: .simul/scripts/traces-pull.sh    # make that directory hold the traces
  after: .simul/scripts/traces-push.sh     # keep what was just recorded into it
```

- **`dir`** — with it the trace of `<module>/src/simulTest/<screen>/<name>.md` is
  `<dir>/<module>/simulTest/<screen>/<name>.trace.json` (`…/simulTestTv/…` for a TV's), and no module has a
  `traces/` of its own. A path from the directory that holds `.simul/`, or an absolute one.
- **`before`** is run once, before anything reads a trace (`simul run`, `simul report`, `simul list`,
  `simul status`, the JUnit engine, the interactive mode).
- **`after`** is run when a recording is over (`--mode llm`, `--mode both`, the recording half of `simul report`),
  with the traces it recorded as arguments, each a path from the directory that holds `.simul/`. A recording that
  kept no trace runs nothing. A replay runs nothing.
- Both are run by `sh` in the directory that holds `.simul/`. What they print is printed after `traces: `. One that
  fails or takes more than three minutes is said as a warning and fails nothing: the run goes on with the traces
  that are there.
- Each of the three stands alone: with no `traces:` the traces are in each module and nothing is run.

[`examples/trace-branches/`](../examples/trace-branches) has a pair of commands to start from. They make `dir` a
checkout — a git worktree — of a trace branch: one for each code branch, in the same repository,
`simul-traces/<branch>`, holding trace files only. The directory *is* the branch, so nothing is copied in or out,
`git -C build/simul/traces status` says what a recording changed, and under `build/` there is nothing to ignore.

- `traces-pull.sh` checks out `simul-traces/<branch checked out>` into the directory, making it from the base
  branch's (`SIMUL_TRACES_BASE`, `main` unless set) the first time. After a `clean` it is checked out again. On a
  feature's trace branch a trace a replay rewrote (its coordinates) is put back first, so the directory goes on
  following origin; recordings not yet kept on the base branch, and a commit whose push failed, are left and said.
- `traces-push.sh` keeps a feature's recordings as **one** commit on top of the base's traces: every recording
  writes that commit over and force-pushes it, so a feature's trace branch never grows. That commit is what the
  feature recorded, and what its workflow replays (above).
- On the base branch it pushes only where `SIMUL_TRACES_PUSH_BASE=true`, as a commit on top; anything else recorded
  there stays in that checkout.
- The job that records needs permission to push (`contents: write`) and a git identity.
- When a branch is merged, write its traces over the base's — the files it changed, not the whole tree, which would
  take back what another branch merged meanwhile — as one commit, and delete its trace branch. In a workflow on the
  merge:

  ```bash
  git fetch -q origin "simul-traces/$BASE" "simul-traces/$BRANCH"
  git worktree add -q -B "simul-traces/$BASE" build/simul/traces "origin/simul-traces/$BASE"
  cd build/simul/traces
  git diff -z --name-only --diff-filter=AM "origin/simul-traces/$BASE...origin/simul-traces/$BRANCH" \
    | xargs -0 git checkout "origin/simul-traces/$BRANCH" --
  git commit -q -m "Traces of $BRANCH" && git push -q origin "simul-traces/$BASE"
  git push -q origin --delete "simul-traces/$BRANCH"
  ```

  The history of the base's trace branch is then one commit for each branch merged.

To move a repository over: set `traces.dir`, run `simul list` once so that the directory is the base's trace
branch, move each module's `src/simulTest/traces/<screen>/` to `<dir>/<module>/simulTest/<screen>/`, run
`traces-push.sh` with `SIMUL_TRACES_PUSH_BASE=true`, and delete the `traces/` directories from the code branch.

Whether a trace still fits its scenario is read from the two files, not from their dates: `simul list` says `stale`
when a step of the scenario is not the step the trace recorded at that place.

Scenarios under `.simul/scenarios/` are not read: simul stops and says so. To move a screen and its traces to its
module:

```bash
m=feature/profile s=Profile                                   # the module, the screen
mkdir -p "$m/src/simulTest/traces"
git mv ".simul/scenarios/$s" "$m/src/simulTest/$s"
[ -d ".simul/traces/$s" ] && git mv ".simul/traces/$s" "$m/src/simulTest/traces/$s"
# traces that were next to their scenarios came along with the screen: put them under traces/, at the same paths
(cd "$m/src/simulTest" && find "$s" -name '*.trace.json' | while IFS= read -r f; do mkdir -p "traces/$(dirname "$f")"; git mv "$f" "traces/$f"; done)
```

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
Gradle reports of the same task under `build/reports/tests/`. The next run replaces it, and `clean` removes it. A
suite that has both a module's `src/simulTest/` and its `src/simulTestTv/` writes `<task>/mobile/` and `<task>/tv/`. The
traces it replays are not an output: they are recorded and committed, in the module's `src/simulTest/traces/`.

In any Gradle build (9.4 or newer) a `Test` task can hand it a directory of scenarios:

```kotlin
dependencies {
    testRuntimeOnly("com.song:simul:0.4.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.3")
}
tasks.test {
    useJUnitPlatform { includeEngines("simul") }
    testDefinitionDirs.from(rootDir.resolve("app/src/simulTest"))   // a module's src/simulTest, or one screen's directory
}
```

A launcher that selects neither a directory nor a file points it with the configuration parameter `simul.scenarios`.
Pointed at nothing, the engine has no tests. Run this way the report is written where the CLI writes it
(`build/reports/simul/mobile/`, or `…/tv/`).

## Trying out one scenario

Before a newly written scenario joins the nightly run:

```bash
simul report auth/login.md
```

records and replays that file only, and prints the path of the scenario's own page
(`build/reports/simul/mobile/auth/login.html`; one per state when the scenario declares `states:`). That page, with the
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
- When the run is over: `adb emu kill`, and upload `build/reports/simul/mobile/` whole (and `…/tv/`, to a place of its own).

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
that pass and fail are counted in. Whether a screen came back after the app was killed in the background (below) is
one more check of that screen, and a screen that did not is listed with what needs attention.

**`<screen>/_screen.html` — the screen's specification.** The screen right after entry (a frame cut from a
recording, when ffmpeg is installed), the ways in — each with a line for whether the screen came back after a
kill — what other screens changed and this screen showed
(**Change checks**), and the screen's scenarios one line each, opening to their prose, their checks and their steps.

**`<screen>/<name>.html` — a scenario.** Its steps beside the video. Clicking a step plays it; a step that only
looked at the screen stops on the frame it read, with what it was held by outlined.

**`<screen>/_entry.restore.html` — the restore check.** Written when a screen's way in was replayed as the scenario it is
(a tab's way in is not checked — the tab is a place in its screen):
the way in, the process kill (`am kill` in the background), and whether the screen was back when the app was
reopened — what was expected and what was there when it was not — beside its own recording (`restore.mp4`: the
kill and the return; the way in's `replay.mp4` ends where its steps do). `NOT_TRIED` means the device could not be asked (the process would not die in the background, the app
did not return to the front), which says nothing about the app and fails nothing. The check is the screen's and not
the way in's: it does not hold back the scenarios that start there, and the way in is still told as passed. A screen
that did not come back fails the run all the same: it is in `run.json` (`restore` of its way in), the `md` and
`junit` summaries name it as not restored, and `simul run`, `simul report` and `--check` exit `1`.
`processDeath: false` in config.yaml leaves it out.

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
