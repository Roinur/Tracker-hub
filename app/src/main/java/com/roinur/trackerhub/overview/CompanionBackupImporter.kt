package com.roinur.trackerhub.overview

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.zip.ZipInputStream
import kotlin.math.abs

/**
 * Pure-JVM auto-detecting importer for companion tracker backups (`.json` and `.zip`).
 * Supports Book Tracker, Caffeine Tracker, Sauce Tracker, Stock Tracker, and Map Tracker.
 */
object CompanionBackupImporter {

    private const val MAX_BYTES = 48 * 1024 * 1024

    fun importFromStream(
        input: InputStream,
        fileName: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): CompanionAppSnapshot? {
        val rawBytes = readBounded(input, MAX_BYTES) ?: return null
        if (rawBytes.isEmpty()) return null

        if (isZipBytes(rawBytes)) {
            return importFromZipBytes(rawBytes, fileName, zoneId, nowMillis)
        }
        val text = rawBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        return importFromJsonText(text, fileName, zoneId, nowMillis)
    }

    const val LIVE_SNAPSHOT_FORMAT = "com.roinur.trackerhub.live_snapshot"

    fun importFromJsonText(
        jsonText: String,
        fileName: String? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMillis: Long = System.currentTimeMillis()
    ): CompanionAppSnapshot? {
        val root = OverviewJson.parseObject(jsonText) ?: return null
        val format = (root["format"] as? String).orEmpty()
        val appIdentity = (root["appIdentity"] as? String).orEmpty()

        return when {
            format.contains("caffeinetracker", ignoreCase = true) ||
                (root["intakes"] is List<*> && root["drinks"] is List<*>) ->
                parseCaffeineBackup(root, fileName, zoneId, nowMillis)

            format.contains("stocktracker", ignoreCase = true) ||
                appIdentity.equals("Stock Tracker", ignoreCase = true) ||
                (root["holdings"] is List<*> && root["transactions"] is List<*>) ->
                parseStockBackup(root, fileName, zoneId, nowMillis)

            root["source_platform"] is Map<*, *> || root["profile_entries"] is List<*> ||
                (root["sources"] is List<*> && root["profiles"] is List<*>) ->
                parseSauceBackup(root, fileName, zoneId, nowMillis)

            root["reading_sessions"] is List<*> || root["books"] is List<*> ->
                parseBookBackup(root, fileName, zoneId, nowMillis)

            format.contains("maptracker", ignoreCase = true) ||
                root["tracks"] is List<*> ||
                root["visits"] is List<*> ||
                root["places"] is List<*> ->
                parseMapBackup(root, fileName, zoneId, nowMillis)

            else -> null
        }
    }

    private fun importFromZipBytes(
        zipBytes: ByteArray,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            var count = 0
            while (entry != null && count < 128) {
                count++
                if (!entry.isDirectory && entry.name.endsWith(".json", ignoreCase = true)) {
                    val entryBytes = readBounded(zis, MAX_BYTES)
                    if (entryBytes != null && entryBytes.isNotEmpty()) {
                        val text = entryBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
                        val parsed = importFromJsonText(text, fileName ?: entry.name, zoneId, nowMillis)
                        if (parsed != null) return parsed
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return null
    }

    internal fun importLiveSnapshot(json: String, nowMillis: Long = System.currentTimeMillis()): CompanionAppSnapshot? {
        val root = OverviewJson.parseObject(json) ?: return null
        if (root["format"] != LIVE_SNAPSHOT_FORMAT || (root["version"] as? Number)?.toDouble() != 1.0) return null
        val source = TrackerSourceId.fromStorageKey(root["source"] as? String) ?: return null
        val totalLibrary = wholeCount(root["totalLibraryCount"]) ?: return null
        val daysRaw = root["days"] as? List<*> ?: return null
        val buckets = linkedMapOf<String, CompanionDailyBucket>()
        for (item in daysRaw) {
            val day = item as? Map<*, *> ?: return null
            val date = (day["d"] as? String)?.takeIf { it.length == 10 } ?: return null
            if (runCatching { LocalDate.parse(date) }.isFailure || date in buckets) return null
            val primary = (day["p"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            val secondary = (day["s"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
            val events = wholeCount(day["e"]) ?: return null
            val extras = decodeExtraMetrics(day["m"], source)
            buckets[date] = CompanionDailyBucket(date, primary, secondary, events, extras)
        }
        return CompanionAppSnapshot(
            source = source,
            importedAtEpochMillis = nowMillis,
            sourceFileName = null,
            totalLibraryCount = totalLibrary,
            dailyBuckets = buckets,
            isLive = true
        )
    }

    private fun wholeCount(value: Any?): Int? {
        val count = (value as? Number)?.toDouble() ?: return null
        return count.toInt().takeIf { it >= 0 && it.toDouble() == count }
    }

    internal fun decodeExtraMetrics(raw: Any?, source: TrackerSourceId): Map<OverviewMetricId, Double> {
        val entries = (raw as? Map<*, *>)?.entries.orEmpty()
        return entries.mapNotNull { (key, value) ->
            val metric = OverviewMetricId.fromStorageKey(key as? String) ?: return@mapNotNull null
            val number = (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 } ?: return@mapNotNull null
            (metric to number).takeIf { metric.source == source }
        }.toMap()
    }

    private fun parseCaffeineBackup(
        root: Map<String, Any?>,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot {
        val intakes = root["intakes"] as? List<*> ?: emptyList<Any?>()
        val drinks = root["drinks"] as? List<*> ?: emptyList<Any?>()
        val buckets = linkedMapOf<String, MutableBucket>()

        for (item in intakes) {
            val map = item as? Map<*, *> ?: continue
            val ts = (map["timestamp"] as? Number)?.toLong() ?: continue
            val date = epochMillisToIsoDate(ts, zoneId) ?: continue
            val mg = (map["caffeineMg"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val servings = (map["servings"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
            val b = buckets.getOrPut(date) { MutableBucket() }
            b.primary += mg
            b.secondary += servings
            b.events += 1
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.CAFFEINE,
            importedAtEpochMillis = nowMillis,
            sourceFileName = fileName,
            totalLibraryCount = drinks.size,
            dailyBuckets = buckets.mapValues { (date, b) -> b.toImmutable(date) }
        )
    }

    private fun parseBookBackup(
        root: Map<String, Any?>,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot {
        val sessions = root["reading_sessions"] as? List<*> ?: emptyList<Any?>()
        val books = root["books"] as? List<*> ?: emptyList<Any?>()
        val buckets = linkedMapOf<String, MutableBucket>()

        for (item in sessions) {
            val map = item as? Map<*, *> ?: continue
            val excluded = (map["exclude_from_statistics"] as? Number)?.toInt() ?: 0
            if (excluded != 0) continue
            val date = parseFlexibleDate(map["ended_at"], zoneId)
                ?: parseFlexibleDate(map["started_at"], zoneId)
                ?: continue
            val pages = (map["pages_read"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            val seconds = (map["duration_seconds"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            val b = buckets.getOrPut(date) { MutableBucket() }
            b.primary += pages
            b.secondary += seconds / 60.0
            b.events += 1
        }

        val finishedCount = books.count { entry ->
            val map = entry as? Map<*, *> ?: return@count false
            val status = (map["status"] as? String).orEmpty()
            status.equals("FINISHED", ignoreCase = true) || status.equals("COMPLETED", ignoreCase = true)
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.BOOK,
            importedAtEpochMillis = nowMillis,
            sourceFileName = fileName,
            totalLibraryCount = finishedCount,
            dailyBuckets = buckets.mapValues { (date, b) -> b.toImmutable(date) }
        )
    }

    private fun parseSauceBackup(
        root: Map<String, Any?>,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot {
        val platform = root["source_platform"] as? Map<*, *>
        val sourceEntries = (platform?.get("source_entries") ?: root["source_entries"]) as? List<*> ?: emptyList<Any?>()
        val sourceByEntryId = hashMapOf<Long, String>()
        val pagesByEntryId = hashMapOf<Long, Double>()
        sourceEntries.filterIsInstance<Map<*, *>>().forEach { row ->
            val id = (row["id"] as? Number)?.toLong() ?: return@forEach
            val src = (row["source_id"] as? String)?.lowercase().orEmpty().ifBlank { "nhentai" }
            sourceByEntryId[id] = src
            val units = (row["unit_count"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            pagesByEntryId[id] = units
        }

        val entries = (platform?.get("profile_entries") ?: root["profile_entries"] ?: root["entries"] ?: root["galleries"])
            as? List<*> ?: emptyList<Any?>()
        val allEntryMaps = entries.filterIsInstance<Map<*, *>>()
        val sessions = (platform?.get("reading_sessions") ?: root["reading_sessions"]) as? List<*>
        val imageActivity = (platform?.get("image_board_activity") ?: root["image_board_activity"]) as? List<*>
        val chapterProgress = (platform?.get("source_chapter_progress") ?: root["source_chapter_progress"]) as? List<*>
        val imageSources = setOf("yandere", "konachan", "danbooru", "gelbooru", "safebooru")

        val buckets = linkedMapOf<String, MutableBucket>()
        val uniqueEntryIds = hashSetOf<String>()

        fun addExtra(date: String, metric: OverviewMetricId, delta: Double) {
            if (delta <= 0.0) return
            val b = buckets.getOrPut(date) { MutableBucket() }
            b.extra[metric] = (b.extra[metric] ?: 0.0) + delta
        }

        val likedKeysFromActivity = hashSetOf<String>()
        imageActivity?.filterIsInstance<Map<*, *>>()?.forEach { row ->
            val likes = (row["likes"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            if (likes <= 0.0) return@forEach
            val src = (row["source_id"] as? String)?.lowercase().orEmpty()
            val remote = (row["remote_id"] as? String).orEmpty()
            if (src.isNotBlank() && remote.isNotBlank()) likedKeysFromActivity += "$src:$remote"
            val date = parseFlexibleDate(row["day_key"], zoneId) ?: return@forEach
            addExtra(date, OverviewMetricId.SAUCE_BOORU_LIKED, likes)
        }

        val sessionChapters = hashSetOf<String>()
        sessions?.filterIsInstance<Map<*, *>>()?.forEach { row ->
            val src = (row["source_id"] as? String)?.lowercase().orEmpty().ifBlank { "nhentai" }
            val date = parseFlexibleDate(row["day_key"], zoneId)
                ?: parseFlexibleDate(row["ended_at"], zoneId)
                ?: parseFlexibleDate(row["started_at"], zoneId) ?: return@forEach
            val pages = (row["pages_viewed"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            if (src == "mangadex") {
                if (pages > 0.0) {
                    val day = buckets.getOrPut(date) { MutableBucket() }
                    day.primary += pages
                    addExtra(date, OverviewMetricId.SAUCE_MANGA_PAGES, pages)
                    val remote = (row["remote_id"] as? String).orEmpty()
                    val chapter = (row["chapter_id"] as? String).orEmpty()
                    if (remote.isNotBlank() && chapter.isNotBlank()) sessionChapters += "$remote:$chapter"
                }
            } else if (src == "nhentai") {
                val day = buckets.getOrPut(date) { MutableBucket() }
                day.primary += pages
                day.events++
            }
        }

        chapterProgress?.filterIsInstance<Map<*, *>>()?.forEach { row ->
            val src = (row["source_id"] as? String)?.lowercase().orEmpty()
            if (src != "mangadex") return@forEach
            val pages = (row["page_count"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0
            val remote = (row["remote_id"] as? String).orEmpty()
            val chapter = (row["chapter_id"] as? String).orEmpty()
            if (pages <= 0.0 || "$remote:$chapter" in sessionChapters) return@forEach
            val date = parseFlexibleDate(row["completed_at"], zoneId) ?: return@forEach
            val day = buckets.getOrPut(date) { MutableBucket() }
            day.primary += pages
            addExtra(date, OverviewMetricId.SAUCE_MANGA_PAGES, pages)
        }

        val seenNhentaiEntryIds = hashSetOf<Long>()
        allEntryMaps.forEach { row ->
            val entryId = (row["source_entry_id"] as? Number)?.toLong()
            val src = entryId?.let { sourceByEntryId[it] } ?: (row["source_id"] as? String)?.lowercase().orEmpty().ifBlank { "nhentai" }
            val uniqueKey = entryId?.toString() ?: row["code"]?.toString() ?: row.hashCode().toString()
            uniqueEntryIds += "$src:$uniqueKey"

            when {
                src == "nhentai" -> {
                    val alreadySeen = entryId != null && !seenNhentaiEntryIds.add(entryId)
                    if (!alreadySeen) {
                        parseFlexibleDate(row["added_at"], zoneId)?.let { added ->
                            addExtra(added, OverviewMetricId.SAUCE_IMPORTED, 1.0)
                        }
                        if (sessions == null) {
                            parseFlexibleDate(row["read_at"], zoneId)?.let { readDate ->
                                val day = buckets.getOrPut(readDate) { MutableBucket() }
                                day.events++
                                day.primary += entryId?.let { pagesByEntryId[it] } ?: 0.0
                            }
                        }
                    }
                }
                src in imageSources -> {
                    val added = parseFlexibleDate(row["added_at"], zoneId)
                    if (added != null && "$src:$uniqueKey" !in likedKeysFromActivity) {
                        addExtra(added, OverviewMetricId.SAUCE_BOORU_LIKED, 1.0)
                    }
                }
            }
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.SAUCE,
            importedAtEpochMillis = nowMillis,
            sourceFileName = fileName,
            totalLibraryCount = uniqueEntryIds.size,
            dailyBuckets = buckets.mapValues { (date, b) -> b.toImmutable(date) }
        )
    }

    private fun parseStockBackup(
        root: Map<String, Any?>,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot {
        val holdings = root["holdings"] as? List<*> ?: emptyList<Any?>()
        val transactions = root["transactions"] as? List<*> ?: emptyList<Any?>()
        val buckets = linkedMapOf<String, MutableBucket>()

        val activeHoldings = holdings.count { entry ->
            val map = entry as? Map<*, *> ?: return@count false
            val shares = (map["shares"] as? Number)?.toDouble() ?: 0.0
            shares > 0.0
        }

        for (item in transactions) {
            val map = item as? Map<*, *> ?: continue
            val date = parseFlexibleDate(map["date"], zoneId)
                ?: parseFlexibleDate(map["createdAt"], zoneId)
                ?: continue
            val type = (map["type"] as? String).orEmpty().uppercase()
            val shares = (map["shares"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
            val price = (map["price"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 0.0
            val amount = abs(shares * price)
            val b = buckets.getOrPut(date) { MutableBucket() }
            if (type.contains("DIVIDEND")) {
                b.primary += amount
            } else {
                b.secondary += amount
            }
            b.events += 1
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.STOCK,
            importedAtEpochMillis = nowMillis,
            sourceFileName = fileName,
            totalLibraryCount = activeHoldings,
            dailyBuckets = buckets.mapValues { (date, b) -> b.toImmutable(date) }
        )
    }

    private fun parseMapBackup(
        root: Map<String, Any?>,
        fileName: String?,
        zoneId: ZoneId,
        nowMillis: Long
    ): CompanionAppSnapshot {
        val buckets = linkedMapOf<String, MutableBucket>()
        val places = root["places"] as? List<*> ?: emptyList<Any?>()
        val visits = root["visits"] as? List<*> ?: emptyList<Any?>()
        val tracks = root["tracks"] as? List<*> ?: emptyList<Any?>()

        val edges = root["distanceEdges"] as? List<*> ?: emptyList<Any?>()
        for (item in edges) {
            val edge = item as? Map<*, *> ?: continue
            val start = (edge["start"] as? Number)?.toLong()?.takeIf { it > 0 } ?: continue
            val end = (edge["end"] as? Number)?.toLong()?.takeIf { it >= start && it - start <= 120_000 } ?: continue
            val meters = (edge["distance"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
            val day = Instant.ofEpochMilli(start).atZone(zoneId).toLocalDate()
            val nextDay = day.plusDays(1)
            val midnight = nextDay.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val beforeMidnight = if (end <= midnight) meters else meters * (midnight - start) / (end - start)
            buckets.getOrPut(day.toString()) { MutableBucket() }.primary += beforeMidnight / 1000
            if (end > midnight) {
                buckets.getOrPut(nextDay.toString()) { MutableBucket() }.primary += (meters - beforeMidnight) / 1000
            }
        }

        for (item in tracks) {
            val map = item as? Map<*, *> ?: continue
            val date = parseFlexibleDate(map["date"], zoneId)
                ?: parseFlexibleDate(map["startedAt"], zoneId)
                ?: parseFlexibleDate(map["timestamp"], zoneId)
                ?: continue
            val km = (map["distanceKm"] as? Number)?.toDouble()
                ?: ((map["distanceMeters"] as? Number)?.toDouble()?.div(1000.0))
                ?: 0.0
            val b = buckets.getOrPut(date) { MutableBucket() }
            b.primary += km.coerceAtLeast(0.0)
            b.events += 1
        }

        for (item in visits) {
            val map = item as? Map<*, *> ?: continue
            val date = parseFlexibleDate(map["start"], zoneId)
                ?: parseFlexibleDate(map["date"], zoneId)
                ?: parseFlexibleDate(map["arrivedAt"], zoneId)
                ?: parseFlexibleDate(map["timestamp"], zoneId)
                ?: continue
            val dwellMin = (map["duration"] as? Number)?.toDouble()?.div(60_000.0)
                ?: (map["dwellMinutes"] as? Number)?.toDouble()
                ?: ((map["dwellSeconds"] as? Number)?.toDouble()?.div(60.0))
                ?: 0.0
            val b = buckets.getOrPut(date) { MutableBucket() }
            b.secondary += dwellMin.coerceAtLeast(0.0)
            b.events += 1
        }

        return CompanionAppSnapshot(
            source = TrackerSourceId.MAP,
            importedAtEpochMillis = nowMillis,
            sourceFileName = fileName,
            totalLibraryCount = places.filterIsInstance<Map<*, *>>().count { it["hidden"] != true },
            dailyBuckets = buckets.mapValues { (date, b) -> b.toImmutable(date) }
        )
    }

    internal fun parseFlexibleDate(value: Any?, zoneId: ZoneId): String? {
        if (value == null) return null
        if (value is Number) {
            val raw = value.toLong()
            if (raw <= 0L) return null
            val millis = if (raw < 10_000_000_000L) raw * 1000L else raw
            return epochMillisToIsoDate(millis, zoneId)
        }
        val text = value.toString().trim()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { numeric ->
            if (numeric > 0L) {
                val millis = if (numeric < 10_000_000_000L) numeric * 1000L else numeric
                return epochMillisToIsoDate(millis, zoneId)
            }
        }
        // Leading YYYY-MM-DD
        if (text.length >= 10 && text[4] == '-' && text[7] == '-') {
            val prefix = text.substring(0, 10)
            runCatching { LocalDate.parse(prefix) }.getOrNull()?.let {
                // If it's a full ISO instant with timezone offset, convert to local zone first
                if (text.length > 10 && (text.endsWith("Z") || text.contains('+') || text.lastIndexOf('-') > 9)) {
                    runCatching { Instant.parse(text).atZone(zoneId).toLocalDate() }.getOrNull()
                        ?.let { zoned -> return zoned.toString() }
                    runCatching { OffsetDateTime.parse(text).atZoneSameInstant(zoneId).toLocalDate() }.getOrNull()
                        ?.let { zoned -> return zoned.toString() }
                    runCatching { ZonedDateTime.parse(text).withZoneSameInstant(zoneId).toLocalDate() }.getOrNull()
                        ?.let { zoned -> return zoned.toString() }
                }
                return it.toString()
            }
        }
        return null
    }

    private fun epochMillisToIsoDate(millis: Long, zoneId: ZoneId): String? {
        if (millis <= 0L) return null
        return runCatching {
            Instant.ofEpochMilli(millis).atZone(zoneId).toLocalDate().toString()
        }.getOrNull()
    }

    private fun isZipBytes(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte() || bytes[2] == 0x07.toByte())
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private class MutableBucket {
        var primary: Double = 0.0
        var secondary: Double = 0.0
        var events: Int = 0
        val extra: MutableMap<OverviewMetricId, Double> = linkedMapOf()
        fun toImmutable(date: String) = CompanionDailyBucket(
            date = date,
            primaryValue = primary,
            secondaryValue = secondary,
            eventCount = events,
            extraMetrics = extra.toMap()
        )
    }
}

/**
 * Lightweight, dependency-free JSON reader/writer shared by Overview persistence and backup import.
 */
internal object OverviewJson {
    fun parseObject(text: String): Map<String, Any?>? {
        if (text.isBlank()) return null
        return try {
            val parser = Parser(text)
            val value = parser.parseValue()
            parser.skipWs()
            if (parser.isAtEnd() && value is Map<*, *>) {
                @Suppress("UNCHECKED_CAST")
                value as Map<String, Any?>
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun appendString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= s.length

        fun skipWs() {
            while (pos < s.length) {
                when (s[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(): Any? {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("Unexpected EOF")
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char ${s[pos]}")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') throw IllegalArgumentException("Expected key")
                val key = parseString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') throw IllegalArgumentException("Expected :")
                pos++
                map[key] = parseValue()
                skipWs()
                if (pos >= s.length) throw IllegalArgumentException("Unterminated object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected , or }")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                if (pos >= s.length) throw IllegalArgumentException("Unterminated array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected , or ]")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Bad unicode")
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else (token.toLongOrNull() ?: token.toDouble())
        }

        private fun expectLiteral(literal: String, result: Any?): Any? {
            if (!s.regionMatches(pos, literal, 0, literal.length)) {
                throw IllegalArgumentException("Expected $literal")
            }
            pos += literal.length
            return result
        }
    }
}
