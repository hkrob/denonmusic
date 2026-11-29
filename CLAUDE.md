# denonmusic

Released Android controller for a Denon AVR-X4500H. Treat `main` as shipping software.

- **The phone is never in the audio path.** The receiver reads the files itself; the app only browses, queues and controls. Prefer HEOS `browse/add_to_queue` over `browse/play_stream`. The SMB bridge (`app/.../bridge/`) is a fallback: don't grow it into a second path.
- `:server` shares `HeosSession`, `AvrSession` and `addAllToQueue` with the app, so a change to the core modules changes both.
- Another session may have uncommitted edits in this checkout: stage only your own files.
