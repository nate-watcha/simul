# Running and reading

The trace a recording leaves and what a replay looks at, how to run, and how to read the result and the evidence and fix what is wrong. Read
it before running a scenario, and when one fails or only its replay breaks.

## trace: what a replay looks at

When the model takes a scenario through to the end, that run is kept as `<name>.trace.json` at the md's path under the `traces/` of its
module (`feature/search/src/simulTest/search/search-query.md` →
`feature/search/src/simulTest/traces/search/search-query.trace.json`). Where `config.yaml` has `traces.dir`, every module's traces are
under that one directory instead (→ `<dir>/feature/search/simulTest/search/search-query.trace.json`). For every step it holds the
actions the model made (what it tapped and typed) and **the evidence of the step**: what the model, asked after the step passed, pointed
at on the screen as showing it. A replay makes the same actions again without the model and looks only at whether the evidence is on the
screen when the step ends. If any one is missing, that step is FAILED. The report shows the same thing under each step, and a click on it
stops the video with the element outlined: what is drawn there is what a replay looks for.

- **What the model pointed at**, up to three elements for a step that acted and five for one that only looked, written down as the
  thing about it that stays:
  - its selected/checked state when it has one, or the state the step took from it (a like pressed again), which the check after that
    step is held by too;
  - else, for an element that came to read what was tapped (a title that takes the name of the row tapped), that it reads what was
    tapped (`toolbarTitle reading what was tapped`), or the one part of it that reads so (`my_profile_name reading name_text of what was
    tapped`, a profile opened from a row that holds the name). A replay compares it with what that part reads in its own run, so
    another day's row passes, and another one's screen or a tap that did nothing does not. It holds for the step that tapped and the
    checks straight after it. The words have to be the same, and the part has to be the only one in the row that reads them and have
    an id of its own: otherwise the element is written down as below. A replay whose row has no such part does not compare, and says so;
  - else the resourceId of the view the step opened: the outermost id on it or around it that was not on screen before;
  - else, for an element that kept its id and changed its words (a button that reads "Follow", then "Unfollow"), the words; when those
    words were already on the screen and are not what was tapped (a title that takes the name of the page coming next), that the id
    reads otherwise than before the step (`a change of toolbarTitle`), which a replay compares with what it read before the step in
    its own run, so another day's page passes and a tap that did nothing does not;
  - else, for what was already there (a check looks at a screen that did not change), its own resourceId, or the nearest one around it
    when it has none, and its own label only when there is no id there. A step that acted is not held by that: when all the model
    pointed at was there before and reads the same, the step is held by nothing and the recording says so under it
    (`not held by toolbarTitle, list: on screen before the step …`).

- **The words the step says.** When the step sentence says the words the pointed element reads (`Verify the title of the top bar is
  Series`), they are written down with it: `toolbarTitle reading "Series"`, and a replay looks for those words in that view, so a title
  that reads otherwise does not pass, and neither do the same words somewhere else on the screen. This is how the author says which
  text a replay is to look for: write it in the step as the screen shows it. It takes the place of `reading what was tapped`. An
  element with no id is held by the words alone. A state on an id that several share is written down by the words too
  (`People=selected`, where `text1=selected` would pass for whichever tab is selected). Quotes around the words change one thing only:
  a part of a label in quotes (`Verify "Not enough ratings" is shown`) is held as that part, wherever the rest of the label goes;
  written without quotes, the label is held whole.

- **What the step took away.** For a step that only took something off the screen (a section folded, a sheet closed, a row deleted)
  the model points at the line that is gone, and it is written down by its id, or by its words when it has none (`banner gone`). A replay
  looks for it before the step acts and after: it fails when that was not on the screen to begin with, and when it is still there after
  the step, so a tap that did nothing does not pass and neither does another screen. It is taken only for a step that acted and did not
  scroll, and only when nothing by that name is on the screen after the step. Written down as words, it breaks on the day the words
  read otherwise, as any words do.

  The model answers with what names each element on its line of the screen (`{"label":"…","resourceId":"…"}`, `{"item":"…","nth":2}`),
  and an answer is read as it is written. A line it copies from what is gone is looked for on the screen before the step. When what
  it answered names nothing on either, or it gave no answer, nothing is taken
  in its place: the step keeps what else the model named, and the recording says so under the step, with the answer as
  it came (``the model answered `…`: that names no element on screen …``, `the model gave no answer to what holds the step …`). The
  report says the same beside the step.

  When several on the screen share that id and it is inside a group whose id is repeated too (the wish button of every row of a
  list), it is written down with the row it is in, the row's id and its place among them (`upcoming_item #1 › btnWish=checked`), and a
  replay looks inside that row only: another row's button neither passes for it nor fails it. That takes a testTag on the row.

  A step that scrolled is held only by an element whose words the step says (`Scroll down to find Age rating` →
  `info_list reading "Age rating"`): where a scroll stops differs every time, so what else came into view is not kept.

**Evidence is only as good as the app's ids.** A resourceId (a Compose `testTag`, a view id) names a view whatever it shows, so evidence
written down as an id says which view the step brought and holds on another day's data: a rating with no id of its own becomes the id
of the cell it is in, or of the list. Without an id the evidence is words as they read (a count, a title), and a replay breaks on the
day they read otherwise; for an element with no name it is nothing. Putting testTags in the app is part of writing the scenario, not
something to ask for afterwards.

When writing, it follows that:

- A check is held by what the model pointed at for it: the element that reads the words the step says, and where the step says none,
  usually the list or the card it looked at. A list that had rows in the recording has to have something in it in a replay, whichever
  rows and however many: an empty list is `something in list` not on screen. Text that changes every time written into a step passes
  the recording and breaks only the replay.
- The app's ids (testTag) work without being written in steps. They are what the evidence is written down as, and a replay finds the
  tapped element again by its id first, and by the label it had in the recording when it has none. That label has to be all the
  element reads: a recorded `Follow` is not found in a button that now reads `Unfollow`, and the step breaks there instead of tapping
  it. Only a part the step quoted (`Tap "results"` on `12 results`) is found wherever it is read. A control with no id whose label
  changes (a button that carries a count) is not found again: give it a testTag in the app. A Compose testTag shows as `resourceId` only
  on a screen with `testTagsAsResourceId = true`. It shows wherever it is put, also on a group that reads nothing and does nothing (a row,
  the column around a section); a view's id shows only on a view that reads or does something.
- The trace is committed together with the md. Where `config.yaml` has `traces:`, there is nothing to commit: its `after` command keeps
  what a recording wrote, and its `before` command fetches the traces ahead of a run. After changing steps, record again.
- The md and its trace are in two trees. When you rename, move or delete an md, do the same to its trace, at the same path where the
  traces are (or delete the trace and record again). `simul list` names the traces left with no md at their path.

## Running it

```bash
simul run search/search-query.md --mode both   # the model records, and if it passes that trace is replayed at once without the model. Paths start at the screen's name
```

It is done only when the recording and the replay are **both PASSED**. What runs every day is the replay, and the model getting through and
that trace replaying are different matters. No HTML and no video are made. The model's turn log for each step (tool calls and the reason
reported) streams on stdout, and each run prints one line, `PASSED|FAILED: <name> (…ms, report: <dir>)`. Given several files, the number
passed and, for every failed scenario, the step it stopped at, the reason and the report path are printed again at the end. Without `--mode`
it only replays when there is a trace and SKIPs when there is none, so while writing or changing, always `--mode both`.

**A step may come back UNVERIFIABLE.** That is a check that asks what the screen does not say: what kind of thing an item is, when no text
on it says so. It is neither passed nor failed, so the scenario goes on and still reads PASSED, and a replay holds that step by nothing.
Such a check checked nothing: write it as something the screen shows, or take it out.

**Read what a scenario that passed is held by.** Under `why:` the recording prints the evidence of each step (`step 3 held by: …`), and
the HTML report shows the same as chips under the step. For each step ask two things: would it still be there had the step done nothing,
and will it still read the same next month. `held by: nothing`, a text that is content (`4 items`), an id that is the whole screen
(`recyclerView`) or was there before the step: put a testTag on the view the step opens or changes (the sheet, the list, the section),
build, record again and read the evidence again. A tag is named for the view (`filter_sheet`, not the scenario), and every cell of a list
gets the same one; what is each a thing of its own (the tabs of a tab row) gets a tag of its own. A state held by an id that several
share with no row around each cannot say which of them: the recording says so under the step
(`text1=selected does not say which: 3 on screen share the id text1 …`), and the tags are what to fix. A step under which the recording
says the model's answer was not on the screen lost the element the model meant: record again. When everything is done, report together
which element got which tag.

When it fails, look in `<dir>` (`build/reports/simul/runs/mobile/<name>-<stamp>/`; a TV scenario's is under `runs/tv/`):

- `result.json` — `status`, `reason` (the reason the model wrote, in a line) and `evidence_expected`/`evidence_found` of `steps[]`. Which
  step it stopped at and what the model saw ends here. A replay's `reason` of `replay broken: evidence not on screen: …` means that what was
  there at the end of that step when recorded was not there when replayed; with `… gone` in it, that what the step took away was not
  there before the step, or was still there after it.
- `layout/NN.json` — the layout when that step ended. If a label was written wrong, the actual `text`/`contentDesc`/`resourceId` is here.
- `steps/NN.png`, `screenshots/` — the screen at the end of each step and at each action. Where the model wandered.
- `logcat.txt` — the device log over the scenario: the deeplink being received, `Fully drawn`, what the app logged around the failure.

A `reason` that says `the app crashed: …` or `the app stopped responding (ANR): …` is the app's own doing: the runner found it in the device
log when the step failed. The exception and the frame that threw it are in the reason, the stack under it in the run's output (`crash:`
lines) and in that step's `crash`. The scenario stays as it is; the app is what to fix.

Which of the three it is to fix shows here: a label or an anchor that was wrong is the scenario's, and a step that held several actions,
where the model wandered, is split. When it was written as the scenario and the app behaved differently, the scenario is not rewritten
to what the app does to get it to pass.

When the recording passes and only the replay breaks, first see whether what that step is held by is text that changes every time: words
the step says that are content, or evidence written down as words for want of an id (then tag it). If it is fixed and it still breaks, it is the runner's problem.
Do not get it to pass by removing the step or making a way round: report it with the report path.

The HTML report to show people is `simul report <file>`; to run by hand or to make a state snapshot, `simul` (the TUI).
