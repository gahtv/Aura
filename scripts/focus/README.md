# Local Android TV focus fixture

Use a disposable Jellyfin server and a separate TV emulator, not an existing personal account. Requirements: Docker, FFmpeg with the MP3 encoder, Python 3.9+, a configured Android SDK/TV AVD, and the repo's JDK/Gradle environment.

From the repo root:

```sh
python3 scripts/focus/seed-focus-fixture.py
docker run -d --name aura-focus-jellyfin -p 127.0.0.1:8096:8096 \
    -v aura-focus-config:/config \
    -v "$HOME/focus-fixture/Music:/music:ro" jellyfin/jellyfin:10.11.6
```

Open `http://127.0.0.1:8096` on the host. Complete the startup wizard with a new local-only account. Add a Music library pointed at `/music` and scan it. There should be 41 tracks across four albums and three artists; **Long D-pad Record** has 26 tracks. Create two playlists in the web UI: **Focus Queue Mix** with at least seven tracks, and **Focus Long Playlist** with the long album's 26 tracks. For biography tests, use Edit metadata in Jellyfin to give **Long D-pad Record** and **Amber Ensemble** long, multiline overviews. Artwork and synced lyrics are seeded by the generator. Don't enable port mapping on the router.

Start the Android TV AVD, build and install:

```sh
"$ANDROID_HOME/emulator/emulator" -avd tv -gpu swiftshader_indirect -no-snapshot -no-audio
# In a separate terminal:
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.hans.aura/.MainActivity
```

On the emulator, sign in at `http://10.0.2.2:8096` with the disposable account. Use `ANDROID_SERIAL` if more than one device is connected. Never publish dumps or screenshots of credentials or linking codes.

```sh
# Get ITEM_ID from the web UI's item URL when needed. This skips navigation setup;
# do not substitute a deep link when the case is testing D-pad navigation itself.
python3 scripts/focus/focus-open-fixture.py MusicAlbum ITEM_ID
python3 scripts/focus/focus-tv.py dump
python3 scripts/focus/focus-tv.py trace album-right right
python3 scripts/focus/focus-tv.py shot rewrite/album-right
```

The default evidence folders are `~/focus-traces` and `~/focus-shots`; use `--output /path` before the subcommand to change their parent. `trace` sends Android key events, accepts `hold-ok` and e.g. `wait0.5`, and clears logcat on the chosen device so the output contains just the case's `AuraFocus` events.

For multi-row and page-boundary checks, add 66 short albums from distinct artists to the disposable library, then rescan:

```sh
python3 scripts/focus/seed-focus-fixture.py --matrix-grids
```

For a scripted six-key replay, start on the first target and pass a JSON plan (see `replay-matrix.py --help` for the schema). Each case can set up its target using remote keys and assert a trace pattern for the outcome. The runner records missing cells and returns nonzero for mismatches.

```sh
python3 scripts/focus/replay-matrix.py plan.json --output "$HOME/focus-matrix"
```

For Mirror Link cases, forward the emulator's Mirror port with `adb forward tcp:8099 tcp:8099`, and from another terminal run `curl -sS -X POST 'http://127.0.0.1:8099/pair/request?name=Focus%20fixture' -o /dev/null`. Decide Allow/Deny on the emulator; do not log the response token. Stop only the disposable server if testing a backend outage; restart it afterward.
