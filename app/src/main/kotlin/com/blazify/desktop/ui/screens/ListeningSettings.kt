package com.blazify.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import com.blazify.desktop.PlayerState
import com.blazify.desktop.audio.AudioEngine
import com.blazify.desktop.audio.AudioFidelity
import com.blazify.desktop.data.Browse
import com.blazify.desktop.data.Listening
import com.blazify.desktop.data.SponsorBlock
import com.blazify.desktop.ui.Blaze
import com.blazify.desktop.ui.Blz
import com.blazify.desktop.ui.hoverBackground
import com.blazify.desktop.ui.hoverGlow
import com.blazify.desktop.ui.rememberHovered

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

/**
 * How songs are heard while they play: their speed and their key.
 *
 * On the player page beside the rest of playback, in sections of its own,
 * because each of these changes the song itself rather than what happens
 * around it.
 */
@Composable
fun ListeningSettingsSection(
    section: @Composable (String, (() -> Unit)?, @Composable () -> Unit) -> Unit,
) {
    section("Speed", { Listening.reset(); PlayerState.chooseMusicSpeed(1f) }) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "For songs. Talk keeps its own speed, chosen beside the episode — an hour of " +
                    "somebody explaining something at one and a half is not a reason to hear " +
                    "an album that way.",
                color = Blz.dim, fontSize = 12.sp, lineHeight = 18.sp,
            )
            Pills(
                Listening.speeds.map(::times),
                times(Listening.speed),
            ) { picked -> PlayerState.chooseMusicSpeed(Listening.speeds.first { times(it) == picked }) }

            Toggle("Keep the pitch natural", Listening.naturalPitch, Listening::chooseNaturalPitch)
            Text(
                buildString {
                    append(
                        if (Listening.naturalPitch) {
                            "A faster song stays in its own key. "
                        } else {
                            "Like a record player: faster is higher, slower is lower. "
                        },
                    )
                    append(
                        if (Listening.pitchWaitsForRestart) {
                            "Takes effect next time Pookify starts — the player is told this " +
                                "once, when it starts."
                        } else {
                            "A change takes effect next time Pookify starts."
                        },
                    )
                },
                color = Blz.dim, fontSize = 11.5.sp, lineHeight = 17.sp,
            )
        }
    }

    SkippingSettingsSection(section)
    DacOutputSettingsSection(section)
    FidelityAndFlacSection(section)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FidelityAndFlacSection(
    section: @Composable (String, (() -> Unit)?, @Composable () -> Unit) -> Unit,
) {
    val report = AudioFidelity.report
    val sp = remember(
        AudioEngine.liveCodec,
        AudioEngine.liveSampleRateHz,
        AudioEngine.activeOutputLabel,
        report,
    ) {
        AudioFidelity.evaluateSignalPath()
    }

    section("Fidelity & SP Score", null) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Blz.surfaceHigh)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text("FIDELITY SCORE", color = Blz.dim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (report != null) "${report.score}/100 • ${report.tier}" else "Play a song to measure",
                        color = Blaze.Amber,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (report != null) {
                        Text(report.summaryChips.joinToString(" • "), color = Blz.muted, fontSize = 11.sp)
                    }
                }
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Blz.surfaceHigh)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text("SP SCORE (SIGNAL PATH)", color = Blz.dim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${sp.spScore}/100 • ${sp.tier}",
                        color = if (sp.clipRisk) Blaze.Ember else Blz.ink,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(sp.pipelineStage, color = Blz.muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    section("Legal Hi-Res FLAC Sources", null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Drop purchased or Creative Commons FLAC files into your Local Music folder for lossless playback.",
                color = Blz.dim, fontSize = 12.sp, lineHeight = 18.sp,
            )
            AudioFidelity.LEGAL_FLAC_SOURCES.forEach { src ->
                val (hoverSrc, hovered) = rememberHovered()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Blz.surfaceHigh)
                        .hoverBackground(Blz.hover, hovered, hoverSrc)
                        .clickable { Browse.open(src.url) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(src.name, color = Blz.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(src.description, color = Blz.dim, fontSize = 11.sp)
                    }
                    Text("Open ↗", color = Blaze.Amber, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/**
 * Poweramp-style DAC & Hi-Res output recognition, signal path telemetry, and
 * output device selection.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DacOutputSettingsSection(
    section: @Composable (String, (() -> Unit)?, @Composable () -> Unit) -> Unit,
) {
    var scanTick by remember { mutableIntStateOf(0) }
    val outputs = remember(scanTick) { AudioEngine.availableOutputs() }
    val dac = remember(scanTick, AudioEngine.activeOutputLabel, AudioEngine.activeOutputModule) {
        AudioFidelity.detectDacCapabilities()
    }
    val signalPath = remember(
        AudioEngine.liveCodec,
        AudioEngine.liveSampleRateHz,
        AudioEngine.activeOutputLabel,
        AudioFidelity.report,
    ) {
        AudioFidelity.evaluateSignalPath()
    }

    section("DAC & Hi-Res Output", { AudioEngine.chooseOutputDevice(null); scanTick++ }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Blz.surfaceHigh)
                    .border(1.dp, Blz.line, RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            dac.kind.label,
                            color = Blaze.Amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            dac.deviceName,
                            color = Blz.ink,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Blz.surface)
                            .border(1.dp, Blz.line, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            "${dac.driver} • ${dac.maxSpecLabel}",
                            color = Blz.ink,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                Text(dac.detailNote, color = Blz.dim, fontSize = 11.5.sp)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    dac.supportedRatesHz.forEach { hz ->
                        val label = AudioFidelity.formatSampleRate(hz) ?: "$hz Hz"
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Blz.surface)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(label, color = Blz.muted, fontSize = 10.5.sp)
                        }
                    }
                }

                Text(
                    "Signal Path (${signalPath.spScore}/100 • ${signalPath.tier}): ${signalPath.pipelineStage}",
                    color = if (signalPath.clipRisk) Blaze.Ember else Blz.muted,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                signalPath.bottleneckNote?.let { note ->
                    Text(note, color = Blaze.Ember, fontSize = 11.sp)
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Output device", color = Blz.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                val (scanSrc, scanHover) = rememberHovered()
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Blz.surfaceHigh)
                        .hoverBackground(Blz.hover, scanHover, scanSrc)
                        .clickable { scanTick++ }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text("Rescan DACs", color = Blz.ink, fontSize = 11.5.sp)
                }
            }

            val selectedKey = if (AudioEngine.selectedOutputModule == null) {
                "System Default"
            } else {
                outputs.firstOrNull {
                    it.module == AudioEngine.selectedOutputModule &&
                        it.deviceId == (AudioEngine.selectedDeviceId ?: "")
                }?.let { "${it.moduleLabel} • ${it.deviceLabel}" } ?: AudioEngine.activeOutputLabel
            }
            val options = listOf("System Default") + outputs.map { "${it.moduleLabel} • ${it.deviceLabel}" }
            Pills(options.distinct(), selectedKey) { picked ->
                if (picked == "System Default") {
                    AudioEngine.chooseOutputDevice(null)
                } else {
                    val match = outputs.firstOrNull { "${it.moduleLabel} • ${it.deviceLabel}" == picked }
                    if (match != null) AudioEngine.chooseOutputDevice(match)
                }
            }

            Text("Audio buffer", color = Blz.ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            val bufferOptions = listOf(500, 1500, 3000, 5000)
            Pills(
                bufferOptions.map { "${it} ms" },
                "${AudioEngine.bufferMs} ms",
            ) { picked ->
                picked.removeSuffix(" ms").toIntOrNull()?.let(AudioEngine::chooseBufferMs)
            }
        }
    }
}

/**
 * Which marked stretches of a video are jumped over.
 *
 * Its own section, because it is the one setting here that asks somebody
 * else something — and saying what is asked, and how, is part of the setting.
 */
@Composable
fun SkippingSettingsSection(
    section: @Composable (String, (() -> Unit)?, @Composable () -> Unit) -> Unit,
) {
    section("Skip silence", null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("Pass over long quiet stretches", Listening.skipSilence, Listening::chooseSkipSilence)
            Text(
                "A hush of a second or more before the first note or after the last, and " +
                    "three seconds or more of nothing in the middle — the wait before a " +
                    "hidden track. Measured on songs that are on this computer: downloaded, " +
                    "kept as you listen, or your own files. A song still arriving over the " +
                    "network plays as it is, since measuring it would mean fetching it twice.",
                color = Blz.dim, fontSize = 11.5.sp, lineHeight = 17.sp,
            )
        }
    }

    section("Skip the talking in music videos", null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "A music video often opens with a minute of scene and closes with a plug for " +
                    "the channel. Viewers mark those stretches in the public SponsorBlock " +
                    "database, and the ones chosen here are jumped over as they come. Asked " +
                    "by a scrambled piece of the song's id, so the database never learns " +
                    "what is playing; when it can't be reached, the song simply plays whole.",
                color = Blz.dim, fontSize = 12.sp, lineHeight = 18.sp,
            )
            SponsorBlock.Kind.entries.forEach { kind ->
                Toggle(kind.label, kind in Listening.skipKinds) { Listening.chooseSkip(kind, it) }
            }
        }
    }
}

/** A speed as it is said: one and a half times, not one point five zero. */
private fun times(value: Float): String =
    if (value == value.toInt().toFloat()) "${value.toInt()}×" else "$value×"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Pills(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { option ->
            val on = option == selected
            val (source, hovered) = rememberHovered()
            Box(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (on) Brush.linearGradient(listOf(Blaze.Amber, Blaze.Ember))
                        else Brush.linearGradient(listOf(Blz.surfaceHigh, Blz.surfaceHigh)),
                    )
                    .then(
                        if (on) Modifier.hoverGlow(hovered, source)
                        else Modifier.hoverBackground(Blz.hover, hovered, source),
                    )
                    .clickable { onSelect(option) }
                    .padding(horizontal = 13.dp, vertical = 7.dp),
            ) {
                Text(
                    option,
                    color = if (on) Blaze.OnAmber else Blz.muted,
                    fontSize = 12.5.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val (source, hovered) = rememberHovered()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .hoverBackground(Blz.hover, hovered, source)
            .clickable { onChange(!on) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Blz.ink, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
        Box(
            Modifier
                .width(38.dp)
                .height(21.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (on) Brush.linearGradient(listOf(Blaze.Amber, Blaze.Ember))
                    else Brush.linearGradient(listOf(Blz.surfaceHigh, Blz.surfaceHigh)),
                ),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(if (on) Blaze.OnAmber else Blz.muted),
            )
        }
    }
}
