package com.denonmusic.app.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.denonmusic.app.bridge.BridgeQueueController
import com.denonmusic.app.bridge.BridgeQueueItem
import com.denonmusic.app.heos.HeosPlaybackStarter
import com.denonmusic.app.heos.PlayFromHere
import com.denonmusic.app.heos.QueueBuildSupersededException
import com.denonmusic.app.heos.playFromHereMessage
import com.denonmusic.app.heos.queueFailureMessage
import com.denonmusic.data.browse.BrowseStackEntity
import com.denonmusic.data.settings.SettingsRepository
import com.denonmusic.heos.AddCriteria
import com.denonmusic.heos.BrowseItem
import com.denonmusic.heos.HeosConnectionState
import com.denonmusic.heos.HeosSession
import com.denonmusic.heos.QueueCollection
import com.denonmusic.heos.QueueTargetResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BrowseUiState(
    val connection: HeosConnectionState = HeosConnectionState.Disconnected,
    val breadcrumb: List<BrowseStackEntity> = emptyList(),
    val items: List<BrowseItem> = emptyList(),
    val isPlayableContainer: Boolean = false,
    val isLoading: Boolean = false,
    /**
     * The (sid, cid) [items] were listed from. Not always the breadcrumb's last entry: on opening a
     * folder the previous one's rows stay on screen until the new listing arrives, and a row
     * long-pressed then belongs to the old folder, not the new one.
     */
    val itemsLevel: Pair<String, String?>? = null,
    /** True once [items] holds every page of [itemsLevel], not just the first ones to arrive. */
    val itemsComplete: Boolean = false,
    val message: String? = null,
    val avrHost: String? = null,
)

/** One long-press menu offering, mapping 1:1 onto the wire `aid` values. */
enum class QueueAction(val criteria: AddCriteria, val label: String) {
    PlayNow(AddCriteria.PlayNow, "Play now"),
    PlayNext(AddCriteria.PlayNext, "Play next"),
    AddToEnd(AddCriteria.AddToEnd, "Add to end"),
    ReplaceAndPlay(AddCriteria.ReplaceAndPlay, "Replace queue and play"),
}

@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val session: HeosSession,
    private val browseRepository: BrowseRepository,
    private val sourceRepository: SourceRepository,
    private val settings: SettingsRepository,
    private val bridgeQueueController: BridgeQueueController,
    private val playbackStarter: HeosPlaybackStarter,
) : ViewModel() {

    private val _uiState = MutableStateFlow(BrowseUiState())
    val uiState: StateFlow<BrowseUiState> = _uiState.asStateFlow()

    private var listingJob: Job? = null

    init {
        viewModelScope.launch {
            // Reactive, not a one-shot read: this screen can be created before the AVR host is ever
            // set (a fresh install lands here first), and it must not get stuck showing the "enter
            // receiver IP" gate forever just because the host was set afterwards from Settings (or
            // picked from LAN discovery there) rather than from this screen's own entry field.
            settings.settings.map { it.avrHost }.distinctUntilChanged().collectLatest { host ->
                _uiState.update { it.copy(avrHost = host) }
                host?.let { session.start(it) }
            }
        }
        viewModelScope.launch {
            // Bridge playback is started from this screen and fails after the call returns, so the
            // reason has to come back to it here or the user sees nothing at all.
            bridgeQueueController.state.map { it.error }.distinctUntilChanged().collect { error ->
                if (error != null) _uiState.update { it.copy(message = error) }
            }
        }
        viewModelScope.launch {
            session.state.collectLatest { state ->
                _uiState.update { it.copy(connection = state) }
                if (state is HeosConnectionState.Connected) bootstrap()
            }
        }
        viewModelScope.launch {
            browseRepository.observeStack().collectLatest { stack ->
                _uiState.update { it.copy(breadcrumb = stack) }
                // Refreshing here, not only from open()/goToBreadcrumb(), is what makes
                // com.denonmusic.app.search.SearchViewModel.openContainer work: it pushes a path onto
                // this same Room-backed stack from outside this view model entirely, and this is the
                // one place that notices regardless of who wrote it. open() and goToBreadcrumb() still
                // call refreshCurrentLevel() themselves too; see that function's own [loadedLevel]
                // guard for why the two don't double the traffic to a receiver already documented as
                // sensitive to being talked over.
                refreshCurrentLevel()
            }
        }
    }

    fun setAvrHost(host: String) {
        viewModelScope.launch {
            settings.setAvrHost(host)
            _uiState.update { it.copy(avrHost = host) }
            session.start(host)
        }
    }

    /**
     * Runs unconditionally on every HEOS reconnect - including the very first thing that happens on
     * every app launch once the session connects - so nothing in here may throw. A stray exception
     * (a transient HEOS error, a timeout right after connecting) previously crashed the app on that
     * same launch, every launch, since reconnecting and re-running this is exactly what happens next
     * time too; only clearing app data (wiping the persisted browse stack this reads) broke the loop.
     * See [BrowseRepository.restoreResolving]'s own hardening for the same reasoning.
     */
    private suspend fun bootstrap() {
        try {
            bootstrapUnsafe()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(message = "Couldn't load the library: ${e.message ?: e.toString()}") }
        }
    }

    private suspend fun bootstrapUnsafe() {
        val client = session.heosClient ?: return

        val existingStack = browseRepository.currentStack()
        if (existingStack.isEmpty()) {
            val source = sourceRepository.detectAndPersist(client)
            if (source == null) {
                _uiState.update { it.copy(message = "No queueable music source found. Add a share in the HEOS app.") }
                return
            }
            browseRepository.replaceStack(listOf(BrowseLevel(sid = source.sid, cid = null, displayName = source.name)))
        } else {
            val resolved = browseRepository.restoreResolving(client)
            if (resolved.isEmpty()) {
                val source = sourceRepository.detectAndPersist(client)
                if (source != null) {
                    browseRepository.replaceStack(listOf(BrowseLevel(sid = source.sid, cid = null, displayName = source.name)))
                }
            }
        }
        // force: a reconnect can land back on the same (sid, cid) it was already showing, but the
        // listing itself may be stale after whatever caused the drop - unlike the dedup this skips
        // elsewhere, a fresh connection always deserves a fresh read.
        refreshCurrentLevel(force = true)
    }

    /** The (sid, cid) [refreshCurrentLevel] last started a listing for - see its own doc. */
    private var loadedLevel: Pair<String, String?>? = null

    /**
     * Reads the target level straight from [BrowseRepository] rather than `_uiState.breadcrumb`:
     * that field is populated by a separate collector on [BrowseRepository.observeStack] and is not
     * guaranteed to have caught up with a `replaceStack` this same call chain just made.
     *
     * Deduped by [loadedLevel] unless [force]: every stack mutation now triggers this twice - once
     * from the call site that made it (`open`, `goToBreadcrumb`, `bootstrapUnsafe`, all of which pass
     * `force = true` for exactly this reason) and once more from the `observeStack` collector in
     * [init] reacting to the write - and without a guard on that second, unforced call, that was two
     * `browseAll` walks per navigation against a receiver already documented (CLAUDE.md) as sensitive
     * to overlapping commands. Recording the target *before* the listing starts, not after it
     * finishes, is what makes the observer's call a no-op rather than a second in-flight walk: both
     * calls run on the same `Dispatchers.Main.immediate` scope, so there is no race to guard the
     * write itself.
     */
    private suspend fun refreshCurrentLevel(force: Boolean = false) {
        val client = session.heosClient ?: return
        val target = browseRepository.currentStack().lastOrNull() ?: return
        val levelKey = target.sid to target.cid
        if (!force && levelKey == loadedLevel) return
        loadedLevel = levelKey
        listingJob?.cancel()
        _uiState.update { it.copy(isLoading = true) }
        listingJob = viewModelScope.launch {
            try {
                browseRepository.listing(client, target.sid, target.cid).collectLatest { listing ->
                    _uiState.update {
                        it.copy(
                            items = listing.items,
                            isPlayableContainer = listing.isPlayableContainer,
                            isLoading = false,
                            itemsLevel = levelKey,
                            itemsComplete = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An uncaught one ends the app. The rows on screen stay only if they are this
                // folder's own; forgetting the level lets the next visit try again.
                loadedLevel = null
                _uiState.update {
                    val shown = it.itemsLevel == levelKey
                    it.copy(
                        items = if (shown) it.items else emptyList(),
                        itemsLevel = levelKey,
                        itemsComplete = false,
                        isLoading = false,
                        message = "Couldn't load this folder: ${e.message ?: e}",
                    )
                }
                return@launch
            }
            _uiState.update { if (it.itemsLevel == levelKey) it.copy(itemsComplete = true) else it }
        }
    }

    fun open(item: BrowseItem) {
        if (session.heosClient == null) return
        val current = _uiState.value.breadcrumb.lastOrNull() ?: return
        if (!item.isContainer || (item.cid == null && item.sid == null)) return
        // The previous folder's rows are still up while the next one loads. A second tap on one of
        // them is a double tap, not a wish to go into a folder that isn't in the one being opened.
        if (_uiState.value.itemsLevel != current.sid to current.cid) return
        viewModelScope.launch {
            // A row can carry its own sid instead of a cid - that's a nested source (e.g. one DLNA
            // server under the aggregate "Local Music" source) rather than a folder within the
            // current one, so it replaces the sid instead of extending the current one's cid.
            val newStack = _uiState.value.breadcrumb + BrowseStackEntity(
                position = _uiState.value.breadcrumb.size,
                sid = item.sid ?: current.sid,
                cid = item.sid?.let { null } ?: item.cid,
                displayName = item.name,
            )
            browseRepository.replaceStack(
                newStack.map { BrowseLevel(it.sid, it.cid, it.displayName) },
            )
            // force: a direct user action always deserves a fresh read - see refreshCurrentLevel's
            // own doc for why the dedup guard exists at all and why it must not swallow this.
            refreshCurrentLevel(force = true)
        }
    }

    fun goToBreadcrumb(position: Int) {
        viewModelScope.launch {
            browseRepository.truncateAfter(position)
            // force: without it, tapping the *current* (already-open) breadcrumb - the one retry a
            // failed listing has - would dedupe into a no-op, since truncateAfter(lastIndex) deletes
            // nothing and so never even reaches the observer that would otherwise trigger a refresh.
            refreshCurrentLevel(force = true)
        }
    }

    /** One level up. */
    fun goUp() {
        val depth = _uiState.value.breadcrumb.size
        if (depth > 1) goToBreadcrumb(depth - 2)
    }

    fun onScroll(position: Int, index: Int, offset: Int) {
        viewModelScope.launch { browseRepository.updateScroll(position, index, offset) }
    }

    fun queue(item: BrowseItem, action: QueueAction) {
        val client = session.heosClient ?: return
        // The folder this row was listed from - see BrowseUiState.itemsLevel for why not the breadcrumb.
        val (sid, cid) = _uiState.value.itemsLevel ?: return
        viewModelScope.launch {
            val playerId = session.resolvePid() ?: run {
                _uiState.update { it.copy(message = "No HEOS player found") }
                return@launch
            }
            // A row that is a source of its own (a DLNA server, say) rather than something in this one.
            val nestedSource = item.sid?.takeIf { item.cid == null && item.mid == null }
            // playbackStarter, not client, because the user explicitly chose the primary HEOS-indexed
            // path - see HeosPlaybackStarter for why that has to relinquish bridge-mode ownership.
            runCatching {
                playbackStarter.addToQueue(
                    client = client,
                    pid = playerId,
                    sid = nestedSource ?: sid,
                    cid = item.cid ?: if (nestedSource == null) cid.orEmpty() else "",
                    mid = item.mid,
                    criteria = action.criteria,
                )
            }.onFailure { e ->
                _uiState.update { it.copy(message = queueFailureMessage(e)) }
            }.onSuccess {
                _uiState.update { it.copy(message = "${action.label}: ${item.name}") }
            }
        }
    }

    /**
     * Walks [current]'s whole subtree to gather everything queueable, not just what HEOS itself
     * marks playable at this level - a multi-disc album (`CD1`/`CD2` subfolders, no tracks at the
     * album's own level) never gets the server's own "playable container" flag, so a plain
     * `addToQueue(cid=current.cid)` would silently do nothing for it. See
     * [QueueTargetResolver.collect], which the LAN control API shares.
     */
    fun playAllCurrentContainer(action: QueueAction) {
        val client = session.heosClient ?: return
        val current = _uiState.value.breadcrumb.lastOrNull() ?: return
        viewModelScope.launch {
            val playerId = session.resolvePid() ?: run {
                _uiState.update { it.copy(message = "No HEOS player found") }
                return@launch
            }
            val collected = runCatching { QueueTargetResolver.collect(client, current.sid, current.cid) }
                .getOrElse { e ->
                    _uiState.update { it.copy(message = e.message ?: "Couldn't gather tracks") }
                    return@launch
                }
            if (collected is QueueCollection.TooMany) {
                _uiState.update {
                    it.copy(
                        message = "Too many items to queue at once " +
                            "(limit ${collected.limit}) - open a smaller folder",
                    )
                }
                return@launch
            }
            val targets = (collected as QueueCollection.Complete).targets
            if (targets.isEmpty()) {
                _uiState.update { it.copy(message = "Nothing playable found") }
                return@launch
            }
            runCatching {
                playbackStarter.addAll(client, playerId, targets, action.criteria) { done ->
                    if (targets.size > 1) _uiState.update { it.copy(message = "Queuing $done/${targets.size}…") }
                }
            }
                .onFailure { e ->
                    _uiState.update { it.copy(message = queueFailureMessage(e)) }
                }.onSuccess {
                    val parts = if (targets.size == 1) "" else " (${targets.size} parts)"
                    _uiState.update { it.copy(message = "${action.label}: ${current.displayName}$parts") }
                }
        }
    }

    /**
     * Replaces the queue with [item] and every track after it in this folder, then plays - see
     * [PlayFromHere]. [index] is the row the user long-pressed, used only as a hint.
     *
     * Playback starts after the last track is queued, about 2 s each on the real receiver, so the
     * count is shown as it goes rather than leaving a silent pause that looks like nothing happened.
     */
    fun playFromHere(item: BrowseItem, index: Int) {
        val client = session.heosClient ?: return
        val mid = item.mid ?: return
        // The folder this row was listed from - see BrowseUiState.itemsLevel for why not the breadcrumb.
        val (sid, cid) = _uiState.value.itemsLevel ?: return
        _uiState.update { it.copy(message = "Starting from ${item.name}…") }
        viewModelScope.launch {
            val playerId = session.resolvePid() ?: run {
                _uiState.update { it.copy(message = "No HEOS player found") }
                return@launch
            }
            // Browse's own listing of this folder, once it has every page, is the slice's source: a
            // second read of the same folder would overlap that one on a receiver sensitive to
            // overlapping commands. Still loading, it is waited for; another folder's by now, read.
            if (_uiState.value.itemsLevel == sid to cid) listingJob?.join()
            val shown = _uiState.value
            val slice = try {
                if (shown.itemsLevel == sid to cid && shown.itemsComplete) {
                    PlayFromHere.slice(shown.items, sid, cid, mid, index)
                } else {
                    PlayFromHere.fromLevel(client, sid, cid, mid, index)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: "Couldn't read this folder") }
                return@launch
            }
            val targets = slice.targets
            if (targets.isEmpty()) {
                _uiState.update { it.copy(message = "${item.name} is no longer in this folder") }
                return@launch
            }
            _uiState.update { it.copy(message = "Queuing 0/${targets.size}…") }
            try {
                playbackStarter.addAll(client, playerId, targets, AddCriteria.ReplaceAndPlay) { done ->
                    if (targets.size > 1) _uiState.update { it.copy(message = "Queuing $done/${targets.size}…") }
                }
                _uiState.update { it.copy(message = playFromHereMessage(item.name, targets.size, slice.truncated)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: QueueBuildSupersededException) {
                // A newer request took over and reports for itself.
            } catch (e: Exception) {
                _uiState.update { it.copy(message = e.message ?: "Queue action failed") }
            }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    /**
     * The raw-URL tester: bypasses the bridge queue entirely and just plays exactly one stream via
     * `play_stream` - for exercising the receiver without any SMB share configured at all.
     */
    fun playBridgeUrl(url: String) {
        val client = session.heosClient ?: return
        viewModelScope.launch {
            val playerId = session.resolvePid() ?: run {
                _uiState.update { it.copy(message = "No HEOS player found") }
                return@launch
            }
            // Outside the bridge queue, which would otherwise carry on as if it were still playing.
            runCatching { playbackStarter.starting { client.playStream(playerId, url) } }
                .onFailure { e -> _uiState.update { it.copy(message = e.message ?: "Stream failed") } }
                .onSuccess { _uiState.update { it.copy(message = "Streaming (degraded bridge mode)") } }
        }
    }

    /** The manual "type a path" field: a one-item bridge queue, same mechanism as folder playback. */
    fun playBridgeFromSmb(path: String) {
        bridgeQueueController.replaceQueueAndPlay(listOf(path.toBridgeQueueItem()))
        _uiState.update { it.copy(message = "Streaming (degraded bridge mode)") }
    }

    /**
     * The SMB file browser's tap behaviour: replaces the bridge queue with every file in the current
     * folder and starts at [startIndex] - tapping any track plays the rest of its folder afterward,
     * the plan's "play a folder, not just one file" gap that a raw `play_stream` call alone can't
     * cover (no real HEOS queue exists for it).
     */
    fun playBridgeFolder(paths: List<String>, startIndex: Int) {
        if (paths.isEmpty()) return
        bridgeQueueController.replaceQueueAndPlay(paths.map { it.toBridgeQueueItem() }, startIndex)
        _uiState.update { it.copy(message = "Streaming (degraded bridge mode)") }
    }

    /** Appends without disturbing whatever's already playing - the browser's "add to queue" action. */
    fun addBridgeToQueue(paths: List<String>) {
        if (paths.isEmpty()) return
        bridgeQueueController.addToQueue(paths.map { it.toBridgeQueueItem() })
        _uiState.update { it.copy(message = "Added ${paths.size} to bridge queue") }
    }

    private fun String.toBridgeQueueItem() = BridgeQueueItem(path = this, displayName = substringAfterLast('/'))
}
