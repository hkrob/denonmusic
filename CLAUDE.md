# denonmusic

Released Android controller for a Denon AVR-X4500H. There is no `main`: the default branch (`origin/HEAD`) is the release branch. Treat it as shipping software; work on other branches is not released until merged there.

- **The phone is never in the audio path.** The receiver reads the files itself; the app only browses, queues and controls. Prefer HEOS `browse/add_to_queue` over `browse/play_stream`. The SMB bridge (`app/.../bridge/`) is a fallback: don't grow it into a second path.
- `:server` shares `HeosSession`, `AvrSession` and `addAllToQueue` with the app, so a change to the core modules changes both.
- Another session may have uncommitted edits in this checkout: stage only your own files.
