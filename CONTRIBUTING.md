# Contributing

Personal project, but PRs are welcome. Ground rules:

- Use JDK 17 and the Gradle wrapper. Run compile, lint and JVM tests as described in
  [README.md](README.md#development); `scripts/check.sh` first needs its shared macOS paths
  adapted on other machines. For focus changes, add Robolectric D-pad coverage and
  do a short TV smoke check with the [focus fixture](scripts/focus/README.md).

- **Verify on a release build** before claiming a perf or playback fix — debug builds are
  not representative of TV hardware behavior.
- **No hardcoded secrets.** API keys go in a gitignored root `.env` (see `.env.example`);
  they surface as `BuildConfig` fields.
- Follow the existing patterns: Navigation 3 back-stack navigation in `AppRoot`, shared
  `JellyfinClient` `Json` with `encodeDefaults = true`, overlays at screen root,
  `docs/ARCHITECTURE.md` has the full list of invariants.
- Route browse work through `SourceQueries` / `MusicSource`; keep backend-specific
  implementation (`data/Jellyfin*`, `data/navidrome/`, `data/plex/`) in the data layer.
  Use the shared theme typography and shape tokens.
- For lyric changes, preserve the [format and timing rules](docs/LYRICS.md).
  Parser coverage lives in `LyricsStoreTest`, `TtmlLyricsTest` and `LyricBreaksTest`;
  changes to lyric presentation also need device checks.
- User-visible text goes in `app/src/main/res/values/strings.xml`. English alone is enough
  for code PRs (see [Translations](#translations) below). Keep labels short for the TV rows.
- Keep the user-visible UX rules: unmistakable focus outlines, ~120dp bottom spacer so
  the now-playing bar never covers the last row, BACK restores exact focus + scroll.
  Use the coordinator and runtime for focus handoffs and the
  [focus migration guide](docs/focus-migration-guide.md) for new focus contracts.

**Anti-slop engineering rules:**

- **No speculative abstractions (YAGNI).** Build for shipped features and concrete backends.
  Do not add factory patterns, plugin seams, or decoder/adapter infrastructure for hypothetical
  future features; abstract only when a second concrete case exists.
- **No new global stateful singletons.** Instantiate stateful stores in `AppContainer` (or a
  replaceable `SessionScope`) and pass them via constructors. Do not add new mutable global
  `object` stores that require manual `.clear()` lists on sign-out or profile switch.
- **Cap file sizes (~350 lines) and refactor before adding.** Before adding a feature to an
  oversized file (> ~350 lines), split its responsibilities into clean modules first, keep
  tests green, and only then add the new feature.
- **No silent catch blocks or unverified comments.** Every `catch` / `runCatching` must either
  propagate an error state to the UI/caller, retry with backoff, or carry a 1-line comment
  justifying why dropping the failure is safe. Never trust comments—verify referenced callers,
  symbols, and invariants exist in code.
- **No hand-rolled protocols or security boundaries.** Never write raw TCP/HTTP parsers,
  custom auth schemes, or custom serialization from scratch when a small, standard library
  exists.

### Translations

To add a new language or improve existing translations, head to
[Crowdin](https://crowdin.com/project/aura-music-player) — manual translation PRs are no longer
needed. New English strings in `app/src/main/res/values/strings.xml` surface automatically in
Crowdin, and completed translations (`app/src/main/res/values-<locale>/strings.xml`) come back as
a single maintained PR.

Code PRs only need to add or update English strings in `app/src/main/res/values/strings.xml`.
Missing translations fall back to English at runtime.

### Regenerate the Baseline Profile

Connect a disposable Android TV device or emulator (API 33+ or rooted API 28–32), install Aura with
`./gradlew :app:installRelease`, and sign in to a Jellyfin music library. Set the device to
English: the profile and the benchmarks find controls by their English labels. Pick
a playable album visible on Home without scrolling. With that device still
connected, run:

```sh
./gradlew :app:generateReleaseBaselineProfile -Pandroid.testInstrumentationRunnerArguments.profileAlbum="Your Album"
```

Commit the updated generated rules. Generation tests a non-minified build and
uninstalls the app from the device afterward, clearing its local data. Ordinary
release builds use the checked-in profiles and require no device or server.

### Run the Macrobenchmarks

`AuraBenchmarks` in `baselineprofile/` measures cold startup (with and without the
baseline profile), D-pad scrolling on Home and Library, opening an album, an artist and
a playlist, and the time from Play to audio. Sign in to Jellyfin on the connected
device, then pass the titles of an album, an artist and a playlist that appear on Home:

```sh
./gradlew --max-workers=2 :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.hans.aura.baselineprofile.AuraBenchmarks \
  -Pandroid.testInstrumentationRunnerArguments.benchAlbum="Your Album" \
  -Pandroid.testInstrumentationRunnerArguments.benchArtist="Your Artist" \
  -Pandroid.testInstrumentationRunnerArguments.benchPlaylist="Your Playlist"
```

The task installs the minified `benchmarkRelease` build over the signed-in app and, like
profile generation, uninstalls it afterward. Results and Perfetto traces land under
`baselineprofile/build/outputs/connected_android_test_additional_output/`. Screen-load
and play-start times come from the `Aura.screenLoad:*` and `Aura.playStart` trace
sections in `util/PerfTrace.kt`. Rendering numbers from an emulator do not carry over
to TV hardware.
