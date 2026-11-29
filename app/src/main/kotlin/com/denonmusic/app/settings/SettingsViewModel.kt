package com.denonmusic.app.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.denonmusic.app.lancontrol.LanControlManager
import com.denonmusic.app.lancontrol.LanControlStatus
import com.denonmusic.app.media.MediaInfoRepository
import com.denonmusic.app.notification.NowPlayingShade
import com.denonmusic.app.notification.ShadeStatus
import com.denonmusic.avr.DiscoveredAvr
import com.denonmusic.avr.SsdpDiscovery
import com.denonmusic.data.settings.AppSettings
import com.denonmusic.data.settings.SettingsRepository
import com.denonmusic.smb.SmbCredentials
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface AvrDiscoveryUiState {
    data object Idle : AvrDiscoveryUiState
    data object Searching : AvrDiscoveryUiState
    data class Found(val results: List<DiscoveredAvr>) : AvrDiscoveryUiState
    data object NotFound : AvrDiscoveryUiState
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val mediaInfoRepository: MediaInfoRepository,
    private val lanControlManager: LanControlManager,
    nowPlayingShade: NowPlayingShade,
) : ViewModel() {

    // Exposed as `settingsState`, not `settings`, only because the injected repository already owns
    // that name in this class - so the usual backing-property pairing can't apply here.
    @Suppress("ktlint:standard:backing-property-naming")
    private val _settings = MutableStateFlow(AppSettings())
    val settingsState: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _smbTestResult = MutableStateFlow<String?>(null)
    val smbTestResult: StateFlow<String?> = _smbTestResult.asStateFlow()

    private val _smbConnectionTestResult = MutableStateFlow<String?>(null)
    val smbConnectionTestResult: StateFlow<String?> = _smbConnectionTestResult.asStateFlow()

    val lanControlStatus: StateFlow<LanControlStatus> = lanControlManager.status

    /** So a phone that will not show the notification can say why - see [ShadeStatus]. */
    val notificationStatus: StateFlow<ShadeStatus> = nowPlayingShade.status

    private val _avrDiscovery = MutableStateFlow<AvrDiscoveryUiState>(AvrDiscoveryUiState.Idle)
    val avrDiscovery: StateFlow<AvrDiscoveryUiState> = _avrDiscovery.asStateFlow()

    /**
     * Every "SAVE ..." button on this screen wrote something and then gave no sign of it - reported
     * live (2026-10-10) against the Plex section specifically, but every section here has the same
     * gap, so this is one mechanism for all of them rather than a Plex-only patch. Set from
     * [SettingsScreen]'s own click handlers right after the real write, not from inside each setter:
     * every setter here is a DataStore/SecretStore write with no failure path exposed to the UI, so
     * there is nothing more precise worth waiting on.
     */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun confirmSaved(label: String) {
        _message.value = label
    }

    fun dismissMessage() {
        _message.value = null
    }

    init {
        // Idempotent - PlayerViewModel is the primary place this gets kicked off, but Settings
        // shouldn't depend on load order to show accurate LAN control status.
        lanControlManager.ensureStarted()
        viewModelScope.launch {
            settings.settings.collectLatest { _settings.value = it }
        }
    }

    fun setAvrHost(host: String) = viewModelScope.launch { settings.setAvrHost(host) }

    /**
     * SSDP M-SEARCH for the receiver, per the plan - manual entry ([setAvrHost]) remains the fallback
     * for a receiver that doesn't answer (different subnet, SSDP blocked, etc).
     */
    fun discoverAvr() {
        viewModelScope.launch {
            _avrDiscovery.value = AvrDiscoveryUiState.Searching
            val results = withContext(Dispatchers.IO) { runCatching { SsdpDiscovery.discover() }.getOrDefault(emptyList()) }
            _avrDiscovery.value = if (results.isEmpty()) AvrDiscoveryUiState.NotFound else AvrDiscoveryUiState.Found(results)
        }
    }

    /** Picking a discovered device is just filling in the same field manual entry would. */
    fun useDiscoveredAvr(host: String) {
        setAvrHost(host)
        _avrDiscovery.value = AvrDiscoveryUiState.Idle
    }

    fun dismissAvrDiscovery() {
        _avrDiscovery.value = AvrDiscoveryUiState.Idle
    }

    fun setAvrInputMnemonic(mnemonic: String) = viewModelScope.launch { settings.setAvrInputMnemonic(mnemonic) }

    fun setSmbCredentials(host: String, share: String, username: String, password: String) =
        viewModelScope.launch { settings.setSmbCredentials(host, share, username, password) }

    /** See [SettingsRepository.setPlexConfig] - used by the Playlists tab, nothing else. */
    fun setPlexConfig(baseUrl: String, token: String) =
        viewModelScope.launch { settings.setPlexConfig(baseUrl, token) }

    fun setKeepScreenOn(enabled: Boolean) = viewModelScope.launch { settings.setKeepScreenOn(enabled) }

    fun setLrclibEnabled(enabled: Boolean) = viewModelScope.launch { settings.setLrclibEnabled(enabled) }

    fun setAutoDim(enabled: Boolean, afterSeconds: Int, brightnessPercent: Int) =
        viewModelScope.launch { settings.setAutoDim(enabled, afterSeconds, brightnessPercent) }

    /**
     * A blank password always keeps the server off regardless of [enabled] - see
     * [com.denonmusic.app.lancontrol.LanControlManager.ensureStarted] - so there's no way to end up
     * with an unauthenticated LAN control API from this screen.
     */
    fun setLanControl(enabled: Boolean, password: String) =
        viewModelScope.launch { settings.setLanControl(enabled, password) }

    /**
     * "Can we actually log in and see the share" - distinct from [testSmbPath] below, which needs a
     * real file path and tests header parsing, not connectivity. Lists the share root: cheap, and
     * succeeding at all proves the host/share/credentials are right without the user having to know a
     * file path first.
     */
    fun testSmbConnection() {
        val current = _settings.value
        val host = current.smbHost
        val share = current.smbShare
        if (host.isNullOrBlank() || share.isNullOrBlank()) {
            _smbConnectionTestResult.value = "Set SMB host/share first"
            return
        }
        viewModelScope.launch {
            _smbConnectionTestResult.value = "Connecting..."
            val credentials = SmbCredentials(host, share, current.smbUsername.orEmpty(), current.smbPassword.orEmpty())
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val overlay = mediaInfoRepository.overlayFor(credentials)
                    overlay.listDirectory("")
                }
            }
            _smbConnectionTestResult.value = result.fold(
                onSuccess = { entries ->
                    if (entries == null) {
                        "Connected, but couldn't list the share root - check the share name"
                    } else {
                        "OK - ${entries.size} item${if (entries.size == 1) "" else "s"} at share root"
                    }
                },
                onFailure = { e -> "Failed: ${e.message ?: e.toString()}" },
            )
        }
    }

    /**
     * Debug affordance for exercising the real SMB path end to end - the plan's own header parsers
     * are unit-tested against crafted fixtures, but jcifs-ng's network path has never touched a real
     * share (see docs/local-setup.md). Mirrors the Browse screen's degraded-bridge tester: manual,
     * opt-in, and the only way to verify this against real hardware until a share exists to browse.
     */
    fun testSmbPath(filePath: String) {
        val current = _settings.value
        val host = current.smbHost
        val share = current.smbShare
        if (host.isNullOrBlank() || share.isNullOrBlank()) {
            _smbTestResult.value = "Set SMB host/share first"
            return
        }
        viewModelScope.launch {
            _smbTestResult.value = "Connecting..."
            val credentials = SmbCredentials(host, share, current.smbUsername.orEmpty(), current.smbPassword.orEmpty())
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val overlay = mediaInfoRepository.overlayFor(credentials)
                    mediaInfoRepository.getFormatInfo(overlay, filePath)
                }
            }
            _smbTestResult.value = result.fold(
                onSuccess = { info -> info?.toString() ?: "Parsed nothing - unsupported extension or unreadable header" },
                onFailure = { e -> "Failed: ${e.message ?: e.toString()}" },
            )
        }
    }
}
