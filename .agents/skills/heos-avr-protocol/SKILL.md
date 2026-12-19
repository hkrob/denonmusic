---
name: heos-avr-protocol
description: Load before changing or debugging denonmusic code that talks to the receiver (HEOS on port 1255, AVR telnet on port 23, queueing, volume, power) or before probing the real unit.
---

# Receiver protocol facts that have already cost time

**Check behaviour against the receiver, not the comments.** Several comments were written from the spec and were wrong. Treat any comment about receiver behaviour as a hypothesis until a probe confirms it. The real unit is on the LAN at `10.1.10.50`; probe it with `tools/probe.py <subcommand> <ip>` (standard library only). Corrections are logged in `docs/local-setup.md`.

- **Port 23 has no correlation ids.** Replies are matched by prefix, which can catch more than you meant: `MV?` returns both `MV40` and `MVMAX 98`.
- **Volume is positional.** Zero-pad to two digits before the optional half-step digit: `MV55` is -25 dB, not -74.5 dB.
- **A receiver in standby (`ZMOFF`) ignores `MV`.** Volume can't be pre-set while it's off, and power-on is the step that can make sound. Ask the user before powering it on when testing at low volume.
- **`browse/add_to_queue` returns success long before the receiver is done** (about 30 ms against 450 ms for a 13-track container, which ends with `event/player_queue_changed`). A second add inside that window is refused with `eid=9 Out of range`. `HeosClient.addToQueue` retries for this: don't add a queueing path that doesn't.
- **`aid=4` (replace and play) is lost if another add follows it.** A multi-part replace clears the queue, appends each part with `aid=3`, then plays.
- **A command arriving while the receiver is still ingesting an add wedges `get_queue`.** Every `get_queue` then takes exactly 20.0 s, longer than `HeosConnection`'s 15 s timeout, until a later add clears it. Triggers seen: `set_play_state play` within about 0.4 s of the last add, and back-to-back single-track (`mid`) adds. `addAllToQueue` paces multi-part runs for this. Don't send a run of adds any other way, and if `get_queue` is slow, suspect this before the network.
- **`set_play_state play` returns success but does nothing on a stopped receiver with a freshly built queue**: there is no current track to resume. After rebuilding a queue, start it with `player/play_queue` (`HeosClient.playQueue(pid, qid)`) on the first qid. Only use `set_play_state` to resume a track that is already current. (0.1.34 "play from here" queued 11 tracks and played none.)
- **Real-unit tests change the user's receiver.** Before powering on, unmuting or queueing, record power, input, volume and mute. Set mute and low volume before any play. Mute may not hold: the receiver unmuted itself when playback started, and `MUON` didn't stick even with the app force-stopped (cause unknown). Restore the recorded state afterwards. If you can't, report the actual end state. Don't say it was left as found.
- **Home Assistant's `denonavr` integration competes for the control ports.** If 23 or 1255 resets instantly, that's usually why. To check the receiver is up, do a TCP connect to 23 and 1255. Success doesn't rule out HA resetting the first command.
