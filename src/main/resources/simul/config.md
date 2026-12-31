# Fitting the environment and the account by settings

The environment a scenario assumes (device settings, the app's language, the network, the screen size) and who the account is are declared as
settings, not as steps. The runner brings the device to that state before the run and puts it back afterwards.

**When the environment does not fit while writing a scenario, change the settings yourself and finish the scenario.** A system sheet covers
the screen, the app comes up in another language, the model does not know the account's circumstances and takes a normal screen for an error.
These are not reasons a scenario could not be written but things one line of settings solves. Do not go round them with steps or have the
model operate the Settings app.

There are two places to set things.

- **That scenario's frontmatter `setup.device`** — what only this scenario needs. Look here first.
- **`.simul/config.yaml`** — what every scenario assumes. Changing it changes what every other scenario assumes.

## Per scenario: `setup.device`

```yaml
setup:
  appState: member
  deeplink: example://settings
  device:
    locale: en-US
    settings:
      secure.autofill_service: null
```

- `settings` — any value of the emulator's `settings` works. The key is `<namespace>.<key>` (`system|secure|global`), the value goes into
  `settings put` as it is, and `null` deletes the key. It is changed before this scenario's launch and put back when it ends. It works only on
  emulators and on real devices marked as simul's own (`adb shell settings put global simul_device 1`).
- `locale` — the app's language (Android 13+ per-app language). One BCP-47 tag (`en-US`) or a preference list (`ko-KR,en-US`). The system
  language is not touched. It has no effect on an app with its own implementation that reads only its own setting.
- `network` — with `off` the device has no network for this scenario (airplane mode). Use it to check the screen the app shows when opened
  without a network. It is turned off before the app is launched and back on when the scenario ends. Not written, there is a network, and for
  every scenario the runner looks whether the device actually reaches the internet and revives it if not. If the screen's way in (`_entry.md`)
  checks something that only shows with a network, that way cannot be taken, so such a scenario opens directly with its own `deeplink` or
  `launch`. It works on the same devices as `settings`.

config.yaml's `device` block has the same shape, and what is written there is the default of every scenario. A scenario's `setup.device` is
laid over it.

## For all: `config.yaml`

```yaml
context: |
  A debug build of a subscription video app. Guests and non-subscribers may meet a login or subscription screen on play.
states:
  guest: not signed in
  member: signed in, subscribed
defaults:
  maxTurns: 12
  scrollLimit: 3
display:
  size: 720x1280
  density: 320
device:
  locale: en-US
```

- `context` — a few lines of fact about the app. It goes into the model session of every scenario. Write what does not show on screen but
  the model has to know to judge, what it could take a normal screen for an error without.
- `states` — for each state (`.simul/states/<name>.tar`), one line on who that account is. When a scenario runs in that state, only that
  line goes into the model session. This line is the only way the model knows who it is. It is a line that briefly says what account it is,
  not a place to record the account's data. When a new snapshot is made, add its line too.
- `defaults` — `maxTurns` is the number of turns the model may use on one step, `scrollLimit` the number of scrolls "scroll to find" makes
  before giving up. When turns run short, split the step before raising the value.
- `display` — the screen the emulator is set to for the run: `size` in pixels and `density` in dpi, both written (720 px wide at 320 dpi
  is 360dp). It holds for the whole run and cannot be changed per scenario.

`context` and `states` hold **facts only.** Written as an expectation, like "tapping Play must bring up the subscription screen", the model
starts out taking that for normal and passes even when the app is wrong. An expectation is written as a scenario's check step.

`processDeath: false` turns off the check that a screen comes back after the app is killed in the background. It is on by default and runs
when a screen's `_entry.md` is replayed.

`display` and `device` describe the phone. An app that also runs on a TV writes what the TV needs under `tv:` ([tv.md](tv.md), "Settings").

`agentVersion`, `app` and `llm` are left as `simul init` made them.
