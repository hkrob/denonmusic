package com.denonmusic.app.lyrics

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.denonmusic.app.player.Progress
import com.denonmusic.app.ui.Winamp
import com.denonmusic.app.ui.bevel
import kotlinx.coroutines.delay

/**
 * Takes the place of the artwork on Now Playing while lyrics are shown. Synced lyrics highlight the
 * line being sung and keep it in view; plain lyrics just scroll.
 */
@Composable
fun LyricsPanel(
    state: LyricsUiState,
    progress: Progress,
    isPlaying: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.bevel().padding(12.dp), contentAlignment = Alignment.Center) {
        when (val status = state.status) {
            LyricsStatus.Hidden -> Unit
            LyricsStatus.NothingPlaying -> Message("NOTHING TO LOOK UP", "Lyrics need a song with a title and artist.")
            LyricsStatus.Loading -> CircularProgressIndicator(color = Winamp.Green)
            is LyricsStatus.Ready -> when (val outcome = status.outcome) {
                is LyricsOutcome.Found -> LyricLines(outcome.lyrics, progress, isPlaying)
                LyricsOutcome.Instrumental -> Message("INSTRUMENTAL", "LRCLIB lists this track as having no words.")
                is LyricsOutcome.None -> Message(
                    "NO LYRICS FOUND",
                    if (outcome.triedLrclib) {
                        "Neither Plex nor LRCLIB has lyrics for this track."
                    } else {
                        "Plex has none for this track. Switch on \"Look up lyrics on LRCLIB\" in " +
                            "Settings to search online too."
                    },
                )
                is LyricsOutcome.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Message("COULDN'T LOOK UP LYRICS", outcome.reason)
                    TextButton(onClick = onRetry) { Text("RETRY", style = Winamp.labelStyle, color = Winamp.Amber) }
                }
            }
        }
    }
}

@Composable
private fun Message(title: String, detail: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = Winamp.labelStyle, color = Winamp.Amber, textAlign = TextAlign.Center)
        Text(detail, style = Winamp.smallStyle, color = Winamp.GreenDim, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LyricLines(lyrics: Lyrics, progress: Progress, isPlaying: Boolean) {
    val position = interpolatedPosition(progress, isPlaying)
    val current = lyrics.currentLineIndex(position)
    val listState = rememberLazyListState()

    // Keep the sung line a couple of rows from the top - but never fight a finger that's scrolling.
    LaunchedEffect(current) {
        if (current >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem((current - 2).coerceAtLeast(0))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(lyrics.lines) { index, line ->
                val isCurrent = index == current
                Text(
                    line.text.ifEmpty { " " },
                    style = if (isCurrent) Winamp.titleStyle else Winamp.labelStyle,
                    color = when {
                        !lyrics.isSynced || isCurrent -> Winamp.Green
                        else -> Winamp.GreenDim
                    },
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                )
            }
        }
        val footer = listOfNotNull(lyrics.source.label + if (lyrics.isSynced) " • SYNCED" else "", lyrics.credit)
        Text(
            footer.joinToString("  •  "),
            style = Winamp.smallStyle,
            color = Winamp.GreenDim,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        )
    }
}

/**
 * The receiver reports position about once a second, which makes a highlight jump late. Between
 * reports this counts on from the last one while playing - re-anchored on every report and seek -
 * and never by more than [MAX_EXTRAPOLATION_MILLIS], so a missed report can't run it away.
 */
@Composable
private fun interpolatedPosition(progress: Progress, isPlaying: Boolean): Long {
    var anchoredAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(progress) {
        anchoredAt = SystemClock.elapsedRealtime()
        now = anchoredAt
    }
    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            now = SystemClock.elapsedRealtime()
            delay(TICK_MILLIS)
        }
    }
    val extra = if (isPlaying) (now - anchoredAt).coerceIn(0, MAX_EXTRAPOLATION_MILLIS) else 0
    return progress.positionMillis + extra
}

private const val TICK_MILLIS = 200L
private const val MAX_EXTRAPOLATION_MILLIS = 3_000L
