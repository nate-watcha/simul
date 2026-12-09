---
name: simul-scenario
description: Use when writing, changing or reviewing a simul (natural-language Android UI test runner) scenario .md. Covers the actions and checks natural language can express, the file format, how to write the description that the report shows as the spec, the rules for step sentences, how to write one flow in one file as sections and bring about its starting state, how to check a result, and how to run what you wrote.
---

A simul scenario is a .md file that writes one flow a user goes through in the app as **natural-language steps**. The model reads the steps one
line at a time, operates the device, and judges each step PASSED or FAILED, and the run is recorded as a trace. The recorded trace is replayed
without the model when the flow has to be run end to end. The scenario is the reference. If the app behaves differently from a step, the app is
wrong: the model does not find another way round, it reports that step FAILED. When one step is FAILED, every step after it is SKIPPED.

What a scenario covers is **how the app behaves** when the user does something: where a tap leads, whether a saved value shows up, what differs
by state. The things that can only be seen with the app actually running. Nothing has to be tapped. A user in some state arriving at a screen is
a scenario too, such as an empty account getting the right empty screen.

How a screen draws a value is outside simul's scope. Whether a number gets a thousands separator, whether colour, size and spacing match the
design: those show as soon as a value is put on that screen, so there is no flow to run for them, and they are taken care of when the design is
matched. Even when they are in the spec they are not turned into scenarios, and they are not counted as items left unwritten.

## What natural language can do

Actions (one step = one action):

- Tap — `Tap the Library tab`, `Tap Save`. A control is called what a person calls it, without quotes.
- Type — `Type "Dune" into the "Search" field`. The value goes in whole (accessibility set-text, not through the keyboard).
- Scroll — `Scroll down to find "Settings"`. If it is already visible, the step goes on without scrolling.
- Back — `Go back`

Checks (they look at the current screen only and operate nothing):

- Label, state — `Verify the "Library" tab is selected`, `Verify the "Redeemed coupons" list is visible`
- One sentence may hold several expectations. If any one is false, the step is FAILED.

What it cannot do (do not write these as steps):

- Long press, double tap, two-finger gestures, drag, screen rotation.
- Content correctness ("are only films listed", a particular title, a price). It changes every time and a replay cannot judge it. If a person
  has to look, write it separately at the end of the description as `To watch in the video: …` and let the steps only get there.
- Counting, branching ("if … then …"), remembering a value from an earlier step to compare. What depends on the state the last run left is
  written in the body's `setup:` block, not as a step ("One flow in one file" below).
- Checking absence ("… is not there"). A replay cannot tell. Write what appears instead.
- Waiting, starting the app. The runner launches the app and waits for the screen to be drawn before the first step starts.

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
that module's traces, never a screen: when a screen is moved or renamed, the directory of the same path under `traces/` moves with it.

```markdown
---
name: Narrow by query
tags: [search]
setup:
  appState: member-basic
  deeplink: example://search
---

After typing a query, tapping the "Titles" tab selects that tab.

1. Type "Dune" into the "Search" field
2. Tap the Titles tab
3. Verify the "Titles" tab is selected
```

- `name` says in a few words what of that screen this is about (`Follow`, `Tab switching`, `Empty account`). The group directory already
  names the screen, so do not repeat it. It becomes the title under that screen in the report and is the name in the logs. Do not use `/`, `@`,
  `#`.
- `tags` are used by `simul list`. `title` and `owner` are optional.
- `setup` is the way in. `appState` (or `clearData: true`) sets the state it assumes, and one of `deeplink` · `launch: true` · `entry: screen`
  sets the screen it starts on. Every scenario declares the state it assumes. Making snapshots and choosing between deeplink and launch are in
  [setup.md](references/setup.md). How to adjust the environment to a scenario (device settings, app language, what an account is) is in
  [config.md](references/config.md). When no starting screen is written, the `_entry.md` of that screen's directory decides it ("Between
  screens" below).
- **Only the numbered list is run.** The text above the first step is the description and goes into the report as it is. How to write it is
  the next section. Text written after the steps is neither run nor shown in the report. Only a `shows:` block under a section's steps
  is different: it hands over to checks of other screens ("Between screens").

### What is written where

There is one setting, `setup`, and where it is written is its scope. At the top of the file it is the default of every section; under a
section's title it changes that section only.

| Place | What is written | Scope |
|---|---|---|
| frontmatter | `name`, `tags`, `values`, `states` | The whole file. A section cannot change them |
| `setup:` in the frontmatter | `appState` (as whom), `deeplink` · `launch` · `entry` (from where), `clearData`, `device` | The default of every section |
| `setup:` under a section's title | `appState`, `deeplink`, `entry` | That section only. A key not written is the file's |
| frontmatter of `_screen.md` | `parts`, `modes` | What the screen is made of (in the order it is drawn), how many modes it behaves in. Not run |
| `@mode` in a file name | One mode of that screen | The file runs in that mode only ("Two faces of one screen") |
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
The model finds a control by its name the way a person does, so quotes add nothing to a tap, and they make the sentence one nobody would
write: a button that reads "Show 12 results" would have to be `Tap "results"`, the part of its label that stays.

**Quotes are for text the step means exactly**: the value typed, the text a check looks for, the text a scroll looks for, an item told from
the others only by its text (`Tap "simul comment"`). What is in quotes is written exactly as it shows on screen, and is matched against an
element's `text`, `contentDesc` and `resourceId` alike.

1. **One step = one action.** "Search and tap the first result" is two steps. A sentence is self-contained, readable without the steps around
   it.
2. **Unambiguous.** Not "choose the one near the close button" but `Tap Close`. Not "type it" but `Type "Dune" into the "Search" field`. The
   model does only what is written and does not tap a similar element instead.
3. **Do not guess labels.** Whether a string in the code appears on screen as it is is not known until checked. When unsure, put the device on
   that screen and run `simul --dump-layout --no-trace`. It prints the layout the model sees (labels, `resourceId`, states), and the strings
   there are what a control is called and what can go in quotes. An element with no text (an icon button) cannot be pointed at. Do not work round it by a
   neighbour or a position: give that element a contentDescription in the app and go on. Write what a screen reader should say
   (`"Change profile photo"`), and when everything is done report together which element got what.
4. **A control's name is the one people read.** The text shown on screen, and failing that the contentDescription. A resourceId (testTag)
   grounds well but only developers read it: not `Tap my_tab_likes` but `Tap the Likes tab`.
5. **Only fixed things are quoted.** Content titles, banner copy and count badges are used neither as targets nor as checks. If only part of
   a label a check looks for is fixed, quote that part only (partial match): `Verify "'s collections" is visible`. A cell of a list is named
   by its order: `Tap the first collection card`. A replay finds it again not by the text in the cell but by which one it is among the cells
   with the same id. If the cells have no id, give every cell of that list the same testTag in the app.
6. **Several elements with the same label stop the step as AMBIGUOUS.** Say which one, in words: `Tap Delete in the confirmation dialog`.
   If the screen has nothing to tell them by (the "Home" of the bottom navigation and a "Home" tab inside the screen), do not fall back to an
   id: give that element a distinguishing contentDescription in the same way.
7. **Write the scroll.** The model does scroll to find a target that is not visible, but with the direction written it does not wander:
   `Scroll down to find "Settings"`. If it is already visible, the step goes on without scrolling.
8. **Find what is to be tapped, then tap it.** Find and tap name the same element: `Scroll down to find "Title poster"` →
   `Tap the first title poster`. That is what tells, on a failure, not found from tapped to no effect. Do not find another element nearby
   (that row's header, the next row) to line the screen up. The element found is brought to the middle of the screen.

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

A check is written **as what is to be checked**. When the result has no text to quote, do not look for text that changes beside it and check
that instead.

```markdown
Tapping the view switch shows the titles as a list.

1. Tap View as list
2. Verify the titles are shown as a list
```

Do not write `2. Verify "View as grid" is visible`. It passes when only the button's text changed and the list stayed as it was, and the
report says so without ever having seen the list change. Scenarios written round it that way remain from when a check without quotes had
nothing for a replay to tell it by. A replay now tells a check without quotes too (by the ids the action right before it made appear). Do not
copy the ones that remain, and when one has to be changed, write it straight. Do not rewrite the description to fit what can be checked either
(`Tapping it changes the button text to "View as grid"`).

- Starts with `Verify …` (or ends with the Korean `… 확인한다`): that is how the runner and the report recognise a check. Steps may otherwise
  be written in any language, with labels quoted as they appear on screen. It is an assert about the current screen. The model neither taps
  nor scrolls and judges from the layout as it is now. What is not on the screen now is not there.
- If the result has fixed text, quote it: `Verify "WELCOME" is visible in the "Redeemed coupons" list`. If it has none, write it without
  quotes. If a replay cannot tell the two states apart (`simul --dump-layout` shows the same ids), do not find text to put in: give that place
  in the app a testTag that differs by state.
- Do not put an arrival check at the start of a scenario. Whether the deeplink opened that screen and whether the account is the right one are
  not judged. If it did not arrive, the first step is FAILED anyway. The first step starts with what the scenario is there to show.
- A transition the model, not knowing the background, could take for an error on a normal screen (a non-subscriber taps Play and gets the
  subscription screen) is not spelled out in the steps. Write that fact as one line of `context` or `states` in config.yaml.
  [config.md](references/config.md).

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

## One flow in one file: `##` sections and the starting state

A flow where the next stage stands on what the stage before changed is written in one file, with the steps split by `## title` into a section
per stage. Checks that do not lean on each other are not put together as sections: each gets its own file ("Screens within a screen" below).
The runner runs the sections **in file order, each one after closing and reopening the app, from the entry screen of `setup`**. The report
counts one section as one check and lists, on the screen's page, the section titles and descriptions a line each with passed or failed. On the
scenario's page they are cards side by side, numbered in order, each with its title, description, the video of that section and its steps.
When one section is FAILED the sections after it do not run. A section with its own `setup` or with an `@screen` is the exception ("Between
screens" below).

The state the sections start from is written not as a section but in **a `setup:` block above the first section**. It is not a test, so it
has no title and no numbered steps. `ensure` is one sentence saying the state that has to hold, and `by` is what is done when it does not. On
every run, in a replay too, the runner asks the model only whether `ensure` holds on the screen now. If it does, nothing is touched; if not,
it does `by`, reopens the app and asks again. What the last run left can only be known by looking then.

```markdown
---
name: Follow
setup:
  appState: member
  deeplink: example://users/42
---

The follow button of the profile.

setup:
  ensure: This user is followed
  by: Tap Follow

## Unfollow

When following, the button is "Unfollow", and tapping it turns it into "Follow".

1. Tap Unfollow
2. Verify "Follow" is visible

## Follow

When not following, the button is "Follow", and tapping it turns it into "Unfollow".

1. Tap Follow
2. Verify "Unfollow" is visible
```

An action that turns something on and off, like following or blocking, stays on the server. Written one way only, the next run starts from the
opposite state, and a run that stopped halfway leaves it flipped. Both ways have to be checked anyway, so write both in one file and let
`setup` bring about the starting state. The sections are written trusting that state.

- `ensure` is written as **one sentence that can be said to hold or not by looking at the screen**: `"Like" is not pressed`,
  `My comment "simul comment" is not there`. What it points at is screen text in quotes. A condition ("if …") or something to do is not
  written here.
- `by` is what is done when the state does not hold, written **one action at a time like a section's steps**. One goes after `by:`, several
  go under it as `- ` lines in order:

  ```markdown
  setup:
    ensure: My comment "simul comment" is not there
    by:
      - Tap "simul comment"
      - Tap More
      - Tap Delete comment
      - Tap Delete
  ```

  After `by` the runner asks `ensure` again on the entry screen, with the app closed and reopened. So `by` needs no steps to come back to the
  starting screen. If there may be several things to delete, write only the steps that delete one. The runner repeats `by` until it holds (up
  to five times).
- If `by` does not bring the state about either, it is FAILED there and the sections do not run.
- Use it only in scenarios that need it. It calls the model once on every run, so it is that much slower, and an environment that only
  replays needs the model (an LLM key) too. Scenarios where a state that stays on the server changes the starting screen are what it is for.
- A section does not go on from the screen the section before ended on. It starts from the entry screen with the app closed and reopened, so
  if what the section before changed shows there, it was saved. The account state (`appState`) is restored once, when the scenario starts.
  Between sections only the app is reopened, so what the section before left in the app is still there.
- When a section writes `appState` in its own `setup`, that section runs restored to that account. Use it to check how what I changed looks
  to someone else. The next section is restored to the file's account again. A restore is the same as a fresh install and a login, so what
  was only in the app (a draft) is gone then.
- The sentence under the title and above the first step is that section's description. The title says the stage and the description that
  stage's result ("The description" above). Section titles must differ from each other.
- There is one trace per file, and `ensure` and `by` of `setup` are not kept in the trace.

## Screens within a screen: parts, tabs, screens opened from here

A screen is a directory, and directories are nested the way the screen is made. It is so that the report reads in that shape. For a screen with
a top bar and a header and tabs below them, the report goes down in that order and tabs come out as tabs.

```
feature/profile/src/simulTest/Profile/
  _screen.md         parts: [Top bar, Profile header, [Home, Activity, Likes, Calendar]]
  _entry.md          the way in
  tabs.md            tab switching
  Top bar/           notifications · settings
  Profile header/    bio · link · rating count …
  Home/  Activity/  Likes/  Calendar/
  Edit profile/
```

**`_screen.md`: what that screen is made of.** `parts:` lists it in the order it is laid out on the screen, top to bottom. It is not a
scenario, so it is not run and has no steps. How the screen is entered is `_entry.md`'s business.

```markdown
---
parts: [Top bar, Profile header, [Home, Activity, Likes, Calendar]]
---
```

- **Part**: a single name. It is the directory of that name underneath. It is already visible once the screen above opens, so it has no
  `_entry.md` of its own, and its scenarios start from the way in of the screen above. In the report it is stacked on the page of the screen
  above in the order written.
- **Tabs**: one bracketed row. The order inside the brackets is the order of the tabs, and where the row stands is where the tab row is. A
  tab that has to be tapped to open has its own `_entry.md`; a tab that is open from the start has none. If there are more parts below the
  tab row, write them after it.
- **Screen opened from here**: a directory underneath that is not written in `parts:`. In the report it is a card on the screen above and
  its content is on its own page.

The three ways of grouping each do a different job.

| | What it groups | What sets the order |
|---|---|---|
| Directory | A place: a screen, a part of a screen | `parts:` of `_screen.md` (the order on the screen) |
| File | One independent check, or one flow | Nothing (by name) |
| `##` section | A stage within one flow | The order written in the file (the order run) |

- A part is always a directory. A piece with only one check still gets a directory with one scenario in it.
- Grouping as sections is only for **a flow that leans on the section before**. Writing something, seeing whether it shows on another
  screen, deleting it. Turning something on and off after `setup` brought about the state. Sections run in order, those after a failed one do
  not run, and they share values and account. The report shows each section with its number in order.
- Checks that do not lean on each other get separate files, not sections. "Tapping the poster" and "tapping the header" of one piece are
  independent.

```
feature/profile/src/simulTest/Profile/Activity/
  _screen.md        parts: [Ratings, Rewatches, Watchlist, Watching, Comments]
  Ratings/          poster.md   header.md
  Rewatches/        poster.md   header.md
  …
  back-keeps-tab.md    not about a piece but about the whole tab: it goes in the tab's directory
```

Making the file by the action (tapping a poster) and the pieces its sections makes the report not read in the shape of the screen. The piece
is the directory and the action is the file.

A part is a directory, so it is mentioned like a screen: `@Profile/Activity/Ratings`. Which piece shows what was changed on another screen is
said by putting a check file in that piece's directory and pointing at it from a `shows:` block
(`Profile/Activity/Ratings/new rating: Dune`, "Between screens" below). The report shows that check under that piece.

A screen without `_screen.md` is told apart by its files. A directory underneath with its own `_entry.md` is a screen opened from here; without
one it is a part, stacked by name. Tabs are tabs only when written in `_screen.md`.

A screen's name is its path. It is written in mentions and `setup.entry` as `@Profile/Activity`, `entry: Profile/Profile header`. A scenario
placed directly in the directory of the screen above (one about the whole screen, like tab switching) comes out right above the tab row.

## Two faces of one screen: modes

When the same screen behaves a little differently by who is looking, like my profile and someone else's, it is written not as two screens
but as **modes** of one screen. Split in two, the same check is written twice and reviewed twice, and what differs is recorded nowhere. Written
as one screen, the report shows the differences by mode as a table at the very top of that screen, and the rest is read once.

**A mode difference is only where the rule differs.** Different data going into the same rule is not a difference. Tapping the follower
count "goes to the follower list of the profile's owner" in both modes. For the owner that owner just happens to be me. The test is whether
it can be written in one sentence without saying "if it is the owner". If it can, it is common; if not, it is a mode difference (the owner
gets an edit-profile button, a visitor a follow button). Splitting by mode down to whose list it is splits every number and every list in two
and buries the places that actually behave differently.

What differs inside the screen arrived at is that screen's. If a follower can be removed from my follower list and not from someone else's,
write it as a scenario of the follower list screen, not of the profile.

**What differs only in data is written with a name for that data.** The data that differs by mode (whose profile it is) is written once in
`_screen.md`, and scenarios use that name as `$owner`. A common file that uses the name runs once per mode, from that mode's way in, with that
mode's value. In the report it is still one line, and under it is which values it was run with (`owner: Robin · Cinephile`). It shows, by
running it, that the same behaviour holds when only the data changes.

```
---
modes:
  owner:
    owner: Robin
  visitor:
    owner: Cinephile
parts: [Top bar, Profile header, [Taste match, Home, Likes]]
---
```

```
Tapping "See all" goes to the detail of $owner's taste analysis.

1. Tap See all on the taste analysis
2. Verify "$owner's taste analysis" is visible
```

The description is read with the name as it is ("goes to the detail of owner's taste analysis"), and the steps run with the value in ("Robin's
taste analysis"). If the screen arrived at does not show the value, writing it in the description alone still runs the file per mode. Do not
use it for behaviour that has nothing to do with the profile's owner (expanding the bio, a poster leading to that title): such a file runs
once.

```
feature/profile/src/simulTest/Profile/
  _screen.md              modes: owner (owner: Robin), visitor (owner: Cinephile)   parts: [Top bar, Profile header, [Taste match, Home, Likes]]
  _entry@owner.md         the way in as the owner
  _entry@visitor.md       the way in as a visitor
  Top bar/
    notifications@owner.md   a check only the owner has
    block@visitor.md         a check only a visitor has
  Profile header/
    bio.md                 no mark, no value used: runs once
    follower list.md       no mark, uses `$owner`: runs once per mode
  Home/
    _entry@owner.md   _entry@visitor.md
    This week/
      header@owner.md      the rule differs: where it leads differs by mode
      header@visitor.md
  Likes/
    _entry@owner.md        one way in: a tab only the owner has
    Liked people/row.md    nothing is attached
```

- **The names and order of the modes** are written in `modes:` of `_screen.md`. Without values it is one line (`modes: [owner, visitor]`);
  with values each mode has them under it as above. The names of the values must be the same in every mode. The names appear in the report as
  they are. `parts:` lists every place that exists in any mode, in screen order.
- **Only what differs in rule gets separate files.** `@mode` is put at the end of the file name. `header@owner.md` and `header@visitor.md`
  in the same place read in the report as two sentences by mode under one name, and become one row of the difference table. A check only one
  mode has is one file of that mode. Inside, the file is like any scenario, and a value used gets that mode's value.
- **A file without a mark is common.** It appears in the report as one line with no mode mark. If it uses no mode value it runs once, in the
  first mode; if it does, it runs once per mode (a trace per mode too: `header@owner.trace.json`, `header@visitor.trace.json`). A file that
  runs per mode starts from that mode's way in, so it has no `setup.deeplink` of its own, and is not used together with `states:`.
- **The values must actually exist in every mode's account.** If the visitor account has no comments, "goes to `$owner`'s comment list"
  cannot run in that mode. Leave such a check common without the value (once), or use an account that has the data for that mode.
- **There is one way in per mode too**: `_entry@owner.md`, `_entry@visitor.md`. Address and account are written in each one's `setup` like
  any way in. A scenario starts from its own mode's way in, a common scenario from the first mode's.
- **A place only one mode has** (a tab, a screen opened from here) has the way in of that mode only. Nothing is attached to the scenarios
  under it. Even a tab that is open from the start in that mode gets a way in (one step that opens the address and checks that the tab is
  selected): it is the way in that makes it a place of that mode.
- **When a tab both modes have needs a tap to open in one only**, write the way in of both modes. The one where it is already open is one
  check step. With one way in only, the tab reads as existing in that mode only.
- For a scenario or a section of another screen to start in one mode of this screen, attach the mode as in `entry: Profile/Home@visitor`.
  Without it, it is the first mode.
- **A mention carries no mode**: `@Profile/Activity/Ratings`. A mention says only which place it is about, and which mode it was seen in is
  set by where that section started (`entry:`). The report marks that line with that mode and does not show it when read in another mode.

Whether to write modes or split the screen is decided by how much overlaps. If the make-up and the behaviour are mostly the same and differ in
a few places, it is modes; if only the names are alike and what they do differs, they are different screens.

## Between screens: way in, mentions, `shows:`

Screens do not stand alone. Each has a way in, and what is changed on one shows on another. These relations are written in three ways.

**`_entry.md`: the way in to that screen.** It is written once, in the screen's directory. `setup` opens the app, and the steps from there to
the screen follow. If the address opens that screen directly, one step checking the arrival is enough.

```markdown
---
setup:
  appState: member
  deeplink: example://my
---

Opens by tapping the "Activity" tab on the profile.

1. Tap the Activity tab
2. Verify the "Activity" tab is selected
```

A scenario in the same directory that writes no `deeplink` (or `launch`) in its `setup` starts after coming in this way. So does a scenario in
a directory underneath that has no `_entry.md` (a part of the screen). The runner replays the trace of `_entry.md` without the model, so the
scenario's steps start with what is done on that screen, and the video starts from that screen too. When the way in changes there is one place
to fix, and when it breaks there is one failure. That screen's scenarios do not run and the report says so.

- A scenario seen from another account writes only `appState` in `setup`. It comes in the same way as that account.
- A scenario that has to start from another address writes its own `deeplink` as before. That scenario does not go through this way in.
- For a scenario in another directory (a bundle for an issue, say) to start this way, write `entry: screen` in `setup`.
- `_entry.md` has steps only. No sections, `values` or `states`. It has to be recorded first, and a recording (`--mode llm`) runs this file
  first when needed.
- The last step of `_entry.md` is also what says "this screen is back": after replaying a way in the runner kills the app in the
  background, reopens it, and looks for what that step was held by. End the way in on a check of something only this screen has.

**`@screen`: this check is about that screen too.** In the description or a section description, write another screen's name (its directory
name) after `@`. The name may contain spaces and text may follow it directly (`@Edit profile's link`). A screen that does not exist is reported
when the runner reads the file. The scenario is written once, on the screen where the action happens, and the report shows that check on the
page of the screen written too. Do not write it in steps.

A check that walked there by tapping appears under **"Ways in"** of the screen written: `Tapping a poster goes to that title's @Title detail.`

**`shows:`: what is changed here shows on that screen.** One rating shows on the activity tab and on the calendar too. Whether it
shows there is **a check of the screen it shows on**. Write it as a file in that screen's place, and let the section that makes the change
name that file in a `shows:` block under its steps, with what to look for.

```markdown
## Rate

Tapping a star saves that score.

1. Tap 4 stars
2. Verify "Log a rewatch" is visible

shows:
  Profile/Activity/Ratings/new rating: Dune
  Profile/Calendar/new entry

## Delete

Tapping the same score again removes the rating.

1. …
```

`Profile/Activity/Ratings/new rating.md` writes only what is seen in that place.

```markdown
The title just rated comes first in the area.

1. Scroll down to find "$title"
2. Verify "$title" is visible
```

- Under `shows:`, each indented line is one check: that file's path (from the screen's name, without `.md`), then `: ` and what it is to
  look for, written without quotes. A check with nothing to be handed is the path alone. One block may name several places.
- The receiving file writes what it is handed as `$name`, in quotes where it is text on screen (`"$title"`). It names one thing, and the
  name is its own to choose: the block does not repeat it. Korean particles written after `$name` are fitted to the value automatically. It
  has no sections, `values` or `states`.
- When that section ends, the runner opens the receiving file by the `_entry.md` of its place and runs it, then runs the remaining sections
  (Delete). The receiving file does not run by itself; it runs once for each scenario that hands over to it. Its steps are kept in the trace
  of the scenario that hands over.
- The sections after it run even when that check is FAILED. It is so that not showing on one screen does not stop the other screen from
  being looked at, or leave what was written undeleted. The scenario is FAILED all the same.
- The report reads and counts that check only on the screen it shows on: in **"Change checks"** at the top of the place it was seen, by the
  name of the section that made the change (`Title detail › Rate`) and the sentence seen there. The screen that makes the change keeps only
  the sections that happen there (Rate, Delete). The check's steps and its part of the video are on a page of its own, which starts with
  the change it came to see; the page of the scenario that makes the change has a line for it where it ran, with whether it passed.
- Whether a screen that was open **has changed when come back to** is a scenario of the screen that shows it. Leave that screen, make the
  change, and come back.
- What happens **when what showed there is tapped** is a scenario of the screen that shows it too. Do not chain it to the scenario that
  makes the change: tap by order on that screen: `Tap the first title`.

**A section's `setup`: this section starts somewhere else, or as another account.** Use it when one stage of the flow happens somewhere
other than where the scenario starts. `appState: account` sees it as that account, `entry: screen` goes in by that screen's `_entry.md`, and
`deeplink: address` opens that address. Do not use it to see whether something shows on another screen: that is a `shows:` block.

## trace: what a replay looks at

When the model takes a scenario through to the end, that run is kept as `<name>.trace.json` at the md's path under the `traces/` of its
module (`feature/search/src/simulTest/search/search-query.md` →
`feature/search/src/simulTest/traces/search/search-query.trace.json`). For every step it holds the
actions the model made (what it tapped and typed) and **the evidence of the step**: what the model, asked after the step passed, pointed
at on the screen as showing it. A replay makes the same actions again without the model and looks only at whether the evidence is on the
screen when the step ends. If any one is missing, that step is FAILED. The report shows the same thing under each step, and a click on it
stops the video with the element outlined: what is drawn there is what a replay looks for.

- **The quotes of the step sentence.** Those that were on the screen when the step ended. The only evidence the author chooses directly.
- **What the model pointed at**, up to three elements a step, written down as the thing about it that stays:
  - its selected/checked state when it has one, or the state the step took from it (a like pressed again);
  - else the resourceId of the view the step opened: the outermost id on it or around it that was not on screen before;
  - else, for an element that kept its id and changed its words (a button that reads "Follow", then "Unfollow"), the words;
  - else the outermost resourceId around it, and its own label only when there is no id there.

  A step that scrolled keeps to its quoted scroll target: where a scroll stops differs every time.

**Evidence is only as good as the app's ids.** A resourceId (a Compose `testTag`, a view id) names a view whatever it shows, so evidence
written down as an id says which view the step brought and holds on another day's data: a rating in a list cell becomes the list's id.
Without an id the evidence is words as they read (a count, a title), and a replay breaks on the day they read otherwise; for an element
with no name it is nothing. Putting testTags in the app is part of writing the scenario, not something to ask for afterwards.

When writing, it follows that:

- A check without quotes is held by what the model pointed at for it, usually the list or the card it looked at. Text that changes every
  time put in quotes passes the recording and breaks only the replay.
- The app's ids (testTag) work without being written in steps. They are what the evidence is written down as, and a replay finds the
  tapped element again by its id first, and by the label it had in the recording when it has none. A control with no id whose label
  changes (a button that carries a count) is not found again: give it a testTag in the app. A Compose testTag shows as `resourceId` only
  on a screen with `testTagsAsResourceId = true`.
- The trace is committed together with the md. After changing steps, record again.
- The md and its trace are in two trees. When you rename, move or delete an md, do the same to its trace under `traces/` (or delete
  the trace and record again). `simul list` names the traces left with no md at their path.

## Checks after writing

- For every step: **had this action not taken, would this step have been FAILED?** The most dangerous thing is not a failure but a false
  pass. The same of the replay: read what each step is held by, and tag the app where it is poor ("Running it" below).
- For every check: **had what the description says not happened, would this check still pass?** Text beside it picked to have something to
  quote, something that was on the screen before the tap, and the first screen come back to after going away all pass.
- The last step closes by checking the result with a fixed anchor.
- A label that was on the previous screen too is no evidence of arrival. Use text only the screen arrived at has.
- Screen, behaviour and state do not overlap with an existing scenario. If the steps that get to the screen are repeated in every scenario,
  move them to `_entry.md`.
- Cover the steps and read only `name`, the description, and the section titles and descriptions in turn. Someone who does not know the
  screen can picture the behaviour, and nothing is said twice.
- **Look at changes that stay on the server.** A state snapshot puts back the app's data only, and the account's server data stays as it
  is. A value that is entered and saved gets candidates under `values` ("Values that must differ every run" above). An action that turns
  something on and off, like following or blocking, is written both ways as sections in one file, with the body's `setup:` block
  (`ensure` / `by`) bringing about the starting state ("One flow in one file" above).

## Running it

```bash
simul run search/search-query.md --mode both   # the model records, and if it passes that trace is replayed at once without the model. Paths start at the screen's name
```

It is done only when the recording and the replay are **both PASSED**. What runs every day is the replay, and the model getting through and
that trace replaying are different matters. No HTML and no video are made. The model's turn log for each step (tool calls and the reason
reported) streams on stdout, and each run prints one line, `PASSED|FAILED: <name> (…ms, report: <dir>)`. Given several files, the number
passed and, for every failed scenario, the step it stopped at, the reason and the report path are printed again at the end. Without `--mode`
it only replays when there is a trace and SKIPs when there is none, so while writing or changing, always `--mode both`.

**Read what a scenario that passed is held by.** Under `why:` the recording prints the evidence of each step (`step 3 held by: …`), and
the HTML report shows the same as chips under the step. For each step ask two things: would it still be there had the step done nothing,
and will it still read the same next month. `held by nothing`, a text that is content (`4개`), an id that is the whole screen
(`recyclerView`) or was there before the step: put a testTag on the view the step opens or changes (the sheet, the list, the section),
build, record again and read the evidence again. A tag is named for the view (`filter_sheet`, not the scenario), and every cell of a list
gets the same one. When everything is done, report together which element got which tag.

**When writing several, get one of each kind through the replay first.** Scenarios of the same shape (switching tabs, scrolling to find,
typing then saving, going in and coming back) break for the same reason. Writing all of them and running them at once shows the same failure
as many times as there are.

**Only the scenarios written or changed are run.** Do not run all the scenarios on your own. It takes long, so even when you want to check
everything while wrapping up, or changed the app and worry about other scenarios, ask first whether to run them.

When it fails, look in `<dir>` (`.simul/reports/<stamp>/`):

- `result.json` — `status`, `reason` (the reason the model wrote in 15 words) and `evidence_expected`/`evidence_found` of `steps[]`. Which
  step it stopped at and what the model saw ends here. A replay's `reason` of `replay broken: evidence not on screen: …` means that what was
  there at the end of that step when recorded was not there when replayed.
- `layout/NN.json` — the layout when that step ended. If a label was written wrong, the actual `text`/`contentDesc`/`resourceId` is here.
- `steps/NN.png`, `screenshots/` — the screen at the end of each step and at each action. Where the model wandered.
- `logcat.txt` — crashes, the deeplink being received, `Fully drawn`.

What to fix is one of three. If a label or an anchor was wrong, the scenario. If one step held several actions and the model wandered, split
the step. If it was written as the scenario and the app behaved differently, the app, and the scenario stays as it is.

When the recording passes and only the replay breaks, first see whether what that step is held by is text that changes every time: a quoted
anchor, or evidence written down as words for want of an id (then tag it). If it is fixed and it still breaks, it is the runner's problem. Do not get it to pass by removing the step or making a way round: report it
with the report path.

The HTML report to show people is `simul report <file>`; to run by hand or to make a state snapshot, `simul` (the TUI).
