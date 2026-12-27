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
- That checkout may be on another branch and several releases behind. Before building, fetch and confirm that `versionName` in the source directory's `app/build.gradle.kts` matches the release being deployed. If it doesn't, leave the checkout alone and build from a clean worktree of the release branch under `/workspace/dev` (on the host: `/mnt/user/appdata/claude-code-projects/dev/...`).
- Each build overwrites the `:local` tag, so first tag the running image `denonmusic-server:pre-<new version>`.
- Build: `docker build -f server/Dockerfile -t denonmusic-server:local .` Then `docker inspect` the running container, stop it, rename it `denonmusic-server-old`, and create the new one with the same arguments (port 8901, data in `/mnt/user/appdata/denonmusic-server`).
- Check the new container with read-only requests: it is healthy, its settings match, a request without the token is refused, and an authenticated search returns results. Then remove `denonmusic-server-old` and keep the `pre-` image for rollback.
- Its API token lives in the container's environment and Unraid template. Read it there when needed; never print it or write it into the repo.
- The audio-path invariant applies to the server too: no bridge.
