# denonmusic

An Android controller for playing music held on an SMB share through a Denon AVR-X4500H
(HEOS Built-in), with queueing, a browser that remembers where you were, and a now-playing panel
that tells you what the receiver is actually doing with the file.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/browse.png" width="220" alt="Browse: the receiver's library views"><br><sub>Browse</sub></td>
    <td align="center"><img src="docs/screenshots/nowplaying.png" width="220" alt="Now Playing with transport, volume and signal info"><br><sub>Now Playing</sub></td>
    <td align="center"><img src="docs/screenshots/queue.png" width="220" alt="The receiver's queue"><br><sub>Queue</sub></td>
    <td align="center"><img src="docs/screenshots/avr.png" width="220" alt="AVR input, sound mode and output map"><br><sub>AVR</sub></td>
  </tr>
</table>

Captured from v0.1.33 on an Android 14 emulator connected to a real AVR-X4500H. The receiver was in
standby, so Now Playing shows the last track at rest (no artwork, 0:00) rather than live playback.

## The one design decision everything follows from

The HEOS CLI offers two ways to start audio:

| Capability | Command | Queue? |
|---|---|---|
| Play something HEOS already knows about | `browse/add_to_queue?pid=&sid=&cid=[&mid=]&aid=1..4` | yes - real queue, receiver handles gapless |
| Play an arbitrary URL | `browse/play_stream?pid=&url=` | no - one stream, no next track |

So an app that reads SMB on the phone and feeds the receiver URLs cannot play an album seamlessly:
there is a gap at every track change, playback stops when the phone sleeps or leaves the network,
and DSD will not survive the trip.

**The primary path therefore never touches the audio.** The receiver reads the files itself; the
phone only browses, queues and controls. Force-stop the app mid-album and the music keeps playing.
This is also what "no processing on the Android" means in practice - there is no decoder in the app
at all.

There is a second, deliberately secondary path for files HEOS hasn't indexed: the app reads them off
the share and relays the bytes to the receiver over `play_stream`, stepping its own client-side queue
at each track end. It still doesn't decode anything, but it does carry the audio, so it inherits
every drawback in the table above. Use it to reach something the receiver can't see on its own, not
to play an album.

## Repository layout

```
app/            Compose UI, ViewModels, Hilt wiring, the SMB bridge queue, the LAN control API.
core/heos/      HEOS CLI protocol: codec, socket, event stream, typed client, the reconnecting
                session, library crawler (LibraryIndexer, behind Search).  Pure JVM.
core/avr/       Raw Denon telnet control (port 23): power, input, sound mode, signal info.  Pure JVM.
core/smb/       SMB access and audio header parsing (FLAC/DSF/DFF/MP3/M4A-MP4).  Pure JVM.
core/data/      Room caches (browse listings, breadcrumb, media info, the search index) and DataStore settings.
server/         Headless HTTP control server for Home Assistant and voice control, as a Docker
                container - see server/README.md.  Pure JVM.
tools/probe.py  Protocol probe for answering open questions against a real receiver.
```

The three protocol modules have no Android dependencies on purpose, so they build and test on any
JDK 17+ machine with no Android SDK installed:

```sh
./gradlew :core:heos:test :core:avr:test :core:smb:test
```

`app` and `core:data` are only configured when an SDK is present (`ANDROID_HOME`,
`ANDROID_SDK_ROOT` or a `local.properties`), so the command above works anywhere. With an SDK:

```sh
./gradlew :app:testDebugUnitTest :core:heos:test :core:avr:test :core:smb:test
```

The Android Gradle plugin needs JDK 17 or newer. If your system default is older, point `JAVA_HOME`
at a 17+ JDK (for example `/usr/lib/jvm/temurin-21-jdk-amd64`, or Android Studio's bundled JBR) or
Gradle fails during startup rather than with anything that names the real problem.

Style is enforced by one ktlint config shared with the IDE, so `./gradlew ktlintCheck` and your
editor agree; rules live in `.editorconfig`.

## Getting your music to the receiver

The receiver has to be able to see the files. Two options, and the app auto-detects either:

1. **A DLNA server on the NAS** - Gerbera or Jellyfin pointed at the same shares. Recommended.
   It must not transcode, and it needs explicit mime mappings for DSD (`.dsf` -> `audio/x-dsd`,
   `.dff` -> `audio/x-dff`), or DSD files will either be skipped or silently converted.
2. **A HEOS native network share** - added in the HEOS app under Music Sources. No server to run,
   but HEOS's SMB support is SMB1-era, which means enabling NT1 on the NAS.

Check what the receiver can currently see:

```sh
./tools/probe.py sources <avr-ip>
```

Rows marked queueable support `browse/add_to_queue`, and therefore gapless playback and DSD.

### DSD only stays DSD in DIRECT or PURE DIRECT

In any other sound mode the receiver converts DSD to PCM so it can run its DSP. The app exposes a
bit-perfect policy (off / auto Direct / auto Pure Direct) that sets the mode when playback starts,
and shows you the result rather than assuming it: the receiver is asked what it thinks it is
receiving (`SSINFAISSIG`, `SSINFAISFSV`) and that appears in the Now Playing technical panel, next
to the file's own header as read from SMB. A DSF file arriving as 176.4 kHz PCM means something in
the chain transcoded it.

The two are automatically compared for the bridge (SMB direct-stream) path, where a mismatch is a
real problem, and only there: this receiver reports PCM for *all* network-sourced audio, because HEOS
decodes internally before the amp section, so "DSD file, PCM at the amp" is expected - not a fault -
for anything played through the native HEOS queue.

## The probe

Several things cannot be settled from documentation and have to be measured on your unit: which
mnemonic selects the HEOS input, which endpoint backs the speaker OUTPUT map, and how the signal-info
commands encode their values. `tools/probe.py` answers them. Standard library only.

```sh
./tools/probe.py tap <avr-ip>                 # watch both control ports live
./tools/probe.py sources <avr-ip>             # list music sources, flag queueable ones
./tools/probe.py avr <avr-ip> 'MS?' 'CV?'     # send raw AVR commands
./tools/probe.py heos <avr-ip> browse/get_music_sources
```

Finding the speaker OUTPUT map is a three-step measurement:

```sh
./tools/probe.py sweep <avr-ip> -o before.json
# change the sound mode on the receiver, e.g. Stereo -> Multi Ch Stereo
./tools/probe.py sweep <avr-ip> -o after.json
./tools/probe.py diff before.json after.json
```

The endpoint whose value tracks the speaker tiles is the one to wire up.

Sweeps capture your receiver's configuration, so `tools/sweeps/` is gitignored. Check a sweep before
attaching it to an issue.

## Releases and in-app updates

Versioned releases are published to GitHub Releases and the app checks there for updates itself
(About tab). Since 0.1.37 it also installs them in the background without a confirm dialog on
Android 12+ (after the first update), checking the signing key first and waiting while the app is in use (0.1.38) - see
`.github/workflows/README-release.md` for the full one-time signing setup.
Briefly: bump `versionCode`/`versionName` in `app/build.gradle.kts`, add a changelog entry in
`AboutScreen.kt`, push, then run the **Release** GitHub Action
(`gh workflow run release.yml --ref <default-branch> -f dry_run=true` first, then `dry_run=false`).

The keystore is never committed (`*.keystore`/`*.jks` are gitignored) and lives only as encrypted
repository secrets during a build - the linked doc covers that one-time setup, which is already in
place for this repo.

## Controlling it from a browser

The app can also serve a small control API and a matching web UI over the LAN, so a laptop or a
second phone can drive the receiver without installing anything. Off by default; enable it in
Settings and set a password, which doubles as the API token. It listens on port **8901**.

Visit `http://<phone-ip>:8901/` for the web UI - it mirrors the app's own tabs (Now Playing, Queue,
AVR, Browse, Files) and prompts for the password. The page itself is served unauthenticated, since it
can't know the token before you type it; every call it makes is gated.

API clients send the password as an `X-Lan-Control-Token` header (or `?token=`, though that leaks
into logs and shell history - prefer the header):

```sh
curl -H "X-Lan-Control-Token: $TOKEN" http://<phone-ip>:8901/status
curl -H "X-Lan-Control-Token: $TOKEN" -X POST 'http://<phone-ip>:8901/volume?level=25'
```

| Route | What it does |
|---|---|
| `GET /status` | Now playing, transport state, volume, plus the AVR's power/input/sound-mode/signal info |
| `GET /queue`, `POST /queue/play?qid=` | The real HEOS queue, and jumping to an item in it |
| `POST /play`, `/pause`, `/stop`, `/next`, `/previous` | Transport |
| `POST /volume?level=`, `/mute?on=` | Volume |
| `GET /browse?sid=&cid=` | One level of the HEOS-indexed library; stateless, items carry their own ids |
| `POST /browse/queue`, `/browse/playall` | Queue one item, or walk a whole subtree and queue all of it |
| `POST /browse/playfrom?sid=&cid=&mid=` | Replace the queue with a track and every track after it at that level, then play |
| `GET /smb`, `POST /smb/play`, `/smb/queue` | The SMB fallback browser - works even with the receiver off |
| `POST /power`, `/soundmode`, `/input`, `/bitperfect` | Direct AVR control |
| `GET /progress` | Live progress of whatever folder-wide scan or queue walk is running |
| `POST /reboot` | Reboots the HEOS network module - the fix when browse/now-playing/queue are wedged and won't recover on their own; interrupts playback |

There is no rate limiting on failed auth, and the server refuses to start at all without a password
set. It is meant for a trusted home LAN, not the open internet.

## Status

Shipping. The protocol layer, probe, and the full Android app are in place and released - see the
About tab or GitHub Releases for the current version and its changelog.

What the app does today:

- **Browse, queue, now playing** over HEOS, with the four `aid` queue actions (play now, replace and
  play, play next, add to end) and the browser remembering where you were.
- **Whole-library Search** (0.1.25, reliability fixes in 0.1.26): builds an index of the queueable
  source once, as a foreground service so it survives the app being backgrounded, then searches it
  instantly. Results open in Browse or queue directly.
- **Playlists** (0.1.27): plays your own Plex playlists, read straight from Plex's API since the
  receiver's HEOS/DLNA connection can't see them at all - still queued through the real HEOS queue,
  never streamed through the phone, and a song matched more than once in your library is flagged for
  you to pick rather than guessed at. Add a track to one from Search's long-press menu or Now
  Playing (0.1.29, 0.1.30), or create a new one from the current Queue (0.1.29);
  remove/reorder/rename/delete aren't implemented yet. (0.1.31 fixed a bug in the Now Playing
  entry point where the wrong track could be added if playback moved on while the picker was open.)
- **Seek** within the current track from the progress bar, the lock screen and Bluetooth/Android
  Auto controls (0.1.23, 0.1.24). Uses the receiver's UPnP transport, since HEOS has no seek command.
- **Lyrics** (0.1.35) on Now Playing and the LAN web page, from Plex, and from lrclib.net if you
  switch it on in Settings (it sends the track's title, artist and album there).
- **Play from here** (0.1.34): long-press a track in Browse or a playlist to play it and everything
  after it, through the real HEOS queue. Also a button in the LAN control web page.
- **Hardware volume keys** control the receiver's volume while the app is open (0.1.22).
- **AVR panel and bit-perfect policy** (see above), the SMB bridge fallback, and LAN control.
  (0.1.33 fixed a crash any LAN host could trigger in the LAN control server without the token, and
  bounded the size, read time and concurrency of requests to both of the app's small HTTP servers;
  0.1.36 stopped one LAN host from holding every connection, and bridge playback failures are now
  reported instead of silently doing nothing.)

Known gaps are recorded in [`docs/local-setup.md`](docs/local-setup.md) under "Where the work
stands", not here, so this page stays accurate between releases.

Further reading, for anyone picking the project up:

| Document | What it's for |
|---|---|
| [`docs/local-setup.md`](docs/local-setup.md) | Current state, build gotchas, and a dated log of every session against the real receiver - including what was measured rather than assumed |
| [`docs/plan.md`](docs/plan.md) | The original design plan. Why the architecture is what it is; kept unedited, so read it as history |
| [`docs/heos-dlna-plex-jellyfin-conflict.md`](docs/heos-dlna-plex-jellyfin-conflict.md) | Why the library is served over Plex DLNA rather than a HEOS-native SMB share |
| [`.github/workflows/README-release.md`](.github/workflows/README-release.md) | Signing setup and the release procedure |
