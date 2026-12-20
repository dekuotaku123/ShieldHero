package com.shieldhero.app.ui.common

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

object Days {
    fun zone(): ZoneId = ZoneId.systemDefault()
    fun startOfDay(date: LocalDate): Long = date.atStartOfDay(zone()).toInstant().toEpochMilli()
    fun startOfToday(): Long = startOfDay(LocalDate.now(zone()))
    fun startOfDaysAgo(days: Long): Long = startOfDay(LocalDate.now(zone()).minusDays(days))
    fun dateOf(ts: Long): LocalDate = Instant.ofEpochMilli(ts).atZone(zone()).toLocalDate()

    /** Values per day for the last [days] days (oldest first), summing [value] of each item. */
    fun <T> buckets(items: List<T>, days: Int, time: (T) -> Long, value: (T) -> Int = { 1 }): List<Int> {
        val today = LocalDate.now(zone())
        val first = today.minusDays(days - 1L)
        val out = IntArray(days)
        items.forEach {
            val d = dateOf(time(it))
            if (!d.isBefore(first) && !d.isAfter(today)) out[(d.toEpochDay() - first.toEpochDay()).toInt()] += value(it)
        }
        return out.toList()
    }

    fun labels(days: Int): List<String> {
        val today = LocalDate.now(zone())
        return (days - 1 downTo 0).map { today.minusDays(it.toLong()) }
            .map { if (days <= 7) it.dayOfWeek.name.take(1) else it.dayOfMonth.toString() }
    }
}

@Composable
fun RingProgress(progress: Float, color: Color, modifier: Modifier = Modifier, stroke: Dp = 10.dp) {
    val animated by animateFloatAsState(progress.coerceIn(0f, 1f), spring(stiffness = Spring.StiffnessVeryLow), label = "ring")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier) {
        val w = stroke.toPx()
        val inset = w / 2
        val arcSize = Size(size.minDimension - w, size.minDimension - w)
        drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(w))
        drawArc(color, -90f, 360f * animated, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
    }
}

@Composable
fun Sparkline(values: List<Int>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.semantics { contentDescription = "Trend: ${values.joinToString()}" }) {
        if (values.size < 2) return@Canvas
        val max = (values.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * stepX
            val y = size.height - (v / max) * size.height * 0.9f - size.height * 0.05f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), Color.Transparent)))
        drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
fun BarChart(values: List<Int>, labels: List<String>, color: Color, modifier: Modifier = Modifier, height: Dp = 160.dp) {
    val max = (values.maxOrNull() ?: 0).coerceAtLeast(1)
    val anim by animateFloatAsState(1f, spring(stiffness = Spring.StiffnessLow), label = "bars")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(modifier.semantics { contentDescription = "Bar chart: ${values.joinToString()}" }) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            if (values.isEmpty()) return@Canvas
            val slot = size.width / values.size
            val barW = (slot * 0.6f).coerceAtMost(28.dp.toPx())
            values.forEachIndexed { i, v ->
                val x = i * slot + (slot - barW) / 2
                drawRoundRect(track, Offset(x, 0f), Size(barW, size.height), CornerRadius(barW / 2))
                val h = size.height * (v / max.toFloat()) * anim
                if (h > 0) drawRoundRect(color, Offset(x, size.height - h), Size(barW, h), CornerRadius(barW / 2))
            }
        }
        val step = if (labels.size > 10) 5 else 1
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            labels.forEachIndexed { i, l ->
                Text(
                    if (i % step == 0 || i == labels.lastIndex) l else "",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

data class PillBar(val label: String, val value: Int, val color: Color)

/**
 * Tall rounded "pill" bars inside soft tracks, with the percentage printed inside the bar and the
 * label underneath.
 */
@Composable
fun PillBarChart(bars: List<PillBar>, modifier: Modifier = Modifier, height: Dp = 220.dp) {
    val total = bars.sumOf { it.value }.coerceAtLeast(1)
    val max = (bars.maxOfOrNull { it.value } ?: 0).coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainer
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        bars.forEach { bar ->
            val target = 0.18f + 0.82f * (bar.value / max.toFloat())
            val frac by animateFloatAsState(if (bar.value == 0) 0f else target, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow), label = "pill")
            val pct = (bar.value * 100f / total).toInt()
            Column(Modifier.weight(1f), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().height(height)
                        .semantics { contentDescription = "${bar.label}: ${bar.value} ($pct%)" },
                    contentAlignment = androidx.compose.ui.Alignment.BottomCenter,
                ) {
                    Canvas(Modifier.fillMaxWidth().height(height)) {
                        val r = CornerRadius(size.width / 2)
                        drawRoundRect(track, cornerRadius = r)
                        val h = size.height * frac
                        if (h > 0f) drawRoundRect(bar.color, Offset(0f, size.height - h), Size(size.width, h), r)
                    }
                    if (bar.value > 0) {
                        Text(
                            "$pct%", style = MaterialTheme.typography.labelLarge,
                            color = if (bar.color.luminance() > 0.5f) Color(0xFF1C1B1A) else Color.White,
                            modifier = Modifier.padding(bottom = 14.dp),
                        )
                    }
                }
                Text(bar.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
            }
        }
    }
}

private fun Color.luminance(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue

@Composable
fun LineChart(values: List<Int>, color: Color, modifier: Modifier = Modifier, height: Dp = 120.dp) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = "Line chart: ${values.joinToString()}" }) {
        for (i in 0..3) {
            val y = size.height * i / 3f
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        if (values.size < 2) return@Canvas
        val max = (values.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
        val stepX = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val p = Offset(i * stepX, size.height - (v / max) * size.height)
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            drawCircle(color, 3.dp.toPx(), p)
        }
        drawPath(path, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}
