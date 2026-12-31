# Writing a scenario

How one scenario file is written: what a step can do, the file format, the description, step sentences, check steps, and values that must
differ every run. Read it before writing or changing a scenario.

## What natural language can do

Actions (one step = one action):

- Tap — `Tap the Library tab`, `Tap Save`. A control is called what a person calls it, without quotes.
- Type — `Type "Dune" into the Search field`. The value goes in whole (accessibility set-text, not through the keyboard). A keyboard the field brought up is put down afterwards, so what the next step sees does not depend on the device's keyboard.
- Scroll — `Scroll down to find Settings`. If it is already visible there is no search: it is only brought to the middle of the screen.
- Back — `Go back`

Checks (they look at the current screen only and operate nothing):

- Label, state — `Verify the Library tab is selected`, `Verify the Redeemed coupons list is visible`
- What was just tapped — `Verify the name of the friend just tapped is shown on the profile that opened`. The model knows what the steps
  before did. A replay compares the two only where the same words are read on both sides
  ([replay.md](replay.md), "trace: what a replay looks at").
- Absence — `Verify there is no "Edit"`. Say what is not there. The model judges it in a recording, but a replay does not look again:
  what is not there leaves no evidence for a step that only looks. The step that took it away is what a replay holds, by its being gone
  ([replay.md](replay.md), "What the step took away").
- One sentence may hold several expectations. If any one is false, the step is FAILED.

What it cannot do (do not write these as steps):

- Long press, double tap, two-finger gestures, drag, screen rotation.
- Content correctness ("are only films listed", a particular title, a price). It changes every time and a replay cannot judge it. If a person
  has to look, write it separately at the end of the description as `To watch in the video: …` and let the steps only get there.
- Counting ("one more like than before"), branching ("if … then …"). What depends on the state the last run left is written in the
  body's `setup:` block, not as a step ([screens.md](screens.md), "One flow in one file").
- Waiting, starting the app. Neither is a step: the runner launches the app and waits for the screen to be drawn before the first step
  starts, and the model waits by itself for a screen that is loading to settle.

## File format

`<module>/src/simulTest/<group>/<name>.md`. One file = one state + one flow. The group directory is one screen, and its
name appears in the report as the screen's name as it is. Name it what the team calls that screen (`Profile`, `Edit profile`). Spaces and
non-ASCII names are fine.

A screen's directory is beside the screen's code: under `src/simulTest/` of the Gradle module that has it
(`feature/profile/src/simulTest/Profile/…`). What belongs to no one module — a flow across screens, a bundle for an issue — goes in the app
module (`app/src/simulTest/…`). Nothing is written under `.simul/`: that holds the config and the account states. The runner reads every
module's `src/simulTest/` as one tree, so a path in `shows:`, `entry:`, an `@screen` mention or `simul run` is the path from the screen's
name (`Profile/Home/header`), whichever module it is in. Look where the project already keeps a screen before adding to it, and keep a
screen whole — the same top directory in two modules is refused. `traces/` at the top of a `src/simulTest/` is where the runner keeps
that module's traces, never a screen: when a screen is moved or renamed, the directory of the same path under `traces/` moves with it
(where `config.yaml` has `traces.dir`, the traces are under that directory, and it is the directory of the same path there that moves).

The screens an app shows on a TV are a tree of their own, under `src/simulTestTv/` of the same modules, and their steps move a focus
and press keys instead of tapping ([tv.md](tv.md)).

```markdown
---
name: Narrow by query
tags: [search]
setup:
  appState: member-basic
  deeplink: example://search
---

After typing a query, tapping the Titles tab lists the titles found.

1. Type "Dune" into the "Search" field
2. Tap the Titles tab
3. Verify the list of titles found is visible
```

- `name` says in a few words what of that screen this is about (`Follow`, `Tab switching`, `Empty account`). The group directory already
  names the screen, so do not repeat it. It becomes the title under that screen in the report and is the name in the logs. Do not use `/`, `@`,
  `#`.
- `tags` are shown by `simul list`, and `simul run --tag <tag>` runs the scenarios that carry one. `title` and `owner` are optional.
- `setup` is the way in. `appState` (or `clearData: true`) sets the state it assumes, and one of `deeplink` · `launch: true` · `entry: screen`
  sets the screen it starts on. Every scenario runs in a declared state: its own, or the one the `_entry.md` it comes in by declares.
  Making snapshots and choosing between deeplink and launch are in [setup.md](setup.md). How to adjust the environment to a scenario
  (device settings, app language, what an account is) is in [config.md](config.md). When no starting screen is written, the `_entry.md`
  of that screen's directory decides it ([screens.md](screens.md), "Between screens").
- **Only the numbered list is run.** The text above the first step is the description and goes into the report as it is. How to write it is
  the next section. Text written after the steps is neither run nor shown in the report. Only a `shows:` block under a section's steps
  is different: it hands over to checks of other screens ([screens.md](screens.md), "Between screens").

### What is written where

There is one setting, `setup`, and where it is written is its scope. At the top of the file it is the default of every section; under a
section's title it changes that section only.

| Place | What is written | Scope |
|---|---|---|
| frontmatter | `name`, `tags`, `values`, `states` | The whole file. A section cannot change them |
| `setup:` in the frontmatter | `appState` (as whom), `deeplink` · `launch` · `entry` (from where), `clearData`, `device` | The default of every section |
| `setup:` under a section's title | `appState`, `deeplink`, `entry` | That section only. A key not written is the file's |
| frontmatter of `_screen.md` | `parts`, `modes` | What the screen is made of (in the order it is drawn), how many modes it behaves in. Not run |
| `@mode` in a file name | One mode of that screen | The file runs in that mode only ([screens.md](screens.md), "Two faces of one screen") |
| Description, section description | One line of spec, `@screen` | Used by the report only |
| Under a section's steps | `shows:` and, indented under it, `screen/…/file: value` | Hands what the section changed over to a check of that screen |
| Numbered list | Steps, `$value` | Run |

A section's `setup:` has the same shape as the file's. It goes right under the title, before the description.

```markdown
## Seen by someone else

setup:
  appState: member-other

Seen from another account, my comment has no "Edit".

1. Verify "$comment" is visible
2. Verify there is no "Edit"
```

## The description: read as the spec in the report

The report groups a group directory into one screen and lists that screen's scenarios on its page, a line each. A line shows `name` and the
description, or for a scenario with sections `name` and the section titles; opening the line shows the description and the section descriptions
in turn. The steps are folded under those. Planners and developers alike read that page from top to bottom to learn how the screen behaves.

```
Someone else's profile                                     ← group directory
  ✓ Calendar months   The arrows move to the previous and next month.   ← name + description (no sections)
  ✓ Follow            Unfollow · Follow                    ← name + section titles
      The follow button of the profile.                    ← opened: description
      ✓ Unfollow   Tapping it turns the button into "Follow".      ←         ## title + section description
      ✓ Follow     Tapping it turns the button into "Unfollow".
```

So the description is not an introduction to the test but **one line of the app's behaviour**. What happens when what is done (or in what
state), at a length that fits one line of the report (around 80 characters).

- **Do not repeat what the line above said.** The directory already said the screen, `name` the subject, the section title the stage.
  When every line starts with the same head, as in `The "See all" of the calendar header on the home tab of someone else's profile …`, what
  differs between the lines is buried.
- **With sections, the section descriptions say the behaviour.** A section title is a stage of the flow (`Unfollow`, `Follow`), and a section
  description is that stage's result. The scenario's description says only what the sections stand on together: what the subject is and where
  on the screen. Summarising the sections' results ahead of them makes the reader read the same thing twice. Without sections, the description
  is that one line.
- **What is not behaviour goes under the steps.** What data this test account has, why some case was left out: those are notes for whoever
  changes this file next. The order the steps go in (`tap A → B → C in turn`) is said by the steps, and a value put in for this run (`$name`)
  is not behaviour.

When a line grows long, look at which of the three got mixed in before shortening it.

```markdown
Entering a value that is not an address in the link and tapping Done does not save it and shows "That link address is not valid." under the field. This account's link is empty.
```

```markdown
A value that is not an address is not saved and "That link address is not valid." is shown.

1. …

Note: this account's link is empty.
```

## Step sentences

A step is one sentence, in whatever language the team writes in. **Steps are read by people.** They are shown in the report next to the video,
and someone who does not know that screen's code has to know what is done from the steps alone.

**A control that is acted on is called what a person calls it, without quotes**: `Tap the Library tab`, `Tap Save`, `Tap the applied filter`.
The model finds a control by its name the way a person does, so a tap needs no quotes, and they make the sentence one nobody would
write: a button that reads "Show 12 results" would have to be `Tap "results"`, the part of its label that stays.

**Text the step means exactly is written as it shows on screen**: the text a check looks for, the text a scroll looks for. A replay holds
the step by the element that reads those words ([replay.md](replay.md), "trace: what a replay looks at"). Quotes are for where the sentence
does not say where the text ends: the value typed (`Type "Dune" into the Search field`), an item told from the others only by its text
(`Tap "simul comment"`), a part of a label (5 below). Anywhere else they change nothing.

1. **One step = one action.** "Search and tap the first result" is two steps. A sentence is self-contained, readable without the steps around
   it.
2. **Unambiguous.** Not "choose the one near the close button" but `Tap Close`. Not "type it" but `Type "Dune" into the Search field`. The
   model does only what is written and does not tap a similar element instead.
3. **Do not guess labels.** Whether a string in the code appears on screen as it is is not known until checked. When unsure, put the device on
   that screen and run `simul --dump-layout --no-trace`. It prints the layout the model sees (labels, `resourceId`, states), and the strings
   there are what a control is called and what a check can say. An element with no text (an icon button) cannot be pointed at. Do not
   work round it by a neighbour or a position: give that element a contentDescription in the app and go on. Write what a screen reader
   should say (`"Change profile photo"`), and when everything is done report together which element got what.
4. **A control's name is the one people read.** The text shown on screen, and failing that the contentDescription. A resourceId (testTag)
   grounds well but only developers read it: not `Tap my_tab_likes` but `Tap the Likes tab`.
5. **Only fixed text is written out.** Content titles, banner copy and count badges are not written into a step, of a target or of a
   check: what a check has to say about them is said as what they are (`the name of the friend just tapped`). If only part of
   a label a check looks for is fixed, quote that part (partial match): `Verify "'s collections" is visible`. A label written out without
   quotes is held whole. A cell of a list is named
   by its order: `Tap the first collection card`. A replay finds it again not by the text in the cell but by which one it is among the cells
   with the same id. If the cells have no id, give every cell of that list the same testTag in the app.
6. **Several elements with the same label are ambiguous**: the model is left to pick one, and a replay that cannot tell them apart
   breaks. Say which one, in words: `Tap Delete in the confirmation dialog`.
   If the screen has nothing to tell them by (the "Home" of the bottom navigation and a "Home" tab inside the screen), do not fall back to an
   id: give that element a distinguishing contentDescription in the same way.
7. **Write the scroll.** The model does scroll to find a target that is not visible, but with the direction written it does not wander:
   `Scroll down to find "Settings"`.
8. **Find what is to be tapped, then tap it.** Find and tap name the same element: `Scroll down to find "Title poster"` →
   `Tap the first title poster`. That is what tells, on a failure, not found from tapped to no effect. Do not find another element nearby
   (that row's header, the next row) to line the screen up.

## Check steps: what this scenario is there to check

An action step is judged by itself. The model looks at how the screen changed after the action and decides whether the action took. Whether a
tap moved to another screen, whether the text went in, is already judged there, and if the screen does not change that step is FAILED. So a
check is not added just because an action was made.

A check step is where **what this scenario is there to check** is written. What the description says has to show as a step, and the point of
the scenario has to be visible from the steps alone.

```markdown
Redeeming a coupon code puts it on the list of redeemed coupons.

1. Tap the Coupons menu
2. Type "WELCOME" into the "Coupon code" field
3. Tap Redeem
4. Verify "WELCOME" is visible in the "Redeemed coupons" list
```

That the coupon screen opened at step 1 is on the way and is not checked. Step 4 is why this scenario exists. The same "the screen opened" is
written as a check step when that move is the point of the scenario ("tapping the find-friends icon goes to the find-friends screen"), and is
not when it is only on the way.

A check is written **as what is to be checked**. When the result has no text of its own, do not look for text that changes beside it and check
that instead.

```markdown
Tapping the view switch shows the titles as a list.

1. Tap View as list
2. Verify the titles are shown as a list
```

Do not write `2. Verify View as grid is visible`. It passes when only the button's text changed and the list stayed as it was, and the
report says so without ever having seen the list change. A replay tells a check that names no text too, by what the model pointed at on the
screen for it. A scenario written round it that way is not one to copy: when it has to be changed, write it straight. Do not rewrite the
description to fit what can be checked either (`Tapping it changes the button text to "View as grid"`).

The same holds for a row that opens a screen of its own. What is to be checked is that the screen is the one of the row tapped:

```markdown
Tapping a friend opens that friend's profile.

1. Tap the first friend
2. Verify the name of the friend just tapped is shown on the profile that opened
```

Do not write `2. Verify Followers is visible`. Every profile has it, so it passes when another person's profile opened.

- Starts with `Verify …` (or ends with the Korean `… 확인한다`): that is how the report marks a check, and the model takes it as one
  from the sentence. Steps may otherwise be written in any language, with labels written as they appear on screen. It is an assert about
  the current screen. The model neither taps nor scrolls and judges from the layout as it is now. What is not on the screen now is not
  there.
- If the result has fixed text, write it as it shows: `Verify WELCOME is visible in the Redeemed coupons list`. If it has none, say what
  it is. If a replay cannot tell the two states apart (`simul --dump-layout` shows the same ids), do not find text to put in: give that place
  in the app a testTag that differs by state.
- Do not put an arrival check at the start of a scenario. Whether the deeplink opened that screen and whether the account is the right one are
  not judged. If it did not arrive, the first step is FAILED anyway. The first step starts with what the scenario is there to show.
- A transition the model, not knowing the background, could take for an error on a normal screen (a non-subscriber taps Play and gets the
  subscription screen) is not spelled out in the steps. Write that fact as one line of `context` or `states` in config.yaml.
  [config.md](config.md).

## Values that must differ every run: `values`

A saved value stays on the server. A scenario that changes the name to "Dusk" leaves the server's name "Dusk" once it passes, and the next run
entering the same value changes nothing, so nothing is saved. Such a value is not written into the step directly: give it a name under `values`
in the frontmatter with a few candidates, and call it in the steps by `$` and that name.

```markdown
---
name: Save name and bio
setup:
  appState: member
  deeplink: example://profile
values:
  name: [Dusk, Tide, Cloud]
  bio: [I like films, Walks on weekends]
---

Changing the name and the bio and saving shows them on the profile at once.

1. Tap Edit profile
2. Type "$name" into the "Name" field
3. Type "$bio" into the "Bio" field
4. Tap Done
5. Verify "$name" and "$bio" are visible on the profile
```

- There are no fixed names. A name written under `values` is a name that can be called with `$`, and as many are added as needed. Names are
  made of ASCII letters, digits and `_`, and each name has two or more candidates. A candidate cannot contain a comma or a quote. Write values
  that field accepts.
- On every run the runner picks one candidate per name and puts it in that place of the steps. Within one run it is the same value to the
  end, and the report shows the steps with that value in them.
- A candidate that is visible on the screen now is not picked. An edit screen shows the current value, so what the last run left is avoided,
  and that is why no step to put the original value back has to be written.
- Use it only for values that are entered and saved. A value that does not stay on the server, such as a search query, is written into the
  step as it is.
