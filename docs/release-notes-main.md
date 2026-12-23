# Aura 0.8.0-alpha.1 and development notes

The source declares **0.8.0-alpha.1**, version code **10**. This is a prerelease source
version, not an APK publication announcement. The earlier release notes remain a record
of their original releases, including the checks reported at the time.

## New in 0.8.0-alpha.1

### Multi-backend support and sign-in

- **Revamped sign-in screen** — choose **Jellyfin**, **Navidrome**, or **Plex** from a
  D-pad backend selector with adaptive fields, per-(server, backend) saved household
  profiles, and runtime backend switching via `BackendFactory` / `AppContainer.activateBackend`.
- **Navidrome / OpenSubsonic backend** — salted MD5 token authentication (no plaintext
  passwords stored), direct-play streaming (`raw=true&format=raw`), full library browsing,
  search, genres, favorites, playlists CRUD, instant mixes, OpenSubsonic lyrics with LRCLIB
  fallback, scrobbling, and a read-only local `ArtworkProxyProvider` for Android TV launcher
  and search artwork so Subsonic auth parameters never leave Aura.
- **Plex Media Server backend** — `X-Plex-Token` sign-in with music section discovery,
  direct-play streaming over `/library/parts/...` with dynamic per-call headers, Dolby Atmos
  catalog scanning and filtering, browsing/paging, search, genres, favorites, playlists CRUD,
  instant mixes, sidecar lyric streams with LRCLIB fallback, and scrobbling.

### Home and navigation

- **Arrange Home your way** — show, hide and reorder Home rows in Settings > Home screen;
  hold OK on a playlist to pin it to a row of its own.
- **Start screen** — choose which screen a fresh launch opens on.
- Home opens at its first row even when shelves load out of order.
- D-pad navigation uses explicit focus rules across screens and overlays. The rail
  no longer opens when content loses focus; BACK returns focus to the opener when
  it is still available.
- **Fast library index** — an opt-in local copy of the library (Settings > Library) so
  browsing, sorting and search no longer wait for the server, with background catch-up.

### Now Playing and playback

- **Visualizer** — optional Spectrum, Wave or Track waveform styles, off by default; the
  live styles work from a read-only tap that leaves Dolby passthrough untouched.
- Fixes: media and volume keys act on the first press in ambient mode; favorite playlists
  stay first in the Playlists tab; playlists edited elsewhere are reconciled before a
  removal or move; waveform downloads keep credentials only on safe redirects; an
  auto-transition between passthrough tracks resets the sink cleanly.

### Lyrics and system integration

- Spatial and stereo TTML lyrics honour their `audio` role and `lyricOffset` metadata.
- Android TV search suggestions now go through the same library selection as in-app
  search, so hidden libraries stay hidden.
- Settings shows the installed Aura version, asks before signing out, and signing out
  keeps your other saved profiles and the server address on the TV.

## Also in the 0.7 rewrite

- A side navigation rail replaced the top bar and put Home,
  Library, Genres, Liked, Search, Settings and Now Playing within reach.
- Album and artist artwork seeds dark Material 3 colour schemes in HCT (hue, chroma,
  tone), giving artwork-led screens coordinated surfaces, text and accents.
- Room persists cached library lists and Atmos catalog results across app restarts.
  Browse lists have a 24-hour lifetime and can be cleared with **Refresh library now**.
- Screens and playback state use immutable domain models such as `Track`, `Album` and
  `Artist` instead of Jellyfin's network DTOs.

## Library and data

- Browse work routes through `SourceQueries` and the active `MusicSource` (`JellyfinSource`,
  `NavidromeSource`, or `PlexSource`) selected via `BackendFactory` and activated at runtime
  on sign-in or profile switch.
- Album-artist queries and album letter jumps work through that seam.
- Server bios, timed lyrics and play-history/scrobble hooks are wired into source capabilities.
  Manual library refresh also drops detail/bio/lyric caches; failed server lyric fetches
  can be retried rather than remembered as permanent misses.

## Lyrics

- Enhanced LRC, Jellyfin word cues and TTML can supply word timings for karaoke highlights.
  TTML relative span times resolve against their paragraph, and lines sort by playback time.
- Singer markers are retained and duet/group lyrics receive distinct alignment/colour.
  Lyrics without word timing still highlight whole lines; unmarked lyrics stay centred.
- Adjacent same-timestamp LRC rows pair as lead and translation, with the translation
  shown beneath the lead. This applies to raw LRC (including LRCLIB) and Jellyfin
  structured lines with `Start`; cue-only lines and explicit different-voice replies
  remain separate. Repeated-stamp copies retain their translations.
- Three breathing music notes fill during synced intros and known instrumental gaps of at
  least 4 seconds. Blank timestamp rows mark the previous line's end instead of
  rendering empty rows. Without explicit line ends, only intro notes can be inferred;
  no outro is guessed. See [lyrics formats and timing](LYRICS.md).

## TV polish

- Shared M3 typography and semantic corner shapes, warmer sign-in fields and focus rings.
- Spring-scaling artwork cards clipped to their rounded outline while focused.
- Accent-filled collection Play and Now Playing Play/Pause controls with readable text/icon ink.
- A seek bar that waves while playing and flattens when paused; D-pad seeks use the live position.
- Now Playing D-pad: DOWN from Play/Pause focuses Shuffle; DOWN from Shuffle or Repeat opens
  the "up next" peek, and closing it returns focus to the control that opened it.
- Clearer current-lyric emphasis and aligned Now Playing title/album/artist text.

## Boundaries

- Motion-artwork rendering and catalog-import hooks exist, but Jellyfin does not enable
  these capabilities. Album covers remain still in the current build.
- No Atmos hardware validation is implied by these source notes. Use a compatible TV,
  HDMI path and receiver to verify passthrough; an emulator cannot prove it.
