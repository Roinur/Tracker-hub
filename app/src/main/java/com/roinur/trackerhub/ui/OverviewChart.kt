package com.roinur.trackerhub.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roinur.trackerhub.overview.OverviewChartBar
import com.roinur.trackerhub.overview.OverviewPeriod
import com.roinur.trackerhub.overview.OverviewSummary
import com.roinur.trackerhub.overview.formatMetricValueWithUnit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverviewPulseCard(
    summary: OverviewSummary,
    today: LocalDate,
    onOpenDay: (LocalDate) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val locale = if (isSwedish) Locale.forLanguageTag("sv-SE") else Locale.ENGLISH
    val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    var selectedIndex by rememberSaveable(summary.period, summary.periodLabel) { mutableStateOf(-1) }
    var showScaleHelp by rememberSaveable { mutableStateOf(false) }
    val selectedBar = summary.chartBars.getOrNull(selectedIndex)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = tr("Samlad aktivitet", "Combined activity"),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Surface(
                    onClick = { showScaleHelp = !showScaleHelp },
                    shape = CircleShape,
                    color = if (showScaleHelp) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    },
                    modifier = Modifier.semantics {
                        contentDescription = if (isSwedish) "Om skalan i diagrammet" else "About chart scaling"
                    }
                ) {
                    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "i",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (showScaleHelp) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            if (showScaleHelp) {
                Text(
                    text = tr(
                        "Varje valt mätvärde skalas mot sin egen topp i perioden. Tryck eller dra i staplarna för att se exakta värden.",
                        "Each selected metric is scaled against its own peak in this period. Tap or drag bars to inspect exact values."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            StackedActivityChart(
                bars = summary.chartBars,
                selectedIndex = selectedIndex,
                today = today,
                dateFormat = dateFormat,
                select = { index, committed ->
                    selectedIndex = index
                    val date = summary.chartBars[index].date
                    if (committed && summary.period == OverviewPeriod.DAY && date != summary.startDate) {
                        onOpenDay(date)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
            )

            selectedBar?.let { bar ->
                val daily = summary.period in listOf(OverviewPeriod.DAY, OverviewPeriod.WEEK, OverviewPeriod.MONTH)
                val label = if (daily) {
                    bar.date.format(dateFormat)
                } else {
                    bar.date.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
                        .replaceFirstChar { it.uppercase(locale) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (daily && summary.period != OverviewPeriod.DAY) {
                        TextButton(onClick = { onOpenDay(bar.date) }) {
                            Text(tr("Visa dag", "Open day"))
                        }
                    }
                }
                bar.readings.forEach { reading ->
                    val dotColor = Color(reading.customAccentArgb ?: reading.metric.source.accentArgb)
                    val readingLabel = reading.customLabel ?: reading.metric.label(isSwedish)
                    val formattedValue = if (reading.customKey != null) {
                        formatMetricValueWithUnit(null, reading.value, isSwedish)
                    } else {
                        formatMetricValueWithUnit(reading.metric, reading.value, isSwedish)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = readingLabel,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = formattedValue,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                if (bar.readings.isEmpty()) {
                    Text(
                        text = tr("Ingen aktivitet", "No activity"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val legendItems = summary.chartLegend
            if (legendItems.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    legendItems.forEach { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(item.accentArgb))
                            )
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else if (summary.activeChartSources.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    summary.activeChartSources.forEach { source ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color(source.accentArgb))
                            )
                            Text(
                                text = source.label(isSwedish),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StackedActivityChart(
    bars: List<OverviewChartBar>,
    selectedIndex: Int,
    today: LocalDate,
    dateFormat: DateTimeFormatter,
    select: (index: Int, committed: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (bars.isEmpty()) return
    fun segmentsFor(bar: OverviewChartBar): List<Pair<Long, Float>> =
        if (bar.coloredSegments.isNotEmpty()) {
            bar.coloredSegments.map { it.accentArgb to it.weight }
        } else {
            bar.relativeSegments.map { (src, w) -> src.accentArgb to w }
        }
    val maxTotal = bars.maxOf { bar -> segmentsFor(bar).sumOf { it.second.toDouble() } }
        .toFloat().coerceAtLeast(1f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    val currentTint = MaterialTheme.colorScheme.primary
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    fun indexAt(x: Float, width: Float): Int {
        return ((x / width) * bars.size).toInt().coerceIn(0, bars.lastIndex)
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(bars, today) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = down.position
                        var dragging = false
                        do {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            val delta = change.position - start
                            if (!dragging && abs(delta.y) > viewConfiguration.touchSlop &&
                                abs(delta.y) > abs(delta.x)
                            ) break
                            if (!dragging && abs(delta.x) > viewConfiguration.touchSlop) dragging = true
                            if (dragging || !change.pressed) {
                                val index = indexAt(change.position.x, size.width.toFloat())
                                if (!bars[index].date.isAfter(today)) select(index, !change.pressed)
                                change.consume()
                            }
                        } while (change.pressed)
                    }
                }
        ) {
            val count = bars.size
            val gap = if (count > 20) 3.dp.toPx() else 6.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
            val radius = (barWidth * 0.35f).coerceAtMost(7.dp.toPx())

            bars.forEachIndexed { index, bar ->
                val x = index * (barWidth + gap)
                val active = index == selectedIndex || (selectedIndex < 0 && bar.isCurrent)
                val track = if (active) currentTint.copy(alpha = 0.21f) else trackColor
                drawRoundRect(track, Offset(x, 0f), Size(barWidth, size.height), CornerRadius(radius))
                val segs = segmentsFor(bar)
                val stackHeight = segs.sumOf { it.second.toDouble() }.toFloat() / maxTotal * size.height
                if (stackHeight <= 0f) return@forEachIndexed
                val clip = Path().apply {
                    addRoundRect(
                        RoundRect(
                            Rect(x, size.height - stackHeight, x + barWidth, size.height),
                            CornerRadius(minOf(radius, stackHeight / 2f))
                        )
                    )
                }
                clipPath(clip) {
                    var bottom = size.height
                    segs.forEach { (accentArgb, weight) ->
                        val height = weight / maxTotal * size.height
                        val top = bottom - height
                        drawRect(Color(accentArgb), Offset(x, top), Size(barWidth, height))
                        bottom = top
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth()) {
            bars.forEachIndexed { index, bar ->
                val active = index == selectedIndex || (selectedIndex < 0 && bar.isCurrent)
                Text(
                    text = bar.label,
                    modifier = Modifier
                        .weight(1f)
                        .clickable(!bar.date.isAfter(today), role = Role.Button) { select(index, true) }
                        .semantics {
                            contentDescription = bar.date.format(dateFormat)
                            selected = active
                        },
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = if (active) currentTint else labelColor
                )
            }
        }
    }
}
