# Picking this up in a local session

The handoff file for local sessions - the ones with a route to the LAN, and therefore to the real
receiver at `10.1.10.50` and a real phone. (The project was started in a cloud container that had
neither, which is why so much below is phrased as "verified against real hardware": for the first
few phases that could not be taken for granted.)

Everything from "Probe findings" down is append-only history in date order. Read this top section
for the current state, and the last section for what happened most recently.

## Where the work stands

**Shipping.** v0.1.39 (`versionCode` 40) is published to GitHub Releases and the in-app updater
offers it. (The version moves often; `app/build.gradle.kts` is the authority, not this line, and the
About tab's CHANGELOG is the authority for what each version changed.) All six phases in
[`plan.md`](plan.md) are done and were verified end-to-end against the real AVR-X4500H. Everything
since then is listed below, newest first, with what was and was not checked on real hardware.

- **0.1.39** - Fixes from a review of the whole codebase.
  - Core: a late HEOS reply no longer reaches the next caller, a lost socket is noticed at once, and
    a replaced connection attempt can't overwrite the one that replaced it. HEOS and AVR timeouts
    are answered as 504 by `:server`.
  - Playing from Stop uses `play_queue` everywhere (`resumePlayback`), not only after a queue build.
    All of the app's surfaces share `PlaybackTransport`, so Stop on a bridge queue no longer skips
    to its next track.
  - The queue is read in full (`getWholeQueue`, 50 rows a page), except while the app is still adding
    to it.
  - `PlayerStateTracker` keeps what it knew when a reply is lost, and for 10 s after a disconnect.
    Volume is latest-wins.
  - Removing a queue row renumbers the rows after it, because HEOS queue ids are positions.
  - MP3s with over 512 KB of artwork and MP4s with `moov` last now show their format.
  - The system media panel gained Previous, and its buttons go through the media session. Headset
    keys do not reach the app, since Android sends them to whichever app last played audio locally.
  - `/browse` stops at 500 rows or 8 s and then says `truncated`.

  CI-green. Unit tests cover the core modules, `PlaybackTransport` (with a fake bridge), the bounded
  browse and the queue row helpers. The media panel, a dropped connection, volume keys, queue swipes,
  Browse queueing and the web page were run on the emulator against a scripted fake receiver.
  `PlayerStateTracker` and `BridgeQueueController` have no unit tests, and **bridge mode was not run
  at all**. **Not run against the real receiver**, which was unreachable. Check there, muted:
  play from Stop on an older queue; a queue over 50 rows; removing two rows in quick succession (that
  queue ids renumber after a removal is assumed); Add All, then the queue still reading normally.
- **0.1.38** - Background updates wait while the app is in use. 0.1.37's silent install replaces the
  running process, so it could close the app on screen, end `NowPlayingService` mid-song or lose a
  crawl. `ApkInstaller.inUse()` is true with a screen up or while a service holds it
  (`ApkInstaller.hold`: playing, indexing); `UpdateCheckWorker` then returns `retry()`, asked before
  and after the download. A tapped Install is not held back. CI-green; **not run on a phone**.
- **0.1.37** - The self-updater installs in place and in the background, as robFX's, Bus Arrivals'
  and BP Tracker's now do. It used `ACTION_VIEW` on the APK, which always shows the system installer
  and only works with the app on screen, and the background check only cached what it found.
  `update/ApkInstaller` checks the download (package, newer versionCode, same signing key) and
  commits a `PackageInstaller` session with `USER_ACTION_NOT_REQUIRED`; `UpdateCheckWorker`
  downloads and installs when "Install updates automatically" is on (About, default on);
  `InstallResultReceiver` opens a still-needed confirm dialog or posts a notification;
  `UpdatedReceiver` posts "updated to x" after a background install. Declares
  `UPDATE_PACKAGES_WITHOUT_USER_ACTION`. CI-green; **not yet run on a phone** - the first real
  update will show whether Android skips the dialog there.
- **0.1.36** - Fixes from a `/code-review` pass over 0.1.33's server hardening. The 32-client cap
  could be held by one LAN host trickling a byte every few seconds (the read timeout is per
  `read()`, not per request), locking out every real client; requests now have a 15 s overall
  deadline, and both servers cap clients per remote address as well as in total
  (`ConnectionLimiter`, `:core:smb`). The SMB bridge had no client cap at all, and leaked its
  `ServerSocket` when `bind` failed. A bare CR inside a line was being deleted, gluing
  `token=sec\rret` into `token=secret`; such a line is now rejected. Bridge playback failures
  are shown instead of swallowed. Unit-tested and CI-green; **not verified on a phone or against
  the receiver**. Detail in the dated entry at the end of this file.
- **0.1.35** - Lyrics (below), and fixes to play from here from a `/code-review` pass: one queue
  build at a time, a newer replace stopping an older one at a settled point (LAN API answers 409 to
  the replaced request), paged folder reads, and a truncation note. Also the fix for a rebuilt queue
  not starting from a stopped player - `play_queue` of the first item instead of `set_play_state
  play`, which the receiver accepts and ignores. Overlap and start verified muted on the real
  receiver; the Browse old-folder and still-loading paths have no test. Detail in the dated entry
  at the end of this file.
- **0.1.35, from branch `claude/lyrics`** - Lyrics on Now Playing (a button swaps the artwork for
  them) and a Lyrics card on the LAN web page (`GET /lyrics`). Plex first, then lrclib.net if the
  user switches it on in Settings (off by default). Synced lyrics follow the sung line. Verified on
  the emulator against the real receiver and Plex - LRCLIB's synced lyrics in the app and through
  `/lyrics`, Plex's own through the Kotlin client - but **not** the moving highlight, which needs
  playback. Detail in the dated entry at the end of this file.
- **0.1.34** - "Play from here" (Browse, Playlists, LAN web UI `POST /browse/playfrom`), and the
  first release to carry the `claude/server` work below: the sessions moved into the core modules
  and paced multi-part queueing. Play from here was run against the real receiver; the paced Play
  All in the app was not. Detail in the dated entry at the end of this file.
- **Merged in 0.1.34, from branch `claude/server`** - A headless control server (`:server`, see
  [`server/README.md`](../server/README.md)) for Home Assistant and voice control, installed and
  running as a container on the Unraid host, and the move of `HeosSession`, `AvrSession` and the
  multi-part queue sequence from `:app` into the core modules so both share them. Every server
  route has been run against the real receiver. That found a receiver fault the app shares - a
  command arriving mid-ingest leaves `get_queue` taking 20 seconds - and `addAllToQueue` now paces
  multi-part adds to avoid it, which changes the app's "play all" timing too. **Until 0.1.34 the app had
  not been run since either change**; see that entry for what has been run since. The Home
  Assistant config and Ollama prompt have still never run. Detail in the two dated entries at the
  end of this file.
- **0.1.33** - Security/robustness fix to the two small HTTP servers, found by a review pass rather
  than a user report. With LAN control on, `GET /status?x=%zz` crashed the app with no token:
  `URLDecoder` throws on a bad escape, the query was decoded before the token check, and an
  exception leaving a plain thread ends the process on Android. Also closed: a CR in a query value
  reaching the AVR telnet or HEOS line protocols as a second command (needed the token), no read
  timeout, unbounded request lines, unbounded client threads. `SmbBridgeServer` shares the new
  `HttpRequestReader` limits and no longer lets an unchecked exception escape. Verified on the
  API 34 emulator: the released 0.1.32 dies with `FATAL EXCEPTION: lan-control-client`, this build
  answers 400 and stays up. **Not verified against the receiver** - nothing here changes what is
  sent to it for a well-formed request. Detail in the dated entry at the end of this file.
- **0.1.32** - No functional change. The project was moved to `/workspace/dev/android/denonmusic`,
  so this release rebuilds from the new location and confirms the toolchain still works there
  (`:core:*` tests and `assembleDebug` passed; JDK is OpenJDK 21 now, not Temurin). `CLAUDE.md`'s
  stale paths and JDK note were corrected, and `:core:plex` was added to its module list and test
  command. The APK is behaviourally identical to 0.1.31. **Not verified on real hardware** - there
  was nothing to verify.
- **0.1.31** - Bug fix, found by a `/code-review` pass run right after 0.1.30 shipped, not by a user
  report: `confirmAddCurrentTrackToPlaylist` read the *live* `PlayerStateTracker.nowPlaying` at
  confirm time rather than the track that was playing when the picker opened, so if playback moved
  on while the picker was loading playlists (a network round trip) or the user was still deciding,
  the wrong track got added - silently, with a success message that looked correct either way.
  Fixed by capturing the target in `PlaylistPickerUiState.target` when the dialog opens (the same
  shape `SearchUiState.addToPlaylistTarget` already used), and reading only that at confirm time.
  Also fixed a smaller gap the same review flagged: if `nowPlaying` had gone null by confirm time
  (receiver dropped, player registry empty - see `noHeosPlayerFound`), the dialog just closed with
  no message at all; it now says so. **Not verified on real hardware** - `PlayerViewModel` has no
  unit test harness at all (same as before this fix; it's exercised live, not by a suite), and
  reproducing the race live would mean timing a track change against a network call precisely
  enough to be impractical to stage - the fix was checked by code inspection plus the existing
  compile/lint/test suite, which cannot catch the timing itself.
- **0.1.30** - A third add-to-playlist entry point: the currently playing track, from a new icon on
  Now Playing's top bar. See the 2026-10-11 "Add the currently playing track" entry below - reuses
  everything 0.1.29 built, and found live that `NowPlayingScreen` had no snackbar host at all before
  this, so every `PlayerViewModel` message was invisible there until now.
- **0.1.29** - Add-to-playlist and create-from-queue, the second pass 0.1.27's own doc said was
  deferred. See the 2026-10-11 "Playlist editing" entry below for the real-server
  verification this was built against and the live test (a throwaway playlist, created, added to,
  read back, then deleted) that confirmed it end to end. "Add to Plex playlist…" is wired into
  Search's long-press menu; a new "PLEX" button on the Queue screen creates a playlist from the
  current queue. Browse's and Playlists' own track rows don't have the add-to-playlist entry yet -
  deferred to keep this slice reviewable, not because it's harder; the same dialog and repository
  methods would wire in there in a few lines.
- **0.1.28** - Two bugs from the first real use of 0.1.27, see the 2026-10-11 entry below for the
  full story: Settings' five "SAVE ..." buttons now confirm (or say why a save didn't happen),
  and the Playlists tab picks up a newly saved Plex server/token immediately instead of needing an
  app restart (`PlaylistsViewModel.refreshOnReentry`, replacing the narrower
  `refreshSelectedIfOpen`-only fix from 0.1.27's own release day).
- **0.1.27** - A Playlists tab for Plex's own playlists (play only), verified end-to-end
  against real hardware (2026-10-10, see that date's entry below). `:core:plex` is a new pure-JVM
  module (an HTTP client over Plex Media Server's own API, port 32400 - not the receiver) because
  HEOS/DLNA cannot see Plex playlists at all: probed live against this project's own receiver and
  Plex server, the DLNA tree Plex exposes stops at `Video`/`Music`/`Photos`, and the Music library's
  eight views have no `Playlists` among them anywhere. A Plex playlist's tracks are matched by
  (artist, album, title) against the existing Search index (`SearchIndexDao.findTrack`) to recover
  HEOS `sid/cid/mid`, then queued through the same `HeosPlaybackStarter.addAll` Browse's "Play All"
  already uses - so this still never streams audio through the phone. A second, equally real outcome
  (`ResolvedTrack.Ambiguous`) exists for when more than one indexed track matches - see the
  2026-10-10 entry below for why that turned out to matter on a real library, not just in theory.
  Confirmed on the real phone and Plex server: `PlexClient`'s JSON parsing needed no changes against
  a real response; a real 20-track user playlist resolved 17 confidently and flagged 3 as ambiguous
  (never silently guessed); "Add All" queued the 17, in order, with correct artist/album, onto the
  real HEOS queue. Editing (add/remove/reorder, create/delete) was out of scope for this slice - see
  the entry above for the second pass that added add-to-playlist and create-from-queue. Remove,
  reorder, rename and delete are still open.
- **0.1.26** - Search indexing made reliable on large libraries. The crawl runs as a foreground
  service (`SearchIndexService`), so Android does not kill it when the app leaves the screen. A
  transport failure retries the whole crawl up to three times; an uncaught exception no longer
  reaches the app's crash handler; a marker records an attempt that never reported how it ended.
  **Not verified on a real device:** a full crawl of a large library to completion. The emulator
  test covered the service lifecycle, the interrupted-build message, and REINDEX after a failure.
- **0.1.25** - Whole-library Search tab. Client-side index of the queueable source, cached in Room
  (`SearchIndexEntity`, schema v4). Results open in Browse or queue directly. Chosen over
  `browse/search` because that is broken on this receiver with Plex (see
  [`heos-dlna-plex-jellyfin-conflict.md`](heos-dlna-plex-jellyfin-conflict.md)).
- **0.1.24** - Seek from the lock screen and Bluetooth/Android Auto controls.
- **0.1.23** - Seek within a track from Now Playing, over the receiver's UPnP AVTransport control
  (port 60006). HEOS has no seek command.
- **0.1.22** - Hardware volume keys control the receiver's volume while the app is open.

Earlier phases verified on real hardware: browse, all four `aid` queue actions, gapless album
playback, force-stop-and-keep-playing, browse memory across a reinstall, the AVR panel, the SMB bridge
fallback, the Now Playing technical panel with chain integrity, LAN control, and the now-playing
notification (including after the app's task is swiped away).

- Every module in `settings.gradle.kts` is live: `:core:heos`, `:core:avr`, `:core:smb` and
  `:core:plex` are pure JVM, plus `:app` and `:core:data` when an Android SDK is present. Only
  `:feature:probe` is still commented out, and nothing wants it - `tools/probe.py` covers that ground.
- **238 unit tests, 0 failures, 0 skipped** across `:app`, `:core:heos`, `:core:avr`, `:core:smb`,
  `:core:plex` and `:core:data` (`<testcase>` entries in the JUnit XML after a clean build,
  2026-11-10; the 282 recorded here on 2026-10-11 was not reproducible, and no test was removed). `ktlintCheck` and
  `:app:lintDebug` clean, `:app:assembleDebug` builds.
- Open, in order of usefulness: remove/reorder/rename/delete on a Plex playlist are still not
  implemented. The add-to-playlist entry is in Search and Now Playing; Browse's and Playlists' own
  track rows don't have it yet. Per-folder retry inside `LibraryIndexer` and incremental
  search-index persistence are both
  deliberately deferred until a report needs them (see the 2026-10-02 entry).
- README screenshots (Browse, Now Playing, Queue, AVR) are in `docs/screenshots/` as of 2026-11-19.
  See "Emulator and screenshots" below for the recipe and what was left out on purpose.

### Building here

The project lives on Linux (`/workspace/dev/android/denonmusic`); it was developed on Windows up to
v0.1.18, which is why the session log below mentions Windows paths and tools. The Android Gradle
plugin needs JDK 17+, so `JAVA_HOME` has to point at one or Gradle fails before it does anything.
Here it is already Temurin 21, and the SDK is `/opt/android-sdk`:

```sh
java -version                          # 17 or newer
./gradlew :app:testDebugUnitTest :core:heos:test :core:avr:test :core:smb:test :core:data:testDebugUnitTest
./gradlew ktlintCheck :app:lintDebug
./gradlew :app:assembleDebug
```

### Emulator and screenshots

Use an emulator for anything version-specific (see the `android-emulator` skill). What worked here, 2026-10-06:

```sh
export ANDROID_HOME=/opt/android-sdk
sdkmanager "system-images;android-34;google_apis;x86_64"       # the emulator and image are already installed
echo no | avdmanager create avd -n shots_avd -k "system-images;android-34;google_apis;x86_64" -d pixel_6 --force
apt-get install -y libx11-xcb1 libxcb1                         # the headless emulator needs it; absent here until installed
emulator -avd shots_avd -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect &
adb install -r app/build/outputs/apk/debug/app-debug.apk        # debug builds install as com.denonmusic.app.debug
adb exec-out screencap -p > shot.png
```

- `-gpu off` and `-feature -Vulkan` both still hit the same missing `libX11-xcb` error; installing
  the library is the fix, not a flag.
- Screenshots: the debug build is `com.denonmusic.app.debug`. Do **not** capture the notification
  shade. A fresh image showed notifications that were not from this project (a Google account
  sign-in notice, a health-tracker reminder), and the same AVD has a separate
  `com.robcloud.bloodpressure.debug` package installed that this project does not own.
- Screenshots in the README were retaken 2026-11-19 from the published v0.1.33 APK on `shots_avd`,
  against the real receiver in standby (nothing was played or powered on). The 2026-10-06 blocker -
  something launching `com.robcloud.bloodpressure.debug` onto the emulator every ~15 s - did not
  recur: `dumpsys activity activities | grep ResumedActivity` stayed on DenonMusic throughout. The
  status bar was cleaned with SystemUI demo mode (`settings put global sysui_demo_allowed 1`, then
  `am broadcast -a com.android.systemui.demo -e command ...` for `clock`, `battery`, `notifications`)
  and the top 126 px cropped off, since the app's dark status-bar icons are unreadable on its dark
  background. Left out on purpose: Settings (receiver IP, SMB host and user, Plex URL, LAN control
  URL), Playlists (empty without a Plex token), Search (needs a full-library index build first), and
  anything from the notification shade. A Now Playing shot during real playback still wants the
  receiver powered on, which means choosing a volume first - a receiver in standby ignores `MV`.

### Local-machine gotchas

- **`keystore.properties` has pointed at a path that no longer exists** (`C:/...` on the Windows
  machine), which fails `assembleRelease` with a missing-file error. Both it and `release.keystore`
  live at the repo root and are gitignored; `storeFile` should be
  `/workspace/dev/android/denonmusic/release.keystore`. Before pointing it anywhere new, confirm the
  fingerprint with `keytool` - it has to match `EXPECTED_SIGNER` in `.github/workflows/release.yml`,
  or the APK will not install over an existing copy.
- **Home Assistant's `denonavr` integration (`connaught`) competes for the receiver's control
  ports.** While it holds its connection, telnet:23 and HEOS:1255 from anywhere else get reset
  instantly. See the probe findings below for how to free it.

### Picking this up on a different machine

Git carries the project; it deliberately does not carry what makes a build signable or a release
publishable. Before trusting the environment, check each of these:

| Thing | Why it needs checking |
|---|---|
| `release.keystore` | Irreplaceable. Without the same key, no new build can install over an existing one - Android refuses it. Confirm the file is present before planning a release. |
| `keystore.properties` | Holds an **absolute** `storeFile` path, so it is valid only where it was written. A release build failing on a missing keystore is almost always this line; it has happened here before. Check the `keytool` SHA-256 against `EXPECTED_SIGNER` in `.github/workflows/release.yml`. |
| `local.properties` | Same problem: `sdk.dir` is absolute. Regenerate rather than trust. |
| `JAVA_HOME` | Never carried. Must point at a JDK 17+; see "Building here" above. |
| `gh` authentication | Never carried. The Release workflow is dispatched with `gh`, and `gh` is also what git's HTTPS pushes borrow credentials from here. |
| An emulator image | Never carried, and the SDK at `/opt/android-sdk` has no `emulator` or `system-images`; install them with `sdkmanager`. It is the tool for anything version-specific, and the physical test phone may be too old to reach the behaviour in question. |

Verify with: `JAVA_HOME`, `gh auth status`, a TCP connect to `10.1.10.50` on 23 and 1255 (`ping` may
not be installed), `adb devices`, the keystore fingerprint, and a full
`./gradlew ktlintCheck :app:lintDebug` plus the unit tests.

Anything beyond that is specific to how a particular machine is set up, and is recorded outside
this repo - see `docs/handoff-prompt.md`.


## Probe findings (2026-09-13, against 10.1.10.50)

- **Home Assistant contention.** This receiver already has HA's `denonavr` integration
  (`connaught`) permanently attached to it. While that integration holds its connection, raw
  telnet:23 and HEOS:1255 connections from anywhere else get reset instantly (`ECONNRESET`), and
  `:10443/ajax/*` hangs on the TLS handshake. Reloading the HA config entry did **not** free the
  socket — only power-cycling the receiver did. If probing needs the receiver again, expect to
  need both: the HA integration disabled (it currently is - re-enable it in HA when the app is
  what should own the connection instead) and, if telnet/HEOS still won't respond after that, a
  receiver restart.
- **HEOS input mnemonic: confirmed `SINET`.** `SI?` returns `SICD`/`SINET`/etc.; sending `SINET`
  selects the network/HEOS input and the receiver echoes `SINET` back as an event. This is the
  command the auto-power-on path should send.
- **Speaker OUTPUT map: it's telnet `CV?`, not the `:10443/ajax` family.** Sweep/diff (Stereo →
  Multi Ch Stereo) showed the ajax speaker/audio endpoints are static setup-menu metadata
  (`display="1"` flags), not live channel state. `CV?` is: it returns one `CV<channel> <level>`
  line per **currently active output channel** - `CVFL/CVFR/CVSW/CVSW2` only in Stereo, plus
  `CVC/CVSL/CVSR/CVSBL/CVSBR` once Multi Ch Stereo is selected. The channels present in the
  reply are the green tiles; everything else is grey. This is simpler and more reliable than the
  ajax API, which timed out entirely before the receiver was rebooted.
- **`SSINFAISSIG ?` / `SSINFAISFSV ?` confirmed**, and self-documenting: e.g.
  `SSINFAISSIG 02` / `SYSDA PCM`, `SSINFAISFSV 441` (44.1 kHz). No separate lookup table needed -
  the receiver sends the human-readable label alongside the code.
- **`sid 1024` ("Local Music") is queueable but currently empty.** `browse/get_source_info`
  reports it `available: true`, but `browse/browse?sid=1024` returns zero items. No DLNA server or
  HEOS SMB network share is registered yet on this HEOS system - per the plan's own note, that
  needs fixing on the Unraid side (Gerbera/Jellyfin, or add the share directly in the HEOS app)
  before browse-into-folder and the queue actions can be exercised against real content. The app
  already detects and latches onto sid 1024 correctly; it just has nothing to show yet.

The full design is in [`plan.md`](plan.md). Read it first - it explains why the app is a pure
controller that never touches the audio, which is the decision the rest of the code follows from.

## Prerequisites on the local machine

| Need | Why | Check |
|---|---|---|
| JDK 17+ | Gradle build | `java -version` |
| Android Studio or cmdline-tools | Building the app; sets `ANDROID_HOME` | `echo $ANDROID_HOME` |
| `adb` | Installing to the phone, reading logs | `adb devices` |
| Phone with USB debugging on | Sideloading and `logcat` | `adb devices` lists it |
| Receiver reachable | Probing and playing | `ping <avr-ip>` |

The phone and the receiver must be on the same network segment as the machine running the session.

## First thing to run

The four open questions in the plan are all answered by the probe, and none of them can be settled
from documentation. Do this before writing any Android code, because the answers change what gets
written.

```sh
# 1. Is the share visible to the receiver, and can it be queued?
./tools/probe.py sources <avr-ip>

# 2. Which endpoint backs the speaker OUTPUT map?
./tools/probe.py sweep <avr-ip> -o /tmp/before.json
#    ...now change the sound mode on the receiver: Stereo -> Multi Ch Stereo...
./tools/probe.py sweep <avr-ip> -o /tmp/after.json
./tools/probe.py diff /tmp/before.json /tmp/after.json

# 3. Which mnemonic selects the HEOS input, and how does signal info encode?
./tools/probe.py avr <avr-ip> 'SI?' 'MS?' 'SSINFAISSIG ?' 'SSINFAISFSV ?'

# 4. What does the receiver emit unprompted? Operate it with the remote while this runs.
./tools/probe.py tap <avr-ip>
```

What to do with the answers:

- `sources` marks a row queueable when it supports `browse/add_to_queue`. That is the source the app
  should latch onto - it is what makes gapless playback and DSD possible. If your share is missing,
  fix that before anything else (see README).
- The `diff` output names the endpoint whose value tracks the speaker tiles. Wire that into the
  OUTPUT map instead of the placeholder ranking in the plan.
- `SI?` returns the current input mnemonic. Select the HEOS/network input on the receiver by hand,
  re-run it, and whatever comes back is the value the auto-power-on path should send.

Sweeps capture receiver configuration and network details, so `tools/sweeps/` is gitignored. Write
them to `/tmp` or that directory, and read one before attaching it to an issue.

## Verifying against real hardware

The protocol layer has never met a real receiver. Before trusting it, point it at one - a short
Kotlin scratch main against `HeosConnection` is enough to confirm `get_music_sources` and a
`browse` round-trip. Mismatches between the fake server and the real thing belong in
`tools/transcripts/` as fixtures so they stay fixed.

The acceptance test for the whole architecture is still the one in the plan: queue an album with
`ReplaceAndPlay`, confirm the track transition is genuinely gapless, then force-stop the app and
confirm the music keeps playing.

## Playback verified end-to-end (2026-09-13), plus a real protocol bug found and fixed

With no HEOS-indexed source populated yet (DLNA still pending, below), playback was verified via
the plan's own phase-6 bridge path (`browse/play_stream`), which was added early and gated behind
a "DEGRADED BRIDGE TEST" field in the empty-state UI specifically for this. A throwaway
`nginx:alpine` container (`denonmusic-test-http`, removed after) served
`/mnt/user/arr/media/music` read-only over HTTP so the receiver could fetch files directly - no
production container touched.

**Formats confirmed against the real AVR-X4500H, receiver-side (`SSINFAISSIG`/`SSINFAISFSV`),
volume held at 0 throughout:**

| Format | Result |
|---|---|
| FLAC 16/44.1 | `SYSDA PCM`, 44.1 kHz - confirmed via the app itself |
| MP3 | `SYSDA MP3` (the receiver reports MP3 as its own distinct signal type, not generic PCM) |
| DSF (DSD64, 2.8 MHz) | `SYSDA DSD`, `56M` - confirmed via the app itself, native, not downconverted |
| DFF (DSD64, 2.8 MHz) | `SYSDA DSD`, `28M` |
| M4A (Atmos source, E-AC-3 JOC) | `SYSDA PCM`, 48 kHz - expected: HEOS network zone downmixes, doesn't decode Atmos objects |

**Bug found and fixed:** `HeosProtocol.buildCommand` applied `escape()` (`%`→`%25` etc.) to
*every* attribute, including `url` - even though `url` is pinned last specifically so the receiver
takes it verbatim (its own doc comment said as much). A real URL's own percent-encoding (`%20`,
`%5B`, ...) got double-escaped into garbage the receiver's HTTP fetch couldn't resolve, so
`play_stream` silently kept whatever was already playing instead of erroring. Fixed in
`core/heos/.../HeosProtocol.kt` (`url`'s value is no longer escaped) with a regression test
(`HeosProtocolTest`, "does not escape the url attribute's own percent-encoding"). This would have
hit `add_to_queue` too the moment any `cid`/`mid` contained one of those three characters.

**Also observed:** `SSINFAISSIG`/`SSINFAISFSV` can read stale or transiently inconsistent
immediately (within ~3s) after a stream change - querying at ~6s+ settle consistently gives a
clean, matching pair. Worth a short settle delay wherever the app reads these after a play/queue
action, not just for probing.

## UI: Winamp-style theme

`app/src/main/kotlin/com/denonmusic/app/ui/WinampTheme.kt` - dark LCD-green palette, monospace
type, hairline Win9x-style bevels instead of Material elevation, and a decorative (non-audio-driven)
equalizer-bar flourish in the now-playing bar. Applied via `WinampTheme` in `MainActivity`. The
Browse screen now also has a compact now-playing bar (play/pause, volume slider, track info) wired
live off the HEOS event socket (`player_now_playing_changed`/`player_state_changed`/
`player_volume_changed`), not polling.

## DLNA setup - still pending on your end

Jellyfin's template is edited (1900/7359 udp port mappings removed) but **not yet applied** - the
running container still holds those ports (`ss` on sugar still shows `docker-proxy` owning them).
Plex's DLNA server is also still off (nothing on port 32469). Until one of these is done, `sid 1024`
stays empty and the primary HEOS-browse path has nothing to show - the bridge-mode field is a
stopgap for testing, not a replacement.

## Phase 3 done (2026-09-13): Now Playing + Queue, verified end-to-end

`PlayerViewModel` (`app/.../player/PlayerViewModel.kt`) is now the single source of truth for "the
currently selected HEOS player": it resolves the player id once, subscribes to the event socket
once, and exposes now-playing/play-state/volume/repeat/shuffle/progress/queue as one `StateFlow`.
It's hoisted at `MainScreen` (`app/.../nav/MainScreen.kt`), outside the nav graph, so Browse, Queue
and Now Playing all observe the one instance instead of each independently resolving the player and
re-subscribing - `BrowseViewModel` was trimmed back to browse-only concerns accordingly.

Navigation: a top `TabRow` (Browse/Queue) plus a persistent mini-player bar; tapping the mini-player
opens a full Now Playing screen (tap-to-expand, the usual mobile music-app convention) with
transport, seek progress, repeat/shuffle chips and volume. Queue screen adds swipe-to-remove
(`SwipeToDismissBox`), a long-press menu for play-now/move-up/move-down/remove, save-as-playlist,
and clear.

Added `HeosClient.getPlayMode` (`player/get_play_mode`) to paint the repeat/shuffle chips correctly
on screen entry rather than only after the first `set_play_mode` call - the client had `set` but not
`get` before this.

**A real edge-to-edge inset bug found and fixed while verifying on the phone:** the top `TabRow`
initially rendered with its labels completely hidden - `uiautomator dump` showed "BROWSE"/"QUEUE"
existed in the tree with correct bounds, but visually the whole tab strip painted as solid green
with invisible text. Cause: `MainActivity` calls `enableEdgeToEdge()`, so `MainScreen`'s bespoke
`Column` (unlike `Scaffold`, which every individual screen uses and which pads for insets
automatically) drew the `TabRow` directly under the physical status bar with no inset padding, and a
custom `TabRowDefaults.SecondaryIndicator(Modifier, color = Winamp.Green)` passed without anchoring
it to `tabPositions` rendered as a full-bleed fill rather than a thin line. Fixed by adding
`Modifier.statusBarsPadding()`/`.navigationBarsPadding()` on `MainScreen`'s root `Column`, marking
the status-bar inset consumed for the nav-host content below (`consumeWindowInsets`, so the nested
per-screen `TopAppBar`s - which ask for the same inset by default - don't reserve it a second time
and push their titles down further) and just dropping the custom indicator in favour of `TabRow`'s
default. Confirmed fixed via `adb shell screencap` before and after.

Verified against the real AVR-X4500H and phone: Browse/Queue tab switching, the mini-player
(tap-to-expand into Now Playing and back), transport controls, live volume (reading 37 from the
receiver), repeat/shuffle chips, and the Queue screen listing real queued items with working
overflow menus - all using the bridge-mode queue populated during phase-2 testing, since `sid 1024`
is still empty (DLNA/HEOS-share setup on Unraid remains pending, see above). Reorder
(`moveQueueItem`) and save-as-playlist are implemented but not yet exercised against hardware -
worth confirming once there's real queued content to reorder.

## Phase 4 done (2026-09-13): `:core:avr`, verified end-to-end

`:core:avr` is a new pure-JVM module (no Android dependency, same rationale as `:core:heos`):
`AvrConnection` (one telnet:23 socket, bare-`\r` termination, prefix-matched query/response since
this protocol carries no correlation id) and `AvrClient` (power/input, sound mode, volume/mute,
`SSINF*` signal info, `CV?` output map, and `ensureOnAndSelected` for the plan's auto-power-on path).
19 unit tests against a `FakeAvrServer` (real loopback socket, same shape as `FakeHeosServer`).

Wired into the app: `AvrSession` (mirrors `HeosSession`'s reconnect-with-backoff, one socket instead
of two), `AvrScreen`/`AvrViewModel` (new AVR tab: input, sound-mode chips including Pure Direct,
bit-perfect policy, OUTPUT map, signal type), and a `SettingsScreen` for AVR host/input mnemonic and
SMB credentials (plain DataStore for now, not the plan's EncryptedSharedPreferences - see caveat
below). Bit-perfect policy is applied from `PlayerViewModel` on the edge into `PlayState.Play` (not
every progress tick), per the plan's "on queue-start."

**Two real protocol bugs found and fixed by probing the actual AVR-X4500H directly** (raw
`TcpClient` against port 23, bypassing the app) rather than trusting the plan's `CV?` description:

1. **`CV?` has an explicit `CVEND` terminator line** the plan didn't call out ("no count or
   terminator" was wrong) - `CVFL 50`/`CVFR 50`/`CVSW 52`/`CVSW2 50`/`CVEND`. `AvrClient.outputChannels`
   now collects up to and including it (`AvrConnection.queryUntilTerminator`) instead of an
   earlier "wait for quiet" heuristic.
2. **The receiver free-runs a full status block (`SSINF*`/`CV*`/`MVMAX`/`DCAUTO`) roughly once a
   second, unprompted**, independent of anything the app asks for - confirmed by watching raw
   telnet output with no query in flight. A "wait until quiet" read (both for `CV?` and for
   `SSINFAISSIG ?`'s numeric-code + `SYSDA`-label pair) can never see quiet and just times out; this
   is what caused the OUTPUT map and SIGNAL panel to intermittently render empty on the phone despite
   `query()`-based single-line reads (power/input/sound mode) working fine. Fixed two ways:
   `SSINFAISSIG` now uses a fixed burst window anchored to the first matching line instead of
   quiescence (`AvrConnection.queryMatchingAny`), and the OUTPUT map stopped re-querying live
   entirely - `AvrViewModel` now parses the `CV.../CVEND` blocks the receiver already free-runs
   straight off the event stream (`AvrClient.parseChannelLine`), which turns the telemetry into a
   live-updating view for free instead of something to race against. A regression test
   (`output channels ignore further CV telemetry the receiver free-runs after CVEND`) pins this.

**Also found and fixed while verifying on the phone:** `AvrScreen`'s content column had no
`verticalScroll`, so on a phone-height screen the OUTPUT map's bottom row and the SIGNAL section were
laid out but unreachable - confirmed via `uiautomator dump` (nodes existed, off-screen) and fixed by
adding `.verticalScroll(rememberScrollState())` and replacing the nine-tile `LazyVerticalGrid` with a
plain chunked `Column`/`Row` grid (a lazy grid can't nest inside a scrollable column with no fixed
height - it measures against an infinite constraint).

**Verified against the real AVR-X4500H:** input (`SOURCE: NET`), sound mode (`Stereo` correctly
highlighted), bit-perfect policy chips, and the OUTPUT map/SIGNAL panel - `FL`/`FR`/`SW`/`SW2` green
and everything else grey while in Stereo, `SIGNAL: PCM`, matching the plan's documented Stereo-mode
channel set exactly. Power toggle and sound-mode writes are covered by unit tests (wire format
verified) but were *not* exercised interactively against the real receiver during this session, since
it was actively playing audio in the room at the time - avoid flipping `PWSTANDBY` or switching sound
modes on a live listening session without warning whoever's in the room.

**Known gap:** SMB credentials in `SettingsScreen` are stored in plain DataStore, not the plan's
EncryptedSharedPreferences. Deliberately deferred at the time it was written - `androidx.security-crypto`
plus Keystore wiring is its own chunk of work. Now that Phase 5 has real credentials that do get typed
into this screen (see below), treat this as higher priority than "before shipping" - do it next.

## Phase 5 done (2026-09-13): `:core:smb`, verified end-to-end against real files

`:core:smb` is a new pure-JVM module (jcifs-ng has no Android dependency, same rationale as
`:core:heos`/`:core:avr`): stream-based header parsers for every format the plan lists (FLAC
`STREAMINFO`, MP3 frame header + Xing/Info VBR detection, DSF header, DFF `FRM8`/`PROP`/`FS` chunks),
artwork extraction (FLAC `PICTURE` block, ID3v2.3/2.4 `APIC` frame), and `SmbOverlay` - the read-only
jcifs-ng wrapper that stats a file, parses its header (capped at 64 KB per file per the plan), and
finds folder-level `folder.jpg`/`cover.jpg` art. 41 unit tests, all against hand-built byte fixtures
(`TestFixtures.kt`) rather than binary files committed to the repo - the parsers only ever look at a
handful of header bytes, so a real encoder's output adds nothing but binary noise for the same
coverage.

Wired into `:core:data` (`MediaInfoCacheEntity`/`Dao`, keyed by path+mtime+size exactly as the plan
specifies - any of the three changing is a cache miss by construction, no separate invalidation path
to keep in sync) and into the app (`MediaInfoRepository` bridges the two; `ChainIntegrity` is the pure
comparison function the plan calls the payoff for this whole module - file-side truth vs. AVR-side
`SSINF*` truth, flagging a DSD-arrives-as-PCM transcode or a resampled sample rate; 7 unit tests). A
debug-only "SMB PARSE TEST" panel was added to `SettingsScreen`, mirroring the Browse screen's
degraded-bridge tester, specifically so this could be exercised against a real share without a full
technical-panel UI (Now Playing's technical panel + chain-integrity indicator - the UI consumer of
all this - is not yet built; this phase is the data layer under it).

**Verified end-to-end against the real unraid share (2026-09-13).** The plan's own SMB path had never
touched a real server before this - jcifs-ng's network behaviour, not just the parsers, was unverified.
Two real snags surfaced getting there, both about *authentication*, not about this project's code:
- The user shares `music` and `arr` are both browsable with no credentials at all from a Windows
  session (unraid allows guest/anonymous read) - which is a red herring for what jcifs-ng needs, since
  it authenticates explicitly rather than falling back to guest the way Explorer does.
  A first credential guess (`shares`/`shares`) failed both `net use` from Windows and jcifs-ng with
  the same `SmbAuthException: Logon failure: unknown user name or bad password` - confirming it was a
  genuinely bad credential, not a project bug.
- The correct SMB path is `\\10.1.10.10\arr\media\music\...` (share `arr`, not `music`) with a
  dedicated `denon`/`denon` account - once entered, `SmbOverlay` correctly stat'd, parsed, and pulled
  art for real files: a 24-bit/44.1kHz FLAC (Sinatra) and a DSD128 `.dsf` (Bill Evans, `5,644,800 Hz`,
  1-bit, stereo - matches the plan's DSD128 rate exactly). Verified via a throwaway JVM test exercising
  `SmbOverlay` directly (not committed - see the module's tests for the fixture-based coverage that
  *is* kept).

**The Settings screen itself was also filled in and exercised on the phone** (host `10.1.10.10`,
share `arr`, username/password `denon`/`denon`) - this took real trial and error via `adb shell input
tap`/`input text`, not because of any app bug: the on-screen keyboard covers the lower fields, so a
coordinate valid before the keyboard opens is invalid after (it now points at a keyboard key or an
obscured field), and `KEYCODE_BACK` reliably closes the IME alone without navigating away, while
`KEYCODE_ESCAPE` does the opposite. Once filled correctly and saved, the app's own "SMB PARSE TEST"
panel returned `AudioFormatInfo(container=Flac, sampleRateHz=44100, bitsPerSample=24, channels=2, ...)`
for the real Sinatra file above - the full path (`SettingsScreen` -> `SettingsViewModel` ->
`MediaInfoRepository` -> `SmbOverlay` -> real jcifs-ng call -> `FlacHeaderParser`) verified through the
running UI, not just a standalone JVM test.

## Phase 6 done (2026-09-13): bridge-mode fallback, the plan's actual design

The plan's phase-6 fallback is "the phone serves SMB over Range-capable HTTP via `play_stream?url=`."
The phase-2 "DEGRADED BRIDGE TEST" tester (a raw URL field calling `play_stream` directly) satisfied
"opt-in, clearly labelled" but not the "phone serves SMB" part - it required something else (an nginx
container, in the phase-2 testing) to actually be the HTTP server. This phase builds that server.

`SmbBridgeServer` (`:core:smb`) is a minimal single-purpose HTTP/1.1 server over a raw `ServerSocket`:
one file per request, thread-per-connection, `Connection: close`, Range-capable (single range only -
the only form this app ever needs). `BridgeResource` describes one servable file (length, MIME type,
and a function that reopens the underlying stream at any byte offset - reopen-and-skip rather than
holding one shared seekable stream, since nothing here needs more than one receiver fetching one file
at a time). `SmbOverlay.openBridgeResource` backs a resource with a real SMB file. 8 new unit tests
(38 total in `:core:smb` now) cover plain GET, ranged GET (closed and open-ended), unknown token,
out-of-range request, and the content-type mapping.

Wired into the app as `SmbBridgeService` (one server for the process lifetime, started lazily): given
an SMB-relative path and the saved credentials, it registers a token, finds the phone's own LAN IPv4
address (`NetworkInterface` enumeration, skipping loopback), and returns a
`http://<phone-ip>:<port>/<token>` URL ready for `play_stream`. The Browse screen's bridge tester now
offers this as the primary option ("PLAY FROM SMB", a bare file path) alongside the original raw-URL
field, both still gated behind the same "DEGRADED BRIDGE MODE - no gapless, no DSD guarantee" label
the plan calls for.

**Verified against the real unraid share, deliberately stopping short of playing audio.** A direct
JVM test opened a real `SmbOverlay.openBridgeResource` against the Sinatra FLAC (14,258,733 bytes),
started `SmbBridgeServer` on it, and fetched `bytes=0-9` over a real loopback HTTP request: got back
`206 Partial Content`, `Content-Type: audio/flac`, `Content-Range: bytes 0-9/14258733` - the exact
shape a receiver's Range GET would see. Stopped there rather than actually calling `play_stream`
against the real AVR-X4500H, since it was audibly playing something in the room at the time and
swapping its stream without asking first would have interrupted whoever's listening - the full
loop (URL -> `play_stream` -> audible on the receiver) is the one piece of phase 6 still to confirm
in person.

## SMB file browser added to the bridge fallback (2026-09-13)

The phase-6 bridge tester originally needed an exact path typed by hand (`Artist/Album/track.flac`).
`SmbOverlay.listDirectory` (folders first, then only files whose extension a header parser actually
recognises - `.nfo`, playlists, artwork are filtered out since this listing exists to pick something
to play, not to be a file manager) backs a small `SmbBrowseViewModel` and a breadcrumb + folder-list UI
in the Browse screen's "BROWSE SMB SHARE" toggle, so a file can be tapped through folders instead.
Tapping a file calls the same `playBridgeFromSmb` the manual-path field already used.

**Verified against the real unraid share**: opened the browser, saw the real share root
(`copyparty`/`images`/`media`/`test`/`torrents`), navigated `media` -> `music` and saw the real genre
folders (Alternative/Atmos/Blues/City Pop/Classical/...), and confirmed the breadcrumb/collapse toggle
both work without crashing. Stopped short of tapping an actual audio file, for the same reason as the
phase-6 write-up above - it would call `play_stream` against the real AVR-X4500H and swap whatever was
audibly playing in the room. 2 new unit tests for the file-type filter (`isSupportedAudioFile`);
`listDirectory` itself isn't unit tested, consistent with `findFolderArtwork`'s existing pattern -
jcifs-touching directory calls are verified against the real share by hand, not mocked.

## Phase 6's full loop verified, and a real threading bug fixed (2026-09-13)

With the file browser in place, actually pressed "PLAY FROM SMB" against a real file. First attempt
failed with the exact same message the plan-6 write-up above assumed away: *"Set SMB host/share in
Settings first, or path not found"* - misleading, since credentials were plainly fine (the browser
had just listed real folders using them). Temporary logging pinned the real cause: `SmbBridgeService
.urlFor` called `overlay.openBridgeResource(path)` directly on the caller's dispatcher
(`viewModelScope`'s `Main`), and jcifs-ng's blocking socket I/O threw `NetworkOnMainThreadException`
- silently, because it was inside a bare `runCatching { }.getOrNull()` with nothing logging the
failure. `SettingsScreen`'s own SMB tester never hit this because `SettingsViewModel.testSmbPath`
happens to wrap its whole body in `withContext(Dispatchers.IO)`; `SmbBridgeService.urlFor` and
`MediaInfoRepository.getFormatInfo` did not. Both now do - `getFormatInfo` wraps internally so this
can't be forgotten again by some future caller the way it was here.

**Verified end-to-end at volume 1** (set directly via a raw `heos://player/set_volume` call, then
confirmed with `get_volume`, before touching playback): tapped "PLAY FROM SMB" on the real Sinatra
FLAC, got "Streaming (degraded bridge mode)", and confirmed on two independent channels that real
audio was actually flowing - the AVR's own telnet `SSINFAISSIG ?` reported `SYSDA FLAC` at `SSINFAISFSV
441` (44.1 kHz, exactly matching the file), and HEOS's `player/get_play_state` reported `state=play`.
Paused afterward via `set_play_state`. This closes the one gap the original phase-6 write-up left
open - the full loop (browse -> bridge URL -> `play_stream` -> audible, decoded output on the
receiver) is now confirmed, not just the HTTP layer in isolation.

## Bridge queue, folder playback, and real Now Playing info (2026-09-13)

Four follow-up requests turned into one connected piece of work: real technical info in Now Playing
instead of a bare "Url Stream" label, an explanation of what the empty Browse state actually means,
switching the SMB share to `\\10.1.10.10\music` (`denon`/`denon` - a top-level share whose root is
already the genre folders, so paths no longer need a `media/music/` prefix), the SMB browser
resetting to the root every time it's reopened, and - raised mid-turn - wanting to play a whole
folder instead of one file at a time, add to a queue, and get real repeat/shuffle.

**`BridgeQueueLogic`** (`app/bridge/BridgeQueue.kt`) is the answer to all of the queueing asks at
once: pure, unit-tested (12 tests) sequencing rules for the bridge's own client-side queue -
`play_stream` starts exactly one stream with no real HEOS queue behind it, so next/previous/repeat/
shuffle/add-to-queue all have to be reimplemented here rather than delegated to HEOS. Shuffle tracks
which indices have played since the last exhaustion so a pass covers every track before repeating.
`BridgeQueueController` is the thin side-effecting wrapper: starts a stream via `SmbBridgeService`
and `HeosSession.heosClient.playStream`, and watches `player_state_changed` -> `stop` to advance
automatically.

**A real race found via the first test, not by inspection:** "PLAY ALL IN FOLDER" on a 6-track album
immediately jumped to track 2 before track 1 had audibly started. Starting a *new* stream while an
old one is still nominally playing makes the AVR-X4500H emit its own transitional `stop` for the
outgoing stream moments later - confirmed on real hardware, not a theoretical race - and that stray
event reached the controller's advance-on-stop listener and was misread as "track 1 already
finished." Fixed with a 4-second guard on `stop` events measured from when the current track was
started - long enough that no legitimately-finished track could be that short, short enough it never
delays a real advance. Re-tested against a real 14-track deluxe-edition folder: correctly stayed on
track 1 for its full length, then genuinely advanced to track 2 on its own.

**A second real discovery changed how "is the bridge active" gets decided.** The original plan was
"HEOS reports the generic `play_stream` label, so anything else means treat it as real HEOS
playback" - reasonable-sounding, and wrong: the AVR-X4500H actually reads embedded tags out of a
streamed file and reports the *real* title/artist/album once it's parsed them (confirmed live -
`get_now_playing_media` returned "The Story of 'Graceland' (as told by Paul Simon)" / "Paul Simon —
Graceland" mid-bridge-playback). `PlayerViewModel.isBridgeModeActive` now trusts the bridge queue's
own state as ground truth instead (`bridgeQueue.currentItem != null`), and `BrowseViewModel`'s
primary HEOS queue actions (`queue`/`playAllCurrentContainer`) call `bridgeQueueController.clear()`
on success so choosing the primary path explicitly hands Now Playing/transport control back to real
HEOS behaviour.

**Verified end-to-end against the real AVR-X4500H and the real 14-track "Graceland 25th Anniversary
Edition" folder** (volume set to 1 directly via `player/set_volume` beforehand): opened the folder,
tapped "PLAY ALL IN FOLDER", watched track 1 play to completion and genuinely auto-advance to track
2, and confirmed Now Playing showed "02. Graceland.flac" / "DEGRADED BRIDGE MODE" /
"FLAC 24-bit/96.0 kHz Stereo" with live progress (`1:47 / 4:51`) - all three technical fields read
from the real file header via `MediaInfoRepository`, not placeholders. The Queue tab correctly
switched to showing the 14-item bridge queue (all bonus tracks included) with the current item
highlighted, and its own repeat/shuffle/clear controls.

**SMB browser now remembers its folder.** `SmbBrowseViewModel.open()` was unconditionally resetting
to the root every time the collapsible panel was re-expanded - not a persistence gap, an outright
bug (it recreated `SmbBrowseUiState` from scratch on every call regardless of whether the same
credentials were already active). Fixed to no-op when the same credentials are already loaded, and
added actual cross-restart persistence via a new `smbBrowsePath` DataStore field, restored on first
open and written back after every successful `listDirectory` call (falling back to the root if a
saved path no longer resolves, the same recovery the primary HEOS browse stack already uses).
Verified across an app reinstall: reopening the browser landed directly back in
`ROOT > FOLK > PAUL SIMON > GRACELAND 25TH ANN` with no extra taps.

**The empty Browse tab now explains itself in-app**, not just in this doc: "NOTHING HERE." is
followed by "No content indexed by HEOS yet - register a DLNA server or SMB network share in the
HEOS app to browse normally here," so the connection to the DLNA-setup gap tracked above is visible
without reading source.

## Continuing the branch

Work continues on `claude/android-smb-denon-player-9710bx`. Phases 1-6 are all done and verified
against real hardware end-to-end, including the phase-6 bridge's full loop (see just above). The one
remaining gap called out earlier: `EncryptedSharedPreferences` for SMB credentials is still
outstanding - there's a real account's credentials going through plain DataStore now, so this should
be next. Once a DLNA server or HEOS-native SMB share is registered in HEOS itself (still pending - see
the DLNA section above), `sid 1024` stops being empty and the primary HEOS-browse path (not the
phase-6 fallback) becomes exercisable with real content: re-verify browsing into a folder, all four
`aid`
actions, force-stop/relaunch restoring the same folder and scroll position, and queue reorder.

With all six planned phases in place, what's left is UI depth rather than new architecture: the Now
Playing technical panel + chain-integrity indicator (the plan's payoff for `:core:smb`/`ChainIntegrity`
existing at all - currently only reachable via the debug SMB parse tester, not surfaced during actual
playback), folder-level format badges in Browse, and the `EncryptedSharedPreferences` migration.

Next up: EncryptedSharedPreferences for the now-real SMB credentials (see the known gap above), then
the Now Playing technical panel + chain-integrity indicator UI that consumes `:core:smb`/`ChainIntegrity`,
folder-level format badges in Browse, and Phase 6 (bridge-mode fallback polish - the degraded
`play_stream` path already exists from earlier testing but was never meant to be the primary path).

> Superseded: everything in that "next up" list has since shipped, `EncryptedSharedPreferences`
> included (0.1.16). Nothing in it is outstanding.

## Plex DLNA as the primary source, and three real bugs it exposed

`sid 1024` stopped being empty once Plex's DLNA server was fixed up on the unraid side (a port
conflict with Jellyfin over `1900/udp` was blocking Plex's own DLNA announce - unrelated to this app,
fixed at the infra layer). The moment there was real nested content to browse into, three bugs surfaced
that a same-level, always-fast source (like the earlier SMB-bridge testing) never exercised:

1. **`BrowseItem` never parsed the wire's `sid` field.** Browsing the aggregate "Local Music" source
   (sid 1024) returns one row per DLNA/HEOS server behind it, each carrying its own `sid` instead of a
   `cid` within 1024 - the model had no field for that at all, so every such row silently had `cid =
   null`. Added `BrowseItem.sid`, and `BrowseViewModel.open()` now switches to `item.sid` with a null
   `cid` when present, instead of always extending the current level's `sid` with `item.cid`.

2. **A nested-source row has no `container` field at all**, not even `"no"` - `isContainer` defaulted
   to `false` for it, so tapping the row silently no-opped (neither the container nor the track branch
   in `BrowseRow`'s `onClick` matched). Fixed by defaulting `isContainer` to `true` whenever the row
   carries a `sid` to browse into.

3. **The real one, at the protocol layer**: browsing into a DLNA/Plex source is slow enough that the
   receiver sends an interim `"command under process"` acknowledgment before the real result - and that
   ack echoes back every argument from the request, `SEQUENCE` included. `HeosConnection.complete()`
   matched pending requests by `SEQUENCE` first, so it treated the ack as the final answer, completed
   the deferred with no payload, and removed the pending entry - meaning the real result that arrived
   moments later had nothing left waiting for it and was silently dropped. Every browse into Plex came
   back "NOTHING HERE" even though the receiver was about to send exactly the right payload. Fixed by
   adding `HeosFrame.isCommandUnderProcess` (detects the bare `"command under process"` token
   `parseMessage` puts in the attributes map) and having `complete()` ignore that frame instead of
   resolving on it. This was invisible in every previous test because every source touched so far
   answered in a single frame; it only shows up once a source is slow enough to need the two-frame
   ack/result pattern, which the spec allows for any command, not just browse.

Verified against real hardware end-to-end after the fix: BROWSE > LOCAL MUSIC > Plex Media Server:
Sugar > Music > Music > All Artists > Adele > 21 > Rolling in the Deep, queued and playing through real
HEOS (`qid=1`, `get_play_state` returned `state=play`), Now Playing showing the real title/artist/album
- not bridge mode, no `play_stream` involved. Tested at volume 8.

## Atmos/M4A/MP4 support, file-type + hi-res indication, and a real bit-perfect bug

Added `Mp4HeaderParser`: a minimal ISO-BMFF (`moov > trak > mdia > minf > stbl > stsd`) box walker for
`.m4a`/`.mp4`, since the bridge had no parser for either before this - `isSupportedAudioFile` didn't
even list them. Reports the real codec inside the wrapper (`AAC`, `ALAC`, or the object-audio codecs
Atmos rips are muxed as, `E-AC-3 (Atmos)`/`AC-4 (Atmos)`), not just "MP4". ALAC needs its own
`ALACSpecificConfig` child box for the real sample rate: the generic 16.16 fixed-point field elsewhere
in the sample entry can only hold a 16-bit integer part, so it cannot represent anything above 65535Hz
at all - every 96/192kHz hi-res ALAC file would otherwise silently misreport its own sample rate.
`AudioFormatInfo` gained `codecLabel`, `isLossy`, `isAtmos` and `isHiRes` (JAS's own definition:
lossless PCM at 24-bit/48kHz+, or DSD at any rate - a lossy codec, Atmos included, is never Hi-Res
regardless of its nominal sample rate). `SmbOverlay`'s header-read budget went from 64KB to 512KB to
give the MP4 walk more room to reach `moov` on a file with a larger-than-usual one.

Verified against the user's real Atmos rips at `\\10.1.10.10\music\Atmos\Prince\2026 Timeless Atmos`
(`.m4a` and `.mp4` siblings of the same tracks): browsed, played, and the Now Playing technical line
correctly read `MP4 (E-AC-3 (Atmos)) 16-bit/48.0 kHz Stereo • ATMOS` for a real file, confirming actual
audible playback through the bridge. Genuine object-based Atmos rendering isn't achievable this way -
that needs HDMI bitstream passthrough to the AVR's own decoder, not a network audio stream - so this
is "plays the Atmos rip" (E-AC-3 decoded to stereo/whatever channel count HEOS negotiates), not
"renders Atmos objects." Worth being explicit about that distinction if it comes up again.

File-type badges (extension only, no per-row header read - cheap) now show next to every file in the
SMB browser; the fuller picture (codec, bit depth, Hi-Res/Atmos badges) only gets read once a track is
actually played, on the Now Playing screen's technical line, same as `AudioFormatInfo` always worked.

Also found and fixed a real bug while wiring the AVR-technical-info Now Playing panel added earlier:
choosing "AutoDirect"/"AutoPureDirect" under Bit-Perfect Policy on the AVR screen only ever persisted
the setting - `AvrViewModel.setBitPerfectPolicy` never actually called `AvrClient.applyBitPerfectPolicy`,
so nothing happened until whatever track was already queued happened to restart (the only place that
was actually wired, in `PlayerViewModel`'s queue-start edge). Fixed by applying it immediately too.
Verified on real hardware: selecting AutoPureDirect while a track was already playing changed `MS?`
from `MSSTEREO` to `MSPURE DIRECT` right away, no track restart needed.

## Follow-up: display dimming, Atmos-as-PCM, and native-path signal classification

Three things found chasing user reports against real hardware again after the above:

- **The AVR's front display staying lit under Pure Direct is not an app bug.** `MS?` correctly
  reports `MSPURE DIRECT` engaged, but the receiver only auto-dims to `DIM DAR` (Dark), not fully
  off, despite Denon's own docs describing Pure Direct as disabling the display outright. Tried
  overriding this with an explicit `DIM` setter three different ways over telnet directly (`DIM OFF`,
  `DIM DAR`, `DIMDAR` with no separator) - none of them changed what a subsequent `DIM ?` reported
  back. This receiver's display dimmer isn't remotely controllable through this command on this
  model/firmware (or needs a command this project has no documentation for), so it's left alone -
  shipping a "fix" that doesn't actually do anything would be worse than not touching it.
- **Atmos files playing back as "PCM 2.0" on the receiver's own display is expected, not a bug.**
  HEOS's network-streaming module always decodes network audio to PCM internally before handing off
  to the amp section - it does not forward a compressed bitstream (Dolby/DTS/Atmos) through for the
  amp's own decoder to process. That decode path only exists for HDMI/optical inputs. So this app
  (or any HEOS network client) playing an Atmos-muxed file will always show as decoded PCM at
  whatever channel count HEOS negotiates - genuine object-based Atmos rendering needs HDMI bitstream
  passthrough, which no network stream can carry. Not something fixable from this side.
- **`AvrClient.signalType()` now classifies HEOS/network audio as PCM correctly.** The AVR-X4500H
  never sends the human-readable `SYSDA` label for network-sourced audio (only for HDMI/optical
  inputs, confirmed by direct probe) - only a bare numeric `SSINFAISSIG` code, `18`, with no official
  table in this project to look it up against. Empirically, every HEOS/DLNA track queued through this
  app - regardless of its own container or codec - reports this same code, which matches the
  architecture above: a network stream can never arrive as anything but PCM here. Added `18 -> Pcm` to
  `classifyByCode`'s fallback. Verified on real hardware: Now Playing's technical line for a native
  Plex-DLNA track changed from the generic "SIGNAL 44.1 kHz" fallback to "PCM 44.1 kHz - 4 ch active".
  Also added a sample-rate-only Hi-Res proxy for this same native path (PCM >=48kHz, or any DSD) -
  the AVR's telnet port has no bit-depth command for a network-sourced signal, so this is a weaker
  signal than the real, header-derived `AudioFormatInfo.isHiRes` the bridge path gets.

## Now Playing losing sync, and album art

Two more real-hardware-driven fixes:

- **"Now Playing loses sync" traced to `HeosSession`'s event socket silently dying.** The session
  keeps two sockets (one for commands, one registered for change events per the spec), but the
  25-second heartbeat loop only ever watched `commands.isConnected` - a closed local socket object,
  which says nothing about whether the far end is still actually delivering anything on the *other*
  socket. A router NAT timeout or WiFi blip that only clips the event connection left it looking
  "connected" forever while `player_state_changed`/`_progress` events just stopped arriving - the UI
  freezes on whatever it last knew while the receiver keeps moving. Fixed by sending `heart_beat` on
  *both* sockets every cycle, so a dead event connection surfaces as a real timeout/IOException and
  sends the session into its existing reconnect-with-backoff path instead of staying silently stuck.
  Added a second, independent safety net too: `PlayerViewModel` now polls a full `refreshAll`/
  `refreshQueue` every 15s regardless of events, since even a healthy socket can miss the odd event,
  or a third party (the receiver's own remote, another HEOS app) can change state without firing one
  this app happens to be listening for.
- **Album art**, requested for both playback paths. Native/DLNA already had `NowPlaying.imageUrl`
  from HEOS itself - just needed rendering. Bridge mode had no image source at all: added
  `SmbOverlay.findArtwork` (folder `folder.jpg`/`cover.jpg` first, per the plan's own preference,
  falling back to an embedded FLAC/MP3 tag picture via the already-existing but previously
  never-wired-up `ArtworkExtractor`) and `SmbBridgeService.artworkFor`, fetched alongside format
  info in `BridgeQueueController.playCurrent`. Added `RemoteArtwork`/`LocalArtwork` - two small
  hand-rolled Compose loaders (a plain `HttpURLConnection` fetch + `BitmapFactory`, an in-memory
  cache for the URL one) rather than pulling in an image-loading library for the one place this app
  needs one. Verified on real hardware: both a native Plex-DLNA track and a bridge-mode Atmos `.m4a`
  (folder art, since `ArtworkExtractor` has no MP4/M4A embedded-picture support) showed real cover
  art on the Now Playing screen.

## Search probed against real hardware (2026-09-21): not usable, jump-index stays the answer

The improvement plan's Track C2 called for probing `browse/get_search_criteria` before building a
search UI, since HEOS search support is source-dependent. Ran against the real AVR-X4500H
(10.1.10.50):

- `browse/get_search_criteria?sid=1024` (the aggregate "Local Music" source) returns an **empty**
  criteria list - no search at all at that level.
- The nested Plex DLNA server (`browse/browse?sid=1024` returns it as its own source, `sid=-66917606`
  in this session) *does* advertise criteria: Artist (`scid=1`), Album (`scid=2`), Track (`scid=3`,
  playable).
- But every actual `browse/search?sid=-66917606&search=...&scid=...` call against it - tried all
  three criteria, with and without a `range` param - fails identically:
  `eid=12, text=System error, syserrno=-10`. `browse/search?sid=1024&...` (the aggregate) fails
  differently: `eid=7, Command not executed`, i.e. rejected outright rather than attempted.

So this receiver's Plex-DLNA integration lies about search support at the criteria-discovery layer
but the actual search call is broken - not a client-side bug, nothing to retry or reformat around,
and no other source on this system is queueable enough to be worth testing search against. Building
a search UI on top of this would ship a control that always errors. Per the plan's own fallback
branch, the already-shipped client-side A-Z jump index (`AlphabetJumpIndex` in `BrowseScreen.kt`) is
the correct and sufficient answer here - no protocol-level search code was added. If a future
receiver/firmware/Plex version fixes `browse/search`, re-probe with the same three commands before
reconsidering.

## Review pass, and v0.1.8 (2026-09-24)

A read of all ~96 Kotlin files, fixing what it found. The whole list is in the `0.1.8` changelog
entry in `AboutScreen.kt`; the ones worth knowing as protocol or lifecycle facts:

- **`setVolumeDb` sent a badly wrong value for half-dB steps below -70 dB.** Only the whole-dB
  branch zero-padded, so -74.5 dB went out as `MV55`, which the receiver reads as -25 dB - a 50 dB
  error, in the loud direction. This is the direct-AVR path (`:core:avr`), not the app's own volume
  slider, which goes through HEOS and was never affected.
- **`MV?` answers with two MV-prefixed lines, not one.** Verified live against 10.1.10.50: `MV40`
  followed by `MVMAX 98`. `volumeDb()` matched a bare `"MV"` prefix, so it could pick up `MVMAX`,
  parse no digits out of it and return null. It now excludes `MVMAX` explicitly. Any future
  response-prefix match on this protocol needs the same care - there are no correlation ids on
  port 23, so prefix matching is all there is.
- **`HeosSession`/`AvrSession` leaked two connections per reconnect** by calling `close()` (which
  cancels the reader job but leaves the connection's own `CoroutineScope` running) instead of
  `shutdown()`. `HeosSession` also sat at `Connected(host)` through the whole backoff delay while
  `heosClient` was already null, and `start(host)` early-returns on `Connected(host)` - so it
  refused to reconnect to the host it had just lost.
- **`AvrConnection` had a real data race**: the response buffer was appended from the reader
  coroutine under a lock, but read without one from the polling caller on a different IO thread.
  Now snapshot-based.
- The release-notes generator was chopping every wrapped changelog bullet into its own fragment, in
  both `publish-release.ps1` and `.github/workflows/release.yml`. v0.1.6's and v0.1.7's published
  notes still show the damage; see the note under "Cutting a release" in
  [`README-release.md`](../.github/workflows/README-release.md) before editing either parser.

### Open questions left deliberately alone

*Both of these were settled on 2026-09-25 - kept here because the answers are the interesting part.*

- **Does the receiver really free-run telemetry "roughly once a second"?** ~~Unknown.~~ Measured:
  no. The block (`SSINFAISSIG`/`SSINFAISFSV`/`CVFL`..`CVEND`/`MVMAX`/`DCAUTO`, about nine lines
  inside 600ms) repeats roughly **every 15 seconds**, not every second, and is not reliably
  unprompted - three separate 30-second taps that sent nothing, in standby and while playing, saw
  no lines at all, while a connection that had sent one command saw a block every ~15s after. The
  comment in `AvrConnection` now says this; the burst-window design it justifies is unchanged.
- **Both passwords are still in plain DataStore.** ~~Outstanding.~~ Done in 0.1.16 - see the
  encrypted-secrets note further down.

## `add_to_queue` is asynchronous, and says "Out of range" when it isn't (2026-09-25)

Reported from the app: "PLAY ALL" on some folders came back
`HEOS browse/add_to_queue failed: eid=9 Out of range`. It correlated with folders containing an
`Artwork` subfolder, which turned out to be a red herring - measured against 10.1.10.50:

- `browse/add_to_queue` answers **success in ~30ms**, but the receiver keeps filling the queue for
  a good while after - ~450ms for a 13-track container, ending with `event/player_queue_changed`.
- A second `add_to_queue` sent inside that window is rejected with `eid=9`, text "Out of range".
  The spec's code 9 is "parameter out of range" and there is a separate code 13 for "processing
  previous command"; this receiver does not use it here. **Nothing is wrong with the parameters.**
- Sweeping the gap between two container adds: **0ms fails every time, 250ms and up never did.**
  Ten adds fired back to back with retry needed at most three attempts each.

So it broke precisely the folders `QueueTargetResolver` resolves to more than one target - a
multi-disc album, or any album whose tracks are queued individually - because `addAll` loops with
no gap. The first add replaced the queue and the rest were refused, which reads in the UI as the
folder being unplayable. `HeosClient.addToQueue` now retries while `HeosError.isBusy`.

The same session made an oversized folder refuse promptly instead of after minutes: the walk used
to gather everything and let the caller check the size, so a huge container was paged through in
full before being refused. `QueueTargetResolver.collect` now returns `QueueCollection.Complete` or
`.TooMany` and gives up the moment the budget is blown. A subtree legitimately inside the limit is
still walked in full, so a deep one still takes its time - only the refusals got faster.

**Probing note:** `tools/probe.py`'s `heos` subcommand used to return the interim "command under
process" ack for any slow DLNA browse, showing an empty payload where the real answer followed a
moment later - the same trap the app itself hit long before (see
[`heos-dlna-plex-jellyfin-conflict.md`](heos-dlna-plex-jellyfin-conflict.md)). The probe was fixed
too on 2026-09-25 and now skips those frames. Anything else scripted against this protocol needs to
do the same.
## The notification, the state tracker, and encrypted secrets (2026-09-25)

A now-playing notification with transport controls, and the three things that had to change under
it. Shipped across 0.1.12 to 0.1.18.

- **`PlayerStateTracker` now owns the receiver's state**, not `PlayerViewModel`. A view model dies
  with the screen, and the notification has to keep telling the truth after the last screen is
  gone. The view model became a screen's view of that state plus the actions a screen can take, and
  lost about 180 lines without a single screen changing - `PlayerUiState` and every field name
  stayed put. `attach`/`detach` counts who needs live state (a screen, or the notification), so the
  one resync loop stops when nobody does, and drops to a 60s tick when only the shade is watching.
- **`aid=4` is not safe to follow with another add.** Measured: sent alone it replaces the queue and
  plays; with a second add arriving straight after, *both* halves are lost - the old queue survives
  and the new parts are merely appended, stopped. So a multi-part replace clears the queue, appends
  every part with `aid=3`, then plays. Same asynchrony as the `eid=9` above.
- **Both stored passwords are encrypted now** (0.1.16), in `EncryptedSharedPreferences` behind a
  keystore-held key, with a one-time migration out of plain DataStore. Verified on a real phone: a
  token set through the UI authenticates, survives a force-stop, and appears nowhere in the clear -
  not in the encrypted file, where even the key names are encrypted, and not in DataStore.

### Where the notification actually appears, which cost three releases

It renders in the **system media panel, not the notification list**. On Samsung's One UI that is the
bottom of the *second* pull-down, past the Quick Settings tiles. It had been working and being
looked for in the wrong place, and three releases of fixes went out aimed at a fault that was not
there.

What that episode is worth remembering for:

- **Diagnose before fixing.** `dumpsys notification` showed the record posted, `dumpsys
  media_session` showed the session active, and the app's own Settings row said `RUNNING`, all
  before anything was changed. Any one of those would have reframed the question.
- **The emulator settles version-specific behaviour in one boot.** An API 36 AVD reproduced the
  correct behaviour immediately, which is what turned "why is it broken" into "where does it
  render". Reach for it first, not third.
- One real bug did come out of it: the media session advertised `state=PLAYING` with `speed=0.0`,
  a contradiction, so the card drew a dead progress bar. Speed is now 1 while playing and the
  position comes from the receiver's own progress events.

## No seek command on this receiver's HEOS CLI (2026-09-27)

Asked to make the Now Playing progress bar seekable. Before writing any UI, checked whether the
receiver's HEOS module can actually seek within a track - the progress bar's `cur_pos`/`duration`
come from `player_now_playing_progress` events, but nothing in this codebase had ever sent it a
position.

Tried four plausible command/param spellings against the real AVR-X4500H (pid `314749401`,
firmware `3.139.173`), each over `tools/probe.py heos`:

```
player/set_progress?pid=314749401&position_ms=60000
player/set_progress?pid=314749401&position=60000
player/seek?pid=314749401&position_ms=60000
player/set_position?pid=314749401&position_ms=60000
```

All four came back `eid=1&text=Command not recognized` - not `eid=9` ("parameter out of range",
the error a real command gives for a bad argument, see the `browse/add_to_queue` entry above).
`eid=1` means the command name itself isn't in this firmware's dispatch table at all. **This HEOS
CLI has no seek-to-position command** - not a wrong guess at the spelling, an absence. That much
still stands.

**The conclusion drawn from it - "nothing to build, the progress bar stays read-only" - did not.**
Told the native HEOS app can seek, which it can. The HEOS CLI (port 1255) is not the only control
surface this receiver exposes: it also runs a completely ordinary UPnP `MediaRenderer`, found by
`GET`ting its own device description, `http://10.1.10.50:60006/upnp/desc/aios_device/aios_device.xml`
(SSDP itself doesn't reach the receiver from this dev sandbox - no multicast, and a unicast
M-SEARCH straight at its IP got no reply either, both consistent with the "no ping" UDP restriction
already noted below; the description URL is plain TCP/HTTP and works fine). That XML advertises a
standard `urn:schemas-upnp-org:service:AVTransport:1` at
`/upnp/control/renderer_dvc/AVTransport`, whose SCPD declares a `Seek` action (`Unit=REL_TIME`,
`Target` as `H:MM:SS`, no leading zero on the hour - `0:01:30` for 90s). Confirmed working
end to end: `GetPositionInfo` before/after a `Seek` SOAP call showed `RelTime` jump from `00:00:01`
to `00:01:00` exactly as asked, on the real track then playing (`With This Tear`, matching what
HEOS itself reported as now-playing).

One more thing worth recording since it shapes the implementation: a `Seek` does **not** produce an
immediate `player_now_playing_progress` push on the HEOS event socket (tapped both ports through
the seek to check). The next progress event afterward does carry the corrected position, but only
on that event's own ~5s cadence - so [`PlayerViewModel.seekTo`][seekto] updates the on-screen
position optimistically rather than waiting for HEOS to confirm it, the same reasoning as
`adjustVolume`.

[seekto]: ../app/src/main/kotlin/com/denonmusic/app/player/PlayerViewModel.kt

The standing advice is still right, just cuts both ways: a negative result against one control
surface of this receiver (the HEOS CLI) is not a negative result against all of them. If a future
firmware changes either surface, re-probe rather than trusting this note - see the "check protocol
behaviour against the receiver" rule at the top of this file's advice in CLAUDE.md.

## Whole-library search, and what a real Plex tree does to a naive crawl (2026-10-02)

The [2026-09-21 search probe](#search-probed-against-real-hardware-2026-09-21-not-usable-jump-index-stays-the-answer)
above still stands exactly as written - `browse/search` is broken on this receiver's Plex-DLNA
integration, not a client bug. What changed is the conclusion drawn from it: "no protocol-level
search, jump-index stays the answer" assumed search had to mean asking the receiver. It doesn't.
[`LibraryIndexer`](../core/heos/src/main/kotlin/com/denonmusic/heos/LibraryIndexer.kt) instead walks
the whole browse tree client-side once, into a Room-cached index
([`SearchIndexRepository`](../app/src/main/kotlin/com/denonmusic/app/search/SearchIndexRepository.kt))
that a query then runs against with one SQLite `LIKE` - no receiver round trip per keystroke, no
reliance on a search command that doesn't work.

A naive version of that walk - recurse into every container, no filtering - was tried first against
the real AVR-X4500H and was not just slow but **wrong**, in two ways only visible on an actual Plex
library rather than the tidy tree a fake server test would serve:

- The aggregate "Local Music" source's Plex entry has a **Video** library as a sibling of **Music**,
  itself a full browsable tree (`By Starring Actor`, `By Country`, `TV Shows`, `Movies`). A
  depth-first walk that visits it before Music burns its entire run on actor and movie folders -
  measured: 400 `browse/browse` calls, 52 seconds, zero tracks found, the walk still inside `By
  Starring Actor`. Nothing in the protocol distinguishes Video from Music at the point the walk has
  to decide whether to descend - both come back as plain `"type":"container"` rows - so this can only
  be caught by name.
- Once inside the real music library, Plex offers **eight parallel views of the identical content**:
  `All Artists`, `By Album`, `By Genre`, `By Decade`, `By Year`, `By Collection`, `Recently Added`,
  `By Folder`. Walking all eight indexes every track up to eight times over.

`LibraryIndexer` now skips known non-music branches by name (Video, Photos, and Plex's own
Channels/queue/preferences/shared-library UI nodes) and, when a level offers several of the known
parallel views at once, walks exactly **one** of them - `By Folder` preferred, since it mirrors the
filesystem 1:1 and so is the only one of the eight that cannot itself be a second, different listing
of a track already found down another view. That is a structural argument, not a measured one: an
early probe that happened to walk two views in full (`All Artists`, then partway into `By Album`)
still came back with `distinct mids == track rows`, which looks like "no duplicates" but isn't
necessarily - it's equally consistent with Plex minting a different `mid` for the same track
depending which view found it, which this app's mid-keyed data has no way to tell apart from a real
duplicate. Walking exactly one view is what actually prevents the problem, by construction; it is
not a result confirmed by that number.

A first naive-walk symptom (the Video trap) was measured with a Python stand-in script, not the
shipping code, and needed a second fix once it was: `LibraryIndexer`'s per-folder `runCatching` used
to swallow *every* exception, including a transport failure (a dropped socket, a command timeout) -
not just a receiver-reported one. Over a walk long enough to hit a flaky Wi-Fi moment or a HEOS
socket reset, that meant every folder after the drop silently came back "empty", the walk still
finished "successfully", and the good index on disk got overwritten with the truncated one -
backwards from `SearchIndexRepository`'s whole reason for building the result in memory before
replacing anything. Fixed by narrowing the catch to `HeosCommandException` (a real receiver answer,
like `eid=12` for a stale cid) and letting anything else propagate out of the crawl and into
`startReindex`'s `Failed` status, leaving the previous index in place. Covered by a test that drops
the fake server's socket mid-walk and asserts the crawl fails rather than finishing.

With the real fix in place, the actual shipping `LibraryIndexer` - not the earlier Python stand-in -
was run against the real receiver, bounded to 280 seconds: 550 containers, 4,696 tracks, zero
reported errors, correctly collapsing all eight views down to `By Folder` the whole time. It was
still inside the `Genre > Artist > Album` tree `By Folder` itself imposes when the bound cut it off,
consistent with the stand-in script's own earlier numbers (557 browses / 4,728 tracks in a
similar window). A full first index of this particular library is a many-minutes operation,
plausibly tens of minutes, not the "a couple of minutes" the code's own doc comments guessed before
this was measured. At the time, `SearchIndexRepository` ran the crawl on its own plain singleton
scope - enough to survive backing out of the Search screen, but not enough to survive the app
leaving the *foreground* for anywhere near tens of minutes, which Android does not let ordinary
background work do. **This is the likeliest cause of a report from a user with a large library**
(2026-10-03): "indexing keeps failing," with nothing more specific than coming back to find it
showing not-indexed again. A background kill fits that shape exactly - the next launch finds no
index and no error either, just `NeverIndexed`, as if nothing had ever been tried - but it is not the
only thing that does: the same code had a second, independent bug, an uncaught exception from
`get_music_sources` or the final DB write that would crash the whole app (see `runReindex`'s own doc
on the fix), and a relaunch after *that* looks identical from the user's side. Both are fixed here,
since there was no way to tell from the report alone which one actually happened, and both are worth
fixing regardless. Moved the crawl into
[`SearchIndexService`](../app/src/main/kotlin/com/denonmusic/app/search/SearchIndexService.kt), a
foreground service for the reason
[`NowPlayingService`](../app/src/main/kotlin/com/denonmusic/app/notification/NowPlayingService.kt)
already is one: it is the one thing on Android that trades a persistent notification for not being
killed on this timescale. `SearchIndexRepository.runReindex` is now just the work, wrapped so nothing
it does can reach the app's own crash handler, and a marker in `SettingsRepository`
(`pendingReindexStartedAt`) now tells "never tried" apart from "was tried and the process disappeared
before it could say how," on whichever future report turns up next - see that setting's own doc.
If a report like this recurs, the two things worth asking are roughly how many tracks are in the
library and whether the app stayed open on screen the whole time - the second one alone rules a
background kill in or out.

Not separately measured, but true by construction: browsing and queueing from the Browse/Queue
screens while a crawl is running share the one HEOS command socket `HeosSession` owns, and
`HeosConnection.command` already correlates concurrent commands by sequence id rather than arrival
order (see `HeosClientTest`'s own test for that) - so the two are expected to interleave correctly,
at the cost of the receiver's attention being split, not to break each other.

If a future receiver, firmware, or Plex version changes this - fixes `browse/search`, or reshapes
the DLNA tree - re-probe rather than trusting these numbers, same as every other entry in this file.

## Documentation pass and emulator check (2026-10-06)

Brought the repo up to 0.1.26 so the next session, on any model, starts from accurate docs rather
than from the 0.1.18 state this file last described. Verified before writing anything: 259 unit
tests across the five test modules, 0 failures, 0 skipped; `ktlintCheck` and `:app:lintDebug` pass;
CI green on commit 9398834.

On an API 34 emulator (the same receiver, `10.1.10.50`), the 0.1.26 debug build connected and
rendered Browse with the receiver's Plex source. The Search tab, AVR and Settings screens were not
captured: a host-side process kept launching an unrelated package onto the same emulator while the
capture ran, which is recorded with the recipe in "Emulator and screenshots" above. No app code
changed in this pass. The README still has no screenshots as a result.

## Plex playlists: a probe, and the play-only slice it led to (2026-10-10)

Asked how to play and edit Plex playlists. Checked the real tree before designing anything: walked
`Local Music` -> `Plex Media Server: Sugar` on `10.1.10.50` down to the Music library's root and its
eight views. There is no `Playlists` container anywhere in it - confirmed at the Plex server's own
DLNA root too (`Video`/`Music`/`Photos` only). So HEOS/browse cannot be the answer for this at all;
it has to go around the receiver, to Plex's own HTTP API (port 32400), confirmed reachable and
confirmed it 401s `/playlists` without a token (`/identity` answers unauthenticated and gives the
`machineIdentifier`).

Built the play-only slice: `:core:plex` (`PlexClient`, pure JVM, `HttpURLConnection` rather than
`java.net.http` - the latter needs API 34, this app's `minSdk` is 26), matched against the Search
index's existing `queueSid/queueCid/mid` via a new `SearchIndexDao.findTrack`, queued through the
existing `HeosPlaybackStarter.addAll`, with a new Playlists tab. No existing code changed its
behaviour - this is additive. See "Where the work stands" above for exactly what is and isn't
verified; the short version is that none of it has met a real Plex server yet, because building it
didn't need one and testing the parsing properly does. Next step is the user's Plex server address
and token, then a real playlist to check the match rate against, before any of this ships.

## Plex playlists verified on the real phone, and the original indexing bug finally reproduced and watched fixed (2026-10-10)

The phone got connected to this machine over USB (a Samsung Galaxy S8, `SM-G950`, Android 9/API 28 -
the same old test phone CLAUDE.md's Android section refers to). Installed today's debug build
(0.1.26's fixes plus the Plex playlists slice above) over the existing `com.denonmusic.app.debug`
without touching the separately-installed release app (`com.denonmusic.app`, still on 0.1.17 - the
user's actual daily driver, deliberately left alone).

**The Search tab on this exact phone was still showing "INDEX FAILED: the last build didn't
finish"** - the precise report that prompted 0.1.26 - left over from before that fix existed. This
was the first chance to actually watch a reindex attempt this library to completion rather than
reason about it. Tapped REINDEX. `dumpsys activity services` confirmed `SearchIndexService` really
was `isForeground=true`, distinct from the now-playing notification's own foreground slot. It ran for
**50 minutes** (slower than the ~23 minute extrapolation from the 280-second sample in the
2026-10-02 entry - c. 9 rows/sec realised against c. 17 rows/sec sampled, plausibly network
contention from probing the Plex API over the same LAN during the same window) and finished clean:
**27,428 items, no crash, no silent failure**. This is the first completed index this device has ever
had. The screen slept repeatedly over that hour, as expected of an old phone with a short timeout,
with zero effect on the service - confirms the fix does what it was built for.

With a real index in place, opened the "2026 Drive" playlist (a real, manually-built Plex playlist,
20 tracks) from the earlier probe. First open showed **0/20 matched** - not a matcher bug: that was
`PlaylistsViewModel`'s `selected` state left over from opening the same playlist against the empty
index earlier in the session and never re-resolving across a tab switch (the ViewModel survives tab
navigation by design, same as Browse/Queue). Backing out and reopening it fresh gave **20/20
matched**, no exceptions. "Add All" queued all 20, in order, with correct artist/album, onto the real
HEOS queue - confirmed by reading the Queue tab itself afterwards, not just the success toast. Titles
with parenthetical suffixes Plex stores as part of the track title (`"4 the Tears in Your Eyes
('We Are the World' version)"`, `"Juke-Joint Jezebel (original single edit)"`) matched exactly,
since both sides ultimately come from the same Plex metadata.

One real duplicate surfaced this playlist has two different library entries both titled "Around the
World in a Day" by Prince on the album "Around the World in a Day" (`ratingKey`s 26644 and 1630,
durations 208346ms vs 208040ms - a genuine Plex-side duplicate, not a parsing artefact). The user
pointed out, correctly, that this is normal for a real library, not a rare edge case worth a footnote
- so rather than leave `findTrack`'s "no duration tie-break" as a documented gap that silently queues
*a* version and calls it done, `PlaylistRepository.resolve` now has a third outcome,
`ResolvedTrack.Ambiguous`, for when more than one indexed row matches. Ambiguous tracks are excluded
from `matchedTargets` - a bulk "Play All"/"Add All" never guesses - and shown distinctly in the UI
(amber, "N AMBIGUOUS - LONG-PRESS TO PICK"), with a long-press menu listing each candidate by ordinal
("Play version 1 of 3", etc. - there's no per-candidate label to show, since a track row's indexed
path isn't kept; see `SearchIndexEntity`'s own doc on why). Reinstalled and reverified on the same
phone: this exact playlist turned out to have **three** ambiguous tracks, not the one found by
inspection - "Around the World in a Day" and "Wildfire" (John Mayer) both flagged correctly, and the
long-press menu on "Around the World in a Day" listed three real candidates (not two - there's a
third physical file in the HEOS index sharing that exact artist/album/title). `PlaylistRepositoryTest`
(new) pins the decision logic (0/1/many candidates) without needing a database.

Also fixed in passing: `PlaylistsViewModel` does not currently invalidate `selected` when the Search
index changes underneath it (a reindex finishing while a playlist is open would show the same stale
state the accidental test above hit). Not fixed yet - noted here since it was found live, not in the
diff that caused it.

## Two reports from the first real use of 0.1.27, both the same shape (2026-10-11)

Live feedback after the release: "no confirmation when I pressed save Plex settings" and "when I
went back to Playlists, it still said I had to enter Plex info - I had to restart the app for it to
work." Both were real, and both came from the same underlying cause as the `selected`-staleness bug
found the day before (see 2026-10-10 above): a screen that trusts state a long-lived ViewModel set
once, with nothing telling it to look again later.

**No save confirmation** turned out not to be Plex-specific - none of Settings' five "SAVE ..."
buttons (Receiver, SMB, Plex, Auto-dim, LAN control) said anything on success, so fixing only the one
reported would have left four others still silent and inconsistent with the one that wasn't.
`SettingsViewModel` gained a `message`/`confirmSaved` pair, the same snackbar mechanism Search and
Playlists already use; each save button's `onClick` calls it right after the real write, since none
of these writes have a failure path exposed to the UI to wait on properly. The Plex button's message
also now distinguishes "saved" from "you left a field blank" - previously the same tap just did
nothing in the latter case, with no hint why.

**The restart requirement** was `PlaylistsViewModel.refresh()` only ever running once, in `init {}`.
Fixing `refreshSelectedIfOpen` the day before only covered the *selected playlist* going stale, not
the *playlist list itself* - saving Plex credentials for the first time and switching to the
Playlists tab hit exactly this: `refresh()` had already run once against the not-yet-configured
state, and nothing re-ran it. Replaced with `refreshOnReentry()` (`refresh()` + `refreshSelectedIfOpen()`
together), called from `PlaylistsScreen`'s `LaunchedEffect(Unit)` on every tab entry, not just the
first. Verified live: saved Plex settings (snackbar appeared), switched straight to Playlists with no
restart, and all 7 playlists loaded correctly on the first try.

Worth noting for whichever model or session touches this next: this is the *second* time a
survives-tab-switches ViewModel has shown stale state because something changed in a different tab
while it wasn't looking. If a third one shows up, it's probably not a one-off anymore - consider
whether `PlaylistsViewModel` (or the pattern generally) needs a more structural fix, like observing
`SettingsRepository.settings` and `SearchIndexDao` changes directly instead of only re-checking on
re-entry.

## Playlist editing: add-to-existing and create-from-queue (2026-10-11)

Asked how to add songs to a Plex playlist from the app - it couldn't, by design (0.1.27's slice was
play only). Scoped to two pieces: add an existing (Search-found) track to an existing Plex playlist,
and create a new Plex playlist from the current HEOS queue.

This is the reverse direction from everything so far: 0.1.27 matches a *Plex* item against the
*HEOS* search index to recover a queue target; this needs to match a *HEOS* track (from Search or
the Queue) against *Plex's own library* to recover a `ratingKey` to write with. Verified against the
real server before writing any Kotlin, the same way as the read side:

- `GET /library/sections` - music section confirmed `key=3`, `type="artist"`.
- `GET /library/sections/3/all?type=10&title=<q>` - confirmed this is a **substring** match, not
  exact: searching "Manic Monday" returned 7 rows, including "Manic Monday (Unreleased)" and an
  "(Apollonia Version Duet with Prince) (1984)" variant alongside the plain title. So the exact
  (artist, album, title) narrowing already built for the other direction
  (`PlaylistRepository.resolveTrack`) has a mirror, `resolveLibraryTrack`, doing the same
  0/1/many -> Unmatched/Matched/Ambiguous decision here.
- `POST /playlists?type=audio&smart=0&title=&uri=server://<machineId>/.../library/metadata/<keys>` -
  creates a playlist seeded with items; several ratingKeys can be comma-joined in one `uri` and land
  in one call (`leafCount` on the response matched the seed count).
- `PUT /playlists/{id}/items?uri=...` - same comma-joined shape, adds to an existing playlist;
  response carries `leafCountAdded`/`leafCountRequested` directly on `MediaContainer`, not inside a
  `Metadata` row - confirmed by creating a throwaway test playlist, adding to it, reading it back,
  then `DELETE /playlists/{id}` (204 No Content) to remove it, leaving the account exactly as found.

Built `:core:plex`'s write side (`identity`, `musicSectionKey`, `findLibraryTracks`, `addToPlaylist`,
`createPlaylist`) against these confirmed shapes, `PlaylistRepository.addTrackToPlaylist`/
`createPlaylistFromTracks` on top, a shared `PlaylistPickerDialog`, and wired "Add to Plex
playlist…" into Search's long-press menu and a new "PLEX" save button into the Queue screen
(alongside the existing HEOS-native "SAVE", which saves into HEOS's own `Playlists` source and is a
different thing entirely). Browse's and Playlists' own track rows don't have this yet - deferred to
keep this slice reviewable; same shared dialog and repository methods would wire into either in a
few lines when wanted.

Verified live end to end, the same way as everything else in this project - against a throwaway test
playlist, not the user's real ones:

- "Add to Plex playlist…" on "Manic Monday" (seven library-wide title matches, only one of them
  Prince/Originals) landed exactly `ratingKey 4492` - confirmed by reading the playlist back from
  Plex directly afterward, not just trusting the app's own success message.
- "PLEX" from the Queue, naming a new playlist, created it with 32 tracks matched out of the queue's
  own (a mixed queue by then - the earlier 2026 Drive test tracks were still appended from
  2026-10-10's verification, plus whatever Prince album was already playing).
- Both throwaway playlists deleted afterward (`204` each); the account's real 7 playlists
  (`❤️ Tracks`/`All Music`/`Fresh ❤️`/`Recently Added`/`Recently Played`/`2026 Drive`/`Christmas`)
  were the only ones left, unchanged.

282 tests (was 272: 6 new `PlexClientTest` cases for the write methods, 4 new
`resolveLibraryTrack` cases), 0 failures. ktlint and `:app:lintDebug` clean.

## Add the currently playing track to a Plex playlist (2026-10-11)

Asked for a third add-to-playlist entry point: the track already playing, not just a Search result
or the whole queue. Reused everything from the 0.1.29 Search integration -
`PlaylistRepository.addTrackToPlaylist`, `PlexLookupTrack`, `PlaylistPickerDialog` - wired onto a new
icon button in `NowPlayingScreen`'s top bar (`PlayerViewModel.startAddCurrentTrackToPlaylist`/
`confirmAddCurrentTrackToPlaylist`, with their own small `PlaylistPickerUiState` kept apart from
`PlayerStateTracker`'s shared state, since which dialog is open is this screen's business, not the
notification's or another screen's). Hidden entirely in bridge mode: a bridge-queue item is only a
display name (see `BridgeQueueItem`), with no artist/album to narrow a Plex match by, so offering the
action there would just fail every time rather than ever working.

Found live, not in review: `NowPlayingScreen` had no `SnackbarHost` at all before this - every
`PlayerViewModel` action's result message (`tracker.state.value.message`) was only ever shown by
`QueueScreen`'s own `LaunchedEffect`, so a message raised while looking at Now Playing was invisible
unless the user happened to also be on the Queue tab. Added one here too, same pattern.

Verified live against a throwaway test playlist (created, added to, read back, deleted - same as
every other write-path check in this project): added the actual track playing at the time, "Love 2
The 9's" (Prince, *Diamonds & Love vol.02*), and confirmed by reading the playlist back from Plex
directly that `ratingKey 32732` landed - the same ratingKey this exact track resolved to in an
earlier, independent check (the 2026-10-10 "2026 Drive" verification). Account's real 7 playlists
unchanged afterward.

## Stale-track bug in 0.1.30's add-current-track, found by `/code-review` (2026-10-17)

Ran a code review right after 0.1.30 shipped, not prompted by a user report. It found that
`PlayerViewModel.confirmAddCurrentTrackToPlaylist` read `tracker.state.value.nowPlaying` - the
*live* now-playing state - at confirm time, instead of the track that was actually playing when the
user opened the picker. `startAddCurrentTrackToPlaylist` kicks off a network call
(`playlistRepository.listPlaylists()`) before the dialog has anything to show, and the user then has
to pick a playlist on top of that - plenty of time for playback to move on. If it did, the wrong
track got added, silently, with a success snackbar indistinguishable from the correct case. The
identical-looking `SearchViewModel.confirmAddToPlaylist` didn't have this bug, because it already
captured its target (`SearchUiState.addToPlaylistTarget`) at open time rather than re-reading live
state - exactly the fix applied here: `PlaylistPickerUiState` gained a `target: NowPlaying?` field,
set once in `startAddCurrentTrackToPlaylist`, and `confirmAddCurrentTrackToPlaylist` now reads only
that. The review also caught a smaller gap: if `nowPlaying` had gone null by confirm time, the
dialog closed with no message at all; it now sets one ("Nothing was playing to add").

Not reproduced live - the race needs playback to change in the gap between opening the picker and
confirming it, which would mean timing a real track change against a real network round trip
precisely enough that staging it on the test phone wasn't practical. Checked by code inspection
(the fix removes the only place `nowPlaying` was re-read after the dialog opened) plus the existing
test/lint suite, which can't exercise the timing itself. Shipped as 0.1.31.

## Unauthenticated crash in the LAN control server, found by review (2026-11-10)

A read-through of the code that listens on the network, not prompted by a report. `LanControlServer`
parsed the request line - including `URLDecoder.decode` on every query name and value - before it
checked the token, inside a `try` that caught only `IOException`. `URLDecoder` throws
`IllegalArgumentException` on a malformed escape, so `GET /status?x=%zz` from anything on the LAN
left the `lan-control-client` thread with an uncaught exception, which on Android kills the process
(and the playback notification with it). Reproduced on the API 34 emulator against the published
0.1.32 APK: one `curl`, `FATAL EXCEPTION: lan-control-client`, pid gone.

Fixed in 0.1.33, along with what the same read turned up next to it:

- `serve` now catches everything; a bad request line or query is a 400.
- A decoded query name or value containing a control character is a 400. Both receiver protocols
  are line-based and neither escapes a line ending, so `/input?mnemonic=NET%0DMV98` would have
  reached telnet:23 as `SINET` then `MV98`, and a `cid` could carry a second HEOS command. This one
  needed the token, so it was a way for a client to exceed the API, not a way in.
- Request reading goes through `HttpRequestReader` (`:core:smb`, shared with `SmbBridgeServer`):
  8 KB per line, 256 KB per request, 10 s read timeout. LAN control also caps concurrent clients
  at 32. Before, a silent socket held a thread forever and a line with no end was buffered whole.
- `SmbBridgeServer.serve` catches non-`IOException` failures too (the SMB library has unchecked
  ones), and `BridgeQueueController.playCurrent` no longer lets a failed bridge bind escape its
  launch.

Checked on the emulator with the fixed debug build: no token 401, `%zz` 400, CR injection 400, a
20 KB request line 400, web UI 200, `/status` with the token 200, a silent client closed at 10.0 s,
same pid throughout. The four new `LanControlServerTest` cases fail against the old server source.
The bridge-server changes are covered by unit tests only - not exercised on the emulator or with
the receiver fetching through it.

Also in this release: `ci.yml`'s JVM job now runs `:core:plex:test`, which it had been skipping. And
a build gotcha from the project move: Gradle's incremental dexing state still named the old
`/workspace/android-denonmusic` path and failed `:app:mergeLibDexDebug` with "is located outside
the root directory"; `./gradlew clean` cleared it.

## A headless server, and what its first crawl of the real library showed (2026-11-17)

Not a release. Branch `claude/server`; no version bump.

The goal is voice control without the phone: a satellite, Home Assistant, a local model turning the
utterance into `{action, query}`, and something on the LAN that owns the receiver's connections and
acts on it. That something is `:server`, a pure-JVM Ktor application packaged as a Docker container.

**What moved.** The server needs the app's reconnect/heartbeat/uncached-pid behaviour and its
clear / `aid=3` / play sequence for a multi-part replace, and all of it lived in `:app`.
`HeosSession` and `AvrSession` are now in `:core:heos` and `:core:avr` (injection annotations
replaced by `@Provides` in `AppModule`, plus an optional port so a test can aim them at a fake), and
`HeosPlaybackStarter.addAll` delegates to `addAllToQueue` in `:core:heos`. The fake receivers moved
to `testFixtures` so `:server` tests against the same harness. No behaviour change was intended for
the app and none was verified on a device.

**Measured against the receiver, from the server's host (not a phone):**

- Three simultaneous connections to port 23, and three to port 1255, were all answered, and the
  first still worked afterwards. Whatever makes Home Assistant's `denonavr` integration and the app
  contend, it is not a one-connection limit at that count. The mechanism is still unknown.
- In standby (`PWSTANDBY`, `ZMOFF`) the receiver answered `heart_beat`, `get_players`,
  `get_now_playing_media`, `get_queue`, `SI?`, `MS?` and `MU?`, and served an entire library crawl.
- A full crawl by the server finished with **27,425 entries in about 30 minutes** (the phone took 50
  for 27,428 on 2026-10-10). `/status` kept answering in about 0.25 s throughout, so a crawl does
  not starve control commands sharing its connection.
- A malformed percent escape (`?q=%zz`) is decoded by Ktor while it is still choosing a route, ahead
  of the handler's own error handling: a bare 500 and a stack trace, token or no token. Found by
  sending it to the running server; fixed, with a raw-socket test, since Ktor's test client refuses
  to build that URL.

**What the real index showed about search.** The first version ranked folders and tracks, as the
app's Search does. On this library that could not play "The Wall": it is three sibling folders
(`01 - The Wall, Disc 1 - Remaster`, ...) with no parent of that name. The numbers behind the fix:
23,608 tracks, every one carrying artist and album tags; 1,607 tagged albums, 262 of them spread
over more than one folder; no folder holding more than one album; three different folders named
`Prince`. So the server now derives album and artist entries from the tags, each listing the
folders its tracks are in, and drops a folder whose track titles repeat one already listed (the same
album filed under two paths). One artist came to 610 folders, which is why a request queues at most
25 and says so.

**Not done at that point** - see the next entry, later the same day, for the state-changing tests
and the install. Still open after it: the Home Assistant YAML parses and its templates render but
it has not run in Home Assistant, and the Ollama prompt has not met a model.

## The server on real hardware: a 20-second `get_queue`, and the container installed (2026-11-17)

Same day, with the receiver available for commands that change it. Everything below was sent by the
server, first run from the development container and then as the installed container.

**What worked first time.** `play` of one track to a receiver in standby: it woke (`PWON`, `ZMON`),
switched from `TV` to `NET`, went to Direct, and played. A volume set over HEOS while in standby
read back as set but was discarded on wake - the amp came up at its own `MV40`. For about ten
seconds during the wake `/status` showed a stale track and no play state. The HEOS volume level and
the amp's `MV` value were the same number at every level tried (15 to 40). Pause, resume, mute,
previous, the four queue actions, jumping to a queue item and clearing the queue all did what they
say. `next` on a one-track queue is refused with `eid=17 Reached skip limit`.

**What did not.** After "play The Wall" - three folders, so clear / `aid=3` x3 / play - the music
played but `/queue` failed, and kept failing. Taken down to raw commands on the wire:

- `get_queue` answered with an interim "command under process" and then the real result **20.0
  seconds later, every time**, for minutes, whatever range was asked for. `HeosConnection` gives a
  command 15 seconds, so to the app or the server the queue is unreadable. `get_now_playing_media`,
  `get_play_state` and `browse` stayed instant throughout.
- It is set off by a command the receiver *accepts* while it is still ingesting an add. `play` sent
  10ms after the last add: wedged. 0.4s after: one slow `get_queue` (1.2s), then normal. 1s after,
  or no play: normal.
- Single-track adds are the second trigger, with no play involved. The receiver refuses a
  *container* add that arrives too soon (`eid=9`, which `HeosClient.addToQueue` retries), but never
  refuses a track add: twelve back to back, and four, each left `get_queue` at 20 seconds. The same
  twelve half a second apart did not. Four containers back to back, paced by its own refusals, did
  not.
- A later add clears the condition; clearing the queue and adding one folder is a reliable reset.

So the app has this too, wherever "play all" resolves to more than one part - most plainly a folder
that holds tracks plus a subfolder, which `QueueTargetResolver` queues track by track. It would show
as a Queue tab that will not load after a play-all. Not confirmed on the app itself.

**The fix** is in `addAllToQueue`, which both share: after each add of a multi-part run it polls
`get_queue` for the count until that has grown and read the same twice, and only then sends the next
command. `get_queue` is the barrier because it was seen to act as one - asked mid-ingest it holds
its answer until the ingest is done (1.1-1.3s for a 13-track folder). A single add is not paced.
Re-run on the receiver: The Wall, a five-folder artist and a 16-part walked folder all left the
queue readable in about 20ms.

**What pacing cost, and the server's answer.** A second or so per add made a five-folder artist
take 23 seconds before anything played, and 25 folders two minutes. So for an album or artist the
server now queues the first folder alone (for a replace, `aid=4` on its own, the form the receiver
handles correctly), replies, and appends the rest in the background; the next request that rewrites
the queue cancels what is left. Measured: reply in 20-200ms, music at once, a 25-folder append
interrupted by "play Dark Side of the Moon" left exactly that album's nine tracks. These entries
also skip `QueueTargetResolver` and add each folder as a container - the walk had turned one folder
with a `covers` subfolder into twelve track adds.

Two smaller things the same runs found: `/queue` returned only the first fifty items (it now pages),
and a command timeout surfaced as "internal error" because `withTimeout`'s exception is a
`CancellationException` (now a 504).

**Installed.** The image built on the Unraid host at the first attempt (72 seconds) and runs as
`denonmusic-server` on port 8901, as uid 99, healthy, about 235 MB of memory, with the index that
had already been crawled copied into its data folder and a weekly rebuild scheduled
(`DENON_REINDEX_AT`/`DENON_REINDEX_DAYS`, new today). Through the installed container: play an
album, read the queue, restart and find the index still loaded, stop, power to standby.

**Left as found, bar one thing:** the receiver is back in standby with the album it had queued at
the start, but its input is now `NET` where it was `TV`.

**Not verified.** The scheduled rebuild has not fired in the container (the schedule arithmetic and
a schedule firing are unit-tested). The app on a phone, since the pacing change. Home Assistant and
the Ollama prompt, as before.

## The voice prompt against real models, and what it changed in search (2026-11-17)

**Run.** The Home Assistant prompt (`docs/home-assistant/ollama-prompt.txt`) went to the local
Ollama with the request body `denon_parse_utterance` sends (`format: json`, temperature 0), for
`llama3.2:3b`, `gemma3:4b`, `hermes3:8b`, `gemma3:12b`, `qwen3:8b` and `qwen3:30b`. The requests
were built from titles in the real library and phrased as Home Assistant hands them over (verb
first). Twenty were used while revising the prompt; sixteen more were written then and not run until
the revision was done. Each answer was then searched in a copy of the real index. One run each.

**What the models get wrong is the kind.** Action, title and artist were nearly always right; every
answer was JSON. But when nobody said "song", "track", "album" or "record", the four fast models
answered "track" or "album" 25 times in 80, from what they knew about the music ("Remedy" is a song).
Telling them not to, with examples, moved this by a case or two. With `type` as a hard filter that
cost real requests: "play remedy by basement jacks" as a track found Snoop Lion, and several came
back with nothing.

**So in `/intent` the kind is now a preference** (+10 for the named kind) instead of a filter, and an
unknown kind is ignored. `/search?type=` still filters; `/search?prefer=` ranks the way `/intent`
does. Right record and right action, of 36, filter -> preference: `gemma3:12b` 32 -> 35,
`gemma3:4b` 29 -> 33, `hermes3:8b` 31 -> 33, `llama3.2:3b` 30 -> 32. The qwen3 models scored
20/20 on the first set but take 5 and 37 seconds, thinking first; `gemma3:12b` takes 2.2.

**Two search bugs the same runs found.** Tags here mostly spell apostrophes as U+2019, which
normalised to a space ("I’m" -> "i m"), so "im gonna be 500 miles by the proclaimers" found a
Various Artists copy with a straight apostrophe instead. And an artist half heard right ("basement
jacks") scored as a wrong artist. Both apostrophes now fold away, dotted initials read as one word
("Run‐D.M.C." -> "run dmc"), and an artist with at least half its words found is neutral.

**Not verified.** Any of this inside Home Assistant, or by voice: the utterances were typed, and a
real speech recogniser will mishear differently. No `/intent` from this change reached the
receiver; the queue code it calls is unchanged and was tested on hardware earlier today.

## Play from here, and 0.1.34 (2026-11-29)

Long-press a track in Browse or a playlist for "Play from here": the queue is replaced with that
track and every track after it at the same level, then playback starts. Built on the paced
`addAllToQueue` from `claude/server` - each track is its own single-track add, exactly the run that
wedges `get_queue` unpaced - which is why this release merges that branch. Browse re-reads the
whole level before slicing, since the listing on screen can still be arriving page by page. The
LAN API gets `POST /browse/playfrom?sid=&cid=&mid=&index=`. Search has no "after it", so it's left out.

**Measured on the receiver.** Via the LAN endpoint from the debug build on the emulator, receiver
muted: "Around the World in a Day" (Plex DLNA, 22-track deluxe copy) from track 3 queued 20 tracks
in 40 s - about 2 s per track, far slower than the few hundred ms assumed - then played the chosen
`mid`. `get_queue` returned all 20 in album order in 0.1 s, so nothing wedged. The cap on one
play-from-here went from 100 to 50 tracks because of that figure.

**Not verified.** Tapping "Play from here" in the app itself (the menu item was seen on the
emulator, not tapped, to avoid replacing a queue someone was listening to); the Playlists version;
Play All with the new pacing from the app. The debug build did connect, browse and report now
playing against the receiver through the moved `HeosSession`/`AvrSession`.

## Lyrics (2026-11-29, released in 0.1.35)

**Coverage**, 30 random tracks of the 23,528 in Plex: Plex had lyrics for 7, LRCLIB for 27 (17
synced) - every Plex hit was also on LRCLIB. LRCLIB's 27 includes a few records that only say
"instrumental". Plex's lyrics come from LyricFind and are often timed: an `lrc` stream beside a
`txt` one, on some copies of a track and not others.

**Plex facts found on the way.** A track's lyrics are `streamType` 4 streams on
`/library/metadata/{ratingKey}`; the stream's key read raw (`Accept: */*`) is LRC or plain text,
while asking for JSON 404'd on a `txt` stream. A listed stream can stop being served: Hot Wit U's
read fine, then 404'd an hour later while still listed - so a 404 skips to the next stream or copy.
On a compilation, `grandparentTitle` is "Various Artists" and the performer is in `originalTitle`.

**Matching.** Any copy of a duplicated track will do (exact title; artist matching the album artist
or `originalTitle`), the playing album's copy first, up to three tried. LRCLIB `get` needs the
length; straight after a track change the tracker can still hold the previous track's, so the app
takes Plex's figure for a matched track, else the next progress report. LRCLIB search is trusted
only with the same title and a length within 3 s - it offered a different "Missing You" for a
compilation track. A remaster title ("Condition of the Heart (2025 Remaster)") matched LRCLIB as is.

**Verified** (debug build on the emulator, receiver paused on "Puff, the Magic Dragon", Plex set up
in the debug app, LRCLIB switched on for the check): Plex had none; LRCLIB's 29 synced lines showed
in the panel and through `/lyrics`, the length coming from Plex's copy since a paused player sends no
progress. Plex's own path through the real `PlexClient`: Norwegian Wood skipped a `txt`-only copy
and found timed LRC with its LyricFind credit on the next. The web page's script passes
`node --check`; Playlists still loads after the DTO change. **Not verified:** the highlight moving
with playback, and the web page's card in a browser.

## Play from here fixes, and why a rebuilt queue sometimes never started (2026-12-05, 0.1.35)

A `/code-review` of 0.1.34 found seven problems: a second play from here could interleave with the
first, cancelling a build mid-ingest could send `clear_queue` into the receiver's ingest window (the
20 s `get_queue` wedge), single adds bypassed any ordering, a 500-row folder was read whole before
anything was queued, and the 50-track cap was silent. `HeosPlaybackStarter` now runs queue work one
at a time in its own scope; a newer replace flags the running build, which stops after its current
part has settled and never sends its play, and drops anything waiting. The LAN API returns 409 to the
replaced request.

**Measured on the receiver, muted:** play from here, then again 5 s later from a later track. The
first answered 409 after 5.4 s, the second queued exactly its 11 tracks in order in 14.4 s, and
`get_queue` read in 0.08 s after. But playback did **not** start: from a *stopped* player,
`set_play_state play` after a clear-and-append is accepted with success and ignored - the fresh
queue has no current track. `play_queue qid=1` started it. Every earlier test began with the receiver
already playing, which hid this. `addAllToQueue` now reads the queue head and uses `play_queue`,
falling back to `set_play_state`. Re-run: it started on the first track.

**Unexplained, both runs:** the receiver unmuted itself the moment playback started, and later went
to standby on the TV input, with the app force-stopped. Setting MV49 and standby was followed within
seconds by MV43.5. Something else drives the receiver (TV over HDMI-CEC or Home Assistant are the
suspects); not investigated further. A muted test is therefore not a guarantee of silence here.


## Review of 0.1.33's server hardening, and 0.1.36 (2026-12-08)

A `/code-review` pass over the 0.1.33 commit found that the hardening it added had gaps of its own:

- **One host could lock everyone out of LAN control.** `soTimeout` limits each `read()`, so a
  client sending a header byte every 9 s never timed out and kept its slot until it had sent
  `HttpRequestReader`'s 256 KB ceiling - weeks. Thirty-two such sockets filled every slot, and
  every real client was closed at accept. `HttpRequestReader` now enforces a 15 s deadline on the
  whole request (checked between reads, so the worst case is deadline plus one read timeout), and
  the new `ConnectionLimiter` caps clients per remote address (8) as well as in total. One host
  can now only fill its own share.
- **The SMB bridge had no client cap**, despite the 0.1.33 notes saying both servers were hardened:
  still a thread per socket on `0.0.0.0`, no auth. Now 16 in total, 8 per address. Its `start()`
  also leaked the `ServerSocket` when `bind` threw, once per track while the bind kept failing.
- **A bare CR was deleted rather than treated as a line end**, so `GET /status?token=sec\rret`
  was read as `token=secret`. A CR not followed by LF now marks the line as rejected. A bad request
  line is still a 400; a bad *header* line is dropped instead of failing the request, so a browser
  with over 8 KB of cookies for the phone's address gets the web UI rather than a 400.
- **A catch-all 500 could be appended to a response already being written.** The server now
  remembers whether a response has started and only closes the socket if it has.
- **Bridge playback failed silently.** `BridgeQueueController` swallowed a null or failing
  `urlFor`, a missing HEOS player and a failed `play_stream`; the queue moved on and nothing
  played. `SmbBridgeService.urlFor` now throws `BridgeUnavailableException` with a reason, which
  shows as a snackbar on Browse and a line at the top of the bridge queue. It also resolves the
  LAN address before opening and registering a resource, where a missing address used to leave
  one registered for nothing.

Checked by unit tests (12 new: the reader's CR, header and deadline handling, `ConnectionLimiter`,
and per-host refusal on both servers) and CI's lint/build. Maven Central rate-limited this machine
(HTTP 429) for the whole session, so the suite ran on CI only. Not tried on the emulator, the
phone or against the receiver.


## Background self-update, and 0.1.37 (2026-12-17)

The user asked for the updater from another of their apps (Tricorder HK) in all their Android apps.
Its source wasn't reachable; its published APK showed an in-app PackageInstaller flow with a
signing-key check. The robFX and Bus Arrivals updaters already went further (background worker,
PackageInstaller session, SHA-256), so those became the model, plus the signing-key check, and
DenonMusic and BP Tracker - both still on `ACTION_VIEW` - were moved to it.

`update/ApkInstaller.kt`, `InstallResultReceiver.kt`, `UpdatedReceiver.kt` and
`UpdateNotifier.kt` are shared file for file with BP Tracker (package name aside); keep them in
step. Android allows a no-dialog update only when this app is the installer of record, so the first
update after a sideload from a browser or file manager still asks once. No SHA-256 here: the release
check reads the Atom feed to stay off the GitHub API's per-IP limit, and the feed has no digests;
the signing-key check plus Android's own APK signature verification cover a corrupt or swapped file.

Checked by CI (lint, unit tests, debug build). Not run on the emulator or the phone.

## Background updates that waited for nobody, and 0.1.38 (2026-12-22)

Found in a review of robFX, which has the same updater. A `PackageInstaller` self-update kills the
process, and 0.1.37's worker installed whenever it ran. Holds are taken for *playing*, not for the
now-playing notification being up: a paused one can stay for days and would block updates for as long.
LAN control is deliberately not a hold either, since it can be on permanently.

Checked by CI only (lint, unit tests, debug build).

## Full review of the codebase, and 0.1.39 (2026-12-22)

The fixes are listed under 0.1.39 in "Where the work stands". Released, by the user's choice, before
a test against the real receiver, which was off the network; the four checks named there are still
open. `tools/probe.py` and the Settings, AVR, Playlists and About screens were only skimmed.

A scripted fake receiver on loopback, reached from the emulator by a NAT rule for the receiver's
address, was enough to run the app without the real one. It found two faults in the web page that no
unit test covers: a status reply older than a volume change moved the slider back, and unanswered
status polls used up the browser's connections.
