---
name: denonmusic-build
description: Load before building, testing or linting denonmusic, when Gradle or the build fails, or when writing Kotlin, coroutine, Dagger or notification code in it.
---

# Building and coding denonmusic

## Check before pushing (CI fails on either)
```sh
./gradlew :app:testDebugUnitTest :core:heos:test :core:avr:test :core:smb:test :core:plex:test :core:data:testDebugUnitTest :server:test
./gradlew ktlintCheck :app:lintDebug   # ktlintFormat fixes most ktlint errors; split lines over 140 chars by hand
```
In the claude-code container `:server:test` fails on an inotify limit. That is the environment, not the code. Run the other modules locally and leave `:server:test` to CI, and say so in the report.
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
