# Placing it in a screen

How a scenario sits in the structure of screens: the sections of one flow and its starting state, a screen's parts and tabs, modes, and what
goes between screens (way in, mentions, `shows:`). Read it when splitting a flow into sections, when making or moving a screen's directory,
and when a scenario reaches across screens.

## One flow in one file: `##` sections and the starting state

A flow where the next stage stands on what the stage before changed is written in one file, with the steps split by `## title` into a section
per stage. Checks that do not lean on each other are not put together as sections: each gets its own file ("Screens within a screen" below).
The runner runs the sections **in file order, each one after closing and reopening the app, from the entry screen of `setup`**. The report
counts one section as one check and lists, on the screen's page, the section titles and descriptions a line each with passed or failed. On the
scenario's page they are blocks one under the other, numbered in order, each with its title, description, the video of that section and its
steps.
When one section is FAILED the sections after it do not run: they stand on what it was to change. A check that a `shows:` block hands
over to is the one exception ("Between screens" below).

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
  stage's result ([writing.md](writing.md), "The description"). Section titles must differ from each other.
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

**A tab is a place with a layout of its own.** A row is written as tabs when what is laid out under it changes from one tab to the next, so
each tab has scenarios that can only be written there. A row that keeps the same list and changes only which items are in it is a filter,
whatever widget draws it, and a filter is a control of that part: one scenario in the part's directory picks a filter and checks that the list
follows. Something that differs under one filter only is one more file there. Written as tabs, the same scenarios are copied once per filter
and the report shows the same page that many times.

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
the screen follow. If the address opens that screen directly, one step checking the arrival is enough. Which screens are opened by an
address of their own, and which from the screen they open from, is in [setup.md](setup.md), "The way in".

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
  A tab's `_entry.md` is not followed by the kill: a tab is a place in its screen, and the screen's own way in is what is checked.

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
`deeplink: address` opens that address. It is a stage like the others: when it fails, the sections after it do not run. Do not use it to
see whether something shows on another screen: that is a `shows:` block.
