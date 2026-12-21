# Handoff prompt

Paste the block below as the first message of a Claude Code session on a new machine. It is
deliberately short: the repo documents itself, so the prompt's job is to point at the docs and to
stop the session trusting an environment it has not checked.

If this file disagrees with [`CLAUDE.md`](../CLAUDE.md) or [`local-setup.md`](local-setup.md),
those two are the authority.

---

```text
You're picking up the denonmusic project on a new machine. It's an Android controller for playing
SMB-hosted music through a Denon AVR-X4500H. It is released and in use - treat changes as changes
to shipping software.

Read these first, in order:
  1. CLAUDE.md - the invariant. The build, protocol and Android facts that have already cost real
     debugging time are in `.agents/skills/` (denonmusic-build, heos-avr-protocol,
     denonmusic-release). Don't re-derive them.
  2. docs/local-setup.md - the "Where the work stands" section at the top, including the
     "Picking this up on a different machine" table in it.

Then verify the environment before relying on it, and tell me what you find:
  - JAVA_HOME points at a JDK 17+ (java -version says which). Gradle fails obscurely without it.
  - local.properties sdk.dir is valid here - it's an absolute path and may be stale. It wins over
    ANDROID_HOME, so a stale value breaks the build even when ANDROID_HOME is right.
  - gh auth status is authenticated.
  - keystore.properties storeFile exists, and its keytool SHA-256 matches EXPECTED_SIGNER in
    .github/workflows/release.yml. A mismatched key means no new build can install over an
    existing one.
  - 10.1.10.50 accepts TCP connections on 23 and 1255 (ping may not be installed); adb devices
    lists a phone if one is attached.
  - ./gradlew ktlintCheck :app:lintDebug and the unit tests pass. CI runs lint too, so a green
    local test run alone is not enough.

Two notes about tooling:
  - git may refuse the checkout ("dubious ownership") and has no identity or HTTPS credentials
    here; the `sandbox-git` skill (`~/.claude/skills/`) has the per-command environment settings that
    avoid editing global config.
  - An emulator is the right tool for anything version-specific. The physical test phone is old
    and cannot reach most modern Android behaviour; assuming otherwise has cost releases before.

Current state: v0.1.38 (versionCode 39), branch claude/android-smb-denon-player-9710bx (also the
default branch), 347 unit tests passing. Features since v0.1.18 are volume keys (0.1.22), seek
(0.1.23, 0.1.24), whole-library Search with a foreground-service indexer (0.1.25, 0.1.26), and a
Playlists tab for Plex's own playlists (0.1.27 play only; 0.1.28 fixed two stale-state bugs found
on first real use; 0.1.29 added add-to-playlist and create-from-queue; 0.1.30 added add-to-playlist
from Now Playing too; 0.1.31 fixed a bug in that last one, found by a `/code-review` pass rather
than a user report; 0.1.32 is a no-change rebuild after the project moved; 0.1.33 fixed an unauthenticated crash in the LAN control server and hardened both small HTTP servers; 0.1.34 added "Play from here" and merged the claude/server branch (the :server headless server, sessions in the core modules, paced multi-part queueing); 0.1.35 added lyrics (Plex, then opt-in LRCLIB) and fixed play from here (one build at a time, supersede at a settled point, play_queue to start a rebuilt queue); 0.1.36 closed gaps a review found in the 0.1.33 server hardening and made bridge playback failures visible; 0.1.37 moved the self-updater to background, in-place installs with a signing-key check; 0.1.38 made those wait while the app is in use - remove/reorder/rename/delete are still open, see below). The "Where the work
stands" section of docs/local-setup.md has the detail, including what has and hasn't been verified
on a phone.

Nothing is urgently broken. Report what the checks say, and don't start work until I've picked
something.
```

---

## Machine-specific setup

How a particular machine is wired - which folder-sync tool, which profile paths, what has to be
restored by hand - is recorded in `.claude/MACHINE-MOVE.md`, which is gitignored and so is not
public. Read that alongside this file when actually moving.

## Open, if something is wanted next

Nothing here is a known defect. In rough order of usefulness:

- **Plex playlist editing**: add-to-playlist (0.1.29, Search; 0.1.30, Now Playing too) and
  create-from-queue (0.1.29) shipped. Remove/reorder/rename/delete are still not implemented.
  Browse's and Playlists' own track rows don't have the add-to-playlist entry yet.
- The multi-part **"Play now"** path (`aid=1` with more than one target) was never measured. The
  replace-and-play path beside it turned out to lose both its replace and its play when another add
  followed, so this one deserves the same scepticism before it is trusted.
- The media card's transport buttons were verified on the older phone but **not on One UI** - the
  adb taps there kept missing the panel rather than failing. The code path is shared, so this is
  confirmation rather than suspicion.
- **README screenshots** (docs/screenshots/, 2026-11-19) are Browse, Now Playing, Queue and AVR from
  v0.1.33. Now Playing was captured with the receiver in standby, so it shows no artwork; a live
  one needs the receiver on, and so a volume chosen first. How they were taken, and what was left
  out and why, is in docs/local-setup.md, "Emulator and screenshots".

## Keeping this current

Whichever model or machine picks this up, update three things when a release ships: the version and
test count in "Where the work stands" in docs/local-setup.md, the feature list in README.md's
Status section, and the "Current state" line above. CLAUDE.md, README.md and local-setup.md are the
authority over this file, not the other way round.
