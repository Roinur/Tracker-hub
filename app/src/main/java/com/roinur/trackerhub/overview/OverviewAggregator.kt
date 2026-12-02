package com.roinur.trackerhub.overview

import com.roinur.trackerhub.counter.CounterItem
import com.roinur.trackerhub.counter.CounterStatsCalculator
import com.roinur.trackerhub.counter.CounterStoreState
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object OverviewAggregator {

    private val SvLocale = Locale("sv", "SE")
    private val EnLocale = Locale.ENGLISH

    private val CounterChartAccents = longArrayOf(
        0xFF3E9C89L,
        0xFF6B8DF0L,
        0xFFD88D4EL,
        0xFF6AB362L,
        0xFFA674C4L,
        0xFFD66A6AL
    )

    internal fun counterChartAccentArgb(colorIndex: Int): Long {
        val idx = ((colorIndex % CounterChartAccents.size) + CounterChartAccents.size) % CounterChartAccents.size
        return CounterChartAccents[idx]
    }

    private data class PinnedCounterSeries(
        val key: String,
        val label: String,
        val accentArgb: Long,
        val valuesByDate: Map<LocalDate, Double>
    )

    private data class ChartBuildResult(
        val bars: List<OverviewChartBar>,
        val activeSources: List<TrackerSourceId>,
        val legend: List<OverviewChartLegendItem>
    )

    private data class PeriodWindow(
        val start: LocalDate?,
        val end: LocalDate?,
        val prevStart: LocalDate?,
        val prevEnd: LocalDate?,
        val label: String,
        val isCurrent: Boolean,
        val canStepForward: Boolean
    )

    fun stepAnchor(period: OverviewPeriod, anchor: LocalDate, delta: Int, today: LocalDate): LocalDate {
        val shifted = when (period) {
            OverviewPeriod.DAY -> anchor.plusDays(delta.toLong())
            OverviewPeriod.WEEK -> anchor.plusWeeks(delta.toLong())
            OverviewPeriod.MONTH -> anchor.plusMonths(delta.toLong())
            OverviewPeriod.YEAR -> anchor.plusYears(delta.toLong())
            OverviewPeriod.ALL -> today
        }
        return if (shifted.isAfter(today)) today else shifted
    }

    fun build(
        counterState: CounterStoreState,
        companionSnapshots: Map<TrackerSourceId, CompanionAppSnapshot>,
        enabledMetricKeys: Set<String>,
        pinnedCounterIds: Set<String>,
        period: OverviewPeriod,
        anchorDate: LocalDate,
        today: LocalDate,
        isSwedish: Boolean,
        includeSauce: Boolean = true
    ): OverviewSummary {
        val visibleCompanions = if (includeSauce) companionSnapshots else companionSnapshots - TrackerSourceId.SAUCE
        val visibleMetricKeys = if (includeSauce) {
            enabledMetricKeys
        } else {
            enabledMetricKeys.filterNot { OverviewMetricId.fromStorageKey(it)?.source == TrackerSourceId.SAUCE }.toSet()
        }
        val clampedAnchor = if (anchorDate.isAfter(today)) today else anchorDate
        val window = resolveWindow(period, clampedAnchor, today, isSwedish)
        val effectiveEnd = window.end ?: today

        // Build per-date counter events across all counters (respecting excludedStatsDates)
        val counterEventsByDate = linkedMapOf<LocalDate, Int>()
        val counterTotalsInPeriod = linkedMapOf<CounterItem, Int>()
        val counterTotalsInPrev = linkedMapOf<CounterItem, Int>()
        var totalCounterEventsInPeriod = 0
        var totalCounterEventsInPrev = 0

        for (counter in counterState.counters) {
            var curSum = 0
            var prevSum = 0
            for ((dateStr, rawCount) in counter.dailyCounts) {
                if (rawCount <= 0 || dateStr in counter.excludedStatsDates) continue
                val date = CounterStatsCalculator.parseLocalDateOrNull(dateStr) ?: continue
                counterEventsByDate[date] = (counterEventsByDate[date] ?: 0) + rawCount
                if (inWindow(date, window.start, window.end)) {
                    curSum += rawCount
                    totalCounterEventsInPeriod += rawCount
                }
                if (window.prevStart != null && window.prevEnd != null && inWindow(date, window.prevStart, window.prevEnd)) {
                    prevSum += rawCount
                    totalCounterEventsInPrev += rawCount
                }
            }
            counterTotalsInPeriod[counter] = curSum
            counterTotalsInPrev[counter] = prevSum
        }

        // Pre-parse companion daily buckets
        val parsedCompanion = visibleCompanions.mapValues { (_, snap) ->
            snap.dailyBuckets.entries.mapNotNull { (dateStr, bucket) ->
                val d = CounterStatsCalculator.parseLocalDateOrNull(dateStr) ?: return@mapNotNull null
                d to bucket
            }
        }

        val selectedIds = visibleMetricKeys.mapNotNull(OverviewMetricId::fromStorageKey)
        val relationSeries = buildDailySeries(counterEventsByDate, parsedCompanion)
        val chartSeries = relationSeries.filterKeys { it in selectedIds }
            .filterKeys { it != OverviewMetricId.MAP_DISTANCE || selectedIds.none { id -> id in mapModes } }
        val pinnedCounterSeries = counterState.counters
            .filter { it.id in pinnedCounterIds }
            .map { counter ->
                val byDate = linkedMapOf<LocalDate, Double>()
                for ((dateStr, count) in counter.dailyCounts) {
                    if (count <= 0 || dateStr in counter.excludedStatsDates) continue
                    val d = CounterStatsCalculator.parseLocalDateOrNull(dateStr) ?: continue
                    byDate[d] = count.toDouble()
                }
                PinnedCounterSeries(
                    key = "counter:${counter.id}",
                    label = counter.name,
                    accentArgb = counterChartAccentArgb(counter.colorIndex),
                    valuesByDate = byDate
                )
            }
        val chartResult = buildChartBars(
            period = period,
            anchor = clampedAnchor,
            today = today,
            window = window,
            counterEventsByDate = counterEventsByDate,
            parsedCompanion = parsedCompanion,
            chartSeries = chartSeries,
            pinnedCounters = pinnedCounterSeries,
            isSwedish = isSwedish
        )
        val chartBars = chartResult.bars
        val chartSources = chartResult.activeSources
        val chartLegend = chartResult.legend

        // Compute total events & active days across all sources in period
        val activeDates = hashSetOf<LocalDate>()
        var totalEvents = totalCounterEventsInPeriod
        counterEventsByDate.forEach { (d, c) ->
            if (c > 0 && inWindow(d, window.start, window.end)) activeDates += d
        }
        val activeSources = hashSetOf<TrackerSourceId>()
        if (totalCounterEventsInPeriod > 0) activeSources += TrackerSourceId.COUNTERS

        val sourcePeriodEvents = hashMapOf<TrackerSourceId, Int>()
        sourcePeriodEvents[TrackerSourceId.COUNTERS] = totalCounterEventsInPeriod

        for ((source, entries) in parsedCompanion) {
            var srcEvents = 0
            for ((d, bucket) in entries) {
                if (inWindow(d, window.start, window.end)) {
                    val ev = bucketActivityCount(bucket)
                    srcEvents += ev
                    if (ev > 0) activeDates += d
                }
            }
            sourcePeriodEvents[source] = srcEvents
            totalEvents += srcEvents
            if (srcEvents > 0) activeSources += source
        }

        // Compute best active streak across counters
        val bestStreak = counterState.counters.maxOfOrNull { counter ->
            CounterStatsCalculator.calculate(counter, today).currentStreakDays
        } ?: 0

        val activeCountersInPeriod = counterTotalsInPeriod.count { it.value > 0 }
        val topCounterEntry = counterTotalsInPeriod.entries.filter { it.value > 0 }.maxByOrNull { it.value }

        // Build KPI tiles for selected catalog metrics
        val kpiTiles = mutableListOf<OverviewKpiTile>()
        val orderedMetrics = OverviewMetricId.entries.filter { it in selectedIds }

        for (metric in orderedMetrics) {
            val snap = visibleCompanions[metric.source]
            val entries = parsedCompanion[metric.source].orEmpty()
            val tile = when (metric) {
                OverviewMetricId.COUNTERS_TOTAL_LOGS -> OverviewKpiTile(
                    id = metric.storageKey,
                    source = metric.source,
                    label = metric.label(isSwedish),
                    value = formatInt(totalCounterEventsInPeriod),
                    subtitle = if (isSwedish) "${counterState.counters.size} räknare" else "${counterState.counters.size} counters",
                    deltaLabel = formatDelta(totalCounterEventsInPeriod.toDouble(), totalCounterEventsInPrev.toDouble(), window.prevStart != null),
                    absoluteDeltaLabel = if (window.prevStart != null) signedDifference(totalCounterEventsInPeriod.toDouble() - totalCounterEventsInPrev) { formatInt(it.roundToInt()) } else null
                )

                OverviewMetricId.COUNTERS_ACTIVE_COUNT -> OverviewKpiTile(
                    id = metric.storageKey,
                    source = metric.source,
                    label = metric.label(isSwedish),
                    value = "$activeCountersInPeriod / ${counterState.counters.size}",
                    subtitle = if (isSwedish) "med aktivitet i perioden" else "active in period"
                )

                OverviewMetricId.COUNTERS_BEST_STREAK -> OverviewKpiTile(
                    id = metric.storageKey,
                    source = metric.source,
                    label = metric.label(isSwedish),
                    value = if (isSwedish) "$bestStreak d" else "${bestStreak}d",
                    subtitle = if (isSwedish) "pågående rekordsvit" else "current top streak"
                )

                OverviewMetricId.COUNTERS_TOP_COUNTER -> OverviewKpiTile(
                    id = metric.storageKey,
                    source = metric.source,
                    label = metric.label(isSwedish),
                    value = topCounterEntry?.key?.name ?: "–",
                    subtitle = topCounterEntry?.let {
                        if (isSwedish) "${it.value} loggar i perioden" else "${it.value} logs in period"
                    } ?: if (isSwedish) "Ingen aktivitet ännu" else "No activity yet"
                )

                OverviewMetricId.BOOK_PAGES -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.primaryValue },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { cur, days ->
                        if (days > 1) {
                            val avg = (cur / days).roundToInt()
                            if (isSwedish) "Snitt $avg s/dag" else "Avg $avg p/day"
                        } else {
                            if (isSwedish) "Sidor lästa" else "Pages read"
                        }
                    }
                )

                OverviewMetricId.BOOK_TIME -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.secondaryValue },
                    formatValue = { formatMinutes(it.roundToInt()) },
                    subtitleFor = { _, days ->
                        if (isSwedish) "$days aktiva läsdagar" else "$days active reading days"
                    }
                )

                OverviewMetricId.BOOK_SESSIONS -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.eventCount.toDouble() },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { _, _ -> if (isSwedish) "Lässessioner" else "Sessions logged" }
                )

                OverviewMetricId.BOOK_LIBRARY -> if (snap == null) {
                    disconnectedTile(metric, isSwedish)
                } else {
                    OverviewKpiTile(
                        id = metric.storageKey,
                        source = metric.source,
                        label = metric.label(isSwedish),
                        value = formatInt(snap.totalLibraryCount),
                        subtitle = if (isSwedish) "Totalt utlästa" else "Total finished"
                    )
                }

                OverviewMetricId.CAFFEINE_MG -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.primaryValue },
                    formatValue = { "${it.roundToInt()} mg" },
                    subtitleFor = { cur, days ->
                        if (days > 1) {
                            val avg = (cur / days).roundToInt()
                            if (isSwedish) "Snitt $avg mg/dag" else "Avg $avg mg/day"
                        } else {
                            if (isSwedish) "Totalt koffein" else "Total caffeine"
                        }
                    }
                )

                OverviewMetricId.CAFFEINE_DRINKS -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.eventCount.toDouble() },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { _, days -> if (isSwedish) "$days dagar med intag" else "$days days logged" }
                )

                OverviewMetricId.CAFFEINE_PEAK_DAY -> if (snap == null) {
                    disconnectedTile(metric, isSwedish)
                } else {
                    val peak = entries
                        .filter { inWindow(it.first, window.start, window.end) }
                        .maxByOrNull { it.second.primaryValue }
                    OverviewKpiTile(
                        id = metric.storageKey,
                        source = metric.source,
                        label = metric.label(isSwedish),
                        value = peak?.let { "${it.second.primaryValue.roundToInt()} mg" } ?: "0 mg",
                        subtitle = peak?.first?.let { formatShortDay(it, isSwedish) }
                            ?: if (isSwedish) "Ingen data i perioden" else "No data in period"
                    )
                }

                OverviewMetricId.SAUCE_LOGGED -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.eventCount.toDouble() },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { _, days -> if (isSwedish) "$days aktiva dagar" else "$days active days" }
                )

                OverviewMetricId.SAUCE_LIBRARY -> if (snap == null) {
                    disconnectedTile(metric, isSwedish)
                } else {
                    OverviewKpiTile(
                        id = metric.storageKey,
                        source = metric.source,
                        label = metric.label(isSwedish),
                        value = formatInt(snap.totalLibraryCount),
                        subtitle = if (isSwedish) "Sparade poster" else "Saved entries"
                    )
                }

                OverviewMetricId.STOCK_TRANSACTIONS -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.eventCount.toDouble() },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { _, _ -> if (isSwedish) "Köp, sälj & utdelning" else "Buys, sells & dividends" }
                )

                OverviewMetricId.STOCK_DIVIDENDS -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.primaryValue },
                    formatValue = { formatDecimal(it) },
                    subtitleFor = { _, _ -> if (isSwedish) "Utdelningar i perioden" else "Dividends in period" }
                )

                OverviewMetricId.STOCK_HOLDINGS -> if (snap == null) {
                    disconnectedTile(metric, isSwedish)
                } else {
                    OverviewKpiTile(
                        id = metric.storageKey,
                        source = metric.source,
                        label = metric.label(isSwedish),
                        value = formatInt(snap.totalLibraryCount),
                        subtitle = if (isSwedish) "Aktiva innehav" else "Active positions"
                    )
                }

                OverviewMetricId.SAUCE_IMPORTED,
                OverviewMetricId.SAUCE_BOORU_LIKED,
                OverviewMetricId.SAUCE_MANGA_PAGES,
                OverviewMetricId.STOCK_PORTFOLIO, OverviewMetricId.STOCK_FUNDS, OverviewMetricId.STOCK_ALL,
                OverviewMetricId.MAP_WALK, OverviewMetricId.MAP_BIKE, OverviewMetricId.MAP_CAR,
                OverviewMetricId.HEALTH_SLEEP, OverviewMetricId.HEALTH_BEDTIME, OverviewMetricId.HEALTH_WAKE_TIME,
                OverviewMetricId.HEALTH_HRV, OverviewMetricId.HEALTH_RESTING_HR, OverviewMetricId.HEALTH_HEART_RATE,
                OverviewMetricId.HEALTH_STEPS, OverviewMetricId.HEALTH_ACTIVE_CALORIES ->
                    buildExtendedTile(
                        metric = metric,
                        series = relationSeries[metric].orEmpty(),
                        window = window,
                        isSwedish = isSwedish,
                        bedtimeSeries = if (metric == OverviewMetricId.HEALTH_SLEEP) relationSeries[OverviewMetricId.HEALTH_BEDTIME] else null,
                        wakeTimeSeries = if (metric == OverviewMetricId.HEALTH_SLEEP) relationSeries[OverviewMetricId.HEALTH_WAKE_TIME] else null
                    )

                OverviewMetricId.MAP_DISTANCE -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.primaryValue },
                    formatValue = { "${formatDecimal(it)} km" },
                    subtitleFor = { _, days -> if (isSwedish) "$days spårade dagar" else "$days tracked days" }
                )

                OverviewMetricId.MAP_PLACES -> buildCompanionTile(
                    metric = metric,
                    snap = snap,
                    entries = entries,
                    window = window,
                    isSwedish = isSwedish,
                    extract = { it.eventCount.toDouble() },
                    formatValue = { "${it.roundToInt()}" },
                    subtitleFor = { _, _ -> if (isSwedish) "Besök / spår" else "Visits / tracks" }
                )
            }
            // Show connected tiles immediately; hide disconnected companion tiles from the main Bento grid
            // so the user only sees clean live/synced numbers (unconnected apps appear in the Connect section below).
            if (tile.connected) {
                kpiTiles += tile
            }
        }

        // Add any individually pinned counters right into the KPI grid
        for (counter in counterState.counters) {
            if (counter.id !in pinnedCounterIds) continue
            val cur = counterTotalsInPeriod[counter] ?: 0
            val prev = counterTotalsInPrev[counter] ?: 0
            kpiTiles += OverviewKpiTile(
                id = "counter:${counter.id}",
                source = TrackerSourceId.COUNTERS,
                label = counter.name,
                value = formatInt(cur),
                subtitle = if (period == OverviewPeriod.ALL) {
                    if (isSwedish) "Totalt alla dagar" else "All-time total"
                } else {
                    if (isSwedish) "Totalt ${counter.totalCount()}" else "All-time ${counter.totalCount()}"
                },
                deltaLabel = formatDelta(cur.toDouble(), prev.toDouble(), window.prevStart != null),
                absoluteDeltaLabel = if (window.prevStart != null) signedDifference(cur.toDouble() - prev) { formatInt(it.roundToInt()) } else null,
                connected = true,
                accentArgb = counterChartAccentArgb(counter.colorIndex)
            )
        }

        // Build per-source breakdown summaries
        val sourceSummaries = TrackerSourceId.entries
            .filter { includeSauce || it != TrackerSourceId.SAUCE }
            .map { source ->
            if (source == TrackerSourceId.COUNTERS) {
                OverviewSourceSummary(
                    source = source,
                    connected = true,
                    isLive = true,
                    importedAtEpochMillis = null,
                    headlineValue = if (isSwedish) "$totalCounterEventsInPeriod loggar" else "$totalCounterEventsInPeriod logs",
                    subtitle = if (isSwedish) {
                        "$activeCountersInPeriod av ${counterState.counters.size} aktiva · bäst svit $bestStreak d"
                    } else {
                        "$activeCountersInPeriod of ${counterState.counters.size} active · top streak ${bestStreak}d"
                    },
                    periodEventCount = totalCounterEventsInPeriod
                )
            } else {
                val snap = visibleCompanions[source]
                val entries = parsedCompanion[source].orEmpty().filter { inWindow(it.first, window.start, window.end) }
                if (snap == null) {
                    OverviewSourceSummary(
                        source = source,
                        connected = false,
                        isLive = false,
                        importedAtEpochMillis = null,
                        headlineValue = if (isSwedish) "Ej kopplad" else "Not connected",
                        subtitle = if (source == TrackerSourceId.HEALTH) {
                            if (isSwedish) "Anslut för sömn, HRV, puls & steg" else "Connect for sleep, HRV, heart rate & steps"
                        } else {
                            if (isSwedish) "Läs in backup (.json/.zip) för att inkludera" else "Import backup (.json/.zip) to include"
                        },
                        periodEventCount = 0
                    )
                } else {
                    val sumPrimary = entries.sumOf { it.second.primaryValue }
                    val sumSecondary = entries.sumOf { it.second.secondaryValue }
                    val sumEvents = entries.sumOf { it.second.eventCount }
                    val headline = when (source) {
                        TrackerSourceId.BOOK -> if (isSwedish) "${sumPrimary.roundToInt()} sidor · ${formatMinutes(sumSecondary.roundToInt())}" else "${sumPrimary.roundToInt()} pages · ${formatMinutes(sumSecondary.roundToInt())}"
                        TrackerSourceId.CAFFEINE -> "${sumPrimary.roundToInt()} mg · $sumEvents ${if (isSwedish) "drycker" else "drinks"}"
                        TrackerSourceId.SAUCE -> if (isSwedish) "$sumEvents loggade · ${snap.totalLibraryCount} sparade" else "$sumEvents logged · ${snap.totalLibraryCount} saved"
                        TrackerSourceId.STOCK -> if (isSwedish) "$sumEvents transaktioner · ${snap.totalLibraryCount} innehav" else "$sumEvents transactions · ${snap.totalLibraryCount} holdings"
                        TrackerSourceId.MAP -> "${formatDecimal(sumPrimary)} km · $sumEvents ${if (isSwedish) "besök" else "visits"}"
                        TrackerSourceId.HEALTH -> {
                            val sleepValues = entries.mapNotNull { it.second.extraMetrics[OverviewMetricId.HEALTH_SLEEP]?.takeIf { v -> v > 0.0 } }
                            val hrvValues = entries.mapNotNull { it.second.extraMetrics[OverviewMetricId.HEALTH_HRV]?.takeIf { v -> v > 0.0 } }
                            val stepTotal = entries.sumOf { it.second.extraMetrics[OverviewMetricId.HEALTH_STEPS] ?: 0.0 }.roundToInt()
                            val parts = buildList {
                                if (sleepValues.isNotEmpty()) add(formatMinutes(sleepValues.average().roundToInt()))
                                if (hrvValues.isNotEmpty()) add("${formatDecimal(hrvValues.average())} ms HRV")
                                if (stepTotal > 0 && size < 2) add("$stepTotal ${if (isSwedish) "steg" else "steps"}")
                            }
                            if (parts.isNotEmpty()) parts.joinToString(" · ")
                            else if (isSwedish) "${snap.activeDaysCount} dagar synkade" else "${snap.activeDaysCount} days synced"
                        }
                        TrackerSourceId.COUNTERS -> ""
                    }
                    OverviewSourceSummary(
                        source = source,
                        connected = true,
                        isLive = snap.isLive,
                        importedAtEpochMillis = snap.importedAtEpochMillis,
                        headlineValue = headline,
                        subtitle = if (source == TrackerSourceId.HEALTH && snap.isLive) {
                            if (isSwedish) "Health Connect · ${snap.activeDaysCount} dagar synkade"
                            else "Health Connect · ${snap.activeDaysCount} days synced"
                        } else if (source == TrackerSourceId.SAUCE && snap.isLive) {
                            val recent = snap.dailyBuckets.values.filter {
                                val date = LocalDate.parse(it.date)
                                inWindow(date, today.minusDays(6), today)
                            }
                            val read = recent.sumOf { it.eventCount }
                            val booru = recent.sumOf { it.extraMetrics[OverviewMetricId.SAUCE_BOORU_LIKED] ?: 0.0 }.roundToInt()
                            val manga = recent.sumOf { it.extraMetrics[OverviewMetricId.SAUCE_MANGA_PAGES] ?: 0.0 }.roundToInt()
                            val parts = buildList {
                                add(if (isSwedish) "$read NHentai" else "$read NHentai")
                                if (booru > 0) add(if (isSwedish) "$booru Booru" else "$booru Booru")
                                if (manga > 0) add(if (isSwedish) "$manga mangasidor" else "$manga manga pages")
                            }
                            val week = if (isSwedish) "Senaste 7 dagar: ${parts.joinToString(" · ")}"
                            else "Last 7 days: ${parts.joinToString(" · ")}"
                            val latest = snap.dailyBuckets.values.filter { bucketActivityCount(it) > 0 }.maxOfOrNull { it.date }
                            val lastRead = latest?.let { if (isSwedish) "Senaste aktivitet: $it" else "Latest activity: $it" }
                            listOfNotNull(week, lastRead).joinToString("\n")
                        } else if (snap.isLive) {
                            if (isSwedish) "Synkad i realtid" else "Synced live"
                        } else {
                            snap.sourceFileName ?: if (isSwedish) "${snap.activeDaysCount} aktiva dagar sparade" else "${snap.activeDaysCount} active days cached"
                        },
                        periodEventCount = sumEvents
                    )
                }
            }
        }

        val allRelationOptions = buildAllRelationOptions(
            counterState = counterState,
            relationSeries = relationSeries
        )

        val heatmapWeeks = buildHeatmapWeeks(
            today = today,
            counterEventsByDate = counterEventsByDate,
            parsedCompanion = parsedCompanion
        )

        val insights = buildInsights(
            period = period,
            window = window,
            today = today,
            counterEventsByDate = counterEventsByDate,
            parsedCompanion = parsedCompanion,
            sourcePeriodEvents = sourcePeriodEvents,
            activeDaysInPeriod = activeDates.size,
            allRelationOptions = allRelationOptions,
            isSwedish = isSwedish
        )

        return OverviewSummary(
            period = period,
            periodLabel = window.label,
            startDate = window.start,
            endDate = effectiveEnd.takeIf { window.end != null },
            canStepForward = window.canStepForward,
            isCurrentPeriod = window.isCurrent,
            totalEventsInPeriod = totalEvents,
            activeSourcesCount = activeSources.size,
            activeDaysInPeriod = activeDates.size,
            chartBars = chartBars,
            activeChartSources = chartSources,
            chartLegend = chartLegend,
            kpiTiles = kpiTiles,
            sourceSummaries = sourceSummaries,
            heatmapWeeks = heatmapWeeks,
            insights = insights,
            relationSeries = relationSeries.mapValues { (_, values) ->
                values.filterKeys { !it.isAfter(today) && inWindow(it, window.start, window.end) }
            },
            allRelationOptions = allRelationOptions
        )
    }

    private fun buildAllRelationOptions(
        counterState: CounterStoreState,
        relationSeries: Map<OverviewMetricId, Map<LocalDate, Double>>
    ): List<RelationSeriesOption> {
        val options = mutableListOf<RelationSeriesOption>()
        // 1. Companion & aggregate daily series (full history, independent of top Day/Week selector)
        for (metric in OverviewMetricId.entries) {
            val values = relationSeries[metric]?.filterValues { it > 0.0 } ?: continue
            if (values.isEmpty()) continue
            options += RelationSeriesOption(
                key = metric.storageKey,
                source = metric.source,
                labelSv = metric.labelSv,
                labelEn = metric.labelEn,
                accentArgb = metric.source.accentArgb,
                metricId = metric,
                valuesByDate = values
            )
        }
        // 2. Individual named counters
        for (counter in counterState.counters) {
            val byDate = linkedMapOf<LocalDate, Double>()
            for ((dateStr, count) in counter.dailyCounts) {
                if (count <= 0 || dateStr in counter.excludedStatsDates) continue
                val date = CounterStatsCalculator.parseLocalDateOrNull(dateStr) ?: continue
                byDate[date] = count.toDouble()
            }
            if (byDate.isEmpty()) continue
            options += RelationSeriesOption(
                key = "counter:${counter.id}",
                source = TrackerSourceId.COUNTERS,
                labelSv = counter.name,
                labelEn = counter.name,
                accentArgb = counterChartAccentArgb(counter.colorIndex),
                metricId = null,
                valuesByDate = byDate
            )
        }
        return options
    }

    private fun buildHeatmapWeeks(
        today: LocalDate,
        counterEventsByDate: Map<LocalDate, Int>,
        parsedCompanion: Map<TrackerSourceId, List<Pair<LocalDate, CompanionDailyBucket>>>
    ): List<List<OverviewHeatmapDay>> {
        val weeksCount = 52
        val currentWeekMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val startMonday = currentWeekMonday.minusWeeks((weeksCount - 1).toLong())

        val combinedByDate = hashMapOf<LocalDate, Int>()
        counterEventsByDate.forEach { (d, c) ->
            if (c > 0) combinedByDate[d] = (combinedByDate[d] ?: 0) + c
        }
        parsedCompanion.values.forEach { list ->
            list.forEach { (d, b) ->
                val ev = bucketActivityCount(b)
                if (ev > 0) combinedByDate[d] = (combinedByDate[d] ?: 0) + ev
            }
        }

        // Compute non-zero values inside the heatmap window to calibrate levels 1..4 cleanly
        val windowCounts = mutableListOf<Int>()
        var cursor = startMonday
        while (!cursor.isAfter(today)) {
            val c = combinedByDate[cursor] ?: 0
            if (c > 0) windowCounts += c
            cursor = cursor.plusDays(1)
        }
        windowCounts.sort()
        val p25 = windowCounts.getOrNull(windowCounts.size / 4) ?: 1
        val p50 = windowCounts.getOrNull(windowCounts.size / 2) ?: 2
        val p75 = windowCounts.getOrNull((windowCounts.size * 3) / 4) ?: 4

        fun levelFor(count: Int): Int = when {
            count <= 0 -> 0
            count <= p25 -> 1
            count <= p50 -> 2
            count <= p75 -> 3
            else -> 4
        }

        val weeks = mutableListOf<List<OverviewHeatmapDay>>()
        for (w in 0 until weeksCount) {
            val weekStart = startMonday.plusWeeks(w.toLong())
            val days = (0 until 7).map { offset ->
                val day = weekStart.plusDays(offset.toLong())
                val future = day.isAfter(today)
                val total = if (future) 0 else (combinedByDate[day] ?: 0)
                OverviewHeatmapDay(
                    date = day,
                    totalEvents = total,
                    intensityLevel = if (future) 0 else levelFor(total),
                    isFuture = future
                )
            }
            weeks += days
        }
        return weeks
    }

    private fun buildInsights(
        period: OverviewPeriod,
        window: PeriodWindow,
        today: LocalDate,
        counterEventsByDate: Map<LocalDate, Int>,
        parsedCompanion: Map<TrackerSourceId, List<Pair<LocalDate, CompanionDailyBucket>>>,
        sourcePeriodEvents: Map<TrackerSourceId, Int>,
        activeDaysInPeriod: Int,
        allRelationOptions: List<RelationSeriesOption>,
        isSwedish: Boolean
    ): List<OverviewInsight> {
        val insights = mutableListOf<OverviewInsight>()

        // 1. Strongest weekday across all trackers combined (last 90 days)
        val cutoff90 = today.minusDays(89)
        val combinedRecent = hashMapOf<LocalDate, Int>()
        counterEventsByDate.forEach { (d, c) ->
            if (!d.isBefore(cutoff90) && !d.isAfter(today) && c > 0) {
                combinedRecent[d] = (combinedRecent[d] ?: 0) + c
            }
        }
        parsedCompanion.values.forEach { list ->
            list.forEach { (d, b) ->
                val ev = bucketActivityCount(b)
                if (!d.isBefore(cutoff90) && !d.isAfter(today) && ev > 0) {
                    combinedRecent[d] = (combinedRecent[d] ?: 0) + ev
                }
            }
        }
        if (combinedRecent.size >= 3) {
            val byDow = combinedRecent.entries.groupBy { it.key.dayOfWeek }
            val bestDow = byDow.maxByOrNull { (_, entries) -> entries.map { it.value }.average() }
            if (bestDow != null) {
                val avg = bestDow.value.map { it.value }.average()
                val dowName = weekdayFullName(bestDow.key, isSwedish)
                val text = if (isSwedish) {
                    "$dowName är din starkaste dag — snitt ${formatDecimal(avg)} loggar."
                } else {
                    "$dowName is your strongest day — averaging ${formatDecimal(avg)} logs."
                }
                insights += OverviewInsight("best-weekday", TrackerSourceId.COUNTERS.accentArgb, text)
            }
        }

        // 2. Period consistency OR top source today
        val totalPeriod = sourcePeriodEvents.values.sum()
        if (period != OverviewPeriod.DAY && window.start != null && window.end != null && activeDaysInPeriod > 0) {
            val cappedEnd = if (window.end.isAfter(today)) today else window.end
            val totalDays = (java.time.temporal.ChronoUnit.DAYS.between(window.start, cappedEnd) + 1L).toInt().coerceAtLeast(1)
            val pct = ((activeDaysInPeriod.toDouble() / totalDays.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            val text = if (isSwedish) {
                "Aktiv $activeDaysInPeriod av $totalDays dagar i perioden ($pct% kontinuitet)."
            } else {
                "Active $activeDaysInPeriod of $totalDays days in this period ($pct% consistency)."
            }
            insights += OverviewInsight("consistency", 0xFF43A047L, text)
        } else if (totalPeriod > 0) {
            val topSrc = sourcePeriodEvents.maxByOrNull { it.value }
            if (topSrc != null && topSrc.value > 0) {
                val share = ((topSrc.value.toDouble() / totalPeriod.toDouble()) * 100.0).roundToInt()
                val text = if (isSwedish) {
                    "${topSrc.key.label(true)} stod för $share% av dagens aktivitet."
                } else {
                    "${topSrc.key.label(false)} accounted for $share% of today's activity."
                }
                insights += OverviewInsight("top-source", topSrc.key.accentArgb, text)
            }
        }

        // 3. Automatically discovered cross-tracker relationships across apps & counters
        insights += discoverAutomaticRelationInsights(
            options = allRelationOptions,
            today = today,
            isSwedish = isSwedish,
            maxInsights = 3
        )

        return insights.take(5)
    }

    private fun weekdayFullName(dow: DayOfWeek, isSwedish: Boolean): String {
        return if (isSwedish) {
            when (dow) {
                DayOfWeek.MONDAY -> "Måndag"
                DayOfWeek.TUESDAY -> "Tisdag"
                DayOfWeek.WEDNESDAY -> "Onsdag"
                DayOfWeek.THURSDAY -> "Torsdag"
                DayOfWeek.FRIDAY -> "Fredag"
                DayOfWeek.SATURDAY -> "Lördag"
                DayOfWeek.SUNDAY -> "Söndag"
            }
        } else {
            when (dow) {
                DayOfWeek.MONDAY -> "Monday"
                DayOfWeek.TUESDAY -> "Tuesday"
                DayOfWeek.WEDNESDAY -> "Wednesday"
                DayOfWeek.THURSDAY -> "Thursday"
                DayOfWeek.FRIDAY -> "Friday"
                DayOfWeek.SATURDAY -> "Saturday"
                DayOfWeek.SUNDAY -> "Sunday"
            }
        }
    }

    private fun buildCompanionTile(
        metric: OverviewMetricId,
        snap: CompanionAppSnapshot?,
        entries: List<Pair<LocalDate, CompanionDailyBucket>>,
        window: PeriodWindow,
        isSwedish: Boolean,
        extract: (CompanionDailyBucket) -> Double,
        formatValue: (Double) -> String,
        subtitleFor: (Double, Int) -> String
    ): OverviewKpiTile {
        if (snap == null) return disconnectedTile(metric, isSwedish)
        val inPeriod = entries.filter { inWindow(it.first, window.start, window.end) }
        val curSum = inPeriod.sumOf { extract(it.second) }
        val activeDays = inPeriod.count { extract(it.second) > 0.0 }
        val prevSum = if (window.prevStart != null && window.prevEnd != null) {
            entries.filter { inWindow(it.first, window.prevStart, window.prevEnd) }.sumOf { extract(it.second) }
        } else {
            0.0
        }
        return OverviewKpiTile(
            id = metric.storageKey,
            source = metric.source,
            label = metric.label(isSwedish),
            value = formatValue(curSum),
            subtitle = subtitleFor(curSum, activeDays),
            deltaLabel = formatDelta(curSum, prevSum, window.prevStart != null),
            absoluteDeltaLabel = if (window.prevStart != null) signedDifference(curSum - prevSum, formatValue) else null,
            connected = true
        )
    }

    private fun disconnectedTile(metric: OverviewMetricId, isSwedish: Boolean): OverviewKpiTile {
        return OverviewKpiTile(
            id = metric.storageKey,
            source = metric.source,
            label = metric.label(isSwedish),
            value = "–",
            subtitle = if (isSwedish) "Ej kopplad" else "Not connected",
            connected = false
        )
    }

    private val mapModes = setOf(OverviewMetricId.MAP_WALK, OverviewMetricId.MAP_BIKE, OverviewMetricId.MAP_CAR)
    private val stockValues = setOf(OverviewMetricId.STOCK_PORTFOLIO, OverviewMetricId.STOCK_FUNDS, OverviewMetricId.STOCK_ALL)
    private val healthAverageMetrics = setOf(
        OverviewMetricId.HEALTH_SLEEP,
        OverviewMetricId.HEALTH_BEDTIME,
        OverviewMetricId.HEALTH_WAKE_TIME,
        OverviewMetricId.HEALTH_HRV,
        OverviewMetricId.HEALTH_RESTING_HR,
        OverviewMetricId.HEALTH_HEART_RATE
    )
    private val healthAllMetrics = healthAverageMetrics + setOf(
        OverviewMetricId.HEALTH_STEPS,
        OverviewMetricId.HEALTH_ACTIVE_CALORIES
    )

    private fun signedDifference(change: Double, format: (Double) -> String): String {
        val sign = if (change > 0) "+" else if (change < 0) "−" else ""
        return sign + format(kotlin.math.abs(change))
    }

    private fun buildExtendedTile(
        metric: OverviewMetricId,
        series: Map<LocalDate, Double>,
        window: PeriodWindow,
        isSwedish: Boolean,
        bedtimeSeries: Map<LocalDate, Double>? = null,
        wakeTimeSeries: Map<LocalDate, Double>? = null
    ): OverviewKpiTile {
        if (series.isEmpty()) return disconnectedTile(metric, isSwedish)
        val valuation = metric in stockValues
        val averaged = metric in healthAverageMetrics
        val clockTime = metric == OverviewMetricId.HEALTH_BEDTIME || metric == OverviewMetricId.HEALTH_WAKE_TIME
        fun periodValue(sourceSeries: Map<LocalDate, Double>, start: LocalDate?, end: LocalDate?): Double? {
            val values = sourceSeries.filterKeys { inWindow(it, start, end) }
            return when {
                valuation -> values.maxByOrNull { it.key }?.value
                averaged -> values.values.filter { it > 0.0 }.takeIf { it.isNotEmpty() }?.average()
                else -> values.values.sum()
            }
        }
        val current = periodValue(series, window.start, window.end)
        val previous = if (window.prevStart != null) periodValue(series, window.prevStart, window.prevEnd) else null
        fun formatted(value: Double): String = when {
            valuation -> "${formatDecimal(value)} SEK"
            metric in mapModes -> "${formatDecimal(value)} km"
            metric == OverviewMetricId.SAUCE_MANGA_PAGES -> "${formatInt(value.roundToInt())} ${if (isSwedish) "sidor" else "pages"}"
            metric == OverviewMetricId.HEALTH_SLEEP -> formatMinutes(value.roundToInt())
            clockTime -> formatClockMinutes(value.roundToInt())
            metric == OverviewMetricId.HEALTH_HRV -> "${formatDecimal(value)} ms"
            metric == OverviewMetricId.HEALTH_RESTING_HR || metric == OverviewMetricId.HEALTH_HEART_RATE -> "${value.roundToInt()} bpm"
            metric == OverviewMetricId.HEALTH_ACTIVE_CALORIES -> "${formatInt(value.roundToInt())} kcal"
            else -> formatInt(value.roundToInt())
        }
        val sleepRangeDetail = if (metric == OverviewMetricId.HEALTH_SLEEP && current != null) {
            val avgBed = bedtimeSeries?.let { periodValue(it, window.start, window.end) }
            val avgWake = wakeTimeSeries?.let { periodValue(it, window.start, window.end) }
            if (avgBed != null && avgWake != null) {
                "${formatClockMinutes(avgBed.roundToInt())}–${formatClockMinutes(avgWake.roundToInt())}"
            } else {
                null
            }
        } else {
            null
        }
        return OverviewKpiTile(
            id = metric.storageKey, source = metric.source, label = metric.label(isSwedish),
            value = current?.let(::formatted) ?: "–",
            subtitle = when {
                valuation -> if (isSwedish) "Senaste värde i perioden" else "Latest value in period"
                metric in mapModes -> if (isSwedish) "Sträcka i perioden" else "Distance in period"
                metric == OverviewMetricId.SAUCE_BOORU_LIKED -> if (isSwedish) "Gillade i perioden" else "Liked in period"
                metric == OverviewMetricId.SAUCE_MANGA_PAGES -> if (isSwedish) "Lästa mangasidor" else "Manga pages read"
                metric == OverviewMetricId.HEALTH_SLEEP -> if (isSwedish) "Snitt per natt" else "Avg per night"
                metric == OverviewMetricId.HEALTH_BEDTIME -> if (isSwedish) "Snitt läggdags" else "Avg bedtime"
                metric == OverviewMetricId.HEALTH_WAKE_TIME -> if (isSwedish) "Snitt uppvaknande" else "Avg wake time"
                metric in healthAverageMetrics -> if (isSwedish) "Snitt i perioden" else "Period average"
                metric == OverviewMetricId.HEALTH_STEPS -> if (isSwedish) "Steg i perioden" else "Steps in period"
                metric == OverviewMetricId.HEALTH_ACTIVE_CALORIES -> if (isSwedish) "Aktiva kalorier" else "Active calories"
                else -> if (isSwedish) "Importerade i perioden" else "Imported in period"
            },
            deltaLabel = if (current != null && previous != null && !clockTime) formatDelta(current, previous, true) else null,
            absoluteDeltaLabel = if (current != null && previous != null) {
                if (clockTime) {
                    signedDifference(current - previous) { formatMinutes(it.roundToInt()) }
                } else {
                    signedDifference(current - previous, ::formatted)
                }
            } else {
                null
            },
            trailingDetail = sleepRangeDetail
        )
    }

    private fun bucketActivityCount(bucket: CompanionDailyBucket): Int {
        val extraEvents = (bucket.extraMetrics[OverviewMetricId.SAUCE_BOORU_LIKED]?.roundToInt() ?: 0) +
            (if ((bucket.extraMetrics[OverviewMetricId.SAUCE_MANGA_PAGES] ?: 0.0) > 0.0) 1 else 0) +
            (bucket.extraMetrics[OverviewMetricId.SAUCE_IMPORTED]?.roundToInt() ?: 0)
        return (bucket.eventCount + extraEvents).coerceAtLeast(if (bucket.primaryValue > 0.0) 1 else 0)
    }

    private fun buildDailySeries(
        counterEvents: Map<LocalDate, Int>,
        companion: Map<TrackerSourceId, List<Pair<LocalDate, CompanionDailyBucket>>>
    ): Map<OverviewMetricId, Map<LocalDate, Double>> {
        val result = linkedMapOf(OverviewMetricId.COUNTERS_TOTAL_LOGS to counterEvents.mapValues { it.value.toDouble() })
        fun add(metric: OverviewMetricId, value: (CompanionDailyBucket) -> Double?) {
            val days = companion[metric.source] ?: return
            val series = days.mapNotNull { (date, bucket) -> value(bucket)?.let { date to it } }.toMap()
            if (series.isNotEmpty()) result[metric] = series
        }
        add(OverviewMetricId.BOOK_PAGES) { it.primaryValue }
        add(OverviewMetricId.BOOK_TIME) { it.secondaryValue }
        add(OverviewMetricId.BOOK_SESSIONS) { it.eventCount.toDouble() }
        add(OverviewMetricId.CAFFEINE_MG) { it.primaryValue }
        add(OverviewMetricId.CAFFEINE_DRINKS) { it.eventCount.toDouble() }
        add(OverviewMetricId.CAFFEINE_PEAK_DAY) { it.primaryValue }
        add(OverviewMetricId.SAUCE_LOGGED) { it.eventCount.toDouble() }
        add(OverviewMetricId.STOCK_TRANSACTIONS) { it.eventCount.toDouble() }
        add(OverviewMetricId.STOCK_DIVIDENDS) { it.primaryValue }
        add(OverviewMetricId.MAP_DISTANCE) { it.primaryValue }
        add(OverviewMetricId.MAP_PLACES) { it.eventCount.toDouble() }
        (mapModes + stockValues + healthAllMetrics + setOf(
            OverviewMetricId.SAUCE_IMPORTED,
            OverviewMetricId.SAUCE_BOORU_LIKED,
            OverviewMetricId.SAUCE_MANGA_PAGES
        )).forEach { metric -> add(metric) { it.extraMetrics[metric] } }
        return result
    }

    private fun buildChartBars(
        period: OverviewPeriod,
        anchor: LocalDate,
        today: LocalDate,
        window: PeriodWindow,
        counterEventsByDate: Map<LocalDate, Int>,
        parsedCompanion: Map<TrackerSourceId, List<Pair<LocalDate, CompanionDailyBucket>>>,
        chartSeries: Map<OverviewMetricId, Map<LocalDate, Double>>,
        pinnedCounters: List<PinnedCounterSeries>,
        isSwedish: Boolean
    ): ChartBuildResult {
        val locale = if (isSwedish) SvLocale else EnLocale
        val enabledSources = chartSeries.keys.mapTo(mutableSetOf()) { it.source }.apply {
            if (pinnedCounters.isNotEmpty()) add(TrackerSourceId.COUNTERS)
        }
        val companionBySourceAndDate = parsedCompanion.mapValues { (_, list) ->
            list.associate { (d, b) -> d to bucketActivityCount(b) }
        }

        fun barForRange(label: String, start: LocalDate, end: LocalDate, selected: Boolean): OverviewChartBar {
            val rangeEnd = minOf(end, today)
            val metricReadings = chartSeries.mapNotNull { (metric, series) ->
                val samples = series.filterKeys { inWindow(it, start, rangeEnd) }
                if (samples.isEmpty()) return@mapNotNull null
                val value = when (metric) {
                    in stockValues -> samples.maxByOrNull { it.key }!!.value
                    in healthAverageMetrics -> samples.values.average()
                    OverviewMetricId.CAFFEINE_PEAK_DAY -> samples.values.max()
                    else -> samples.values.sum()
                }
                OverviewChartReading(metric, value)
            }
            val pinnedReadings = pinnedCounters.mapNotNull { counter ->
                val sum = counter.valuesByDate.entries.sumOf { (d, v) ->
                    if (inWindow(d, start, rangeEnd)) v else 0.0
                }
                if (sum <= 0.0) return@mapNotNull null
                OverviewChartReading(
                    metric = OverviewMetricId.COUNTERS_TOTAL_LOGS,
                    value = sum,
                    customKey = counter.key,
                    customLabel = counter.label,
                    customAccentArgb = counter.accentArgb
                )
            }
            val readings = metricReadings + pinnedReadings
            val sourcesWithActivity = readings.filter { it.value > 0.0 }.map { it.metric.source }.toSet()
            val counts = TrackerSourceId.entries.mapNotNull { source ->
                if (source !in enabledSources || source !in sourcesWithActivity) return@mapNotNull null
                val dateMap = if (source == TrackerSourceId.COUNTERS) counterEventsByDate else companionBySourceAndDate[source].orEmpty()
                val count = dateMap.entries.sumOf { (date, value) ->
                    if (inWindow(date, start, rangeEnd)) value else 0
                }
                (source to count).takeIf { count > 0 }
            }
            return OverviewChartBar(label, counts.sumOf { it.second }, selected, counts, start, readings = readings)
        }

        val bars = mutableListOf<OverviewChartBar>()
        when (period) {
            OverviewPeriod.DAY -> {
                // Show 7-day window ending at anchor so a single day has visual context
                val dowFmt = DateTimeFormatter.ofPattern("EE", locale)
                for (offset in 6 downTo 0) {
                    val day = anchor.minusDays(offset.toLong())
                    bars += barForRange(day.format(dowFmt).replace(".", "").take(2).replaceFirstChar { it.uppercase(locale) }, day, day, day == anchor)
                }
            }

            OverviewPeriod.WEEK -> {
                val weekStart = window.start ?: anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val dowFmt = DateTimeFormatter.ofPattern("EE", locale)
                for (i in 0 until 7) {
                    val day = weekStart.plusDays(i.toLong())
                    bars += barForRange(day.format(dowFmt).replace(".", "").take(2).replaceFirstChar { it.uppercase(locale) }, day, day, day == today)
                }
            }

            OverviewPeriod.MONTH -> {
                val ym = YearMonth.from(anchor)
                val daysInMonth = ym.lengthOfMonth()
                for (dayNum in 1..daysInMonth) {
                    val day = ym.atDay(dayNum)
                    val label = if (dayNum == 1 || dayNum % 5 == 0 || dayNum == daysInMonth) "$dayNum" else ""
                    bars += barForRange(label, day, day, day == today)
                }
            }

            OverviewPeriod.YEAR -> {
                val year = anchor.year
                val monthFmt = DateTimeFormatter.ofPattern("MMM", locale)
                for (m in 1..12) {
                    val ym = YearMonth.of(year, m)
                    bars += barForRange(ym.atDay(1).format(monthFmt).replace(".", "").take(1).uppercase(locale), ym.atDay(1), ym.atEndOfMonth(), ym == YearMonth.from(today))
                }
            }

            OverviewPeriod.ALL -> {
                // Show last 12 months through today
                val endYm = YearMonth.from(today)
                val monthFmt = DateTimeFormatter.ofPattern("MMM", locale)
                for (offset in 11 downTo 0) {
                    val ym = endYm.minusMonths(offset.toLong())
                    bars += barForRange(ym.atDay(1).format(monthFmt).replace(".", "").take(1).uppercase(locale), ym.atDay(1), ym.atEndOfMonth(), ym == endYm)
                }
            }
        }

        val peaksByKey = bars.flatMap { it.readings }
            .groupBy { it.readingKey }
            .mapValues { (_, readings) -> readings.maxOf { it.value } }
            .filterValues { it > 0.0 }

        // Per-source normalized series counts (for backwards-compatible relativeSegments)
        val sourceSeriesCount = bars.flatMap { it.readings }
            .filter { it.readingKey in peaksByKey }
            .groupBy { it.metric.source }
            .mapValues { (_, list) -> list.map { it.readingKey }.distinct().size }

        // Per-source catalog-only series counts (for coloredSegments where pinned counters are distinct segments)
        val catalogSeriesCount = bars.flatMap { it.readings }
            .filter { it.customKey == null && it.readingKey in peaksByKey }
            .groupBy { it.metric.source }
            .mapValues { (_, list) -> list.map { it.readingKey }.distinct().size }

        val pinnedOrder = pinnedCounters.mapIndexed { idx, c -> c.key to idx }.toMap()

        val relativeBars = bars.map { bar ->
            val sourceWeights = bar.readings.groupBy { it.metric.source }.mapNotNull { (source, readings) ->
                val scores = readings.sumOf { reading -> peaksByKey[reading.readingKey]?.let { reading.value / it } ?: 0.0 }
                val weight = scores / (sourceSeriesCount[source] ?: 1)
                (source to weight.toFloat()).takeIf { weight > 0.0 }
            }.sortedBy { it.first.ordinal }

            val catalogSegments = bar.readings
                .filter { it.customKey == null }
                .groupBy { it.metric.source }
                .mapNotNull { (source, readings) ->
                    val scores = readings.sumOf { reading -> peaksByKey[reading.readingKey]?.let { reading.value / it } ?: 0.0 }
                    val weight = scores / (catalogSeriesCount[source] ?: 1)
                    if (weight <= 0.0) null else OverviewChartSegment(
                        key = source.storageKey,
                        label = source.label(isSwedish),
                        accentArgb = source.accentArgb,
                        weight = weight.toFloat()
                    )
                }
                .sortedBy { seg -> TrackerSourceId.fromStorageKey(seg.key)?.ordinal ?: 99 }

            val counterSegments = bar.readings
                .filter { it.customKey != null }
                .mapNotNull { reading ->
                    val peak = peaksByKey[reading.readingKey] ?: return@mapNotNull null
                    val weight = reading.value / peak
                    if (weight <= 0.0) null else OverviewChartSegment(
                        key = reading.customKey!!,
                        label = reading.customLabel ?: reading.metric.label(isSwedish),
                        accentArgb = reading.customAccentArgb ?: TrackerSourceId.COUNTERS.accentArgb,
                        weight = weight.toFloat()
                    )
                }
                .sortedBy { pinnedOrder[it.key] ?: 99 }

            // Place pinned counter segments right after the Counters aggregate segment (if present)
            val orderedColored = buildList {
                val countersSeg = catalogSegments.firstOrNull { it.key == TrackerSourceId.COUNTERS.storageKey }
                if (countersSeg != null) add(countersSeg)
                addAll(counterSegments)
                addAll(catalogSegments.filter { it.key != TrackerSourceId.COUNTERS.storageKey })
            }

            bar.copy(
                relativeSegments = sourceWeights,
                coloredSegments = orderedColored
            )
        }

        val activeSources = relativeBars.flatMap { it.relativeSegments.map { segment -> segment.first } }.distinct()
        val legendSeen = linkedMapOf<String, OverviewChartLegendItem>()
        // Stable legend order: Counters -> Pinned Counters -> Other companion sources
        val allSegs = relativeBars.flatMap { it.coloredSegments }.associateBy { it.key }
        allSegs[TrackerSourceId.COUNTERS.storageKey]?.let {
            legendSeen[it.key] = OverviewChartLegendItem(it.key, it.label, it.accentArgb)
        }
        pinnedCounters.forEach { counter ->
            allSegs[counter.key]?.let {
                legendSeen[it.key] = OverviewChartLegendItem(it.key, it.label, it.accentArgb)
            }
        }
        TrackerSourceId.entries.filter { it != TrackerSourceId.COUNTERS }.forEach { source ->
            allSegs[source.storageKey]?.let {
                legendSeen[it.key] = OverviewChartLegendItem(it.key, it.label, it.accentArgb)
            }
        }

        return ChartBuildResult(relativeBars, activeSources, legendSeen.values.toList())
    }

    private fun resolveWindow(
        period: OverviewPeriod,
        anchor: LocalDate,
        today: LocalDate,
        isSwedish: Boolean
    ): PeriodWindow {
        val locale = if (isSwedish) SvLocale else EnLocale
        return when (period) {
            OverviewPeriod.DAY -> {
                val fmt = DateTimeFormatter.ofPattern("d MMM yyyy", locale)
                val label = when (anchor) {
                    today -> if (isSwedish) "Idag · ${anchor.format(DateTimeFormatter.ofPattern("d MMM", locale))}" else "Today · ${anchor.format(DateTimeFormatter.ofPattern("MMM d", locale))}"
                    today.minusDays(1) -> if (isSwedish) "Igår · ${anchor.format(DateTimeFormatter.ofPattern("d MMM", locale))}" else "Yesterday · ${anchor.format(DateTimeFormatter.ofPattern("MMM d", locale))}"
                    else -> anchor.format(fmt)
                }
                PeriodWindow(
                    start = anchor,
                    end = anchor,
                    prevStart = anchor.minusDays(1),
                    prevEnd = anchor.minusDays(1),
                    label = label,
                    isCurrent = anchor == today,
                    canStepForward = anchor.isBefore(today)
                )
            }

            OverviewPeriod.WEEK -> {
                val start = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val end = start.plusDays(6)
                val weekNum = start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
                val todayStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val isCurrent = start == todayStart
                val shortFmt = DateTimeFormatter.ofPattern("d MMM", locale)
                val label = if (isSwedish) {
                    "Vecka $weekNum · ${start.format(shortFmt)}–${end.format(shortFmt)}"
                } else {
                    "Week $weekNum · ${start.format(shortFmt)}–${end.format(shortFmt)}"
                }
                val prevStart = start.minusWeeks(1)
                val prevEnd = if (isCurrent) {
                    val elapsedDays = java.time.temporal.ChronoUnit.DAYS.between(start, today).coerceIn(0L, 6L)
                    prevStart.plusDays(elapsedDays)
                } else {
                    end.minusWeeks(1)
                }
                PeriodWindow(
                    start = start,
                    end = end,
                    prevStart = prevStart,
                    prevEnd = prevEnd,
                    label = label,
                    isCurrent = isCurrent,
                    canStepForward = start.isBefore(todayStart)
                )
            }

            OverviewPeriod.MONTH -> {
                val ym = YearMonth.from(anchor)
                val prevYm = ym.minusMonths(1)
                val fmt = DateTimeFormatter.ofPattern("LLLL yyyy", locale)
                val label = ym.atDay(1).format(fmt).replaceFirstChar { it.uppercase(locale) }
                val todayYm = YearMonth.from(today)
                val isCurrent = ym == todayYm
                val prevStart = prevYm.atDay(1)
                val prevEnd = if (isCurrent) {
                    prevYm.atDay(minOf(today.dayOfMonth, prevYm.lengthOfMonth()))
                } else {
                    prevYm.atEndOfMonth()
                }
                PeriodWindow(
                    start = ym.atDay(1),
                    end = ym.atEndOfMonth(),
                    prevStart = prevStart,
                    prevEnd = prevEnd,
                    label = label,
                    isCurrent = isCurrent,
                    canStepForward = ym.isBefore(todayYm)
                )
            }

            OverviewPeriod.YEAR -> {
                val start = LocalDate.of(anchor.year, 1, 1)
                val end = LocalDate.of(anchor.year, 12, 31)
                val isCurrent = anchor.year == today.year
                val prevStart = start.minusYears(1)
                val prevEnd = if (isCurrent) {
                    val prevYearDays = LocalDate.of(anchor.year - 1, 12, 31).dayOfYear
                    prevStart.plusDays((minOf(today.dayOfYear, prevYearDays) - 1).coerceAtLeast(0).toLong())
                } else {
                    end.minusYears(1)
                }
                PeriodWindow(
                    start = start,
                    end = end,
                    prevStart = prevStart,
                    prevEnd = prevEnd,
                    label = anchor.year.toString(),
                    isCurrent = isCurrent,
                    canStepForward = anchor.year < today.year
                )
            }

            OverviewPeriod.ALL -> PeriodWindow(
                start = null,
                end = null,
                prevStart = null,
                prevEnd = null,
                label = if (isSwedish) "All historik" else "All time",
                isCurrent = true,
                canStepForward = false
            )
        }
    }

    private fun inWindow(date: LocalDate, start: LocalDate?, end: LocalDate?): Boolean {
        if (start != null && date.isBefore(start)) return false
        if (end != null && date.isAfter(end)) return false
        return true
    }

    private fun formatDelta(current: Double, previous: Double, hasPrev: Boolean): String? {
        if (!hasPrev || (current == 0.0 && previous == 0.0)) return null
        if (previous <= 0.0) return if (current > 0.0) "+100%" else null
        val pct = (((current - previous) / previous) * 100.0).roundToInt()
        return when {
            pct > 0 -> "+$pct%"
            pct < 0 -> "−${-pct}%"
            else -> "0%"
        }
    }

    private fun formatMinutes(minutes: Int): String {
        if (minutes <= 0) return "0m"
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun formatInt(value: Int): String = value.toString()

    private fun formatDecimal(value: Double): String {
        val rounded = (value * 10.0).roundToLong() / 10.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    private fun formatShortDay(date: LocalDate, isSwedish: Boolean): String {
        val locale = if (isSwedish) SvLocale else EnLocale
        return date.format(DateTimeFormatter.ofPattern("d MMM", locale))
    }
}
