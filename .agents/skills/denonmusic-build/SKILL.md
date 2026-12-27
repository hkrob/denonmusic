---
name: denonmusic-build
description: Load before building, testing or linting denonmusic, when Gradle or the build fails, or when writing Kotlin, coroutine, Dagger or notification code in it.
---

# Building and coding denonmusic

## Check before pushing (CI fails on either)
```sh
./gradlew :app:testDebugUnitTest :core:heos:test :core:avr:test :core:smb:test :core:plex:test :core:data:testDebugUnitTest :server:test
./gradlew ktlintCheck :app:lintDebug   # ktlintFormat fixes the first
```
- Keep `:core:heos`, `:core:avr`, `:core:smb`, `:core:plex` and `:server` Android-free. `settings.gradle.kts` gates `:app` and `:core:data` on an SDK being present, and CI depends on that.

## When the build breaks
- The project moved from Windows. Any `C:/...` path or `.bat`/`.ps1` reference is a leftover. `local.properties` `sdk.dir` beats `ANDROID_HOME`, so a stale path there breaks the build.
- `:app:mergeLibDexDebug` "is located outside the root directory", or any error naming `/workspace/android-denonmusic`, means stale incremental Gradle state from the move. Run `./gradlew clean` and re-run the full check.
- Line endings are LF (`gradlew.bat` is the only CRLF file). If `git ls-files --eol` shows `i/lf w/crlf`, convert the working files before editing or committing. A CRLF `gradlew` fails with "No such file or directory".

## Code facts
- **`@Inject lateinit var` doesn't compile here** ("Unable to read Kotlin metadata due to unsupported metadata version"). Use constructor injection, and `@EntryPoint` + `EntryPointAccessors` for the Application, Activity and Service.
- Connections own a `CoroutineScope`. Use `shutdown()`, not `close()`: `close()` leaves the scope alive and leaked two connections per reconnect.
- For a `MutableStateFlow` touched from more than one dispatcher, use `update {}` or `getAndUpdate {}`, not `value = value.copy(...)`. Inside `onFailure { }`, the implicit `it` shadows the throwable.
- A test asserting on a fire-and-forget send must wait for it with `AvrClientTest.awaitReceived`. `send()` returns once the bytes are written, not once the fake server has read them.
- **The now-playing notification appears in the system media panel, not the notification list.** On One UI that's the bottom of the second pull-down. Before "fixing" it, check `dumpsys notification`, `dumpsys media_session` and the app's Settings -> NOTIFICATION row.
- Comments explain why, at the density of the surrounding code.

## Testing on the emulator
- The debug app saved on the emulator may have the real receiver as its host, so taps and media keys can change playback or volume on real hardware. To test without it, run a scripted fake receiver on loopback and add a NAT rule inside the emulator that redirects the receiver's address to it. Leave the app's settings unchanged. See the 2026-12-22 entry in `docs/local-setup.md`.
