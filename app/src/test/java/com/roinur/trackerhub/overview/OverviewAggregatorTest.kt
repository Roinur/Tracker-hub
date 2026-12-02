package com.roinur.trackerhub.overview

import com.roinur.trackerhub.counter.CounterItem
import com.roinur.trackerhub.counter.CounterMode
import com.roinur.trackerhub.counter.CounterStoreState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OverviewAggregatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun chartUsesSelectedMetricsAndNormalizesEachSource() {
        val today = LocalDate.of(2026, 12, 1)
        val day = today.toString()
        val metrics = mapOf(OverviewMetricId.MAP_WALK to 2.0, OverviewMetricId.MAP_CAR to 200.0)
        val companions = mapOf(
            TrackerSourceId.BOOK to CompanionAppSnapshot(TrackerSourceId.BOOK, 1,
                dailyBuckets = mapOf(day to CompanionDailyBucket(day, primaryValue = 15.0))),
            TrackerSourceId.MAP to CompanionAppSnapshot(TrackerSourceId.MAP, 1,
                dailyBuckets = mapOf(day to CompanionDailyBucket(day, primaryValue = 202.0, extraMetrics = metrics)))
        )
        fun build(vararg selected: OverviewMetricId) = OverviewAggregator.build(
            CounterStoreState(), companions, selected.map { it.storageKey }.toSet(), emptySet(),
            OverviewPeriod.WEEK, today, today, true
        )
        val bookOnly = build(OverviewMetricId.BOOK_PAGES)
        assertEquals(listOf(TrackerSourceId.BOOK), bookOnly.activeChartSources)
        val walking = build(OverviewMetricId.BOOK_PAGES, OverviewMetricId.MAP_DISTANCE, OverviewMetricId.MAP_WALK)
        val bar = walking.chartBars.first { it.date == today }
        assertEquals(mapOf(TrackerSourceId.BOOK to 1f, TrackerSourceId.MAP to 1f), bar.relativeSegments.toMap())
        assertEquals(setOf(OverviewMetricId.BOOK_PAGES, OverviewMetricId.MAP_WALK), bar.readings.map { it.metric }.toSet())
    }

    @Test
    fun relationsUseOnlySharedDaysAndTreatConstantSeriesAsUnknown() {
        val start = LocalDate.of(2026, 12, 1)
        val caffeine = OverviewMetricId.CAFFEINE_MG
        val reading = OverviewMetricId.BOOK_TIME
        val book = (0L..2L).associate { start.plusDays(it) to (it + 1).toDouble() }
        val coffee = book.mapValues { (_, value) -> 4 - value } + (start.minusDays(1) to 400.0)
        val series = mapOf(caffeine to coffee, reading to book)
        val result = compareOverviewSeries(listOf(caffeine, reading), series).single()
        assertEquals(3, result.sharedDays)
        assertEquals(-1.0, result.coefficient!!, 0.00001)
        assertEquals(null, compareOverviewSeries(listOf(caffeine, reading),
            series + (reading to book.mapValues { 1.0 })).single().coefficient)
    }

    @Test
    fun liveSnapshotsRequireValidVersionedAggregates() {
        val payload = """
            {"format":"com.roinur.trackerhub.live_snapshot","version":1,"source":"book",
             "totalLibraryCount":1,"days":[{"d":"2026-12-01","p":42,"s":45,"e":1}]}
        """.trimIndent()
        assertTrue(CompanionBackupImporter.importLiveSnapshot(payload)!!.isLive)
        assertEquals(null, CompanionBackupImporter.importFromJsonText(payload))
        assertEquals(null, CompanionBackupImporter.importLiveSnapshot(payload.replace("2026-12-01", "2026-02-31")))
        assertEquals(null, CompanionBackupImporter.importLiveSnapshot(payload.replace("1}]", "-1}]")))
    }

    @Test
    fun liveRefreshDoesNotReplaceImportedBackup() {
        val repo = CompanionDataRepository(File(tempFolder.root, "fallback.json"))
        val source = TrackerSourceId.BOOK
        val backup = CompanionAppSnapshot(source, 1, "book.json", 7, emptyMap())
        repo.saveSnapshot(backup)
        repo.replaceLiveSnapshots(listOf(backup.copy(isLive = true, totalLibraryCount = 8)))
        assertEquals(8, repo.current().getValue(source).totalLibraryCount)
        repo.replaceLiveSnapshots(emptyList())
        assertEquals(backup, repo.current().getValue(source))
    }

    @Test
    fun companionBackupImporterAutoDetectsAllTrackerFormats() {
        val zone = ZoneOffset.UTC

        // 1. Caffeine Tracker JSON
        val caffeineJson = """
            {
              "format": "com.roinur.caffeinetracker.backup",
              "version": 1,
              "intakes": [
                {"id":"i1","name":"Espresso","caffeineMg":80.0,"timestamp":1796112000000,"servings":1.0},
                {"id":"i2","name":"Matcha","caffeineMg":65.0,"timestamp":1796126400000,"servings":1.0}
              ],
              "drinks": [{"id":"d1","name":"Espresso"}]
            }
        """.trimIndent()
        val caffeine = CompanionBackupImporter.importFromJsonText(caffeineJson, "caffeine.json", zone)
        assertNotNull(caffeine)
        assertEquals(TrackerSourceId.CAFFEINE, caffeine!!.source)
        assertEquals(1, caffeine.totalLibraryCount)
        assertEquals(145.0, caffeine.dailyBuckets["2026-12-01"]!!.primaryValue, 0.01)
        assertEquals(2, caffeine.dailyBuckets["2026-12-01"]!!.eventCount)

        // 2. Book Tracker JSON (respects exclude_from_statistics)
        val bookJson = """
            {
              "books": [
                {"id":1,"title":"Dune","status":"FINISHED"},
                {"id":2,"title":"Foundation","status":"READING"}
              ],
              "reading_sessions": [
                {"id":1,"ended_at":"2026-12-01T18:30:00Z","duration_seconds":2700,"pages_read":42,"exclude_from_statistics":0},
                {"id":2,"ended_at":"2026-12-01T20:00:00Z","duration_seconds":900,"pages_read":100,"exclude_from_statistics":1}
              ]
            }
        """.trimIndent()
        val book = CompanionBackupImporter.importFromJsonText(bookJson, "book.json", zone)
        assertNotNull(book)
        assertEquals(TrackerSourceId.BOOK, book!!.source)
        assertEquals(1, book.totalLibraryCount)
        assertEquals(42.0, book.dailyBuckets["2026-12-01"]!!.primaryValue, 0.01)
        assertEquals(45.0, book.dailyBuckets["2026-12-01"]!!.secondaryValue, 0.01)
        assertEquals(1, book.dailyBuckets["2026-12-01"]!!.eventCount)

        // 3. Stock Tracker ZIP archive wrapping stock_backup.json
        val stockJson = """
            {
              "format": "com.roinur.stocktracker.backup",
              "appIdentity": "Stock Tracker",
              "holdings": [
                {"id":1,"symbol":"AAPL","shares":10.0,"buyPrice":180.0},
                {"id":2,"symbol":"MSFT","shares":5.0,"buyPrice":400.0}
              ],
              "transactions": [
                {"id":1,"holdingId":1,"date":"2026-12-01","type":"DIVIDEND","shares":10.0,"price":0.25},
                {"id":2,"holdingId":2,"date":"2026-12-01","type":"BUY","shares":1.0,"price":410.0}
              ]
            }
        """.trimIndent()
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("stock_backup.json"))
                zos.write(stockJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val stock = CompanionBackupImporter.importFromStream(ByteArrayInputStream(zipBytes), "stock.zip", zone)
        assertNotNull(stock)
        assertEquals(TrackerSourceId.STOCK, stock!!.source)
        assertEquals(2, stock.totalLibraryCount)
        assertEquals(2.5, stock.dailyBuckets["2026-12-01"]!!.primaryValue, 0.01)
        assertEquals(2, stock.dailyBuckets["2026-12-01"]!!.eventCount)

        // 4. Sauce Tracker JSON
        val sauceJson = """
            {
              "schema_version": 5,
              "sources": [{"id": 1}],
              "profiles": [{"id": 1}],
              "source_entries": [{"id": 10, "unit_count": 24}],
              "profile_entries": [{"source_entry_id": 10, "read_at": "2026-12-01T14:00:00Z"}]
            }
        """.trimIndent()
        val sauce = CompanionBackupImporter.importFromJsonText(sauceJson, "sauce.json", zone)
        assertNotNull(sauce)
        assertEquals(TrackerSourceId.SAUCE, sauce!!.source)
        assertEquals(1, sauce.totalLibraryCount)
        assertEquals(1, sauce.dailyBuckets["2026-12-01"]!!.eventCount)
    }

    @Test
    fun overviewAggregatorSummarizesAcrossPeriodsAndCustomMetrics() {
        val today = LocalDate.of(2026, 12, 1) // Tuesday
        val counterState = CounterStoreState(
            counters = listOf(
                CounterItem(
                    id = "c-water",
                    name = "Water",
                    mode = CounterMode.DAILY_RESET,
                    colorIndex = 3,
                    createdAtEpochMillis = 1_796_000_000_000L,
                    updatedAtEpochMillis = 1_796_112_000_000L,
                    dailyCounts = mapOf(
                        "2026-11-30" to 4,
                        "2026-12-01" to 6
                    )
                ),
                CounterItem(
                    id = "c-gym",
                    name = "Gym",
                    mode = CounterMode.CUMULATIVE,
                    colorIndex = 5,
                    createdAtEpochMillis = 1_796_000_000_000L,
                    updatedAtEpochMillis = 1_796_112_000_000L,
                    dailyCounts = mapOf(
                        "2026-11-24" to 1,
                        "2026-12-01" to 1
                    )
                )
            )
        )
        val companions = mapOf(
            TrackerSourceId.BOOK to CompanionAppSnapshot(
                source = TrackerSourceId.BOOK,
                importedAtEpochMillis = 1_796_112_000_000L,
                totalLibraryCount = 12,
                dailyBuckets = mapOf(
                    "2026-11-30" to CompanionDailyBucket("2026-11-30", primaryValue = 30.0, secondaryValue = 35.0, eventCount = 1),
                    "2026-12-01" to CompanionDailyBucket("2026-12-01", primaryValue = 50.0, secondaryValue = 60.0, eventCount = 2)
                )
            )
        )

        // DAY view (Dec 1)
        val daySummary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = companions,
            enabledMetricKeys = setOf(
                OverviewMetricId.COUNTERS_TOTAL_LOGS.storageKey,
                OverviewMetricId.BOOK_PAGES.storageKey,
                OverviewMetricId.BOOK_TIME.storageKey,
                OverviewMetricId.CAFFEINE_MG.storageKey // disconnected -> omitted from Bento grid
            ),
            pinnedCounterIds = setOf("c-water"),
            period = OverviewPeriod.DAY,
            anchorDate = today,
            today = today,
            isSwedish = false
        )
        assertEquals(9, daySummary.totalEventsInPeriod) // 6 water + 1 gym + 2 book sessions
        assertEquals(2, daySummary.activeSourcesCount)
        assertEquals(7, daySummary.chartBars.size)
        assertFalse(daySummary.canStepForward)
        assertTrue(daySummary.isCurrentPeriod)
        assertEquals(4, daySummary.kpiTiles.size) // 3 connected metrics + 1 pinned counter
        assertEquals("50", daySummary.kpiTiles.first { it.id == OverviewMetricId.BOOK_PAGES.storageKey }.value)
        assertEquals("1h", daySummary.kpiTiles.first { it.id == OverviewMetricId.BOOK_TIME.storageKey }.value)
        assertEquals("6", daySummary.kpiTiles.first { it.id == "counter:c-water" }.value)
        assertEquals("+50%", daySummary.kpiTiles.first { it.id == "counter:c-water" }.deltaLabel)

        // WEEK view (Mon Nov 30 - Sun Dec 6)
        val weekSummary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = companions,
            enabledMetricKeys = setOf(OverviewMetricId.BOOK_PAGES.storageKey),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true
        )
        assertEquals("80", weekSummary.kpiTiles.first().value)
        assertEquals(7, weekSummary.chartBars.size)
    }

    @Test
    fun companionDataRepositoryPersistsAndRecoversFromCorruptMainFile() {
        val file = File(tempFolder.root, "companion_overview_test.json")
        val repo1 = CompanionDataRepository(file)
        val snap1 = CompanionAppSnapshot(
            source = TrackerSourceId.CAFFEINE,
            importedAtEpochMillis = 123456L,
            sourceFileName = "caffeine.json",
            totalLibraryCount = 5,
            dailyBuckets = mapOf("2026-12-01" to CompanionDailyBucket("2026-12-01", 160.0, 2.0, 2))
        )
        repo1.saveSnapshot(snap1)
        val snap2 = CompanionAppSnapshot(
            source = TrackerSourceId.BOOK,
            importedAtEpochMillis = 123999L,
            sourceFileName = "book.json",
            totalLibraryCount = 8,
            dailyBuckets = mapOf("2026-12-01" to CompanionDailyBucket("2026-12-01", 40.0, 45.0, 1))
        )
        repo1.saveSnapshot(snap2)

        // Corrupt main file -> .bak should recover snap1
        file.writeText("{corrupt", Charsets.UTF_8)
        val repo2 = CompanionDataRepository(file)
        assertNotNull(repo2.current()[TrackerSourceId.CAFFEINE])
        assertEquals(160.0, repo2.current()[TrackerSourceId.CAFFEINE]!!.dailyBuckets["2026-12-01"]!!.primaryValue, 0.01)
    }

    @Test
    fun currentWeekComparesPeriodToDateWhilePastWeekComparesFullWeek() {
        val today = LocalDate.of(2026, 12, 1) // Tuesday (2 days elapsed in week: Mon Nov 30 & Tue Dec 1)
        val companions = mapOf(
            TrackerSourceId.BOOK to CompanionAppSnapshot(
                source = TrackerSourceId.BOOK,
                importedAtEpochMillis = 1L,
                dailyBuckets = mapOf(
                    // Previous week (Mon Nov 23 .. Sun Nov 29): 20 on Mon, 20 on Tue, 200 on Wed..Sun
                    "2026-11-23" to CompanionDailyBucket("2026-11-23", primaryValue = 20.0),
                    "2026-11-24" to CompanionDailyBucket("2026-11-24", primaryValue = 20.0),
                    "2026-11-25" to CompanionDailyBucket("2026-11-25", primaryValue = 200.0),
                    // Week before previous (Mon Nov 16 .. Sun Nov 22): 120 total
                    "2026-11-18" to CompanionDailyBucket("2026-11-18", primaryValue = 120.0),
                    // Current week (Mon Nov 30 .. Tue Dec 1): 40 total
                    "2026-11-30" to CompanionDailyBucket("2026-11-30", primaryValue = 20.0),
                    "2026-12-01" to CompanionDailyBucket("2026-12-01", primaryValue = 20.0)
                )
            )
        )

        // Current week: compares Mon-Tue (40) vs previous week Mon-Tue (40) -> 0%, NOT vs full 240 (-83%)
        val currentWeek = OverviewAggregator.build(
            counterState = CounterStoreState(),
            companionSnapshots = companions,
            enabledMetricKeys = setOf(OverviewMetricId.BOOK_PAGES.storageKey),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true
        )
        assertEquals("0%", currentWeek.kpiTiles.single().deltaLabel)

        // Past week (Nov 23..Nov 29, 240) vs week before (Nov 16..Nov 22, 120) -> +100%
        val pastWeek = OverviewAggregator.build(
            counterState = CounterStoreState(),
            companionSnapshots = companions,
            enabledMetricKeys = setOf(OverviewMetricId.BOOK_PAGES.storageKey),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = LocalDate.of(2026, 11, 25),
            today = today,
            isSwedish = true
        )
        assertEquals("+100%", pastWeek.kpiTiles.single().deltaLabel)
    }

    @Test
    fun savedRelationsSupportIndividualCountersWindowFilteringAndMedianSplit() {
        val today = LocalDate.of(2026, 12, 1)
        val counterCounts = (0L..5L).associate { offset ->
            today.minusDays(offset).toString() to (offset.toInt() + 1)
        }
        val counterState = CounterStoreState(
            counters = listOf(
                CounterItem(
                    id = "c-sleep",
                    name = "Sömn",
                    mode = CounterMode.DAILY_RESET,
                    colorIndex = 1,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                    dailyCounts = counterCounts
                )
            )
        )
        val bookBuckets = (0L..5L).associate { offset ->
            val date = today.minusDays(offset).toString()
            val pages = ((offset + 1) * 10).toDouble()
            date to CompanionDailyBucket(date, primaryValue = pages, secondaryValue = pages)
        } + mapOf(
            // Older point outside 30-day window
            today.minusDays(45).toString() to CompanionDailyBucket(today.minusDays(45).toString(), primaryValue = 500.0)
        )
        val summary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = mapOf(
                TrackerSourceId.BOOK to CompanionAppSnapshot(
                    source = TrackerSourceId.BOOK,
                    importedAtEpochMillis = 1L,
                    dailyBuckets = bookBuckets
                )
            ),
            enabledMetricKeys = setOf(OverviewMetricId.BOOK_PAGES.storageKey),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.DAY,
            anchorDate = today,
            today = today,
            isSwedish = true
        )

        val optionsByKey = summary.allRelationOptions.associateBy { it.key }
        val sleepOpt = optionsByKey["counter:c-sleep"]
        val pagesOpt = optionsByKey[OverviewMetricId.BOOK_PAGES.storageKey]
        assertNotNull(sleepOpt)
        assertNotNull(pagesOpt)

        // Encode / decode round-trip
        val spec = SavedRelationSpec("counter:c-sleep", OverviewMetricId.BOOK_PAGES.storageKey)
        assertEquals(spec, SavedRelationSpec.decode(spec.encode()))

        // Evaluate within 30 days -> 6 shared days, perfect positive correlation r = 1.0 + median-split text
        val eval = evaluateSavedRelation(spec, optionsByKey, RelationWindow.DAYS_30, today, isSwedish = true)!!
        assertEquals(6, eval.sharedDays)
        assertEquals(1.0, eval.coefficient!!, 0.0001)
        assertNotNull(eval.comparisonSummary)
        assertTrue(eval.comparisonSummary!!.contains("sidor"))

        // Unit formatting sanity check
        assertEquals("45m", formatMetricValueWithUnit(OverviewMetricId.BOOK_TIME, 45.0, isSwedish = true))
        assertEquals("33 sidor", formatMetricValueWithUnit(OverviewMetricId.BOOK_PAGES, 33.0, isSwedish = true))
        assertEquals("1,3 km", formatMetricValueWithUnit(OverviewMetricId.MAP_DISTANCE, 1.34, isSwedish = true))
        assertEquals("1.3 km", formatMetricValueWithUnit(OverviewMetricId.MAP_DISTANCE, 1.34, isSwedish = false))
    }

    @Test
    fun binaryHabitCounterEvaluatesPresenceVsAbsenceAgainstContinuousMetric() {
        val today = LocalDate.of(2026, 12, 1)
        // Binary habit: logged as 1 on 3 days, absent (0) on 3 other days inside the same 6-day span
        val habitCounts = mapOf(
            today.minusDays(5).toString() to 1,
            today.minusDays(3).toString() to 1,
            today.minusDays(1).toString() to 1
        )
        val counterState = CounterStoreState(
            counters = listOf(
                CounterItem(
                    id = "c-morning",
                    name = "Morning Routine",
                    mode = CounterMode.DAILY_RESET,
                    colorIndex = 2,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                    dailyCounts = habitCounts
                )
            )
        )
        // Reading time: 60m on Morning Routine days, 20m on missed days
        val bookBuckets = (0L..5L).associate { offset ->
            val date = today.minusDays(offset).toString()
            val minutes = if (offset in setOf(1L, 3L, 5L)) 60.0 else 20.0
            date to CompanionDailyBucket(date, primaryValue = minutes, secondaryValue = minutes)
        }
        val summary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = mapOf(
                TrackerSourceId.BOOK to CompanionAppSnapshot(
                    source = TrackerSourceId.BOOK,
                    importedAtEpochMillis = 1L,
                    dailyBuckets = bookBuckets
                )
            ),
            enabledMetricKeys = setOf(OverviewMetricId.BOOK_TIME.storageKey),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true
        )
        val optionsByKey = summary.allRelationOptions.associateBy { it.key }
        val spec = SavedRelationSpec("counter:c-morning", OverviewMetricId.BOOK_TIME.storageKey)
        val eval = evaluateSavedRelation(spec, optionsByKey, RelationWindow.DAYS_30, today, isSwedish = true)!!
        assertEquals(5, eval.sharedDays) // overlap span: today-5 .. today-1 (5 days: 3 with habit, 2 without)
        assertEquals(1.0, eval.coefficient!!, 0.0001)
        assertNotNull(eval.comparisonSummary)
        assertTrue(eval.comparisonSummary!!.contains("Dagar med Morning Routine"))
    }

    @Test
    fun pinnedCountersAppearInCombinedActivityChartAndLegend() {
        val today = LocalDate.of(2026, 12, 1)
        val counterState = CounterStoreState(
            counters = listOf(
                CounterItem(
                    id = "c-science",
                    name = "Science",
                    mode = CounterMode.DAILY_RESET,
                    colorIndex = 2,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                    dailyCounts = mapOf(today.toString() to 2)
                )
            )
        )
        // Even with COUNTERS_TOTAL_LOGS disabled, pinned counter Science must appear in bars, readings, and legend
        val summary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = emptyMap(),
            enabledMetricKeys = emptySet(),
            pinnedCounterIds = setOf("c-science"),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true
        )
        val bar = summary.chartBars.first { it.date == today }
        assertTrue(bar.readings.any { it.customKey == "counter:c-science" && it.customLabel == "Science" && it.value == 2.0 })
        assertTrue(bar.coloredSegments.any { it.key == "counter:c-science" && it.weight > 0f })
        assertTrue(summary.chartLegend.any { it.key == "counter:c-science" && it.label == "Science" })
    }

    @Test
    fun patternsAutoDiscoverCrossTrackerRelationsAndParseSauceMultiSourceSnapshot() {
        val today = LocalDate.of(2026, 12, 1)
        // 12 days of strong cross-tracker correlation: Science counter vs Booru liked & Manga pages
        val scienceCounts = (0L..11L).associate { offset ->
            today.minusDays(offset).toString() to (offset.toInt() + 1)
        }
        val counterState = CounterStoreState(
            counters = listOf(
                CounterItem(
                    id = "c-sci",
                    name = "Science",
                    mode = CounterMode.DAILY_RESET,
                    colorIndex = 1,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                    dailyCounts = scienceCounts
                )
            )
        )
        val daysJson = (0L..11L).joinToString(",") { offset ->
            val d = today.minusDays(offset).toString()
            val v = offset + 1
            """{"d":"$d","p":${v * 20},"s":0,"e":1,"m":{"sauce_imported":1,"sauce_booru_liked":${v * 3},"sauce_manga_pages":${v * 15}}}"""
        }
        val saucePayload = """{"format":"com.roinur.trackerhub.live_snapshot","version":1,"source":"sauce","totalLibraryCount":4217,"days":[$daysJson]}"""
        val sauceSnap = CompanionBackupImporter.importLiveSnapshot(saucePayload)
        assertNotNull(sauceSnap)
        assertEquals(4217, sauceSnap!!.totalLibraryCount)

        val summary = OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = mapOf(TrackerSourceId.SAUCE to sauceSnap),
            enabledMetricKeys = setOf(
                OverviewMetricId.SAUCE_LOGGED.storageKey,
                OverviewMetricId.SAUCE_BOORU_LIKED.storageKey,
                OverviewMetricId.SAUCE_MANGA_PAGES.storageKey,
                OverviewMetricId.SAUCE_LIBRARY.storageKey
            ),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.MONTH,
            anchorDate = today,
            today = today,
            isSwedish = true
        )
        assertNotNull(summary.kpiTiles.firstOrNull { it.id == OverviewMetricId.SAUCE_BOORU_LIKED.storageKey })
        assertNotNull(summary.kpiTiles.firstOrNull { it.id == OverviewMetricId.SAUCE_MANGA_PAGES.storageKey })
        assertEquals("4217", summary.kpiTiles.first { it.id == OverviewMetricId.SAUCE_LIBRARY.storageKey }.value)
        // Automatic cross-tracker discovery should find a COUNTERS <-> SAUCE insight with relationSpec
        assertTrue(summary.insights.any { it.relationSpec != null && it.text.contains("r =") })
    }

    @Test
    fun healthConnectAggregatorMergesOverlappingSleepAveragesHrvAndFindsRelations() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 12, 1)

        val sleepIntervals = (0L..9L).flatMap { offset ->
            val wakeDay = today.minusDays(offset)
            val bedtime = wakeDay.minusDays(1).atTime(23, 0).toInstant(zone)
            val durationMinutes = 360L + offset * 15L
            val mainEnd = bedtime.plusSeconds(durationMinutes * 60L)
            if (offset == 0L) {
                listOf(
                    HealthSleepInterval(bedtime, bedtime.plusSeconds(300L * 60L)),
                    HealthSleepInterval(bedtime.plusSeconds(120L * 60L), mainEnd)
                )
            } else {
                listOf(HealthSleepInterval(bedtime, mainEnd))
            }
        }
        val hrvSamples = (0L..9L).flatMap { offset ->
            val day = today.minusDays(offset)
            val base = 40.0 + offset * 4.0
            listOf(
                HealthTimedSample(day.atTime(7, 0).toInstant(zone), base - 2.0),
                HealthTimedSample(day.atTime(8, 0).toInstant(zone), base + 2.0)
            )
        }
        val stepsByDate = (0L..9L).associate { offset -> today.minusDays(offset) to (5000.0 + offset * 500.0) }
        val healthSnap = HealthConnectDailyAggregator.buildSnapshot(
            sleepIntervals = sleepIntervals,
            hrvSamples = hrvSamples,
            restingHrByDate = mapOf(today to 54.0, today.minusDays(1) to 56.0),
            stepsByDate = stepsByDate,
            zoneId = zone
        )

        assertEquals(TrackerSourceId.HEALTH, healthSnap.source)
        assertTrue(healthSnap.isLive)
        assertEquals(360.0, healthSnap.dailyBuckets[today.toString()]!!.extraMetrics[OverviewMetricId.HEALTH_SLEEP]!!, 0.1)
        assertEquals(40.0, healthSnap.dailyBuckets[today.toString()]!!.extraMetrics[OverviewMetricId.HEALTH_HRV]!!, 0.1)

        val caffeineBuckets = (0L..9L).associate { offset ->
            val d = today.minusDays(offset).toString()
            d to CompanionDailyBucket(d, primaryValue = 400.0 - offset * 30.0, eventCount = 2)
        }
        val summary = OverviewAggregator.build(
            counterState = CounterStoreState(),
            companionSnapshots = mapOf(
                TrackerSourceId.HEALTH to healthSnap,
                TrackerSourceId.CAFFEINE to CompanionAppSnapshot(TrackerSourceId.CAFFEINE, 1L, dailyBuckets = caffeineBuckets, isLive = true)
            ),
            enabledMetricKeys = setOf(
                OverviewMetricId.HEALTH_SLEEP.storageKey,
                OverviewMetricId.HEALTH_HRV.storageKey,
                OverviewMetricId.HEALTH_RESTING_HR.storageKey,
                OverviewMetricId.HEALTH_STEPS.storageKey,
                OverviewMetricId.CAFFEINE_MG.storageKey
            ),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true
        )

        assertEquals("55 bpm", summary.kpiTiles.first { it.id == OverviewMetricId.HEALTH_RESTING_HR.storageKey }.value)
        assertTrue(summary.allRelationOptions.any { it.key == OverviewMetricId.HEALTH_SLEEP.storageKey })
        assertTrue(summary.allRelationOptions.any { it.key == OverviewMetricId.HEALTH_HRV.storageKey })
        assertTrue(summary.insights.any { it.relationSpec != null && it.text.contains("r =") })
    }

    @Test
    fun disablingSauceHidesItFromOverviewKpisSourcesChartAndRelations() {
        val today = LocalDate.of(2026, 12, 1)
        val sauceSnap = CompanionAppSnapshot(
            source = TrackerSourceId.SAUCE,
            importedAtEpochMillis = 1L,
            totalLibraryCount = 4217,
            dailyBuckets = mapOf(
                today.toString() to CompanionDailyBucket(
                    today.toString(),
                    primaryValue = 120.0,
                    eventCount = 5,
                    extraMetrics = mapOf(
                        OverviewMetricId.SAUCE_IMPORTED to 2.0,
                        OverviewMetricId.SAUCE_BOORU_LIKED to 12.0,
                        OverviewMetricId.SAUCE_MANGA_PAGES to 40.0
                    )
                )
            ),
            isLive = true
        )
        val hidden = OverviewAggregator.build(
            counterState = CounterStoreState(),
            companionSnapshots = mapOf(TrackerSourceId.SAUCE to sauceSnap),
            enabledMetricKeys = OverviewMetricId.defaultKeys,
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.WEEK,
            anchorDate = today,
            today = today,
            isSwedish = true,
            includeSauce = false
        )
        assertTrue(hidden.kpiTiles.none { it.source == TrackerSourceId.SAUCE })
        assertTrue(hidden.sourceSummaries.none { it.source == TrackerSourceId.SAUCE })
        assertTrue(hidden.activeChartSources.none { it == TrackerSourceId.SAUCE })
        assertTrue(hidden.allRelationOptions.none { it.source == TrackerSourceId.SAUCE })
    }

    @Test
    fun sleepWindowAppearsOnSleepTileAndCorrelatesCaffeineWithLateBedtime() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 12, 2)

        // 8 nights: higher caffeine on day d -> later bedtime that night (crossing midnight from 23:00 to 02:13!)
        val sleepIntervals = (0L..7L).map { offset ->
            val wakeDay = today.minusDays(offset)
            // offset=0 (last night, wake 2 dec): 02:13 -> 11:17 (9h 4m)
            // older nights gradually earlier: 23:00 -> 07:30
            val bedShiftMin = (7 - offset) * 27L // 0..189 min past 23:04 -> reaches 02:13 at offset=0
            val start = wakeDay.minusDays(1).atTime(23, 4).plusMinutes(bedShiftMin).toInstant(zone)
            val end = if (offset == 0L) {
                wakeDay.atTime(11, 17).toInstant(zone)
            } else {
                start.plusSeconds(8L * 3600L)
            }
            HealthSleepInterval(start, end)
        }
        val healthSnap = HealthConnectDailyAggregator.buildSnapshot(
            sleepIntervals = sleepIntervals,
            zoneId = zone
        )

        // Caffeine drunk on the evening BEFORE each wakeDay (today.minusDays(offset + 1))
        val caffeineBuckets = (0L..7L).associate { offset ->
            val intakeDay = today.minusDays(offset + 1).toString()
            val mg = 100.0 + (7 - offset) * 45.0 // highest caffeine on Dec 1 -> 02:13 bedtime waking Dec 2
            intakeDay to CompanionDailyBucket(intakeDay, primaryValue = mg, eventCount = 2)
        }

        val daySummary = OverviewAggregator.build(
            counterState = CounterStoreState(),
            companionSnapshots = mapOf(
                TrackerSourceId.HEALTH to healthSnap,
                TrackerSourceId.CAFFEINE to CompanionAppSnapshot(TrackerSourceId.CAFFEINE, 1L, dailyBuckets = caffeineBuckets, isLive = true)
            ),
            enabledMetricKeys = setOf(
                OverviewMetricId.HEALTH_SLEEP.storageKey,
                OverviewMetricId.CAFFEINE_MG.storageKey
            ),
            pinnedCounterIds = emptySet(),
            period = OverviewPeriod.DAY,
            anchorDate = today,
            today = today,
            isSwedish = true
        )

        val sleepTile = daySummary.kpiTiles.first { it.id == OverviewMetricId.HEALTH_SLEEP.storageKey }
        assertEquals("9h 4m", sleepTile.value)
        assertEquals("02:13–11:17", sleepTile.trailingDetail)

        // Bedtime is available in Relations and aligns Tuesday's caffeine with Tuesday night's bedtime
        val optionsByKey = daySummary.allRelationOptions.associateBy { it.key }
        assertTrue(OverviewMetricId.HEALTH_BEDTIME.storageKey in optionsByKey)
        assertTrue(OverviewMetricId.HEALTH_WAKE_TIME.storageKey in optionsByKey)

        val spec = SavedRelationSpec(OverviewMetricId.CAFFEINE_MG.storageKey, OverviewMetricId.HEALTH_BEDTIME.storageKey)
        val eval = evaluateSavedRelation(spec, optionsByKey, RelationWindow.DAYS_30, today, isSwedish = true)!!
        assertEquals(8, eval.sharedDays)
        assertEquals(1.0, eval.coefficient!!, 0.0001)
        assertNotNull(eval.comparisonSummary)
        assertTrue(eval.comparisonSummary!!.contains(":"))
    }
}
