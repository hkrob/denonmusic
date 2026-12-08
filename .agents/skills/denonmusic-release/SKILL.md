---
name: denonmusic-release
description: Load before releasing the denonmusic app (version bump, changelog, Release workflow, signing) or deploying its :server container on the Unraid host.
---

# Releasing and deploying denonmusic

## App release
Read `.github/workflows/README-release.md` first. The changelog entry in `AboutScreen.kt` feeds both the GitHub notes and the in-app updater, and two regexes that must stay in step parse it.

1. Bump `versionCode`/`versionName` in `app/build.gradle.kts` and add a `CHANGELOG` entry for that exact `versionName`.
2. Bring the docs up to date: "Where the work stands" and the dated log in `docs/local-setup.md`, the Status list in `README.md`, and `docs/handoff-prompt.md` ("Current state" and open items).
3. Push, then dry run: `gh workflow run release.yml --ref <branch> -f dry_run=true` and `gh run watch <run-id> --exit-status`. Repeat with `dry_run=false` to publish. The workflow refuses a version that already has a release, so a dry run only means something after the bump is pushed.
4. After publishing, download the APK and confirm `apksigner verify --print-certs` shows the fingerprint pinned as `EXPECTED_SIGNER` in `release.yml`.

- `publish-release.ps1` is Windows-only and can't run here, even with `pwsh`.
- A local signed build needs an absolute `storeFile` in `keystore.properties` (`/workspace/dev/android/denonmusic/release.keystore`), and its SHA-256 must match `EXPECTED_SIGNER`. Never commit `release.keystore`, `keystore.properties` or `local.properties`.

## Server deploy (`:server`, container `denonmusic-server`)
`ssh unraid` reaches the Docker host. There the repo is at `/mnt/user/appdata/claude-code-projects/dev/android/denonmusic`.
- Build: `docker build -f server/Dockerfile -t denonmusic-server:local .` Then `docker inspect` the running container and recreate it with the same arguments (port 8901, data in `/mnt/user/appdata/denonmusic-server`).
- Its API token lives in the container's environment and Unraid template. Read it there when needed; never print it or write it into the repo.
- The audio-path invariant applies to the server too: no bridge.
