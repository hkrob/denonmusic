package com.denonmusic.app.queue

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.denonmusic.app.bridge.BridgeQueueItem
import com.denonmusic.app.player.PlayerViewModel
import com.denonmusic.app.player.icon
import com.denonmusic.app.player.next
import com.denonmusic.app.ui.Winamp
import com.denonmusic.heos.QueueItem

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(playerViewModel: PlayerViewModel) {
    val state by playerViewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showSavePlexDialog by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            playerViewModel.dismissMessage()
        }
    }

    val bridgeMode = state.bridgeQueue.items.isNotEmpty()

    Scaffold(
        containerColor = Winamp.Background,
        topBar = {
            TopAppBar(
                title = { Text(if (bridgeMode) "B R I D G E   Q U E U E" else "Q U E U E", style = Winamp.titleStyle) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Winamp.Panel,
                    titleContentColor = Winamp.Green,
                ),
                actions = {
                    if (bridgeMode) {
                        IconButton(onClick = { playerViewModel.setRepeat(state.bridgeQueue.repeat.next()) }) {
                            Icon(state.bridgeQueue.repeat.icon(), contentDescription = "Repeat mode", tint = Winamp.Green)
                        }
                        IconButton(onClick = playerViewModel::toggleShuffle) {
                            Icon(
                                Icons.Filled.Shuffle,
                                contentDescription = "Shuffle",
                                tint = if (state.bridgeQueue.shuffle) Winamp.Green else Winamp.GreenDim,
                            )
                        }
                        TextButton(onClick = playerViewModel::clearBridgeQueue) {
                            Text("CLEAR", style = Winamp.labelStyle, color = Winamp.Amber)
                        }
                    } else {
                        TextButton(onClick = { showSaveDialog = true }, enabled = state.queue.isNotEmpty()) {
                            Text("SAVE", style = Winamp.labelStyle, color = Winamp.Amber)
                        }
                        // The HEOS-native save above goes into HEOS's own Playlists source (sid
                        // 1025); this one is a separate, genuinely new Plex playlist - see
                        // PlayerViewModel.saveQueueAsPlexPlaylist's own doc.
                        TextButton(onClick = { showSavePlexDialog = true }, enabled = state.queue.isNotEmpty()) {
                            Text("PLEX", style = Winamp.labelStyle, color = Winamp.Amber)
                        }
                        TextButton(onClick = playerViewModel::clearQueue, enabled = state.queue.isNotEmpty()) {
                            Text("CLEAR", style = Winamp.labelStyle, color = Winamp.Amber)
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (bridgeMode) {
            LazyColumn(modifier = Modifier.fillMaxSize().background(Winamp.Background).padding(padding)) {
                state.bridgeQueue.error?.let { error ->
                    item(key = "bridge-error") {
                        Text(
                            error,
                            style = Winamp.labelStyle,
                            color = Winamp.Amber,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                }
                val keys = rowKeys(state.bridgeQueue.items) { it.path }
                itemsIndexed(state.bridgeQueue.items, key = { index, _ -> keys[index] }) { index, item ->
                    BridgeQueueRow(
                        item = item,
                        isCurrent = index == state.bridgeQueue.currentIndex,
                        onTap = { playerViewModel.playBridgeQueueItem(index) },
                        onRemove = { playerViewModel.removeBridgeQueueItem(index) },
                    )
                }
            }
        } else if (state.queue.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().background(Winamp.Background).padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text("QUEUE IS EMPTY", style = Winamp.labelStyle, color = Winamp.GreenDim)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().background(Winamp.Background).padding(padding)) {
                val keys = rowKeys(state.queue) { it.mid }
                itemsIndexed(state.queue, key = { index, _ -> keys[index] }) { index, item ->
                    QueueRow(
                        item = item,
                        isCurrent = item.qid == state.nowPlaying?.qid,
                        onTap = { playerViewModel.playQueueItem(item.qid) },
                        onRemove = { playerViewModel.removeFromQueue(item.qid) },
                        onMoveUp = { if (index > 0) playerViewModel.moveQueueItem(item.qid, state.queue[index - 1].qid) },
                        onMoveDown = {
                            // Null past the end: the second-to-last row has no item after the one it
                            // swaps with, and PlayerViewModel.moveQueueItem reads that as "to the end".
                            playerViewModel.moveQueueItem(item.qid, state.queue.getOrNull(index + 2)?.qid)
                        },
                        canMoveUp = index > 0,
                        canMoveDown = index < state.queue.lastIndex,
                    )
                }
            }
        }
    }

    if (showSaveDialog) {
        SavePlaylistDialog(
            title = "Save queue as playlist",
            onDismiss = { showSaveDialog = false },
            onSave = { name ->
                showSaveDialog = false
                playerViewModel.saveQueueAsPlaylist(name)
            },
        )
    }

    if (showSavePlexDialog) {
        SavePlaylistDialog(
            title = "Save queue as Plex playlist",
            onDismiss = { showSavePlexDialog = false },
            onSave = { name ->
                showSavePlexDialog = false
                playerViewModel.saveQueueAsPlexPlaylist(name)
            },
        )
    }
}

/**
 * A key per row that stays with its track as others are removed. Queue ids can't be it, being
 * positions, and a track can be queued twice, so: the track's own id and which copy this is.
 */
internal fun <T> rowKeys(items: List<T>, id: (T) -> String): List<String> {
    val seen = HashMap<String, Int>()
    return items.map { item -> id(item).let { "$it#${seen.merge(it, 1, Int::plus)}" } }
}

/** Swipe either way to remove. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RemovableRow(onRemove: () -> Unit, content: @Composable () -> Unit) {
    // The dismiss state holds on to the first callback it is given, whose queue id is out of date as
    // soon as a row above this one is removed.
    val currentOnRemove by rememberUpdatedState(onRemove)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            val swiped = value != SwipeToDismissBoxValue.Settled
            if (swiped) currentOnRemove()
            swiped
        },
    )
    // Saved with the row's key, so a removed track queued again would come back already swiped away.
    LaunchedEffect(Unit) { dismissState.snapTo(SwipeToDismissBoxValue.Settled) }

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            Box(
                modifier = Modifier.fillMaxSize().background(Winamp.Amber).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Filled.Delete, contentDescription = "Remove", tint = Winamp.Background)
            }
        },
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    item: QueueItem,
    isCurrent: Boolean,
    onTap: () -> Unit,
    onRemove: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    RemovableRow(onRemove = onRemove) {
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isCurrent) Winamp.PanelLight else Winamp.Background)
                    .combinedClickable(onClick = onTap, onLongClick = { menuExpanded = true })
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = if (isCurrent) "Now playing" else null,
                    tint = if (isCurrent) Winamp.Green else Winamp.GreenDim,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(
                        item.song,
                        style = Winamp.smallStyle,
                        color = if (isCurrent) Winamp.Green else Winamp.GreenDim,
                    )
                    val subtitle = listOf(item.artist, item.album).filter { it.isNotBlank() }.joinToString(" — ")
                    if (subtitle.isNotEmpty()) Text(subtitle, style = Winamp.smallStyle)
                }
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(28.dp)) {
                    Text("⋮", style = Winamp.labelStyle, color = Winamp.GreenDim)
                }
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("Play now") },
                    onClick = { menuExpanded = false; onTap() },
                )
                DropdownMenuItem(
                    text = { Text("Move up") },
                    enabled = canMoveUp,
                    onClick = { menuExpanded = false; onMoveUp() },
                )
                DropdownMenuItem(
                    text = { Text("Move down") },
                    enabled = canMoveDown,
                    onClick = { menuExpanded = false; onMoveDown() },
                )
                DropdownMenuItem(
                    text = { Text("Remove") },
                    onClick = { menuExpanded = false; onRemove() },
                )
            }
        }
    }
}

/** No move-up/down here - the phase-6 bridge queue is a simple client-side list, not a real HEOS
 * queue, so reordering isn't wired up; play-now and remove cover what this fallback needs. */
@Composable
private fun BridgeQueueRow(item: BridgeQueueItem, isCurrent: Boolean, onTap: () -> Unit, onRemove: () -> Unit) {
    RemovableRow(onRemove = onRemove) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (isCurrent) Winamp.PanelLight else Winamp.Background)
                .clickable(onClick = onTap)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.MusicNote,
                contentDescription = if (isCurrent) "Now playing" else null,
                tint = if (isCurrent) Winamp.Green else Winamp.GreenDim,
                modifier = Modifier.size(18.dp),
            )
            Text(
                item.displayName,
                style = Winamp.smallStyle,
                color = if (isCurrent) Winamp.Green else Winamp.GreenDim,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}

@Composable
private fun SavePlaylistDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = Winamp.labelStyle) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text("Playlist name") },
            )
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim()) }) {
                Text("SAVE", color = Winamp.Amber)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL") }
        },
    )
}
