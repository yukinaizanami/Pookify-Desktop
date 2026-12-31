package com.blazify.desktop.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Coffee
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.blazify.desktop.data.Browse
import com.blazify.desktop.ui.Backdrop
import com.blazify.desktop.ui.Blaze
import com.blazify.desktop.ui.Blz
import com.blazify.desktop.ui.hoverBackground
import com.blazify.desktop.ui.hoverGlow
import com.blazify.desktop.ui.rememberHovered

/**
 * Blazify Project (C) 2026
 * Licensed under GPL-3.0
 */

private const val WEBSITE_URL = "https://kinioto-anime.com/en/"
private const val DISCORD_URL = "https://discord.gg/jstD5Xfpen"
private const val GITHUB = "https://github.com/yukinaizanami"
private const val COFFEE = "https://buymeacoffee.com/yukinaizanami"
private const val INSTAGRAM = "https://www.instagram.com/yukinaizanami"

/**
 * Who made this.
 *
 * Every other page in this application is about the music. This one is the only
 * place the person behind it appears, which is worth doing properly rather than
 * as a version number and a copyright line — somebody who has been using a
 * thing for months is entitled to know whose work it is.
 */
@Composable
fun AboutSection(
    section: @Composable (String, (() -> Unit)?, @Composable () -> Unit) -> Unit,
) {
    section("About Pookify", null) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                val creatorBitmap = remember {
                    runCatching { useResource("creator_photo.jpg") { loadImageBitmap(it) } }.getOrNull()
                }
                Box(
                    Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(Blz.surfaceHigh),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    if (creatorBitmap != null) {
                        Image(
                            bitmap = creatorBitmap,
                            contentDescription = "Yukina Izanami",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        com.blazify.desktop.ui.BlazifyLogo(size = 80.dp)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Yukina Izanami", color = Blz.ink, fontSize = 24.sp,
                        fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp,
                    )
                    Text("Creator • Pookify", color = Blaze.Amber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Social(Icons.Rounded.Language, "Green Yuri", Modifier.weight(1f)) { Browse.open(WEBSITE_URL) }
                Social(Icons.Rounded.Forum, "Discord Support", Modifier.weight(1f)) { Browse.open(DISCORD_URL) }
                Social(Icons.Rounded.Code, "GitHub", Modifier.weight(1f)) { Browse.open(GITHUB) }
                Social(Icons.Rounded.PhotoCamera, "@yukinaizanami", Modifier.weight(1f)) { Browse.open(INSTAGRAM) }
            }

            Text(
                "Pookify is built and maintained by Yukina Izanami — a Sakura-themed music " +
                    "player for Linux (.AppImage/.deb/.tar.gz), Windows (.exe), and macOS (.dmg).\n" +
                    "Website (Green Yuri): kinioto-anime.com/en/ • Discord Support: discord.gg/jstD5Xfpen\n" +
                    "Instagram: @yukinaizanami • Support: buymeacoffee.com/yukinaizanami",
                color = Blz.muted, fontSize = 13.sp, lineHeight = 21.sp,
            )

            Wide("Buy me a coffee • yukinaizanami", Icons.Rounded.Coffee) { Browse.open(COFFEE) }
            Social(Icons.Rounded.Forum, "Pookify Support • Join Discord", Modifier.fillMaxWidth()) {
                Browse.open(DISCORD_URL)
            }

            Text(
                "Made with Sakura by Yukina Izanami • @yukinaizanami",
                color = Blz.dim, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun Social(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val (source, hovered) = rememberHovered()
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Blz.surfaceHigh)
            .hoverBackground(Blz.hover, hovered, source)
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, label, Modifier.size(17.dp), tint = Blz.muted)
        Text(
            label, color = Blz.ink, fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun Wide(label: String, icon: ImageVector?, onClick: () -> Unit) {
    val (source, hovered) = rememberHovered()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(Blaze.Amber, Blaze.Ember)))
            .hoverGlow(hovered, source)
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let {
            Icon(it, null, Modifier.size(18.dp), tint = Blaze.OnAmber)
        }
        Text(
            label, color = Blaze.OnAmber, fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = if (icon != null) 9.dp else 0.dp),
        )
    }
}

