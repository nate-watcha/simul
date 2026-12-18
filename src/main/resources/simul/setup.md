# Assumed state and the way in

## A precondition is injected as a state, not written as steps

Login steps in front of every scenario are slow and break easily. Use a snapshot of the app's data.

```bash
simul state save member-basic     # once, after bringing about the state by hand → .simul/states/member-basic.tar
```

```yaml
setup:
  appState: member-basic   # pm clear → restore the snapshot → cold start
  launch: true
```

- `clearData: true` does only the pm clear, with no snapshot. It guarantees the guest (fresh install) state.
- Every scenario runs in a declared state: it declares `appState:` or `clearData: true`, or comes in by an `_entry.md` that does. Without
  one the result depends on the state the device happens to be in.
- Let the name and the tags show what is assumed: `guest-library-login-prompt`, `tags: [member]`.
- When no snapshot holds the state a scenario needs, ask the user before writing it (SKILL.md, "What is asked first"): an account is
  made and signed in to by a person.
- Which account a state is goes in config.yaml `states:` as one short line. [config.md](config.md).
- Restoring a snapshot assumes a debuggable build (`run-as`). In an app whose tokens are encrypted with the Keystore the restore breaks, so
  use a logged-in AVD snapshot instead.
- A snapshot tar holds the test account's tokens. Whether to commit it is decided by the team's security rules, and when it expires do
  `state save` again.
- What a snapshot puts back is **the app's data only**. The account's server data, such as follows, blocks and profile values, stays as the
  run before left it. A value that is saved goes under `values`, and a state that is turned on and off is written both ways as sections with
  the body's `setup:` block bringing about the starting state ([writing.md](writing.md) "Values that must differ every run", [screens.md](screens.md) "One flow in one file").

## Several states in one file: `states:`

To run the same flow in several states, write `states:` in the frontmatter instead of `setup.appState` (both together is a parse error). Each
state becomes a run of its own.

```yaml
states: [member, nosub, guest]
setup:
  launch: true
```

- A state's name = the name of the snapshot `.simul/states/<name>.tar`. Before the run: pm clear → restore the snapshot → launch. Only
  `guest` is an exception and needs no snapshot; then only the pm clear is done (fresh install).
- A run is named `<name>@<state>`, and its trace is `<file name>@<state>.trace.json`, one for each state (under `traces/`, at the md's path).
  `simul status`/`simul list`/the report show a line per state too.
- `simul run <path>` runs every state, and with `--state <name>` only that state.
- The steps apply to every state alike. A flow whose result differs by state gets a file per state.

## What is assumed outside the app's data

What is assumed outside the app's data, like the saved-password sheet, autofill and the app's language, is declared as a setting, not as
steps. In the frontmatter's `setup.device` if only that scenario needs it, in config.yaml's `device` if every scenario assumes it.
[config.md](config.md).

## The way in

A scenario under a screen that has an `_entry.md` writes neither of these: it starts from that way in ([screens.md](screens.md), "Between
screens"). `launch` and `deeplink` are how an `_entry.md`, or a scenario that starts somewhere of its own, opens the app.

```yaml
setup:
  launch: true                          # cold start (force-stop → launcher start)
  # deeplink: example://settings/coupons  # in by deeplink
```

- **The way in is an address, then controls that are always on the screen.** An `_entry.md` opens the screen by its deeplink and checks
  the arrival, or opens the nearest screen that has one and taps in from there (the profile's address, then "Edit profile").
- **When the way there is unclear and the app has no deeplink for the screen, ask the user before writing its scenarios.** Unclear is a
  way in that has to look for the screen: open the app, scroll home's feed down to a section, tap its title. Say what the way in would be
  and give the choices to pick from: add a deeplink for the screen in the app, walk that way, or start from somewhere the user names. A
  deeplink is a change to the app and a way into it from outside, so whether to add one is the user's to say. When one is added, the walk
  it replaces is a scenario of the screen it starts on, written once there with this screen's `@screen`.
- **In by launch** is for what is reached from where the app opens by a control that is always there (a bottom tab), and for a scenario
  about opening the app itself.
- Before using a deeplink, check by hand once that it really reaches the destination. Gates on the way, like login or profile selection, do
  swallow the destination in practice.
- The first step starts after the destination activity has called `reportFullyDrawn()` (the runner waits for `Fully drawn` in logcat, so as
  not to observe on top of a splash activity). An "app did not report fully drawn" warning in the run log means that activity lacks the call:
  do not put a waiting step in the scenario, put the call in the app.
