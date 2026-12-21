# Scenarios for a TV

An app that also runs on a TV has a second set of screens, used with a remote. Their scenarios are written the same way as the phone's,
kept apart from them, and run only on a TV.

## Where they live

`<module>/src/simulTestTv/<screen>/<name>.md`, beside the module's `src/simulTest/`, with their traces under `src/simulTestTv/traces/` (under `<dir>/<module>/simulTestTv/` where `config.yaml` has `traces.dir`).
The runner reads every module's `src/simulTestTv/` as one tree of its own, so a TV screen may have the name a phone screen has
(`Settings` in both), and `@screen`, `entry:` and `shows:` in a TV scenario name TV screens. In `simul list` and in what a run prints
a TV scenario is shown under `TV/` (`TV/Settings/terms.md`), and `simul run TV/Settings/terms.md` runs it. The TV's screens have a report of
their own (`build/reports/simul/tv/`), where they are named as they are written (`Settings/terms.md`).

The runner tells a TV from a phone by itself. Scenarios under `src/simulTestTv/` go to the TVs that are attached and the others to the
phones. When no device of that kind is attached they are not run, and the run says so.

## What a step can do

A user of a TV moves a focus with the arrow keys and presses OK. The model has those two things and nothing of touch: it moves the focus
to the element the step names — the runner works out which arrows and how many — and it presses a key.

| The step says | What happens |
|---|---|
| Select or open an element (`Select Settings`, `설정을 누른다`) | The focus goes to it, then OK |
| Move to an element (`Move to Playback`, `재생 설정으로 이동한다`) | The focus goes to it. OK is not pressed |
| Press a key, or count presses (`Press back`, `Go down six times`) | That key, that many times: ok, back, up, down, left, right |
| Type into a field | The focus goes to the field and the text is entered |

## Writing the steps

- **Moving and selecting are judged apart.** A TV screen often answers the focus alone: a pane that previews the focused entry, the
  options beside a setting. Write that as a move and a check (`Move to "Autoplay"`, then `Verify "On" and "Off" are visible`). A step that
  selects passes on what OK did, so `Select "Autoplay" to open its options` fails when the options were already there and OK changed
  nothing.
- **Name the element.** The runner finds the way to a named element from wherever the focus is, so the scenario survives a row or a
  column being added; a count of presses does not. Count presses where the pressing is itself what is checked (seeking in the player), or
  where nothing on the way can be named.
- **What the focus lands on needs a name.** An icon-only menu entry or a poster with no label cannot be named in a step and shows in a
  result as coordinates. Give it a content description in the app, as for TalkBack.
- **Say what state a way in starts from.** Where the focus is when the app opens is the app's business and can differ from one launch to
  the next. Begin the way in with what brings the screen to a known state, and name that state in the same step
  (`Press right, then back, to open the side menu with "Search"`): the replay is held by what the step names.
- **A list whose order changes gives a move nothing steady to be held by.** A step that only moves through such a list is held by
  whatever title the focus landed on that time. Put the move and what it is for in one step (`Go down six times, then select the filter
  to open the list of genres`), and say what a select opens.

## Settings

config.yaml's `display` and `device` describe the phone and are never applied to a TV. What the TV needs is under `tv:`.

```yaml
tv:
  context: |
    Used with a remote. Playback needs a signed-in subscriber.
  device:
    locale: en-US
```

- `tv.context` is added after `context` in the model session of a TV scenario.
- `tv.device` and `tv.display` have the shapes of `device` and `display`. Leave `tv.display` out to keep the TV's own resolution.
