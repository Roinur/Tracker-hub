package com.roinur.trackerhub.overview

import java.time.LocalDate

enum class TrackerSourceId(
    val storageKey: String,
    val labelSv: String,
    val labelEn: String,
    val accentArgb: Long
) {
    COUNTERS("counters", "Räknare", "Counters", 0xFF6384F7L),
    BOOK("book", "Book Tracker", "Book Tracker", 0xFF9B5C2EL),
    CAFFEINE("caffeine", "Caffeine Tracker", "Caffeine Tracker", 0xFF8D5B4CL),
    SAUCE("sauce", "Sauce Tracker", "Sauce Tracker", 0xFF176B5BL),
    STOCK("stock", "Stock Tracker", "Stock Tracker", 0xFF4267D9L),
    MAP("map", "Map Tracker", "Map Tracker", 0xFF53764BL),
    HEALTH("health", "Health Connect", "Health Connect", 0xFFD95B72L);

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        fun fromStorageKey(value: String?): TrackerSourceId? {
            return entries.firstOrNull { it.storageKey.equals(value, ignoreCase = true) }
        }
    }
}

enum class OverviewPeriod(val labelSv: String, val labelEn: String) {
    DAY("Dag", "Day"),
    WEEK("Vecka", "Week"),
    MONTH("Månad", "Month"),
    YEAR("År", "Year"),
    ALL("Totalt", "All");

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn
}

enum class OverviewMetricId(
    val storageKey: String,
    val source: TrackerSourceId,
    val labelSv: String,
    val labelEn: String,
    val defaultEnabled: Boolean
) {
    COUNTERS_TOTAL_LOGS("counters_total_logs", TrackerSourceId.COUNTERS, "Räknarloggar", "Counter logs", true),
    COUNTERS_ACTIVE_COUNT("counters_active_count", TrackerSourceId.COUNTERS, "Aktiva räknare", "Active counters", true),
    COUNTERS_BEST_STREAK("counters_best_streak", TrackerSourceId.COUNTERS, "Längsta svit", "Best streak", true),
    COUNTERS_TOP_COUNTER("counters_top_counter", TrackerSourceId.COUNTERS, "Mest aktiv räknare", "Top counter", false),

    BOOK_PAGES("book_pages", TrackerSourceId.BOOK, "Lästa sidor", "Pages read", true),
    BOOK_TIME("book_time", TrackerSourceId.BOOK, "Lästid", "Reading time", true),
    BOOK_SESSIONS("book_sessions", TrackerSourceId.BOOK, "Lässessioner", "Reading sessions", false),
    BOOK_LIBRARY("book_library", TrackerSourceId.BOOK, "Utlästa böcker", "Books finished", false),

    CAFFEINE_MG("caffeine_mg", TrackerSourceId.CAFFEINE, "Koffeinintag", "Caffeine intake", true),
    CAFFEINE_DRINKS("caffeine_drinks", TrackerSourceId.CAFFEINE, "Loggade drycker", "Drinks logged", true),
    CAFFEINE_PEAK_DAY("caffeine_peak_day", TrackerSourceId.CAFFEINE, "Högsta koffeindag", "Peak caffeine day", false),

    SAUCE_LOGGED("sauce_logged", TrackerSourceId.SAUCE, "NHentai lästa", "NHentai read", true),
    SAUCE_IMPORTED("sauce_imported", TrackerSourceId.SAUCE, "NHentai importerade", "NHentai imported", false),
    SAUCE_BOORU_LIKED("sauce_booru_liked", TrackerSourceId.SAUCE, "Booru gillade", "Booru liked", true),
    SAUCE_MANGA_PAGES("sauce_manga_pages", TrackerSourceId.SAUCE, "Manga lästa (sidor)", "Manga read (pages)", true),
    SAUCE_LIBRARY("sauce_library", TrackerSourceId.SAUCE, "Sparade i bibliotek", "Saved in library", false),

    STOCK_TRANSACTIONS("stock_transactions", TrackerSourceId.STOCK, "Transaktioner", "Transactions", true),
    STOCK_DIVIDENDS("stock_dividends", TrackerSourceId.STOCK, "Utdelningar", "Dividends", false),
    STOCK_HOLDINGS("stock_holdings", TrackerSourceId.STOCK, "Innehav", "Holdings", false),
    STOCK_PORTFOLIO("stock_portfolio", TrackerSourceId.STOCK, "Portfölj", "Portfolio", false),
    STOCK_FUNDS("stock_funds", TrackerSourceId.STOCK, "Fonder", "Funds", false),
    STOCK_ALL("stock_all", TrackerSourceId.STOCK, "Allt kapital", "All assets", false),

    MAP_DISTANCE("map_distance", TrackerSourceId.MAP, "Sträcka", "Distance", true),
    MAP_WALK("map_walk", TrackerSourceId.MAP, "Gång", "Walking", false),
    MAP_BIKE("map_bike", TrackerSourceId.MAP, "Cykel", "Cycling", false),
    MAP_CAR("map_car", TrackerSourceId.MAP, "Bil / motorfordon", "Car / motor vehicle", false),
    MAP_PLACES("map_places", TrackerSourceId.MAP, "Besökta platser", "Places visited", false),

    HEALTH_SLEEP("health_sleep", TrackerSourceId.HEALTH, "Sömn", "Sleep", true),
    HEALTH_BEDTIME("health_bedtime", TrackerSourceId.HEALTH, "Läggdags", "Bedtime", false),
    HEALTH_WAKE_TIME("health_wake_time", TrackerSourceId.HEALTH, "Uppvaknande", "Wake time", false),
    HEALTH_HRV("health_hrv", TrackerSourceId.HEALTH, "Hjärtvariation (HRV)", "Heart rate variability", true),
    HEALTH_RESTING_HR("health_resting_hr", TrackerSourceId.HEALTH, "Vilopuls", "Resting heart rate", true),
    HEALTH_HEART_RATE("health_heart_rate", TrackerSourceId.HEALTH, "Puls (snitt)", "Heart rate (avg)", false),
    HEALTH_STEPS("health_steps", TrackerSourceId.HEALTH, "Steg", "Steps", true),
    HEALTH_ACTIVE_CALORIES("health_active_calories", TrackerSourceId.HEALTH, "Aktiva kalorier", "Active calories", false);

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        val defaultKeys: Set<String> = entries.filter { it.defaultEnabled }.map { it.storageKey }.toSet()

        fun fromStorageKey(key: String?): OverviewMetricId? {
            return entries.firstOrNull { it.storageKey == key }
        }
    }
}

/**
 * Aggregated per-day metrics imported from a companion tracker backup.
 *
 * Meaning per [TrackerSourceId]:
 * - BOOK: primaryValue = pages read, secondaryValue = reading minutes, eventCount = reading sessions
 * - CAFFEINE: primaryValue = total caffeine mg, secondaryValue = servings, eventCount = drinks logged
 * - SAUCE: primaryValue = pages/units read, secondaryValue = 0, eventCount = entries read/added
 * - STOCK: primaryValue = dividend/cash amount, secondaryValue = trade volume, eventCount = transactions
 * - MAP: primaryValue = distance in km, secondaryValue = dwell minutes, eventCount = places/visits
 */
data class CompanionDailyBucket(
    val date: String,
    val primaryValue: Double = 0.0,
    val secondaryValue: Double = 0.0,
    val eventCount: Int = 0,
    val extraMetrics: Map<OverviewMetricId, Double> = emptyMap()
)

data class CompanionAppSnapshot(
    val source: TrackerSourceId,
    val importedAtEpochMillis: Long,
    val sourceFileName: String? = null,
    val totalLibraryCount: Int = 0,
    val dailyBuckets: Map<String, CompanionDailyBucket> = emptyMap(),
    val isLive: Boolean = false
) {
    val activeDaysCount: Int
        get() = dailyBuckets.values.count { it.eventCount > 0 || it.primaryValue > 0.0 || it.secondaryValue > 0.0 }
}

data class OverviewHeatmapDay(
    val date: LocalDate,
    val totalEvents: Int,
    val intensityLevel: Int, // 0..4
    val isFuture: Boolean = false
)

data class OverviewInsight(
    val id: String,
    val accentArgb: Long,
    val text: String,
    val relationSpec: SavedRelationSpec? = null
)

data class OverviewKpiTile(
    val id: String,
    val source: TrackerSourceId,
    val label: String,
    val value: String,
    val subtitle: String,
    val deltaLabel: String? = null,
    val connected: Boolean = true,
    val accentArgb: Long = source.accentArgb,
    val absoluteDeltaLabel: String? = null,
    val trailingDetail: String? = null
)

data class OverviewChartReading(
    val metric: OverviewMetricId,
    val value: Double,
    val customKey: String? = null,
    val customLabel: String? = null,
    val customAccentArgb: Long? = null
) {
    val readingKey: String get() = customKey ?: metric.storageKey
}

data class OverviewChartSegment(
    val key: String,
    val label: String,
    val accentArgb: Long,
    val weight: Float
)

data class OverviewChartLegendItem(
    val key: String,
    val label: String,
    val accentArgb: Long
)

data class OverviewChartBar(
    val label: String,
    val totalEvents: Int,
    val isCurrent: Boolean,
    val segments: List<Pair<TrackerSourceId, Int>>,
    val date: LocalDate = LocalDate.MIN,
    val relativeSegments: List<Pair<TrackerSourceId, Float>> = emptyList(),
    val readings: List<OverviewChartReading> = emptyList(),
    val coloredSegments: List<OverviewChartSegment> = emptyList()
)

data class OverviewSourceSummary(
    val source: TrackerSourceId,
    val connected: Boolean,
    val isLive: Boolean,
    val importedAtEpochMillis: Long?,
    val headlineValue: String,
    val subtitle: String,
    val periodEventCount: Int
)

enum class RelationWindow(val labelSv: String, val labelEn: String, val days: Int?) {
    DAYS_30("30 d", "30d", 30),
    DAYS_90("90 d", "90d", 90),
    YEAR("1 år", "1y", 365),
    ALL("Alla", "All", null);

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        fun fromKey(key: String?): RelationWindow =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: DAYS_90
    }
}

data class RelationSeriesOption(
    val key: String,
    val source: TrackerSourceId,
    val labelSv: String,
    val labelEn: String,
    val accentArgb: Long,
    val metricId: OverviewMetricId? = null,
    val valuesByDate: Map<LocalDate, Double> = emptyMap()
) {
    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn
}

data class SavedRelationSpec(
    val firstKey: String,
    val secondKey: String
) {
    fun encode(): String = "$firstKey|$secondKey"

    companion object {
        fun decode(raw: String): SavedRelationSpec? {
            val parts = raw.split('|')
            if (parts.size != 2) return null
            val a = parts[0].trim()
            val b = parts[1].trim()
            if (a.isEmpty() || b.isEmpty() || a == b) return null
            return SavedRelationSpec(a, b)
        }
    }
}

data class OverviewSummary(
    val period: OverviewPeriod,
    val periodLabel: String,
    val startDate: LocalDate?,
    val endDate: LocalDate?,
    val canStepForward: Boolean,
    val isCurrentPeriod: Boolean,
    val totalEventsInPeriod: Int,
    val activeSourcesCount: Int,
    val activeDaysInPeriod: Int,
    val chartBars: List<OverviewChartBar>,
    val activeChartSources: List<TrackerSourceId>,
    val chartLegend: List<OverviewChartLegendItem> = emptyList(),
    val kpiTiles: List<OverviewKpiTile>,
    val sourceSummaries: List<OverviewSourceSummary>,
    val heatmapWeeks: List<List<OverviewHeatmapDay>> = emptyList(),
    val insights: List<OverviewInsight> = emptyList(),
    val relationSeries: Map<OverviewMetricId, Map<LocalDate, Double>> = emptyMap(),
    val allRelationOptions: List<RelationSeriesOption> = emptyList()
)
