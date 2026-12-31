package com.blazify.desktop.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blazify.desktop.PlayerState
import com.blazify.desktop.data.Browse
import com.blazify.desktop.data.Catalogue
import com.blazify.desktop.data.Recognise
import com.blazify.desktop.data.Track
import kotlinx.coroutines.launch

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

/**
 * Listening to the room.
 *
 * One thing on screen at a time: it is listening, or it has an answer, or it
 * has a reason. A dialog that shows a spinner beside a result beside an
 * explanation is three states pretending to be one.
 */
@Composable
fun ListenSheet(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(Recognise.Source.EXTERNAL) }
    var mode by remember { mutableStateOf(Recognise.Mode.BOTH) }
    var answer by remember { mutableStateOf<Recognise.Answer?>(null) }
    var listening by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    fun ask() {
        showHistory = false
        listening = true
        answer = null
        scope.launch {
            answer = Recognise.listen(source = source, mode = mode)
            listening = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Blz.page.copy(alpha = 0.86f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(440.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Blz.surface)
                .clickable(enabled = false) {}
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when {
                !Recognise.canListen -> Explain(
                    "Nothing to listen with",
                    "This machine has no microphone or loopback device that can be opened.",
                    onDismiss,
                )

                listening -> Listening()

                showHistory -> HistoryView(
                    onBack = { showHistory = false },
                    onDismiss = onDismiss,
                )

                answer == null -> ReadySelector(
                    source = source,
                    onSelectSource = { source = it },
                    mode = mode,
                    onSelectMode = { mode = it },
                    onStart = ::ask,
                    onShowHistory = { showHistory = true },
                    onDismiss = onDismiss,
                )

                else -> when (val found = answer) {
                    is Recognise.Answer.Found -> Found(found.song, onDismiss)
                    is Recognise.Answer.Rhythm -> RhythmFound(found.bpm, found.energyLabel, found.suggestedQuery, onDismiss, ::ask)
                    is Recognise.Answer.Trouble -> Explain(
                        "That didn't work",
                        found.why,
                        onDismiss,
                        onAgain = { answer = null },
                    )
                    else -> Explain(
                        "Nothing recognised",
                        "Try switching between In this device / External or using Both mode.",
                        onDismiss,
                        onAgain = { answer = null },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadySelector(
    source: Recognise.Source,
    onSelectSource: (Recognise.Source) -> Unit,
    mode: Recognise.Mode,
    onSelectMode: (Recognise.Mode) -> Unit,
    onStart: () -> Unit,
    onShowHistory: () -> Unit,
    onDismiss: () -> Unit,
) {
    Icon(Icons.Rounded.Mic, null, Modifier.size(38.dp), tint = Blaze.Amber)
    Text("Recognise music", color = Blz.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)

    Text("Audio source", color = Blz.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("In this device", filled = source == Recognise.Source.DEVICE) {
            onSelectSource(Recognise.Source.DEVICE)
        }
        Pill("External (Mic)", filled = source == Recognise.Source.EXTERNAL) {
            onSelectSource(Recognise.Source.EXTERNAL)
        }
    }

    Text("Recognise as", color = Blz.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Music", filled = mode == Recognise.Mode.MUSIC) { onSelectMode(Recognise.Mode.MUSIC) }
        Pill("Rhythm", filled = mode == Recognise.Mode.RHYTHM) { onSelectMode(Recognise.Mode.RHYTHM) }
        Pill("Both", filled = mode == Recognise.Mode.BOTH) { onSelectMode(Recognise.Mode.BOTH) }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
        Pill("Start listening", filled = true, onClick = onStart)
        if (Recognise.history.isNotEmpty()) {
            Pill("History (${Recognise.history.size})", filled = false, onClick = onShowHistory)
        }
        Pill("Close", filled = false, onClick = onDismiss)
    }
}

@Composable
private fun HistoryView(
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Text("Recognition history", color = Blz.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(Recognise.history) { item ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Blz.surfaceHigh)
                    .clickable {
                        val videoId = item.youtubeVideoId
                        if (!videoId.isNullOrBlank()) {
                            PlayerState.startRadio(
                                Track(
                                    id = videoId,
                                    title = item.title,
                                    artist = item.artist,
                                    thumbnail = item.artwork,
                                    durationSeconds = null,
                                ),
                            )
                            onDismiss()
                        } else {
                            scope.launch {
                                val track = Catalogue.search("${item.title} ${item.artist}".trim())
                                    .getOrDefault(emptyList())
                                    .firstOrNull()
                                if (track != null) {
                                    PlayerState.startRadio(track)
                                    onDismiss()
                                }
                            }
                        }
                    }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Artwork(item.artwork, size = 40.dp, corner = 8.dp)
                Column(Modifier.weight(1f)) {
                    Text(item.title, color = Blz.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.artist, color = Blz.muted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Rounded.PlayArrow, "Play", Modifier.size(18.dp), tint = Blaze.Amber)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Back", filled = true, onClick = onBack)
        if (Recognise.history.isNotEmpty()) {
            Pill("Clear", filled = false) {
                Recognise.clearHistory()
                onBack()
            }
        }
    }
}

@Composable
private fun RhythmFound(
    bpm: Int,
    energyLabel: String,
    suggestedQuery: String,
    onDismiss: () -> Unit,
    onAgain: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var searching by remember { mutableStateOf(false) }

    Icon(Icons.Rounded.Mic, null, Modifier.size(40.dp), tint = Blaze.Amber)
    Text("~$bpm BPM • $energyLabel", color = Blz.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    Text(
        "No exact studio fingerprint matched, but we detected the rhythm and tempo. Search & play a matching vibe or try again.",
        color = Blz.muted, fontSize = 12.5.sp, lineHeight = 19.sp, textAlign = TextAlign.Center,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill(if (searching) "Searching…" else "Smart Search & Play", filled = true) {
            if (searching) return@Pill
            searching = true
            scope.launch {
                val track = Catalogue.search(suggestedQuery).getOrDefault(emptyList()).firstOrNull()
                searching = false
                if (track != null) {
                    PlayerState.startRadio(track)
                    onDismiss()
                }
            }
        }
        Pill("Try again", filled = false, onClick = onAgain)
    }
    Pill("Close", filled = false, onClick = onDismiss)
}

/** A microphone with something happening around it, so the wait reads as work. */
@Composable
private fun Listening() {
    val beat = rememberInfiniteTransition(label = "listening")
    val pulse by beat.animateFloat(
        initialValue = 1f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse",
    )

    Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(112.dp)
                .scale(pulse)
                .clip(CircleShape)
                .background(Blaze.Amber.copy(alpha = 0.12f)),
        )
        Box(
            Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Blaze.Amber, Blaze.Ember))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Mic, null, Modifier.size(32.dp), tint = Blaze.OnAmber)
        }
    }
    Text(Recognise.stageLabel, color = Blz.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Text(
        "Progressive smart matching checks at 4s, 8s and 12s — no API key needed.",
        color = Blz.muted, fontSize = 12.5.sp, textAlign = TextAlign.Center,
    )
}

@Composable
private fun Found(song: Recognise.Heard, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var looking by remember { mutableStateOf(false) }

    Artwork(song.artwork, size = 132.dp, corner = 12.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            song.title, color = Blz.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(
                song.artist.takeIf { it.isNotBlank() },
                song.album,
                song.genre,
            ).joinToString("  ·  "),
            color = Blz.muted, fontSize = 13.sp, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill(if (looking) "Finding it…" else "Play it", filled = true) {
            if (looking) return@Pill
            val videoId = song.youtubeVideoId
            if (!videoId.isNullOrBlank()) {
                PlayerState.startRadio(
                    Track(
                        id = videoId,
                        title = song.title,
                        artist = song.artist,
                        thumbnail = song.artwork,
                        durationSeconds = null,
                    ),
                )
                onDismiss()
                return@Pill
            }
            looking = true
            scope.launch {
                val found = Catalogue.search("${song.title} ${song.artist}".trim())
                    .getOrDefault(emptyList())
                    .firstOrNull()
                looking = false
                if (found != null) {
                    PlayerState.startRadio(found)
                    onDismiss()
                }
            }
        }
        song.spotifyUrl?.let { url ->
            Pill("Spotify", filled = false) { Browse.open(url) }
        }
    }
    Pill("Close", filled = false, onClick = onDismiss)
}

@Composable
private fun Explain(
    title: String,
    detail: String,
    onDismiss: () -> Unit,
    onAgain: (() -> Unit)? = null,
) {
    Icon(Icons.Rounded.Mic, null, Modifier.size(40.dp), tint = Blz.dim)
    Text(title, color = Blz.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Text(
        detail, color = Blz.muted, fontSize = 12.5.sp, lineHeight = 19.sp,
        textAlign = TextAlign.Center,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        onAgain?.let { Pill("Try again", filled = true, onClick = it) }
        Pill("Close", filled = false, onClick = onDismiss)
    }
}

@Composable
private fun Pill(label: String, filled: Boolean, onClick: () -> Unit) {
    val (source, hovered) = rememberHovered()
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (filled) Modifier.background(Brush.linearGradient(listOf(Blaze.Amber, Blaze.Ember)))
                else Modifier.background(Blz.surfaceHigh),
            )
            .then(
                if (filled) Modifier.hoverGlow(hovered, source)
                else Modifier.hoverBackground(Blz.hover, hovered, source),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 11.dp),
    ) {
        Text(
            label,
            color = if (filled) Blaze.OnAmber else Blz.ink,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
