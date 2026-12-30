# simul

**UI tests for Android written in plain sentences — recorded once by a model running on your own machine, then replayed every night without it.**

```markdown
1. Tap the "Headlines" topic
2. Tap "Done"
3. Verify the feed shows news cards
```

simul reads a scenario like this, drives your app on an emulator, and keeps what it did as a trace. From then on the
trace is replayed deterministically, with no model in the loop, and every run ends in an HTML report with a video of
each scenario.

![The first page of a simul report](docs/images/report-home.png)

## Why simul

- **Runs on a local model.** The default endpoint is `http://localhost:8080`: a `llama-server` with an open model
  such as Qwen 3.8 or Gemma 4. Your app's screens never leave your machine and a test run costs nothing per token.
  Any OpenAI-compatible endpoint works too, when you would rather use a hosted one.
- **Record once, replay forever.** The model is only used to *record* a scenario. What it did — which element it
  tapped, what appeared afterwards — is written to a `.trace.json` and committed with the scenario. Replays follow
  that trace without a model: fast, repeatable, and free to run on every build.
- **A report people read.** Each run writes a self-contained HTML report: a checklist of every screen, the step a
  failed scenario stopped on with the screen at that moment, and a step-by-step timeline beside the video.
- **Made for testing that keeps going.** Scenarios live in your app's repository, organised by screen. A nightly
  job re-records them against today's build, replays them, and opens a pull request when a trace changed — so a
  scenario that silently drifted is a diff someone reviews, not a test that rots.

simul reads the screen through the accessibility tree (`android layout`), and the inside of a WebView through the
Chrome DevTools protocol. It does not look at screenshots, so it needs no vision model.

## How it works

```
 scenario.md ──▶ record ──▶ scenario.trace.json ──▶ replay ──▶ report
 (sentences)    (model)     (committed with it)    (no model)  (HTML + video)
```

| | Record | Replay |
|---|---|---|
| Who decides what to tap | the model, one sentence at a time | the trace |
| Passes when | the model judges the step from what changed on screen | what the recording saw appears again |
| Needs a model | yes | no |
| When | you wrote or changed a scenario; the nightly job | every build, every pull request |

The scenario is the specification. If the app no longer behaves as a step says, the step fails — the model does not
look for another way through, and a replay never repairs itself.

## Quick start

### 1. What you need

- **JDK 17 or newer** and **Android SDK platform-tools** (`adb`) on your `PATH`.
- **Android CLI** (`android`), which simul uses to read the screen and to type:
  [download and install](https://developer.android.com/tools/agents/android-cli), then `android update`.
- **An emulator** with a debug build of your app installed. (A real device works as well; see
  [docs/ci.md](docs/ci.md#real-devices).)
- **A model** behind an OpenAI-compatible endpoint that supports tool calling — next step.
- Optional: **ffmpeg**, for the videos in the report.

### 2. Install simul

```bash
git clone https://github.com/nate-watcha/simul.git && cd simul
./gradlew installDist
ln -s "$(pwd)/scripts/simul" ~/.local/bin/simul    # any directory on your PATH
simul --version
```

### 3. Start a model

With [llama.cpp](https://github.com/ggml-org/llama.cpp):

```bash
llama-server -m <path to a Qwen 3.8 or Gemma 4 GGUF> --jinja --port 8080
```

`--jinja` turns on the model's chat template, which tool calling needs. Any model that calls tools reliably will
do; simul was developed against Qwen. Ollama, LM Studio, vLLM or a gateway such as LiteLLM work the same way — set
`llm.url` (and `llm.model`) to wherever it listens.

### 4. Set up your app's repository

```bash
cd path/to/your-android-app
simul init --app com.example.yourapp
```

This creates:

```
.simul/config.yaml                     which app, which model, what every scenario assumes
.claude/skills/simul-scenarios/        the authoring guide, as a skill for coding agents
```

Try it before writing anything — with your app open on the emulator:

```bash
simul 'Tap the Settings button'
```

### 5. Write a scenario

A scenario is a file beside the code of the screen it is about: under `src/simulTest/` of the Gradle module that has
that screen, and in the app module when no other module does. `app/src/simulTest/Onboarding/pick topics.md`:

```markdown
---
name: pick topics
setup:
  clearData: true     # start as a fresh install
  launch: true        # open the app's launcher activity
---

A new user picks a topic and the feed of that topic replaces the question.

1. Tap the "Headlines" topic
2. Verify "Headlines" is checked
3. Tap "Done"
4. Verify the feed shows news cards
```

One step is one action (tap, type, scroll, back) or one check of the current screen (`Verify …`). Quote labels as
they appear on screen. The directory is the screen the scenario is about; the prose above the steps is what the
report shows as that screen's specification. Steps can be written in any language.

### 6. Record it, then replay it

```bash
simul run "Onboarding/pick topics.md" --mode both
```

`--mode both` records the scenario with the model and, if that passed, immediately replays the recording without
it. This is the loop to stay in while writing: a scenario is done when its replay passes.

Commit the scenario and its trace, `app/src/simulTest/traces/Onboarding/pick topics.trace.json`. A module's
`src/simulTest/` holds what people write and read; its `traces/` holds what the recordings wrote, at the same paths.
A repository that would rather not have traces in its pull requests keeps them in one directory outside its source
trees (`traces.dir`) and names two commands of its own, `traces.before` and `traces.after`, that fetch them and keep
them: [docs/ci.md](docs/ci.md#traces-out-of-the-code-branches).

### 7. Get the report

```bash
simul report
```

Records every scenario, replays what was recorded, and writes `build/reports/simul/mobile/index.html` (for the
screens of a TV, `build/reports/simul/tv/`). Open it in a browser; the directory is self-contained and can be
uploaded as a CI artifact as it is. The next run replaces it.

Running `simul` with no arguments inside the repository opens an interactive view of your scenarios — run, record,
watch and open reports from there.

## Writing scenarios

The full guide is installed into your repository by `simul init` as
[`.claude/skills/simul-scenarios/SKILL.md`](src/main/resources/simul/SKILL.md). It is written to be read by a coding
agent as much as by a person: ask the agent in your app's repository to "write a simul scenario for the edit-profile
screen" and it follows the guide. In short:

- **A scenario is a user's journey, not a code path.** Write what a user does and what they should then see.
- **Where it starts** is `setup`: an account state (`appState`, see below) or a fresh install (`clearData: true`),
  and a `deeplink`, a plain `launch`, or the `entry` of a screen.
- **Screens are directories.** A directory may hold `_entry.md` — the way into that screen — which every scenario
  beside it starts from, replayed from its own trace.
- **Every screen with a way in is checked to survive the app being killed.** When `_entry.md` is replayed, simul then
  sends the app to the background, kills its process as the system does for memory (`am kill`), brings it back from
  the recent apps (by its task, where a launcher's recent apps do not, and on a TV, which has none), and looks for what the way in's last step was held by. The report says, per screen, whether it
  came back. Nothing to write. A screen that does not come back fails the run: its way in is still told as passed and
  the scenarios after it run, and the run's summary, exit code and `--check` say the screen was not restored.
  A tab is not checked: a directory named in its screen's row of tabs (`parts: [Header, [Home, Activity]]`) is a
  place in that screen, and which tab was open is the screen's state, not whether the screen is back.
  `processDeath: false` in the config turns the check off.
- **Scenarios live beside the code.** A screen's directory is under `src/simulTest/` of the Gradle module that has
  the screen's code (`feature/profile/src/simulTest/Profile/…`). What belongs to no one module — a flow across
  screens, a bundle for an issue — goes in the app module (`app/src/simulTest/…`). simul finds those directories by
  itself and reads them all as one tree. Their traces are in the module too, under `src/simulTest/traces/`. `.simul/`
  holds the config and the account snapshots. Reports are outputs of the build, under `build/reports/simul/` of the repository.
- **A TV is a tree of its own.** The screens an app shows on a TV are under `src/simulTestTv/` of the same modules. simul tells a
  TV from a phone by itself, sends those scenarios to the TVs that are attached and the others to the phones, and gives the model a
  focus to move and keys to press instead of taps. In lists they are shown under `TV/`, and they have a report of their own.
- **Signed-in states are snapshots.** Sign in once by hand, then `simul state save member`; scenarios that say
  `appState: member` start from that snapshot instead of signing in through the UI (needs a debuggable build).
- **What simul does not check** is how a value is drawn — colours, spacing, number formatting. It tests behaviour.

`SKILL.md` is the frame — what simul is for, what is written and what is not, how recording and replay work, the order
of work. The rules are in the references beside it: [writing a scenario](src/main/resources/simul/writing.md),
[placing it in a screen](src/main/resources/simul/screens.md), [running and reading](src/main/resources/simul/replay.md),
[preconditions and entry](src/main/resources/simul/setup.md) and
[device and account settings](src/main/resources/simul/config.md).

## Configuration

`.simul/config.yaml`, created by `simul init`:

```yaml
agentVersion: ">=0.2.0"
app: com.example.yourapp
llm:
  url: http://localhost:8080     # OpenAI-compatible endpoint
  model: qwen                    # model name sent with each request
  thinking: true                 # whether the model thinks before it answers
  # apiKey: ${OPENAI_API_KEY}    # hosted endpoints: read from the environment, never written here
display:                         # the screen every run is forced to, so traces carry over between emulators
  size: 720x1280                 # pixels
  density: 320                   # dpi: 720 px wide at 320 dpi is 360dp
report:
  lang: en                       # language of the report's own words: en (default) or ko
# processDeath: false            # do not check that each screen comes back after the app is killed in the background
```

| Key | What it does |
|---|---|
| `app` | The application id under test. |
| `llm.url`, `llm.model` | The endpoint and model used to record. Left out, `$SIMUL_LLM_URL` and `$SIMUL_LLM_MODEL` are used, then `http://localhost:8080` and `qwen`. |
| `llm.thinking` | `true` (default) or `false`: sent with each request as the chat template's `enable_thinking`. Some models pick the wrong tool with it off: Qwen4 taps on steps that ask for a scroll or a check. |
| `llm.apiKey` | `${VAR}` reads an environment variable. Left out, `$SIMUL_LLM_API_KEY` is used when set. Replays never need it. |
| `display.size`, `display.density` | The screen in pixels (`720x1280`) and its dpi (`320`), as `wm size` and `wm density` take them; both are written. Applied for the run and restored afterwards. |
| `defaults.maxTurns`, `defaults.scrollLimit` | How many model turns one step may take, and how far a "scroll to find" goes. |
| `context` | Facts about the app the model cannot see on screen ("a subscription video app; guests meet a login wall"). Facts only — never what *should* happen. |
| `states` | One line per account snapshot, describing who that account is. |
| `device.locale`, `device.settings` | The app language and emulator settings every scenario assumes; set before each scenario and restored after the run. |
| `report.lang` | `en` or `ko`. Scenario names, prose and steps are always shown as written. |
| `processDeath` | `true` (default) or `false`. Whether each way in's replay goes on to kill the app in the background and check that its screen comes back. |

Details and examples: [config.md](src/main/resources/simul/config.md).

## Continuous testing

simul is meant to run every night, not once.

```bash
simul report                                    # record → replay → build/reports/simul/mobile/ (a TV's: …/tv/)
R=build/reports/simul/mobile
simul report $R/record.json $R/run.json --format md      # summary for a job page or a pull request
simul report $R/record.json $R/run.json --format junit   # for test reporters
simul report $R/record.json $R/run.json --check          # exit 1 on a regression
```

- **Nightly:** `simul report` re-records every scenario against today's build and replays the result. Traces that
  changed are opened as a pull request for a person to review.
- **On a feature branch:** `simul report <changed>.trace.json …` replays only the traces the branch changed, with no
  recording and no model.
- **Several emulators:** scenarios are spread over every attached emulator that has the app installed.
- **As a Gradle test suite:** simul is a JUnit engine too. Declared as the engine of an Android test suite, a
  module's `src/simulTest/` is replayed by `./gradlew :module:testDebugSimulTestDefaultTestSuite`, and the report is
  in that module's `build/reports/simul/` ([how](docs/ci.md#as-a-junit-engine); experimental, like the test suites
  it stands on).

The exit code is `0` when everything passed and `1` otherwise. How to assemble the workflow, what the runner needs,
and how the report is laid out: **[docs/ci.md](docs/ci.md)**.

## Example

[`examples/nowinandroid`](examples/nowinandroid) holds scenarios for Google's
[Now in Android](https://github.com/android/nowinandroid) sample app, their recorded traces, and the steps to run
them yourself. The screenshots on this page are from that report.

| A screen's page | A scenario's page |
|---|---|
| ![A screen's page: its entry and its scenarios as a specification](docs/images/report-screen.png) | ![A scenario's page: the steps beside the video](docs/images/report-scenario.png) |

## Scope and limits

- Android only; Compose and View apps alike, as long as elements are exposed to accessibility.
- Gestures: tap, type, scroll, back. No long-press, drag, multi-touch or rotation.
- Typing sets the field's text through accessibility and does not go through the keyboard: any language can be
  typed, but IME composition and autocomplete are not exercised.
- WebView content needs a debuggable build (`setWebContentsDebuggingEnabled`); cross-origin iframes are not seen.
- No screenshot comparison and no visual judgement.
- The check that a screen comes back after a kill looks for what its way in's last step was held by, and nothing
  else: what is done after arriving (typed text, a scroll further down) is not checked, and a screen that comes
  back showing another item passes when that step would. A way in that scrolled to what its last step was held by
  fails the check when the screen comes back at the top.
- A replay cannot confirm that something is *absent*, and cannot follow content that changes on every run. The
  authoring guide says how to write around both.

## Development

```bash
./gradlew test          # unit tests; no device or model needed
./gradlew installDist   # build/install/simul/bin/simul
```

Work lands on `develop`; `main` is the released line, and what the install step above clones. A release is
`develop` merged into `main`: the commit is tagged `v<version>` with the `version` in
[gradle.properties](gradle.properties), so that number is raised on `develop` before the merge.
`simul --version` prints the version and the commit the binary was built from — `simul 0.3.0 (abc1234)`.
