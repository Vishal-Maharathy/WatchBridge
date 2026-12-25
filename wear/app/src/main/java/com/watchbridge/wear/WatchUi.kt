package com.watchbridge.wear

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneIphone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

object Palette {
    val card = Color(0xFF1B1B1F)
    val muted = Color(0xFF8E8E96)
    val steps = Color(0xFFB4FF39)
    val energy = Color(0xFFFF4F70)
    val distance = Color(0xFF39DCFF)
    val heart = Color(0xFFFF3B5C)
    val sleep = Color(0xFF9D8CFF)
    val ok = Color(0xFF3BE07F)
    val warn = Color(0xFFFFB443)
    val bad = Color(0xFFFF6B6B)
    val music = Color(0xFFFF8A3D)
}

private const val KCAL_GOAL = 2200.0   // total daily calories (Health Services includes resting burn)
private const val KM_GOAL = 6.0
private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

/** Ticks every [periodMs] so "x min ago" labels stay fresh. */
@Composable
private fun rememberNow(periodMs: Long = 30_000): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(periodMs); value = System.currentTimeMillis() }
    }
    return now
}

// ---------------------------------------------------------------------------
// App shell
// ---------------------------------------------------------------------------

@Composable
fun WatchPages(
    s: BridgeStatus,
    initialPage: Int = 0,
    contactsGranted: Boolean,
    onAllowContacts: () -> Unit,
    onToggleBridge: () -> Unit,
) {
    val pager = rememberPagerState(initialPage = initialPage, pageCount = { 5 })
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            when (page) {
                0 -> ActivityPage(s)
                1 -> HeartPage(s)
                2 -> SleepPage(s)
                3 -> MusicPage(s.media)
                else -> PhonePage(s, contactsGranted, onAllowContacts, onToggleBridge)
            }
        }
        if (pager.currentPage != 0) TimeText()
        PageDots(
            current = pager.currentPage,
            count = 5,
            colors = listOf(Palette.steps, Palette.heart, Palette.sleep, Palette.music, Color.White),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
        )
    }
}

@Composable
private fun PageDots(current: Int, count: Int, colors: List<Color>, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(count) { i ->
            val on = i == current
            Box(
                Modifier
                    .size(width = if (on) 14.dp else 6.dp, height = 6.dp)
                    .clip(CircleShape)
                    .background(if (on) colors[i] else Color(0xFF3A3A40))
            )
        }
    }
}

@Composable
fun Onboarding(onGrant: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Color.Black).padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Favorite, null, tint = Palette.heart, modifier = Modifier.size(30.dp))
        Spacer(Modifier.height(6.dp))
        Text("WatchBridge", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            "Sync health and iPhone notifications. Allow sensors, Bluetooth and notifications to start.",
            fontSize = 11.sp, color = Palette.muted, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        PillButton("Get started", Palette.ok, Icons.Filled.PlayArrow, onGrant)
    }
}

// ---------------------------------------------------------------------------
// Page 1 — Activity rings
// ---------------------------------------------------------------------------

@Composable
private fun ActivityPage(s: BridgeStatus) {
    val now = rememberNow()
    val km = s.distanceToday / 1000
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Rings(
            progress = listOf(
                s.stepsToday / max(1, s.stepGoal).toFloat(),
                (s.caloriesToday / KCAL_GOAL).toFloat(),
                (km / KM_GOAL).toFloat(),
            ),
            colors = listOf(Palette.steps, Palette.energy, Palette.distance),
            modifier = Modifier.fillMaxSize().padding(5.dp),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).format(timeFmt),
                fontSize = 13.sp, color = Palette.muted, fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(2.dp))
            Icon(Icons.Filled.DirectionsWalk, null, tint = Palette.steps, modifier = Modifier.size(18.dp))
            Text(
                String.format(Locale.getDefault(), "%,d", s.stepsToday),
                fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Color.White,
            )
            Text(
                "/ " + String.format(Locale.getDefault(), "%,d", s.stepGoal) + " steps",
                fontSize = 11.sp, color = Palette.muted,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconValue(Icons.Filled.LocalFireDepartment, Palette.energy, "${s.caloriesToday.toInt()}", "kcal")
                Spacer(Modifier.width(12.dp))
                IconValue(Icons.Filled.Route, Palette.distance, String.format(Locale.getDefault(), "%.1f", km), "km")
            }
        }
    }
}

@Composable
private fun Rings(progress: List<Float>, colors: List<Color>, modifier: Modifier, stroke: Dp = 11.dp, gap: Dp = 3.dp) {
    val anims = progress.map { remember { Animatable(0f) } }
    progress.forEachIndexed { i, p ->
        LaunchedEffect(p) { anims[i].animateTo(p.coerceIn(0f, 2f), tween(1100, easing = FastOutSlowInEasing)) }
    }
    Canvas(modifier) {
        val w = stroke.toPx()
        val g = gap.toPx()
        progress.indices.forEach { i ->
            val inset = w / 2 + i * (w + g)
            val topLeft = Offset(inset, inset)
            val size = Size(this.size.width - 2 * inset, this.size.height - 2 * inset)
            val c = colors[i]
            drawArc(c.copy(alpha = 0.18f), 0f, 360f, false, topLeft, size, style = Stroke(w))
            val p = anims[i].value
            if (p > 0.001f) {
                drawArc(
                    Brush.sweepGradient(listOf(c.copy(alpha = 0.75f), c, c.copy(alpha = 0.75f))),
                    -90f, 360f * min(p, 1f), false, topLeft, size, style = Stroke(w, cap = StrokeCap.Round),
                )
            }
            if (p > 1f) {   // past the goal: second lap in a brighter tone
                drawArc(
                    Color.White.copy(alpha = 0.35f), -90f, 360f * (p - 1f), false, topLeft, size,
                    style = Stroke(w * 0.45f, cap = StrokeCap.Round),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Page 2 — Heart
// ---------------------------------------------------------------------------

@Composable
private fun HeartPage(s: BridgeStatus) {
    val now = rememberNow()
    val today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val points = s.hrHistory.filter { it.t >= today }
    val values = points.map { it.bpm }
    Column(
        Modifier.fillMaxSize().padding(top = 30.dp, start = 22.dp, end = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingHeart(s.heartRate, Modifier.size(22.dp))
            if (s.liveHr) { Spacer(Modifier.width(6.dp)); Badge("LIVE", Palette.heart) }
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(s.heartRate?.toString() ?: "--", fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(" BPM", fontSize = 13.sp, color = Palette.heart, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 10.dp))
        }
        Text(ago(s.heartRateAt, now), fontSize = 11.sp, color = Palette.muted)
        Spacer(Modifier.height(6.dp))
        Sparkline(points, today, Palette.heart, Modifier.fillMaxWidth().height(44.dp))
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            MiniStat("MIN", values.minOrNull()?.toString() ?: "--")
            MiniStat("AVG", if (values.isEmpty()) "--" else values.average().toInt().toString())
            MiniStat("MAX", values.maxOrNull()?.toString() ?: "--")
        }
    }
}

@Composable
private fun PulsingHeart(bpm: Int?, modifier: Modifier) {
    val beat = (60_000 / (bpm ?: 60).coerceIn(30, 200)).coerceAtLeast(300)
    val t = rememberInfiniteTransition(label = "pulse")
    val scale by t.animateFloat(
        1f, 1.18f,
        infiniteRepeatable(tween(beat / 2, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "scale",
    )
    Icon(Icons.Filled.Favorite, null, tint = Palette.heart, modifier = modifier.scale(if (bpm != null) scale else 1f))
}

@Composable
private fun Sparkline(points: List<HrPoint>, dayStart: Long, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val dayEnd = dayStart + 24 * 3600_000L
        // faint 6-hour grid
        for (h in 1..3) {
            val x = size.width * h / 4f
            drawLine(Color(0xFF2A2A30), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        }
        if (points.size < 2) return@Canvas
        val lo = (points.minOf { it.bpm } - 5).toFloat()
        val hi = (points.maxOf { it.bpm } + 5).toFloat()
        fun pt(p: HrPoint) = Offset(
            size.width * (p.t - dayStart) / (dayEnd - dayStart).toFloat(),
            size.height * (1f - (p.bpm - lo) / (hi - lo)),
        )
        val line = Path().apply {
            moveTo(pt(points.first()).x, pt(points.first()).y)
            points.drop(1).forEach { val o = pt(it); lineTo(o.x, o.y) }
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(pt(points.last()).x, size.height)
            lineTo(pt(points.first()).x, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), Color.Transparent)))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(Color.White, 3.dp.toPx(), pt(points.last()))
    }
}

// ---------------------------------------------------------------------------
// Page 3 — Sleep
// ---------------------------------------------------------------------------

@Composable
private fun SleepPage(s: BridgeStatus) {
    val start = s.lastSleepStart
    val end = s.lastSleepEnd
    val zone = ZoneId.systemDefault()
    Column(
        Modifier.fillMaxSize().padding(top = 34.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.Bedtime, null, tint = Palette.sleep, modifier = Modifier.size(24.dp))
        Text(
            if (s.sleeping) "Sleeping now" else "Last sleep",
            fontSize = 12.sp, color = Palette.muted,
        )
        if (start != null && end != null) {
            val mins = ((end - start) / 60_000).toInt()
            Row(verticalAlignment = Alignment.Bottom) {
                Text("${mins / 60}", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("h ", fontSize = 16.sp, color = Palette.sleep, modifier = Modifier.padding(bottom = 7.dp))
                Text("${mins % 60}", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text("m", fontSize = 16.sp, color = Palette.sleep, modifier = Modifier.padding(bottom = 7.dp))
            }
            Spacer(Modifier.height(6.dp))
            SleepBar(start, end, Modifier.fillMaxWidth().height(14.dp))
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                IconValue(Icons.Filled.Bedtime, Palette.sleep, Instant.ofEpochMilli(start).atZone(zone).format(timeFmt), "")
                IconValue(Icons.Filled.WbSunny, Palette.warn, Instant.ofEpochMilli(end).atZone(zone).format(timeFmt), "")
            }
        } else {
            Spacer(Modifier.height(10.dp))
            Text(
                "No sleep yet.\nWear the watch to bed.",
                fontSize = 13.sp, color = Color.White, textAlign = TextAlign.Center,
            )
        }
    }
}

/** Sleep block on a 20:00 → 12:00 track. */
@Composable
private fun SleepBar(start: Long, end: Long, modifier: Modifier) {
    val zone = ZoneId.systemDefault()
    val wakeDay = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
    val trackStart = wakeDay.minusDays(1).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
    val trackEnd = wakeDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    Canvas(modifier) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(Color(0xFF2A2A33), cornerRadius = r)
        val span = (trackEnd - trackStart).toFloat()
        val x0 = size.width * ((start - trackStart) / span).coerceIn(0f, 1f)
        val x1 = size.width * ((end - trackStart) / span).coerceIn(0f, 1f)
        if (x1 > x0) {
            drawRoundRect(
                Brush.horizontalGradient(listOf(Palette.sleep, Color(0xFF6E5BFF))),
                topLeft = Offset(x0, 0f), size = Size(x1 - x0, size.height), cornerRadius = r,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Page 4 — Now playing (Apple Media Service)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MusicPage(m: MediaState) {
    val now = rememberNow(1000)
    val hasTrack = m.title.isNotBlank()
    val supports = { c: Int -> m.commands.isEmpty() || c in m.commands }
    Column(
        Modifier.fillMaxSize().padding(top = 30.dp, start = 18.dp, end = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.MusicNote, null, tint = Palette.music, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(3.dp))
            Text(
                m.app.ifBlank { if (m.available) "iPhone" else "Now Playing" },
                fontSize = 11.sp, color = Palette.music, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (hasTrack) m.title else if (m.available) "Nothing playing" else "Not connected",
            fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1,
            modifier = Modifier.basicMarquee(),
        )
        Text(
            listOf(m.artist, m.album).filter { it.isNotBlank() }.joinToString(" · ").ifBlank {
                if (m.available) "Play something on your iPhone" else "Open WatchBridge on iPhone"
            },
            fontSize = 12.sp, color = Palette.muted, maxLines = 1, modifier = Modifier.basicMarquee(),
        )
        Spacer(Modifier.height(8.dp))
        if (m.duration > 0) {
            val elapsed = (m.elapsed + if (m.playing) (now - m.elapsedAt) / 1000.0 else 0.0).coerceIn(0.0, m.duration)
            ProgressBar((elapsed / m.duration).toFloat(), Palette.music, Modifier.fillMaxWidth(0.8f).height(4.dp))
            Row(Modifier.fillMaxWidth(0.8f), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(mmss(elapsed), fontSize = 9.sp, color = Palette.muted)
                Text("-" + mmss(m.duration - elapsed), fontSize = 9.sp, color = Palette.muted)
            }
        } else {
            Spacer(Modifier.height(16.dp))
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundButton(Icons.Filled.SkipPrevious, 40.dp, Palette.card, Color.White, m.available && supports(MediaControl.PREVIOUS)) {
                MediaControl.send(MediaControl.PREVIOUS)
            }
            RoundButton(
                if (m.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, 56.dp, Palette.music, Color.Black,
                m.available,
            ) { MediaControl.send(MediaControl.TOGGLE) }
            RoundButton(Icons.Filled.SkipNext, 40.dp, Palette.card, Color.White, m.available && supports(MediaControl.NEXT)) {
                MediaControl.send(MediaControl.NEXT)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RoundButton(Icons.AutoMirrored.Filled.VolumeDown, 30.dp, Palette.card, Palette.muted,
                m.available && supports(MediaControl.VOLUME_DOWN)) { MediaControl.send(MediaControl.VOLUME_DOWN) }
            if (m.volume >= 0) ProgressBar(m.volume, Palette.muted, Modifier.width(44.dp).height(3.dp))
            RoundButton(Icons.AutoMirrored.Filled.VolumeUp, 30.dp, Palette.card, Palette.muted,
                m.available && supports(MediaControl.VOLUME_UP)) { MediaControl.send(MediaControl.VOLUME_UP) }
        }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, size: Dp, bg: Color, fg: Color, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(if (enabled) bg else bg.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (enabled) fg else fg.copy(alpha = 0.35f), modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
private fun ProgressBar(fraction: Float, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(Color(0xFF2E2E34), cornerRadius = r)
        drawRoundRect(color, size = Size(size.width * fraction.coerceIn(0f, 1f), size.height), cornerRadius = r)
    }
}

private fun mmss(sec: Double): String {
    val t = sec.toInt().coerceAtLeast(0)
    return "%d:%02d".format(t / 60, t % 60)
}

// ---------------------------------------------------------------------------
// Page 5 — iPhone / status
// ---------------------------------------------------------------------------

@Composable
private fun PhonePage(s: BridgeStatus, contactsGranted: Boolean, onAllowContacts: () -> Unit, onToggle: () -> Unit) {
    val connected = s.iphoneConnected && s.subscribed
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = rememberScalingLazyListState(initialCenterItemIndex = 0),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 18.dp)) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    Icon(Icons.Filled.PhoneIphone, null, tint = Color.White, modifier = Modifier.size(30.dp))
                    Box(
                        Modifier.size(10.dp).clip(CircleShape)
                            .background(if (connected) Palette.ok else if (s.running) Palette.warn else Palette.bad)
                    )
                }
                Text(
                    when {
                        !s.running -> "Bridge stopped"
                        connected -> "iPhone connected"
                        s.iphoneConnected -> "Connecting…"
                        else -> "Looking for iPhone…"
                    },
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                )
            }
        }
        item {
            StatusCard(Icons.Filled.Notifications, Palette.warn, "Notifications", s.ancs,
                if (s.ancs == "Active") Palette.ok else Palette.muted)
        }
        item {
            StatusCard(Icons.Filled.Contacts, Palette.distance, "Contacts",
                s.contactsStatus.ifEmpty { if (contactsGranted) "Waiting for iPhone" else "Not allowed" },
                if (s.contactsStatus.contains("contacts from")) Palette.ok else Palette.muted)
        }
        item {
            StatusCard(Icons.Filled.Sync, Palette.steps, "Health sync",
                if (s.pending == 0) "Up to date" else "${s.pending} waiting",
                if (s.pending == 0) Palette.ok else Palette.warn)
        }
        s.lastError?.let { err ->
            item { Text(err, fontSize = 11.sp, color = Palette.bad, textAlign = TextAlign.Center) }
        }
        if (!contactsGranted) {
            item { PillButton("Allow contacts", Palette.distance, Icons.Filled.Contacts, onAllowContacts) }
        }
        item {
            if (s.running) PillButton("Stop bridge", Palette.bad, Icons.Filled.Stop, onToggle)
            else PillButton("Start bridge", Palette.ok, Icons.Filled.PlayArrow, onToggle)
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------------------------------------------------------------------------
// Small building blocks
// ---------------------------------------------------------------------------

@Composable
private fun StatusCard(icon: ImageVector, tint: Color, title: String, value: String, valueColor: Color) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.card)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(tint.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp)) }
        Spacer(Modifier.width(9.dp))
        Column {
            Text(title, fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(value, fontSize = 11.sp, color = valueColor, maxLines = 2)
        }
    }
}

@Composable
private fun PillButton(label: String, color: Color, icon: ImageVector, onClick: () -> Unit) {
    Chip(
        onClick = onClick,
        label = { Text(label, fontWeight = FontWeight.SemiBold) },
        icon = { Icon(icon, null, modifier = Modifier.size(18.dp)) },
        colors = ChipDefaults.chipColors(backgroundColor = color.copy(alpha = 0.22f), contentColor = color,
            iconColor = color),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun IconValue(icon: ImageVector, tint: Color, value: String, unit: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(3.dp))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
        if (unit.isNotEmpty()) Text(" $unit", fontSize = 10.sp, color = Palette.muted)
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 9.sp, color = Palette.muted, fontWeight = FontWeight.SemiBold)
        Text(value, fontSize = 16.sp, color = Color.White, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Badge(text: String, color: Color, size: TextUnit = 9.sp) {
    Text(
        text, fontSize = size, fontWeight = FontWeight.Bold, color = Color.Black,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color).padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

private fun ago(t: Long, now: Long): String {
    if (t <= 0) return "Waiting for a reading"
    val m = (now - t) / 60_000
    return when {
        m < 1 -> "Just now"
        m < 60 -> "$m min ago"
        else -> "${m / 60} h ago"
    }
}
