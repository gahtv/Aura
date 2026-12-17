# Local Android TV focus fixture

Use these scripts to replay the [focus contracts](../../docs/focus-migration-guide.md)
on a debug build and capture `AuraFocus` handoff traces and screenshots.

Use a disposable Jellyfin server and a separate TV emulator, not an existing personal account. Requirements: Docker, FFmpeg with the MP3 encoder, Python 3.9+, a configured Android SDK/TV AVD, and the repo's JDK/Gradle environment.

From the repo root:

```sh
python3 scripts/focus/seed-focus-fixture.py
docker run -d --name aura-focus-jellyfin -p 127.0.0.1:8096:8096 \
    -v aura-focus-config:/config \
    -v "$HOME/focus-fixture/Music:/music:ro" jellyfin/jellyfin:10.11.6
```

Open `http://127.0.0.1:8096` on the host. Complete the startup wizard with a new local-only account. Add a Music library pointed at `/music` and scan it. There should be 50 tracks across nine albums and eight artists; **Long D-pad Record** has 26 tracks. For an existing fixture, rerun the generator and rescan before testing. Create two playlists in the web UI: **Focus Queue Mix** with at least seven tracks, and **Focus Long Playlist** with the long album's 26 tracks. For biography tests, use Edit metadata in Jellyfin to give **Long D-pad Record** and **Amber Ensemble** long, multiline overviews. Artwork and synced lyrics are seeded by the generator. Don't enable port mapping on the router.

For Similar Artists tests, check the genre on the **artist** metadata for Amber Ensemble, Indigo Quartet, Juniper Trio, Ochre Quintet, and Sienna Collective. If Jellyfin did not copy the Jazz genre from the audio tags, use Edit metadata to set it on those artists. Amber Ensemble's Similar Artists tab should then show the four other artists.

For the instrumental Lyrics state, enable **Look up lyrics online** and play **Flying** on **Magical Mystery Tour**. The file is a synthetic tone with no local lyrics. Its 136-second length and tags match LRCLIB recording 235031, which marks the track instrumental. This case requires LRCLIB network access.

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

To hold an uncached detail pane in loading or error, run the local fixture proxy in a separate terminal. Replace the example IDs with IDs from the disposable Jellyfin server:

```sh
python3 scripts/focus/fixture-proxy.py "$HOME/focus-fixture/proxy-mode" \
  'ParentId=ALBUM_ID|Playlists/PLAYLIST_ID/Items|AlbumArtistIds=ARTIST_ID|Artists/ARTIST_ID/Similar'
```

On the disposable TV emulator, set the proxy with `adb shell settings put global http_proxy 10.0.2.2:18096`. Write `stall` to the mode file before entering detail to hold matching requests for up to 45 seconds, or `error` to return HTTP 503 on new matching requests. Empty the file to resume normal requests, then Retry or reopen the detail. Use an uncached item or clear the disposable app's library cache first; a warm cache can hide both states. When done, restore the emulator's previous proxy setting (for a previously unset proxy: `adb shell settings put global http_proxy :0` and `adb shell settings delete global http_proxy`), then stop the proxy. The proxy is only for this local HTTP fixture, not a general internet proxy.

For multi-row and page-boundary checks, add 66 short albums from distinct artists to the disposable library, then rescan:

```sh
python3 scripts/focus/seed-focus-fixture.py --matrix-grids
```

For a scripted six-key replay, start on the first target and pass a JSON plan (see `replay-matrix.py --help` for the schema). Each case can set up its target using remote keys and assert a trace pattern for the outcome. The runner records missing cells and returns nonzero for mismatches.

```sh
python3 scripts/focus/replay-matrix.py plan.json --output "$HOME/focus-matrix"
```

For Mirror Link cases, forward the emulator's Mirror port with `adb forward tcp:8099 tcp:8099`, and from another terminal run `curl -sS -X POST 'http://127.0.0.1:8099/pair/request?name=Focus%20fixture' -o /dev/null`. Decide Allow/Deny on the emulator; do not log the response token. Stop only the disposable server if testing a backend outage; restart it afterward.
