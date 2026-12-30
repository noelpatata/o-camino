package com.noel.ocamino

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ServiceNotice(notice: String) {
    val handler = LocalUriHandler.current
    Text(
        "$notice · Ver aviso de STELA",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable {
            runCatching { handler.openUri(HOLIDAY_NOTICE_URL) }
        }.padding(vertical = 6.dp),
    )
}

enum class BadgeSize { Small, Normal, Large }

fun onColorFor(c: Color): Color = Color(onColorArgb(c.toArgb()))

@Composable
fun LineBadge(line: Line?, size: BadgeSize = BadgeSize.Normal, modifier: Modifier = Modifier) {
    val bg = Color(line?.color ?: 0xFF607D8B.toInt())
    val edge = Color(strokeColor(bg.toArgb()))
    val shape = RoundedCornerShape(if (size == BadgeSize.Large) 10.dp else 6.dp)
    val (minW, fs, padH, padV) = when (size) {
        BadgeSize.Small -> Quad(22, 11, 4, 1)
        BadgeSize.Normal -> Quad(30, 14, 6, 2)
        BadgeSize.Large -> Quad(58, 20, 6, 6)
    }
    Box(
        modifier
            .background(bg, shape)
            // The circulars' pastels melt into the cards without an edge.
            .then(if (edge != bg) Modifier.border(1.dp, edge, shape) else Modifier)
            .widthIn(min = minW.dp)
            .padding(horizontal = padH.dp, vertical = padV.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            line?.code ?: "?",
            color = onColorFor(bg),
            fontWeight = FontWeight.Bold,
            fontSize = fs.sp,
            lineHeight = (fs + 2).sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

fun distText(m: Int) = if (m < 1000) "$m m" else String.format(java.util.Locale.ROOT, "%.1f km", m / 1000.0).replace('.', ',')

private val clockFmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.ROOT)
    .withZone(Api.MADRID)

/** Wall-clock time a bus is due, from when the feed was read. */
fun clockAt(fetchedAt: Long, minutes: Int): String =
    clockFmt.format(java.time.Instant.ofEpochMilli(fetchedAt + minutes * 60_000L))

/** One line at a stop, as one easy row:  [6]  5 min  19:19      → Os Tilos */
@Composable
fun ArrivalRow(line: Line?, minutes: Int, fetchedAt: Long, heading: String?) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(48.dp)) { LineBadge(line) }
        Spacer(Modifier.width(8.dp))
        Text(
            if (minutes <= 0) "llegando" else "$minutes min",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (minutes <= 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        if (minutes > 0 && fetchedAt > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                clockAt(fetchedAt, minutes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (heading != null) Text(
            heading,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 16.dp, bottom = 8.dp, start = 4.dp),
    )
}

@Composable
fun Dim(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}
