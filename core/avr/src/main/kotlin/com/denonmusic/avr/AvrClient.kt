package com.denonmusic.avr

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Typed wrapper over [AvrConnection] for the commands the plan calls out: power/input for
 * auto-power-on, sound mode for the bit-perfect policy, `SSINF*` for the technical panel, and `CV?`
 * for the speaker OUTPUT map.
 */
class AvrClient(private val connection: AvrConnection) {

    // -- power / input -------------------------------------------------------

    suspend fun powerState(): PowerState? = PowerState.fromWire(connection.query("PW?", "PW"))

    suspend fun powerOn() = connection.send(PowerState.On.wire)

    suspend fun powerStandby() = connection.send(PowerState.Standby.wire)

    suspend fun mainZoneOn() = connection.send("ZMON")

    /** e.g. `SICD`, `SINET` - strips the two-letter `SI` prefix. */
    suspend fun inputSource(): String = connection.query("SI?", "SI").removePrefix("SI")

    suspend fun selectInput(mnemonic: String) = connection.send("SI$mnemonic")

    /**
     * Brings the receiver up and onto the network input if it's asleep or on something else -
     * the auto-power-on path the plan calls for before the first queue action.
     *
     * Waits for the receiver's own `PWON` echo rather than assuming the command took, since the
     * event stream (not optimistic local state) is what the rest of the app trusts.
     */
    suspend fun ensureOnAndSelected(inputMnemonic: String, powerOnTimeoutMillis: Long = 8_000) {
        if (powerState() == PowerState.Standby) {
            withTimeoutOrNull(powerOnTimeoutMillis) {
                // Listening before sending: the echo can beat a subscription made afterwards.
                connection.events.onSubscription { powerOn() }.first { it.startsWith(PowerState.On.wire) }
            }
        }
        mainZoneOn()
        selectInput(inputMnemonic)
    }

    // -- sound mode ------------------------------------------------------------

    suspend fun soundMode(): SoundMode? = SoundMode.fromWire(connection.query("MS?", "MS"))

    suspend fun setSoundMode(mode: SoundMode) = connection.send(mode.wire)

    /**
     * No-op when [policy] is [BitPerfectPolicy.Off].
     *
     * Engaging `MSPURE DIRECT` on the AVR-X4500H probed for this project only auto-dims its own front
     * display to `DIM DAR` (Dark), not fully off, even though Denon's own docs describe Pure Direct as
     * disabling the display outright. Tried overriding that with an explicit `DIM` setter command
     * (`DIM OFF`, `DIM DAR`, and `DIMDAR` with no separator) directly over telnet - none of the three
     * changed what a subsequent `DIM ?` reported back, so this receiver's front-display dimmer isn't
     * remotely controllable through this command at all on this model/firmware, or needs a command
     * this project has no documentation for. Not chased further - the sound mode itself (the part that
     * actually matters for bit-perfect playback) does switch correctly; the display staying lit is a
     * receiver behavior outside this app's control, not a bug in [setSoundMode] below.
     */
    suspend fun applyBitPerfectPolicy(policy: BitPerfectPolicy) {
        policy.targetMode?.let { setSoundMode(it) }
    }

    // -- volume / mute (advanced, absolute-dB path; HEOS volume is preferred for session use) ------

    /**
     * Denon's `MV` encodes half-dB steps as digits with an implicit `-80dB` floor: two digits are
     * whole dB (`MV50` -> 50 -> -30dB), three digits carry a half-dB remainder divided by 10
     * (`MV505` -> 50.5 -> -29.5dB).
     */
    suspend fun volumeDb(): Double? {
        // Not a bare "MV" prefix match. `MV?` answers with *two* MV-prefixed lines - measured on the
        // real AVR-X4500H, `MV40` then `MVMAX 98` - and only the first is the volume; `MVMAX` is the
        // ceiling, and it also appears in the telemetry block this receiver free-runs while it's
        // awake (see AvrConnection's note). A prefix match takes whichever arrives first, and on
        // `MVMAX 98` that parses to no digits at all and reads back as null.
        val line = connection.queryFirstMatching("MV?") { it.startsWith("MV") && !it.startsWith("MVMAX") }
        val digits = line.removePrefix("MV").takeWhile { it.isDigit() }
        if (digits.isEmpty()) return null
        val value = if (digits.length == 3) digits.toInt() / 10.0 else digits.toInt().toDouble()
        return value - VOLUME_FLOOR_DB
    }

    suspend fun setVolumeDb(db: Double) {
        val value = (db + VOLUME_FLOOR_DB).coerceIn(0.0, 98.0)
        val whole = value.toInt()
        // Both forms pad the whole part to two digits: a half step below -70dB (whole < 10) built as
        // "${whole}5" alone produced e.g. "MV55" for 5.5, which the receiver reads as 55 - a jump
        // from -74.5dB to -25dB rather than the half-dB nudge asked for.
        val paddedWhole = whole.toString().padStart(2, '0')
        val wireValue = if (value - whole >= 0.25) "${paddedWhole}5" else paddedWhole
        connection.send("MV$wireValue")
    }

    suspend fun isMuted(): Boolean = connection.query("MU?", "MU") == "MUON"

    suspend fun setMute(mute: Boolean) = connection.send(if (mute) "MUON" else "MUOFF")

    // -- technical panel ---------------------------------------------------

    /**
     * The signal the receiver is currently *receiving*, independent of what's playing according to
     * HEOS - comparing the two is the chain-integrity check the plan describes.
     *
     * `SSINFAISSIG ?` answers with a numeric code line and, per the probe findings, a human-readable
     * `SYSDA` label line (`SYSDA PCM` / `SYSDA DSD` / ...); either is enough to classify, and the
     * label needs no lookup table, so it wins when both arrive.
     */
    suspend fun signalType(): SignalType {
        val lines = runCatching {
            connection.queryMatchingAny("SSINFAISSIG ?", setOf("SSINFAISSIG", "SYSDA"))
        }.getOrDefault(emptyList())
        val label = lines.firstOrNull { it.startsWith("SYSDA") }
        val code = lines.firstOrNull { it.startsWith("SSINFAISSIG") }
        return (label ?: code)?.let(::classifyByCode) ?: SignalType.Unknown
    }

    private fun classifyByCode(line: String): SignalType = when {
        line.contains("PCM", ignoreCase = true) -> SignalType.Pcm
        line.contains("DSD", ignoreCase = true) -> SignalType.Dsd
        line.contains("ANALOG", ignoreCase = true) -> SignalType.Analog
        // The AVR-X4500H probed for this project never sends a `SYSDA` label for network-sourced
        // audio (only for HDMI/optical inputs, per the probe) - only the bare numeric code, which
        // this project has no official table for. Empirically, every HEOS/DLNA-streamed track this
        // app has queued - regardless of the file's own container or codec - reports code 18, which
        // matches the architecture: HEOS's network module always decodes to PCM internally before
        // handing off to the amp section, so a network stream can never arrive as anything else here.
        line.removePrefix("SSINFAISSIG").trim() == "18" -> SignalType.Pcm
        else -> SignalType.Unknown
    }

    /**
     * `SSINFAISFSV ?` reports the sample rate in two different encodings depending on which family
     * it belongs to, confirmed live against the real AVR-X4500H: `SSINFAISFSV 441` for 44.1 kHz (the
     * existing regression test), and - found via this project's own ChainIntegrity display falsely
     * flagging a genuine 192 kHz FLAC as "resampled to 19.2 kHz" - `SSINFAISFSV 192` for 192 kHz, with
     * no `*10` scaling at all.
     *
     * The two families never overlap in raw value: the 44.1 kHz-derived family (44.1/88.2/176.4/352.8)
     * encodes as 441/882/1764/3528, all above 400; the 48 kHz-derived family (48/96/192/384) encodes
     * as itself, all at or below 400. [DECODE_THRESHOLD] splits on that gap. Only the two endpoints
     * (441, 192) have been observed against real hardware; 88.2/96/176.4/352.8/384 are inferred from
     * the doubling relationship within each family, not independently confirmed.
     */
    suspend fun sampleRateKhz(): Double? {
        val line = connection.query("SSINFAISFSV ?", "SSINFAISFSV")
        val digits = line.removePrefix("SSINFAISFSV").trim().takeWhile { it.isDigit() }
        val raw = digits.toIntOrNull() ?: return null
        return if (raw > DECODE_THRESHOLD) raw / 10.0 else raw.toDouble()
    }

    /**
     * `CV?` returns one `CV<channel> <level>` line per currently-active output channel, terminated by
     * a literal `CVEND` line - the green tiles on the Denon app's OUTPUT screen. Everything configured
     * but absent from this list is the grey tiles; there is no separate "off" signal for them.
     */
    suspend fun outputChannels(): List<OutputChannel> =
        connection.queryUntilTerminator("CV?", "CV", terminator = "CVEND")
            .filterNot { it.startsWith("CVEND") }
            .map(::parseChannelLine)

    companion object {
        private const val VOLUME_FLOOR_DB = 80.0

        /** See [sampleRateKhz]'s doc: splits the two `SSINFAISFSV` encodings (441 vs. 192). */
        private const val DECODE_THRESHOLD = 400

        /**
         * Parses one `CV<channel> <level>` line. Shared with callers that read the output map
         * straight off the live event stream instead of querying: the same real AVR-X4500H that
         * answers `CV?` also free-runs this exact line shape unprompted roughly once a second, so a
         * live view can stay current for free without ever re-querying (and racing its own query).
         */
        fun parseChannelLine(line: String): OutputChannel {
            val body = line.removePrefix("CV")
            val code = body.takeWhile { !it.isWhitespace() }
            val level = body.removePrefix(code).trim()
            return OutputChannel(code = code, level = level)
        }
    }
}
