package com.roinur.trackerhub.overview

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import kotlin.math.roundToLong

enum class HealthConnectAvailability {
    AVAILABLE,
    UPDATE_REQUIRED,
    UNAVAILABLE
}

data class HealthConnectStatus(
    val availability: HealthConnectAvailability,
    val grantedPermissions: Set<String> = emptySet(),
    val totalMetricPermissions: Int = HealthConnectSync.metricReadPermissions.size,
    val hasHistoryPermission: Boolean = false
) {
    val grantedMetricCount: Int
        get() = HealthConnectSync.metricReadPermissions.count { it in grantedPermissions }

    val hasAnyReadPermission: Boolean
        get() = grantedMetricCount > 0

    val hasAllMetricPermissions: Boolean
        get() = grantedMetricCount >= totalMetricPermissions
}

data class HealthConnectSyncResult(
    val status: HealthConnectStatus,
    val snapshot: CompanionAppSnapshot? = null,
    val errorMessage: String? = null
)

data class HealthSleepInterval(val start: Instant, val end: Instant)
data class HealthDailySleep(
    val totalMinutes: Double,
    val bedtimeMinutes: Double,
    val wakeMinutes: Double
)
data class HealthTimedSample(val time: Instant, val value: Double)

/**
 * Pure-JVM aggregator for Google Health Connect daily metrics.
 *
 * - Sleep intervals are merged to avoid double-counting overlapping wearable/phone records and
 *   attributed to the wake-up calendar date (`end.atZone(zoneId).toLocalDate()`).
 * - Bedtime is noon-anchored (12:00..35:59 -> 720..2159 min) so later nights always sort higher
 *   across midnight for both averaging and correlation analysis (e.g. caffeine vs. late bedtime).
 * - HRV (RMSSD ms), Resting HR (bpm), and Average HR (bpm) are averaged per day.
 * - Steps and Active Calories (kcal) are summed per day.
 */
object HealthConnectDailyAggregator {

    fun buildSnapshot(
        sleepIntervals: List<HealthSleepInterval> = emptyList(),
        hrvSamples: List<HealthTimedSample> = emptyList(),
        restingHrByDate: Map<LocalDate, Double> = emptyMap(),
        avgHrByDate: Map<LocalDate, Double> = emptyMap(),
        stepsByDate: Map<LocalDate, Double> = emptyMap(),
        activeCaloriesByDate: Map<LocalDate, Double> = emptyMap(),
        restingHrSamples: List<HealthTimedSample> = emptyList(),
        avgHrSamples: List<HealthTimedSample> = emptyList(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): CompanionAppSnapshot {
        val sleepByDate = computeSleepByWakeDate(sleepIntervals, zoneId)
        val hrvByDate = computeDailyMean(hrvSamples, zoneId)
        val mergedRestingHr = restingHrByDate.filterValues { it.isFinite() && it > 0.0 }.toMutableMap()
        computeDailyMean(restingHrSamples, zoneId).forEach { (d, v) -> mergedRestingHr.putIfAbsent(d, v) }
        val mergedAvgHr = avgHrByDate.filterValues { it.isFinite() && it > 0.0 }.toMutableMap()
        computeDailyMean(avgHrSamples, zoneId).forEach { (d, v) -> mergedAvgHr.putIfAbsent(d, v) }

        val allDates = sortedSetOf<LocalDate>().apply {
            addAll(sleepByDate.keys)
            addAll(hrvByDate.keys)
            addAll(mergedRestingHr.keys)
            addAll(mergedAvgHr.keys)
            addAll(stepsByDate.filterValues { it.isFinite() && it > 0.0 }.keys)
            addAll(activeCaloriesByDate.filterValues { it.isFinite() && it > 0.0 }.keys)
        }

        val buckets = linkedMapOf<String, CompanionDailyBucket>()
        var trackedMetricTypes = 0
        if (sleepByDate.isNotEmpty()) trackedMetricTypes++
        if (hrvByDate.isNotEmpty()) trackedMetricTypes++
        if (mergedRestingHr.isNotEmpty()) trackedMetricTypes++
        if (mergedAvgHr.isNotEmpty()) trackedMetricTypes++
        if (stepsByDate.any { it.value > 0.0 }) trackedMetricTypes++
        if (activeCaloriesByDate.any { it.value > 0.0 }) trackedMetricTypes++

        for (date in allDates) {
            val extra = linkedMapOf<OverviewMetricId, Double>()
            val sleep = sleepByDate[date]
            val sleepMin = sleep?.totalMinutes?.takeIf { it > 0.0 }
            val hrv = hrvByDate[date]?.takeIf { it > 0.0 }
            val restingHr = mergedRestingHr[date]?.takeIf { it > 0.0 }
            val avgHr = mergedAvgHr[date]?.takeIf { it > 0.0 }
            val steps = stepsByDate[date]?.takeIf { it.isFinite() && it > 0.0 }
            val activeKcal = activeCaloriesByDate[date]?.takeIf { it.isFinite() && it > 0.0 }

            if (sleepMin != null && sleep != null) {
                extra[OverviewMetricId.HEALTH_SLEEP] = round1(sleepMin)
                extra[OverviewMetricId.HEALTH_BEDTIME] = sleep.bedtimeMinutes
                extra[OverviewMetricId.HEALTH_WAKE_TIME] = sleep.wakeMinutes
            }
            if (hrv != null) extra[OverviewMetricId.HEALTH_HRV] = round1(hrv)
            if (restingHr != null) extra[OverviewMetricId.HEALTH_RESTING_HR] = round1(restingHr)
            if (avgHr != null) extra[OverviewMetricId.HEALTH_HEART_RATE] = round1(avgHr)
            if (steps != null) extra[OverviewMetricId.HEALTH_STEPS] = steps.roundToLong().toDouble()
            if (activeKcal != null) extra[OverviewMetricId.HEALTH_ACTIVE_CALORIES] = round1(activeKcal)

            if (extra.isEmpty()) continue
            val iso = date.toString()
            buckets[iso] = CompanionDailyBucket(
                date = iso,
                primaryValue = sleepMin?.let(::round1) ?: 0.0,
                secondaryValue = steps?.roundToLong()?.toDouble() ?: 0.0,
                eventCount = extra.size,
                extraMetrics = extra
            )
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.HEALTH,
            importedAtEpochMillis = nowMillis,
            sourceFileName = null,
            totalLibraryCount = trackedMetricTypes,
            dailyBuckets = buckets,
            isLive = true
        )
    }

    internal fun computeSleepByWakeDate(
        intervals: List<HealthSleepInterval>,
        zoneId: ZoneId
    ): Map<LocalDate, HealthDailySleep> {
        val valid = intervals
            .filter { it.end.isAfter(it.start) }
            .sortedBy { it.start }
        if (valid.isEmpty()) return emptyMap()

        // Merge overlapping or contiguous intervals across sources so duplicate wearables never double-count
        val merged = mutableListOf<HealthSleepInterval>()
        for (item in valid) {
            val prev = merged.lastOrNull()
            if (prev == null || item.start.isAfter(prev.end)) {
                merged += item
            } else if (item.end.isAfter(prev.end)) {
                merged[merged.lastIndex] = HealthSleepInterval(prev.start, item.end)
            }
        }

        val sessionsByDate = linkedMapOf<LocalDate, MutableList<Pair<HealthSleepInterval, Double>>>()
        for (session in merged) {
            val minutes = Duration.between(session.start, session.end).toSeconds() / 60.0
            // Ignore micro-glitches (< 5 min) or corrupted multi-day spans (> 24h)
            if (minutes < 5.0 || minutes > 1440.0) continue
            val wakeDate = session.end.atZone(zoneId).toLocalDate()
            sessionsByDate.getOrPut(wakeDate) { mutableListOf() }.add(session to minutes)
        }

        return sessionsByDate.mapValues { (_, sessions) ->
            val totalMinutes = sessions.sumOf { it.second }
            val main = sessions.maxBy { it.second }.first
            val startLocal = main.start.atZone(zoneId).toLocalTime()
            val endLocal = main.end.atZone(zoneId).toLocalTime()
            val rawBed = startLocal.hour * 60 + startLocal.minute
            val bedtimeMinutes = (if (rawBed < 12 * 60) rawBed + 24 * 60 else rawBed).toDouble()
            val rawWake = endLocal.hour * 60 + endLocal.minute
            val wakeMinutes = (if (rawWake < 4 * 60) rawWake + 24 * 60 else rawWake).toDouble()
            HealthDailySleep(
                totalMinutes = totalMinutes,
                bedtimeMinutes = bedtimeMinutes,
                wakeMinutes = wakeMinutes
            )
        }
    }

    internal fun computeSleepMinutesByWakeDate(
        intervals: List<HealthSleepInterval>,
        zoneId: ZoneId
    ): Map<LocalDate, Double> = computeSleepByWakeDate(intervals, zoneId).mapValues { it.value.totalMinutes }

    internal fun computeDailyMean(
        samples: List<HealthTimedSample>,
        zoneId: ZoneId
    ): Map<LocalDate, Double> {
        if (samples.isEmpty()) return emptyMap()
        val grouped = linkedMapOf<LocalDate, MutableList<Double>>()
        for (sample in samples) {
            if (!sample.value.isFinite() || sample.value <= 0.0) continue
            val day = sample.time.atZone(zoneId).toLocalDate()
            grouped.getOrPut(day) { mutableListOf() }.add(sample.value)
        }
        return grouped.mapValues { (_, values) -> values.average() }
    }

    private fun round1(v: Double): Double = (v * 10.0).roundToLong() / 10.0
}

object HealthConnectSync {
    private const val HISTORY_PERMISSION = "android.permission.health.READ_HEALTH_DATA_HISTORY"
    private const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
    private const val MAX_HISTORY_DAYS = 365L
    private const val DEFAULT_NO_HISTORY_DAYS = 30L
    private const val CHUNK_DAYS = 90L

    val sleepPermission: String = HealthPermission.getReadPermission(SleepSessionRecord::class)
    val hrvPermission: String = HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class)
    val restingHrPermission: String = HealthPermission.getReadPermission(RestingHeartRateRecord::class)
    val heartRatePermission: String = HealthPermission.getReadPermission(HeartRateRecord::class)
    val stepsPermission: String = HealthPermission.getReadPermission(StepsRecord::class)
    val activeCaloriesPermission: String = HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class)

    val metricReadPermissions: Set<String> = linkedSetOf(
        sleepPermission,
        hrvPermission,
        restingHrPermission,
        heartRatePermission,
        stepsPermission,
        activeCaloriesPermission
    )

    val allRequestedPermissions: Set<String> = metricReadPermissions + HISTORY_PERMISSION

    fun availability(context: Context): HealthConnectAvailability {
        return when (runCatching { HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE) }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)) {
            HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectAvailability.UPDATE_REQUIRED
            else -> HealthConnectAvailability.UNAVAILABLE
        }
    }

    suspend fun status(context: Context): HealthConnectStatus = withContext(Dispatchers.IO) {
        val avail = availability(context)
        if (avail != HealthConnectAvailability.AVAILABLE) {
            return@withContext HealthConnectStatus(avail)
        }
        val granted = runCatching {
            HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
        }.getOrDefault(emptySet())
        HealthConnectStatus(
            availability = avail,
            grantedPermissions = granted,
            hasHistoryPermission = HISTORY_PERMISSION in granted
        )
    }

    /**
     * Reads granted Health Connect metrics (up to 365 days with history permission, or 30 days without)
     * and updates [repository]. Safe to call on resume; does nothing if no permissions are granted.
     */
    suspend fun sync(
        context: Context,
        repository: CompanionDataRepository,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): HealthConnectSyncResult = withContext(Dispatchers.IO) {
        val currentStatus = status(context)
        if (currentStatus.availability != HealthConnectAvailability.AVAILABLE || !currentStatus.hasAnyReadPermission) {
            repository.removeLiveSnapshot(TrackerSourceId.HEALTH)
            return@withContext HealthConnectSyncResult(currentStatus)
        }

        val client = runCatching { HealthConnectClient.getOrCreate(context) }.getOrElse { err ->
            return@withContext HealthConnectSyncResult(currentStatus, errorMessage = err.message)
        }

        val today = LocalDate.now(zoneId)
        val lookbackDays = if (currentStatus.hasHistoryPermission) MAX_HISTORY_DAYS else DEFAULT_NO_HISTORY_DAYS
        val startDate = today.minusDays(lookbackDays - 1)
        val startInstant = startDate.atStartOfDay(zoneId).toInstant()
        val endInstant = Instant.now()
        val granted = currentStatus.grantedPermissions

        val sleepIntervals = if (sleepPermission in granted) {
            readSleepIntervals(client, startInstant, endInstant)
        } else {
            emptyList()
        }

        val hrvSamples = if (hrvPermission in granted) {
            readHrvSamples(client, startInstant, endInstant)
        } else {
            emptyList()
        }

        val restingHrByDate = if (restingHrPermission in granted) {
            aggregateSingleDailyMetric(client, RestingHeartRateRecord.BPM_AVG, startDate, today) { it.toDouble() }
        } else {
            emptyMap()
        }

        val avgHrByDate = if (heartRatePermission in granted) {
            aggregateSingleDailyMetric(client, HeartRateRecord.BPM_AVG, startDate, today) { it.toDouble() }
        } else {
            emptyMap()
        }

        val stepsByDate = if (stepsPermission in granted) {
            aggregateSingleDailyMetric(client, StepsRecord.COUNT_TOTAL, startDate, today) { it.toDouble() }
        } else {
            emptyMap()
        }

        val activeCaloriesByDate = if (activeCaloriesPermission in granted) {
            aggregateSingleDailyMetric(client, ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL, startDate, today) {
                it.inKilocalories
            }
        } else {
            emptyMap()
        }

        val snapshot = HealthConnectDailyAggregator.buildSnapshot(
            sleepIntervals = sleepIntervals,
            hrvSamples = hrvSamples,
            restingHrByDate = restingHrByDate,
            avgHrByDate = avgHrByDate,
            stepsByDate = stepsByDate,
            activeCaloriesByDate = activeCaloriesByDate,
            zoneId = zoneId
        )

        repository.upsertLiveSnapshot(snapshot)
        HealthConnectSyncResult(status = currentStatus, snapshot = snapshot)
    }

    fun openHealthConnectSettings(context: Context): Boolean {
        val settingsIntent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(settingsIntent) }.isSuccess) return true
        return openHealthConnectStorePage(context)
    }

    fun openHealthConnectStorePage(context: Context): Boolean {
        val uri = Uri.parse("market://details?id=$PROVIDER_PACKAGE&url=healthconnect%3A%2F%2Fonboarding")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage("com.android.vending")
            putExtra("overlay", true)
            putExtra("callerId", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
        val web = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$PROVIDER_PACKAGE")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        return runCatching { context.startActivity(web) }.isSuccess
    }

    private suspend fun readSleepIntervals(
        client: HealthConnectClient,
        start: Instant,
        end: Instant
    ): List<HealthSleepInterval> = runCatching {
        val result = mutableListOf<HealthSleepInterval>()
        var token: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = SleepSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageSize = 500,
                    pageToken = token
                )
            )
            response.records.forEach { rec ->
                if (rec.endTime.isAfter(rec.startTime)) {
                    result += HealthSleepInterval(rec.startTime, rec.endTime)
                }
            }
            token = response.pageToken
            pages++
        } while (!token.isNullOrBlank() && pages < 20)
        result
    }.getOrDefault(emptyList())

    private suspend fun readHrvSamples(
        client: HealthConnectClient,
        start: Instant,
        end: Instant
    ): List<HealthTimedSample> = runCatching {
        val result = mutableListOf<HealthTimedSample>()
        var token: String? = null
        var pages = 0
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = HeartRateVariabilityRmssdRecord::class,
                    timeRangeFilter = TimeRangeFilter.between(start, end),
                    pageSize = 1000,
                    pageToken = token
                )
            )
            response.records.forEach { rec ->
                val ms = rec.heartRateVariabilityMillis
                if (ms.isFinite() && ms > 0.0) {
                    result += HealthTimedSample(rec.time, ms)
                }
            }
            token = response.pageToken
            pages++
        } while (!token.isNullOrBlank() && pages < 30)
        result
    }.getOrDefault(emptyList())

    private suspend fun <T : Any> aggregateSingleDailyMetric(
        client: HealthConnectClient,
        metric: AggregateMetric<T>,
        startDate: LocalDate,
        endDate: LocalDate,
        toDouble: (T) -> Double
    ): Map<LocalDate, Double> = runCatching {
        val out = linkedMapOf<LocalDate, Double>()
        var chunkStart = startDate
        val endExclusive = endDate.plusDays(1)
        while (chunkStart.isBefore(endExclusive)) {
            val next = chunkStart.plusDays(CHUNK_DAYS)
            val chunkEnd = if (next.isAfter(endExclusive)) endExclusive else next
            val response = client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(metric),
                    timeRangeFilter = TimeRangeFilter.between(
                        LocalDateTime.of(chunkStart, java.time.LocalTime.MIDNIGHT),
                        LocalDateTime.of(chunkEnd, java.time.LocalTime.MIDNIGHT)
                    ),
                    timeRangeSlicer = Period.ofDays(1)
                )
            )
            for (bucket in response) {
                val raw = bucket.result[metric] ?: continue
                val value = toDouble(raw)
                if (value.isFinite() && value > 0.0) {
                    out[bucket.startTime.toLocalDate()] = value
                }
            }
            chunkStart = chunkEnd
        }
        out
    }.getOrDefault(emptyMap())
}
