---
name: simul-scenario
description: Use when deciding what to cover with simul (natural-language Android UI test runner), when writing, changing or reviewing a scenario .md, or when running one and reading its result. Covers what simul is for, what is written and what is not, how recording, trace and replay work, the order of work, what is asked of the user first, and the checks after writing. The detailed rules for writing, for the structure of screens and for the replay are in references/.
---

simul is Android UI testing written in natural language. A flow a user goes through in the app is written in words a person reads, and that
text is both the test and the spec.

It is used for two things.

- **The spec, made visible.** The scenarios read in the report as each screen's spec, with a video beside every step. Anyone, whatever
  their role, can see how that screen behaves now.
- **Regression testing.** When behaviour everyone took to be working breaks, it says so.

It does not replace QA. It is not a tool for finding the bugs of a feature just built, but for seeing that what the app is already meant to
do still holds. So a scenario does not go looking in corners: it writes down, a line at a time, the behaviour that has to hold.

## How it runs

A scenario is a .md file that writes one flow a user goes through in the app as **natural-language steps**. That one file is used in four
places.

- **Recording.** The model reads the steps one line at a time, operates the device, and judges each step PASSED or FAILED. The scenario is
  the reference: when the app behaves differently from a step, the model does not find another way round, it reports that step
  FAILED. When one step is FAILED, every step after it is SKIPPED. A check that asks what the screen does not say is UNVERIFIABLE,
  neither of the two: the scenario goes on, and that check checked nothing.
- **Trace.** A recording that passes to the end is kept as a trace. For every step it holds the action the model took and **the step's
  evidence**: what the model pointed at on the screen the step passed on, with the words of it that the step sentence says. It is kept for the md: committed with it, or, where `config.yaml` has `traces:`, kept by the repository's own command after the recording.
- **Replay.** What runs every day is the replay. It repeats the actions without the model and looks only at whether the evidence is on
  screen when each step ends.
- **Report.** Each screen has a page where its scenarios read as lines of spec, with the video beside the steps. Whoever reads it does not
  know that screen's code.

The rules for writing follow from this.

- The description and the steps are read by people in the report. The description is a line of spec, and a step calls things what a person
  calls them.
- A replay looks at the evidence only. When text that changes every time becomes the evidence, the recording passes and only the replay
  breaks.
- Evidence is only as good as the app's ids (testTag). Putting testTags in the app is part of writing the scenario.
- It is done only when the recording and the replay are both PASSED.

## What to write

Write behaviour the app is already meant to have: **how the app behaves** when the user does something. Where a tap leads, whether a saved
value shows up, what differs by state — the things that can only be seen with the app actually running. Nothing has to be tapped. A user
in some state arriving at a screen is a scenario too, such as an empty account getting the right empty screen.

Given a screen, look at it in this order.

- The way in: how that screen is reached.
- Each part the screen is made of: what can be done there, and what happens when it is.
- What differs by state or mode: an empty account, someone else looking.
- What is changed here and shows on another screen.

What is not written:

- **How a screen draws a value.** Whether the format of a value, and colour, size and spacing, match the design: those show as soon as a
  value is put on that screen, so there is no flow to run for them, and they are taken care of when the design is matched. Even when they
  are in the spec they are not turned into scenarios, and they are not counted as items left unwritten.
- **Whether a control takes a press, and nothing more.** A scenario that taps a chip or a tab and checks only that it became selected
  guards nothing. Check what the press changed.
- **What a step cannot do.** Long press, content correctness, counting and the like: the first section of
  [writing.md](references/writing.md).

## Order of work

1. Get to know the screen: where and how it is already written (`simul list`, the screen's directory, its `_screen.md` and
   `_entry.md`), its code, and the screen itself on the device. Do not write a scenario that overlaps one that exists.
2. Decide what to write (the section above).
3. Ask the user what is theirs to say ("What is asked first" below).
4. Read [writing.md](references/writing.md) and write. When the flow is split into sections or reaches across screens, read
   [screens.md](references/screens.md) too.
5. Record and replay with `simul run <file> --mode both`. When writing several, get one of each kind through the replay first: scenarios
   of the same shape (switching tabs, typing then saving) break for the same reason, and run all at once they show it that many times.
6. When it passes, read what each step is held by. Where that is poor, put a testTag in the app and record again
   ([replay.md](references/replay.md)).
7. When it fails, what to fix is one of three: the scenario, a step to split, or the app. If it was written as the scenario and the app
   behaved differently, the screen does not say whether the app or the expectation is wrong. Ask the user: the app is wrong and the
   scenario stays, the expectation was wrong and is written as the app is meant to behave, or the app is fixed now. A scenario is never
   rewritten to what the app does to get it to pass.
8. Go through "Checks after writing" below.

Only the scenarios written or changed are run. Running all of them takes long: ask first, also when wrapping up, and when the app was
changed and the other scenarios are a worry.

## What is asked first

How a scenario is written follows from the rules here. Which way into the app a screen gets, what the team calls it, which accounts
there are and what may be left on the server are in no file. Ask the user once, before writing: every row below that applies, together,
each with its reason in a line and the choices to pick from. When no row applies, nothing is asked.

| When | Why it is the user's to say | Choices |
|---|---|---|
| The way to the screen is unclear and the app has no deeplink for it ([setup.md](references/setup.md), "The way in") | A deeplink is a change to the app and a way into it from outside | Add a deeplink in the app · walk that way · start from somewhere the user names |
| A screen is written for the first time | Its directory is its name and its shape in the report, and what the team calls it is not in the code | Show the tree (name, parts, tabs, modes): as shown · another name · another shape |
| The state a scenario needs has no snapshot: an empty account, one with comments, another user | An account is made and signed in to by a person | The user saves the snapshot · bring the state about with `ensure` / `by` on an account there is · leave that scenario out |
| A step would leave what other users see or what cannot be taken back: a comment on someone's post, a block, a deletion | Which content and which accounts may be written to is known to the team only | Write to what the user names · write it and remove it in the same file · leave it out |

## What to read

| File | What it holds | When |
|---|---|---|
| [writing.md](references/writing.md) | What a step can do, the file format, the description, step sentences, check steps, `values` | Before writing or changing a scenario, always |
| [screens.md](references/screens.md) | Sections and the starting state, parts and tabs, modes, way in · mentions · `shows:` | When splitting into sections, making or moving a screen's directory, reaching across screens |
| [replay.md](references/replay.md) | The trace and its evidence, how to run, reading a result, what to fix | Before running, and when a run fails or only the replay breaks |
| [setup.md](references/setup.md) | The assumed state (snapshots), the way in (launch, deeplink) | When writing `setup` |
| [config.md](references/config.md) | Device settings, the app's language, the network, what an account is | When the environment does not fit the scenario |
| [tv.md](references/tv.md) | Scenarios of the screens a TV shows: where they live, focus and keys instead of touch, the `tv:` settings | When the screen is used with a remote |

## Checks after writing

- For every step: **had this action not taken, would this step have been FAILED?** The most dangerous thing is not a failure but a false
  pass. The same of the replay: read what each step is held by, and tag the app where it is poor
  ([replay.md](references/replay.md), "Running it").
- For every check: **had what the description says not happened, would this check still pass?** Text beside it picked to have something to
  name, something that was on the screen before the tap, and the first screen come back to after going away all pass. A label the
  previous screen had too is no evidence of arrival: use what only the screen arrived at has.
- The last step closes by checking the result the description names: by its text where that is fixed, as what it is where it is not.
- Screen, behaviour and state do not overlap with an existing scenario. If the steps that get to the screen are repeated in every scenario,
  move them to `_entry.md`.
- Cover the steps and read only `name`, the description, and the section titles and descriptions in turn. Someone who does not know the
  screen can picture the behaviour, and nothing is said twice.
- **Look at changes that stay on the server.** A state snapshot does not put them back. A value that is entered and saved is written with
  `values` ([writing.md](references/writing.md), "Values that must differ every run"), and an action that turns something on and off is
  written both ways ([screens.md](references/screens.md), "One flow in one file").
