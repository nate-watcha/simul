# Example: Now in Android

simul scenarios for Google's [Now in Android](https://github.com/android/nowinandroid) sample app, with the traces
they were recorded into. The screenshots in the main README are from this example's report.

```
.simul/
  config.yaml
app/src/simulTest/
  Onboarding/
    pick topics.md                a fresh install picks a topic and gets its feed
  For you/
    _entry.md                     the way into the feed: pick a topic, tap "Done"
    bookmark.md                   bookmarking a card keeps it under Saved
  Saved/
    _entry.md                     the way in: the "Saved" tab
    empty.md                      nothing saved yet
  Interests/
    _entry.md                     the way in: the "Interests" tab
    open topic.md                 a topic opens, and back returns to the list
  Settings/
    dark mode.md                  the chosen dark mode preference stays chosen
  traces/                         what the recordings wrote, at the same paths
    Onboarding/
      pick topics.trace.json
    …
```

Each directory is a screen. A scenario with no `launch` or `deeplink` of its own starts from its screen's
`_entry.md`, which is replayed from its trace before the scenario's first step. When a way in is replayed by itself,
simul also kills the app in the background and reopens it, and the report says whether the screen came back. Every `.md` has a `.trace.json` at
the same path under `traces/`: that is what a replay follows.

Scenarios are kept beside the code, under a module's `src/simulTest/`. This example holds no code, so everything is
in one `app/src/simulTest/`; in the app's own repository each screen would be in the module that has it
(`feature/foryou/src/simulTest/For you/`).

## Run it

1. Build and install the app. The scenarios use the `demo` flavour, which ships its data with the app, so every
   run sees the same content.

   ```bash
   git clone https://github.com/android/nowinandroid && cd nowinandroid
   ./gradlew :app:assembleDemoRelease
   adb install app/build/outputs/apk/demo/release/app-demo-release.apk
   ```

   The release build is used because Now in Android's debug build is slow enough on an emulator to time out its
   first screen. Nothing in these scenarios needs a debuggable build (that is only required for WebView content and
   for account snapshots).

2. Replay the committed traces — no model needed:

   ```bash
   cd path/to/simul/examples/nowinandroid
   simul run --all
   ```

3. Or do the whole thing — record every scenario with your model, replay the recordings, write the report:

   ```bash
   llama-server -m <a Qwen 3.8 or Gemma 4 GGUF> --jinja --port 8080     # in another terminal
   simul report
   open build/reports/simul/mobile/index.html
   ```

   `config.yaml` points at `http://localhost:8080`; change `llm.url` and `llm.model` there to use another endpoint.

The traces were recorded on a 720×1280 emulator (API 35). `display:` in `config.yaml` (`size: 720x1280`, `density: 320`) forces that
size for the run on any emulator and restores it afterwards.

## What to look at

- [`For you/bookmark.md`](app/src/simulTest/For%20you/bookmark.md): four sentences, and `@Saved` in its description
  tells the report that this check is about the Saved screen too.
- [`For you/bookmark.trace.json`](app/src/simulTest/traces/For%20you/bookmark.trace.json): what the model did, as a replay
  reads it — the element each step acted on and the evidence that has to appear afterwards.
- [`For you/_entry.md`](app/src/simulTest/For%20you/_entry.md): the onboarding steps every For you scenario would
  otherwise repeat, written once.
