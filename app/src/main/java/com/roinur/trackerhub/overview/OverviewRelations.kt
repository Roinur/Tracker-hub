package com.roinur.trackerhub.overview

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

data class OverviewRelation(
    val first: OverviewMetricId,
    val second: OverviewMetricId,
    val sharedDays: Int,
    val coefficient: Double?
)

data class EvaluatedRelation(
    val spec: SavedRelationSpec,
    val first: RelationSeriesOption,
    val second: RelationSeriesOption,
    val sharedDays: Int,
    val coefficient: Double?,
    val strengthLabel: String,
    val comparisonSummary: String?
)

internal fun compareOverviewSeries(
    selected: List<OverviewMetricId>,
    series: Map<OverviewMetricId, Map<LocalDate, Double>>
): List<OverviewRelation> = selected.flatMapIndexed { index, first ->
    selected.drop(index + 1).map { second ->
        val x = series[first].orEmpty()
        val y = series[second].orEmpty()
        val (shared, r) = pearsonCorrelation(x, y)
        OverviewRelation(first, second, shared, r)
    }
}

fun evaluateSavedRelation(
    spec: SavedRelationSpec,
    optionsByKey: Map<String, RelationSeriesOption>,
    window: RelationWindow,
    today: LocalDate,
    isSwedish: Boolean
): EvaluatedRelation? {
    val first = optionsByKey[spec.firstKey] ?: return null
    val second = optionsByKey[spec.secondKey] ?: return null
    val cutoff = window.days?.let { today.minusDays((it - 1).toLong()) }

    // Sleep timing (bedtime/wake time) is stored on the wake-up morning, while daytime intake/activity
    // (such as caffeine, reading, steps, counters) happens on the evening before that sleep night.
    // Shift bedtime/wake time back by 1 day when paired with a daytime metric so Tuesday's caffeine
    // aligns with Tuesday night's bedtime (ending Wednesday morning).
    val shiftFirstToSleepNight = isSleepTimingMetric(first.metricId) && !isOvernightHealthMetric(second.metricId)
    val shiftSecondToSleepNight = isSleepTimingMetric(second.metricId) && !isOvernightHealthMetric(first.metricId)

    val alignedFirst = if (shiftFirstToSleepNight) {
        first.valuesByDate.entries.associate { (d, v) -> d.minusDays(1) to v }
    } else {
        first.valuesByDate
    }
    val alignedSecond = if (shiftSecondToSleepNight) {
        second.valuesByDate.entries.associate { (d, v) -> d.minusDays(1) to v }
    } else {
        second.valuesByDate
    }

    val rawX = filterSeries(alignedFirst, cutoff, today)
    val rawY = filterSeries(alignedSecond, cutoff, today)
    var evalX = rawX
    var evalY = rawY
    var (sharedDays, r) = pearsonCorrelation(evalX, evalY)

    // Binary/habit counters only store days where the habit was logged (e.g. value 1).
    // When one activity/counter series is constant on the intersection, evaluate across the
    // other series' observed dates inside the overlapping span, treating unlogged days as 0.
    if (r == null && rawX.isNotEmpty() && rawY.isNotEmpty()) {
        val overlapStart = maxOf(rawX.keys.min(), rawY.keys.min())
        val overlapEnd = minOf(rawX.keys.max(), rawY.keys.max())
        if (!overlapStart.isAfter(overlapEnd)) {
            val shared = rawX.keys.intersect(rawY.keys)
            val xConstant = shared.isEmpty() || shared.map { rawX.getValue(it) }.distinct().size <= 1
            val yConstant = shared.isEmpty() || shared.map { rawY.getValue(it) }.distinct().size <= 1
            when {
                xConstant && !isNonZeroBasedMetric(first.metricId) -> {
                    val dates = rawY.keys.filter { !it.isBefore(overlapStart) && !it.isAfter(overlapEnd) }
                    val candidateX = dates.associateWith { rawX[it] ?: 0.0 }
                    val candidateY = dates.associateWith { rawY.getValue(it) }
                    val (d, candR) = pearsonCorrelation(candidateX, candidateY)
                    if (candR != null) {
                        evalX = candidateX
                        evalY = candidateY
                        sharedDays = d
                        r = candR
                    }
                }
                yConstant && !isNonZeroBasedMetric(second.metricId) -> {
                    val dates = rawX.keys.filter { !it.isBefore(overlapStart) && !it.isAfter(overlapEnd) }
                    val candidateX = dates.associateWith { rawX.getValue(it) }
                    val candidateY = dates.associateWith { rawY[it] ?: 0.0 }
                    val (d, candR) = pearsonCorrelation(candidateX, candidateY)
                    if (candR != null) {
                        evalX = candidateX
                        evalY = candidateY
                        sharedDays = d
                        r = candR
                    }
                }
            }
        }
    }

    val strength = formatRelationStrength(r, sharedDays, isSwedish)
    val comparison = buildMedianSplitSummary(first, second, evalX, evalY, isSwedish)

    return EvaluatedRelation(
        spec = spec,
        first = first,
        second = second,
        sharedDays = sharedDays,
        coefficient = r,
        strengthLabel = strength,
        comparisonSummary = comparison
    )
}

private fun isSleepTimingMetric(metric: OverviewMetricId?): Boolean = when (metric) {
    OverviewMetricId.HEALTH_BEDTIME,
    OverviewMetricId.HEALTH_WAKE_TIME -> true
    else -> false
}

private fun isOvernightHealthMetric(metric: OverviewMetricId?): Boolean = when (metric) {
    OverviewMetricId.HEALTH_SLEEP,
    OverviewMetricId.HEALTH_BEDTIME,
    OverviewMetricId.HEALTH_WAKE_TIME,
    OverviewMetricId.HEALTH_HRV,
    OverviewMetricId.HEALTH_RESTING_HR -> true
    else -> false
}

private fun isBalanceMetric(metric: OverviewMetricId?): Boolean = when (metric) {
    OverviewMetricId.STOCK_PORTFOLIO,
    OverviewMetricId.STOCK_FUNDS,
    OverviewMetricId.STOCK_ALL -> true
    else -> false
}

private fun isNonZeroBasedMetric(metric: OverviewMetricId?): Boolean =
    isBalanceMetric(metric) || isOvernightHealthMetric(metric) || metric == OverviewMetricId.HEALTH_HEART_RATE

internal fun formatMetricValueWithUnit(
    metric: OverviewMetricId?,
    value: Double,
    isSwedish: Boolean
): String {
    fun dec(v: Double): String {
        val rounded = (v * 10.0).roundToLong() / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(if (isSwedish) Locale("sv", "SE") else Locale.US, "%.1f", rounded)
        }
    }
    return when (metric) {
        OverviewMetricId.BOOK_PAGES -> "${dec(value)} ${if (isSwedish) "sidor" else "pages"}"
        OverviewMetricId.BOOK_TIME -> formatDurationMinutes(value.roundToInt())
        OverviewMetricId.BOOK_SESSIONS -> "${dec(value)} ${if (isSwedish) "pass" else "sessions"}"
        OverviewMetricId.CAFFEINE_MG, OverviewMetricId.CAFFEINE_PEAK_DAY -> "${value.roundToInt()} mg"
        OverviewMetricId.CAFFEINE_DRINKS -> "${dec(value)} ${if (isSwedish) "drycker" else "drinks"}"
        OverviewMetricId.MAP_DISTANCE,
        OverviewMetricId.MAP_WALK,
        OverviewMetricId.MAP_BIKE,
        OverviewMetricId.MAP_CAR -> "${dec(value)} km"
        OverviewMetricId.MAP_PLACES -> "${dec(value)} ${if (isSwedish) "besök" else "visits"}"
        OverviewMetricId.STOCK_PORTFOLIO,
        OverviewMetricId.STOCK_FUNDS,
        OverviewMetricId.STOCK_ALL,
        OverviewMetricId.STOCK_DIVIDENDS -> "${dec(value)} SEK"
        OverviewMetricId.STOCK_TRANSACTIONS -> "${dec(value)} ${if (isSwedish) "affärer" else "trades"}"
        OverviewMetricId.SAUCE_BOORU_LIKED -> "${dec(value)} ${if (isSwedish) "gillade" else "liked"}"
        OverviewMetricId.SAUCE_MANGA_PAGES -> "${dec(value)} ${if (isSwedish) "sidor" else "pages"}"
        OverviewMetricId.HEALTH_SLEEP -> formatDurationMinutes(value.roundToInt())
        OverviewMetricId.HEALTH_BEDTIME,
        OverviewMetricId.HEALTH_WAKE_TIME -> formatClockMinutes(value.roundToInt())
        OverviewMetricId.HEALTH_HRV -> "${dec(value)} ms"
        OverviewMetricId.HEALTH_RESTING_HR,
        OverviewMetricId.HEALTH_HEART_RATE -> "${value.roundToInt()} bpm"
        OverviewMetricId.HEALTH_STEPS -> "${value.roundToInt()} ${if (isSwedish) "steg" else "steps"}"
        OverviewMetricId.HEALTH_ACTIVE_CALORIES -> "${value.roundToInt()} kcal"
        OverviewMetricId.SAUCE_LOGGED,
        OverviewMetricId.SAUCE_IMPORTED,
        OverviewMetricId.COUNTERS_TOTAL_LOGS,
        null -> dec(value)
        else -> dec(value)
    }
}

internal fun formatClockMinutes(minutes: Int): String {
    val normalized = ((minutes % 1440) + 1440) % 1440
    val h = normalized / 60
    val m = normalized % 60
    return String.format(Locale.US, "%02d:%02d", h, m)
}

private fun formatDurationMinutes(minutes: Int): String {
    if (minutes <= 0) return "0m"
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

private fun filterSeries(
    series: Map<LocalDate, Double>,
    cutoff: LocalDate?,
    today: LocalDate
): Map<LocalDate, Double> {
    if (series.isEmpty()) return emptyMap()
    return series.filterKeys { d ->
        !d.isAfter(today) && (cutoff == null || !d.isBefore(cutoff))
    }
}

internal fun pearsonCorrelation(
    x: Map<LocalDate, Double>,
    y: Map<LocalDate, Double>
): Pair<Int, Double?> {
    val days = x.keys.intersect(y.keys)
    if (days.size < 3) return days.size to null
    val xMean = days.map(x::getValue).average()
    val yMean = days.map(y::getValue).average()
    val varianceX = days.sumOf { (x.getValue(it) - xMean).let { d -> d * d } }
    val varianceY = days.sumOf { (y.getValue(it) - yMean).let { d -> d * d } }
    val scale = sqrt(varianceX * varianceY)
    if (scale == 0.0) return days.size to null
    val r = days.sumOf { (x.getValue(it) - xMean) * (y.getValue(it) - yMean) }
        .div(scale)
        .takeIf { it.isFinite() }
        ?.coerceIn(-1.0, 1.0)
    return days.size to r
}

private fun formatRelationStrength(r: Double?, sharedDays: Int, isSwedish: Boolean): String {
    if (sharedDays < 3) {
        return if (isSwedish) "Behöver minst 3 gemensamma dagar ($sharedDays/3)"
        else "Needs at least 3 shared days ($sharedDays/3)"
    }
    if (r == null) {
        return if (isSwedish) "Oförändrade värden i perioden" else "Constant values in period"
    }
    val mag = abs(r)
    return when {
        mag >= 0.65 && r > 0 -> if (isSwedish) "Starkt positivt samband" else "Strong positive link"
        mag >= 0.65 && r < 0 -> if (isSwedish) "Starkt negativt samband" else "Strong negative link"
        mag >= 0.35 && r > 0 -> if (isSwedish) "Måttligt positivt samband" else "Moderate positive link"
        mag >= 0.35 && r < 0 -> if (isSwedish) "Måttligt negativt samband" else "Moderate negative link"
        mag >= 0.15 && r > 0 -> if (isSwedish) "Svagt positivt samband" else "Weak positive link"
        mag >= 0.15 && r < 0 -> if (isSwedish) "Svagt negativt samband" else "Weak negative link"
        else -> if (isSwedish) "Inget tydligt samband" else "No clear linear link"
    }
}

private fun buildMedianSplitSummary(
    first: RelationSeriesOption,
    second: RelationSeriesOption,
    x: Map<LocalDate, Double>,
    y: Map<LocalDate, Double>,
    isSwedish: Boolean
): String? {
    val shared = x.keys.intersect(y.keys)
    if (shared.size < 4) return null
    val xSorted = shared.map { x.getValue(it) }.sorted()
    val median = xSorted[xSorted.size / 2]
    var highDays = shared.filter { x.getValue(it) > median }
    var lowDays = shared.filter { x.getValue(it) <= median }
    if (highDays.isEmpty() || lowDays.isEmpty()) {
        highDays = shared.filter { x.getValue(it) >= median }
        lowDays = shared.filter { x.getValue(it) < median }
    }
    if (highDays.isEmpty() || lowDays.isEmpty()) return null

    val highAvgY = highDays.map { y.getValue(it) }.average()
    val lowAvgY = lowDays.map { y.getValue(it) }.average()
    val highStr = formatMetricValueWithUnit(second.metricId, highAvgY, isSwedish)
    val lowStr = formatMetricValueWithUnit(second.metricId, lowAvgY, isSwedish)
    val isBinaryPresence = lowDays.all { x.getValue(it) <= 0.0 } && highDays.all { x.getValue(it) > 0.0 }
    val firstLabel = first.label(isSwedish)
    val secondLabel = second.label(isSwedish)

    return if (isBinaryPresence) {
        if (isSwedish) {
            "Dagar med $firstLabel — $secondLabel: snitt $highStr (mot $lowStr utan)."
        } else {
            "Days with $firstLabel — $secondLabel: avg $highStr (vs $lowStr without)."
        }
    } else {
        val firstLower = firstLabel.lowercase(if (isSwedish) Locale("sv", "SE") else Locale.ENGLISH)
        if (isSwedish) {
            "Vid högre $firstLower — $secondLabel: snitt $highStr (mot $lowStr annars)."
        } else {
            "On higher $firstLower days — $secondLabel: avg $highStr (vs $lowStr otherwise)."
        }
    }
}

/**
 * Automatically discovers the strongest cross-tracker patterns across all available daily series
 * (companion apps + individual counters) for display inside the Patterns ("Mönster") card.
 */
internal fun discoverAutomaticRelationInsights(
    options: List<RelationSeriesOption>,
    today: LocalDate,
    isSwedish: Boolean,
    maxInsights: Int = 3
): List<OverviewInsight> {
    if (options.size < 2) return emptyList()

    val candidates = options.filter { opt ->
        !isBalanceMetric(opt.metricId) &&
            opt.metricId != OverviewMetricId.CAFFEINE_PEAK_DAY &&
            opt.valuesByDate.size >= 6
    }
    if (candidates.size < 2) return emptyList()
    val byKey = candidates.associateBy { it.key }

    data class Candidate(
        val eval: EvaluatedRelation,
        val score: Double,
        val sourcePair: Set<TrackerSourceId>
    )

    val found = mutableListOf<Candidate>()
    for (i in candidates.indices) {
        for (j in i + 1 until candidates.size) {
            val a = candidates[i]
            val b = candidates[j]
            // Only cross-tracker relationships (never trivial same-app pairs)
            if (a.source == b.source) continue
            val spec = SavedRelationSpec(a.key, b.key)

            // Prefer last 90 days when there is enough overlap; fall back to ALL history otherwise
            val eval90 = evaluateSavedRelation(spec, byKey, RelationWindow.DAYS_90, today, isSwedish)
            val chosen = if (eval90 != null && eval90.sharedDays >= 10 && eval90.coefficient != null) {
                eval90
            } else {
                evaluateSavedRelation(spec, byKey, RelationWindow.ALL, today, isSwedish)
            } ?: continue

            val r = chosen.coefficient ?: continue
            val absR = abs(r)
            if (chosen.sharedDays < 6 || absR < 0.22) continue
            if (chosen.comparisonSummary == null) continue

            // Score balances correlation strength and sample size (log-weighted)
            val score = absR * kotlin.math.ln(chosen.sharedDays.toDouble().coerceAtLeast(2.0))
            found += Candidate(
                eval = chosen,
                score = score,
                sourcePair = setOf(a.source, b.source)
            )
        }
    }

    if (found.isEmpty()) return emptyList()

    val locale = if (isSwedish) Locale("sv", "SE") else Locale.US
    val picked = mutableListOf<Candidate>()
    val usedSourcePairs = hashSetOf<Set<TrackerSourceId>>()
    val usedKeys = hashSetOf<String>()

    // Pass 1: maximize diversity (distinct source pairs and distinct metrics)
    for (cand in found.sortedByDescending { it.score }) {
        if (picked.size >= maxInsights) break
        if (cand.sourcePair in usedSourcePairs) continue
        if (cand.eval.first.key in usedKeys && cand.eval.second.key in usedKeys) continue
        picked += cand
        usedSourcePairs += cand.sourcePair
        usedKeys += cand.eval.first.key
        usedKeys += cand.eval.second.key
    }
    // Pass 2: fill remaining slots if needed (still distinct source pairs)
    if (picked.size < maxInsights) {
        for (cand in found.sortedByDescending { it.score }) {
            if (picked.size >= maxInsights) break
            if (cand.sourcePair in usedSourcePairs) continue
            picked += cand
            usedSourcePairs += cand.sourcePair
        }
    }

    return picked.map { cand ->
        val eval = cand.eval
        val r = eval.coefficient ?: 0.0
        val rText = String.format(locale, "%+.2f", r).replace('-', '−')
        val summary = eval.comparisonSummary.orEmpty().removeSuffix(".")
        val daysSuffix = if (isSwedish) "${eval.sharedDays} d" else "${eval.sharedDays}d"
        val text = "$summary (r = $rText · $daysSuffix)."
        OverviewInsight(
            id = "auto-rel:${eval.spec.encode()}",
            accentArgb = eval.first.accentArgb,
            text = text,
            relationSpec = eval.spec
        )
    }
}
