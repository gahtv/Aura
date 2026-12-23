<div align="center">

# Aura

**A native Android TV music player for [Jellyfin](https://jellyfin.org), [Navidrome](https://www.navidrome.org) (OpenSubsonic), and [Plex](https://www.plex.tv), built around Dolby Atmos.**

Aura streams your self-hosted music library straight to the living room: E-AC-3 JOC
(Dolby Atmos) is direct-played and bitstreamed to your receiver untouched, and every
screen is designed for a D-pad, a sofa and a 10-foot view.

![Platform](https://img.shields.io/badge/Android%20TV-API%2026%2B-3ddc84)
![Kotlin](https://img.shields.io/badge/Kotlin-2.x-7f52ff)
![Compose TV](https://img.shields.io/badge/Compose%20TV-Material%203%20Expressive-4285f4)
![Version](https://img.shields.io/badge/version-0.8.0--alpha.1-orange)
![License](https://img.shields.io/badge/license-MIT-lightgrey)
[![Crowdin](https://badges.crowdin.net/aura-music-player/localized.svg)](https://crowdin.com/project/aura-music-player)

![Aura Home on Android TV](docs/images/home.jpg)

[Features](#features) · [Getting started](#getting-started) · [Architecture](docs/ARCHITECTURE.md) ·
[Roadmap](docs/ROADMAP.md) · [Aura Remote](https://github.com/gahtv/aura-remote)

</div>

---

## Why Aura

- **Atmos first.** Aura asks your server (Jellyfin, Navidrome or Plex) for the original
  file and hands the bitstream to Media3, so an Atmos-capable TV/HDMI/AVR chain gets the
  real thing. No transcoding, no in-app volume, no crossfade.
- **Built for the remote.** Visible focus rings, predictable D-pad movement, BACK that
  restores your place, and a side rail that opens only with an explicit remote action.
- **Looks like your music.** Artist, album and Now Playing screens take their colour
  scheme from the artwork, and covers glide between screens.

## Features

### Dolby Atmos, clearly marked

Albums and tracks that carry an E-AC-3 JOC stream get an **ATMOS** badge everywhere
they appear: library grids, album and artist pages, genre pages, track rows and Now
Playing. One tap on the Atmos filter shows only Atmos releases, and Home has a
**Your Atmos** shelf. When a library holds both the standard and the Atmos release,
both stay visible; the Atmos one is the badged tile.

| Library with Atmos badges | Atmos album |
|---|---|
| ![Albums grid with ATMOS badges](docs/images/library-atmos.jpg) | ![Atmos album detail with DD+ • ATMOS badge](docs/images/album-atmos.jpg) |

### Now Playing and lyrics

A full-screen player with an artwork-tinted background, a seek bar that waves while
music plays, ±10 s jumps, shuffle, repeat, radio, a sleep timer and an "up next" peek.
An optional visualizer (Settings > Visualizer) adds spectrum bars or waves in the colours
of the artwork, or turns the seek bar into the waveform of the whole track.
Lyrics are synced from your server (Jellyfin cues/LRC/TTML, Navidrome OpenSubsonic
lyrics, or Plex sidecar lyric streams), with karaoke-style word highlighting, duet
colours, translations beneath the lead line, instrumental-break notes and a per-track
timing nudge. Online lookup via [LRCLIB](https://lrclib.net) is available and off by
default.

| Now Playing | Word-synced lyrics |
|---|---|
| ![Now Playing an Atmos track](docs/images/now-playing-atmos.jpg) | ![Karaoke lyrics](docs/images/lyrics.jpg) |

### Browse the whole library

| Navigation rail | Genres |
|---|---|
| ![Expanded navigation rail](docs/images/navigation-rail.jpg) | ![Genre grid](docs/images/genres.jpg) |

- **Home** — a featured album, recently played, recently added, recently played
  artists, Your Atmos, artists and playlists, built from lazy rows. Show, hide and
  reorder the rows in Settings > Home screen, and pin playlists to a row of their own
  by holding OK on them.
- **Library** — Albums, Artists, Tracks and Playlists with sort chips, paging, an A–Z
  jump and the Atmos filter.
- **Genres, Liked and Search** — first-class destinations on the side rail. Search
  remembers recent terms and accepts voice input from the remote.
- **Artists** — discography, popular tracks, similar artists and server artist bios.
- **Radio** — start an instant mix from any track, album, artist or genre; when the
  queue runs out, Aura can keep the music going.

### Living-room comforts

- **Queue you can steer** — reorder, clear upcoming, smart shuffle, resume where you
  left off, sleep timer.
- **Even volume, if you want it** — optional track or album normalization from server
  loudness / ReplayGain metadata (Jellyfin and Plex). It applies to PCM output only and
  never touches a Dolby or DTS bitstream.
- **Playlists** — create, add, remove and reorder.
- **Multi-backend sign-in** — pick **Jellyfin**, **Navidrome**, or **Plex** on the login
  screen. Jellyfin supports username/password and Quick Connect; Navidrome uses salted
  MD5 OpenSubsonic tokens (plaintext passwords are never stored); Plex uses token auth.
  Saved household profiles are kept per server and backend in Settings.
- **Choose your start screen** — open on Home, Playlists, Albums, Artists, Tracks,
  Liked or Genres.
- **Choose your libraries** — switched-off libraries are never queried, so their
  music never appears on Home, in search or in the caches.
- **Android TV integration** — a Home-screen channel with recent and Atmos albums,
  system-wide search results, and `aura://item/…` deep links. Backends whose artwork
  URLs carry auth parameters (Navidrome) stream launcher art through a read-only local
  `ContentProvider` proxy so credentials never leave Aura.
- **Music screensaver** — select Aura in the TV's screensaver settings for a drifting
  cover, synced lyrics or a full-screen visualizer, and a clock when nothing plays.
  Settings > Screensaver can also show it inside Aura while music plays.
- **Remote control** — Aura is a Jellyfin "Play On" target for any Jellyfin client, and
  serves a paired LAN link for **[Aura Remote](https://github.com/gahtv/aura-remote)**,
  a browser remote with queue, lyrics and on-screen mirroring.
- **English and Italian** — the interface follows the TV's language. Help translate Aura into
  more languages on [Crowdin](https://crowdin.com/project/aura-music-player).
- **Fast starts** — library lists and the Atmos catalogue persist in a Room cache
  (24-hour lifetime, refreshable from Settings), and release builds ship a baseline
  profile. The optional **Fast library index** (Settings > Library) keeps the whole library
  list on the device, so browsing, sorting and search don't wait for the server.
- **Smart playlists** — rule-based playlists (genre, artist, years, favourites, plays, date added)
  in the Playlists tab, made with the remote and kept on the device. They need the Fast library index.

## Supported backends

| Capability | Jellyfin | Navidrome (OpenSubsonic) | Plex Media Server |
|---|---|---|---|
| Sign-in | Username/password, Quick Connect | Username/password (salted MD5 token) | `X-Plex-Token` |
| Direct play | Yes | Yes (`raw=true&format=raw`) | Yes (`/library/parts/...`) |
| Dolby Atmos catalog & filter | Yes | — | Yes |
| Browse, search, genres, favorites, playlists, radio | Yes | Yes | Yes |
| Server lyrics (+ optional LRCLIB) | Cues, LRC, TTML | `getLyricsBySongId` / `getLyrics` | Sidecar lyric streams |
| Play reporting / scrobbling | Live state + history | Scrobble + history | Scrobble + history |
| Launcher artwork | Direct URL | Local read-only proxy (`ArtworkProxyProvider`) | Direct URL |
| "Play On" remote target | Yes | — | — |
| Follow-up enhancements | — | [#202](https://github.com/gahtv/Aura/issues/202) | [#203](https://github.com/gahtv/Aura/issues/203) |

## Getting started

### Requirements

| | |
|---|---|
| Device | Android TV / Google TV, Android 8.0 (API 26) or newer |
| Server | Jellyfin (developed and tested against 12.x), Navidrome / OpenSubsonic, or Plex Media Server |
| Atmos | E-AC-3 JOC files (usually `.m4a`) and an HDMI chain that passes Atmos through |
| Build | JDK 17, Android SDK platform 37.1, the bundled Gradle 9.3.1 wrapper |

### Build and install

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk

./gradlew :app:assembleDebug     # quick builds for the emulator
./gradlew :app:assembleRelease   # what goes on a real TV (R8 + baseline profile)

adb -s <serial> install -r app/build/outputs/apk/release/app-release.apk
adb -s <serial> shell am start -n com.hans.aura/.MainActivity
```

Release builds are signed with the debug key on purpose, so they install over debug
builds with `adb install -r`. Benchmark and judge playback on release builds; debug
builds are much slower on TV hardware.

The scripts in `scripts/` (`install-emulator.sh`, `deploy-streamer.sh`, `check.sh`)
source `scripts/common.sh`, whose defaults match the author's macOS paths and device
serials. Override `JAVA_HOME`, `ANDROID_HOME`, `ADB`, `EMULATOR_SERIAL` or
`STREAMER_SERIAL` in the environment on other machines, or run the Gradle commands
directly.

### Sign in

Choose **Jellyfin**, **Navidrome**, or **Plex** at the top of the sign-in card (prefer
`https://` whenever your server supports TLS; use plain `http://` only on a trusted home
LAN so credentials and tokens are not sent in cleartext):

- **Jellyfin** — enter your server address (for example `https://jellyfin.example.com` or
  `http://192.168.1.20:8096` on a trusted LAN) and sign in with a username and password, or
  choose **Sign in with a code** to approve the TV from another Jellyfin client via Quick
  Connect.
- **Navidrome** — enter your server address (for example `https://music.example.com` or
  `http://192.168.1.20:4533` on a trusted LAN) and your username and password. Aura derives
  a salted MD5 Subsonic token and never stores your plaintext password.
- **Plex** — enter your server address (for example `https://plex.example.com` or
  `http://192.168.1.20:32400` on a trusted LAN) and your Plex token (`X-Plex-Token`).

### Is Atmos actually reaching my receiver?

Your server showing "Direct Play" only means Aura requested the original file. Whether the
TV passes the bitstream through or decodes it to PCM is decided on the device, so the
receiver's display (Dolby Atmos, not PCM or multichannel) is the final word. Aura's
playback log tag is `AURA_PLAY` (`adb logcat -s AURA_PLAY`). An emulator cannot prove
passthrough.

## Configuration

Aura needs no API keys for Jellyfin, Navidrome, or Plex. Optional settings live in a
gitignored root `.env`, copied from `.env.example`:

```bash
cp .env.example .env
# LRCLIB_APP_ID=your-app-id   # optional client id sent with online lyrics lookups
```

Each `KEY=VALUE` line becomes a `BuildConfig` string at build time, and builds without
`.env` still compile. Online lyrics lookup is off by default; when enabled it sends
track, artist, album and duration to LRCLIB. Never commit `.env` or put keys in source.

## Development

```bash
./gradlew --max-workers=2 :app:compileDebugKotlin --rerun-tasks
./gradlew --max-workers=2 :app:lintDebug
./gradlew --max-workers=2 :app:testDebugUnitTest
```

Lint runs against a checked-in baseline, so any new lint error fails the build. The
JVM suite (Robolectric where Android is needed, no device) covers the data layer,
lyrics parsing, playback clock and queue rules, focus behaviour and theming.

| Read next | |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | How the app is wired and the invariants that keep it working |
| [Focus migration guide](docs/focus-migration-guide.md) | Focus contracts, Robolectric D-pad tests and TV fixture replays |
| [Contributing](CONTRIBUTING.md) | Ground rules, device checks, baseline profile regeneration |
| [Lyrics formats](docs/LYRICS.md) | Supported lyric sources, timing rules and limits |
| [Remote control](docs/REMOTE-CONTROL.md) | Jellyfin remote target and the LAN mirror-link protocol |
| [Roadmap](docs/ROADMAP.md) | What's shipped, what's next, what's out of scope |
| [Release notes](docs/release-notes-main.md) | Notes for the current source version and earlier releases |

## Translations

Translations for Aura (and [Aura Remote](https://github.com/gahtv/aura-remote)) are managed on
[Crowdin](https://crowdin.com/project/aura-music-player). To add a new language or improve an
existing translation, head to Crowdin — no pull request needed.

## AI usage

Aura was built with AI assistance: an AI agent wrote essentially all of the code under
the author's direction and testing. It works on the author's hardware but has had no
security review. Details in [AI_USAGE.md](AI_USAGE.md).

## License

MIT — see [LICENSE](LICENSE).
