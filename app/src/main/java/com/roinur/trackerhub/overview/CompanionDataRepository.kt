package com.roinur.trackerhub.overview

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

data class FolderSyncSummary(
    val syncedSources: List<TrackerSourceId>,
    val scannedFiles: Int
)

class CompanionDataRepository(
    private val storeFile: File
) {
    private val backupFile = File(storeFile.parentFile, "${storeFile.name}.bak")
    private val tempFile = File(storeFile.parentFile, "${storeFile.name}.tmp")
    private val lock = Any()
    private var backups = loadFromDisk().mapValues { (_, snapshot) -> snapshot.copy(isLive = false) }
    private var liveSnapshots = emptyMap<TrackerSourceId, CompanionAppSnapshot>()
    private val _snapshots = MutableStateFlow(backups)

    fun replaceLiveSnapshots(snapshots: List<CompanionAppSnapshot>) {
        synchronized(lock) {
            val preservedHealth = liveSnapshots[TrackerSourceId.HEALTH]
            val next = snapshots.associateBy { it.source }.toMutableMap()
            if (preservedHealth != null && TrackerSourceId.HEALTH !in next) {
                next[TrackerSourceId.HEALTH] = preservedHealth
            }
            liveSnapshots = next.toMap()
            _snapshots.value = backups + liveSnapshots
        }
    }

    fun upsertLiveSnapshot(snapshot: CompanionAppSnapshot) {
        synchronized(lock) {
            val next = liveSnapshots.toMutableMap()
            next[snapshot.source] = snapshot
            liveSnapshots = next.toMap()
            _snapshots.value = backups + liveSnapshots
        }
    }

    fun removeLiveSnapshot(source: TrackerSourceId) {
        synchronized(lock) {
            if (source !in liveSnapshots) return
            val next = liveSnapshots.toMutableMap()
            next.remove(source)
            liveSnapshots = next.toMap()
            _snapshots.value = backups + liveSnapshots
        }
    }
    val snapshots: StateFlow<Map<TrackerSourceId, CompanionAppSnapshot>> = _snapshots.asStateFlow()

    fun current(): Map<TrackerSourceId, CompanionAppSnapshot> = synchronized(lock) { _snapshots.value }

    fun saveSnapshot(snapshot: CompanionAppSnapshot) {
        synchronized(lock) {
            val next = backups.toMutableMap()
            next[snapshot.source] = snapshot
            persistLocked(next)
            backups = next.toMap()
            _snapshots.value = backups + liveSnapshots
        }
    }

    fun removeSource(source: TrackerSourceId) {
        synchronized(lock) {
            if (source !in backups) return
            val next = backups.toMutableMap()
            next.remove(source)
            persistLocked(next)
            backups = next.toMap()
            _snapshots.value = backups + liveSnapshots
        }
    }

    fun importFromUri(context: Context, uri: Uri): CompanionAppSnapshot? {
        val displayName = queryDisplayName(context, uri)
        val parsed = context.contentResolver.openInputStream(uri)?.use { stream ->
            CompanionBackupImporter.importFromStream(stream, fileName = displayName)
        } ?: return null
        saveSnapshot(parsed)
        return parsed
    }

    /**
     * Scans a user-granted backup folder (`ACTION_OPEN_DOCUMENT_TREE`) for the newest valid
     * backup file of each companion tracker app and refreshes the local overview cache.
     */
    fun syncFromBackupFolder(context: Context, treeUri: Uri): FolderSyncSummary {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
        val candidates = mutableListOf<Triple<Uri, String, Long>>()

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            while (cursor.moveToNext()) {
                val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                val modified = if (modIdx >= 0) cursor.getLong(modIdx) else 0L
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                if (name.endsWith(".json", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    candidates += Triple(docUri, name, modified)
                }
            }
        }

        // Process newest files first so we pick the latest backup per tracker source
        candidates.sortByDescending { it.third }
        val discovered = linkedMapOf<TrackerSourceId, CompanionAppSnapshot>()
        var scanned = 0
        for ((docUri, name, _) in candidates.take(40)) {
            if (discovered.size >= TrackerSourceId.entries.size - 1) break
            scanned++
            val parsed = runCatching {
                resolver.openInputStream(docUri)?.use { stream ->
                    CompanionBackupImporter.importFromStream(stream, fileName = name)
                }
            }.getOrNull() ?: continue
            if (parsed.source != TrackerSourceId.COUNTERS && !discovered.containsKey(parsed.source)) {
                discovered[parsed.source] = parsed
            }
        }

        if (discovered.isNotEmpty()) {
            synchronized(lock) {
                val merged = backups.toMutableMap()
                discovered.forEach { (source, snap) -> merged[source] = snap }
                persistLocked(merged)
                backups = merged.toMap()
                _snapshots.value = backups + liveSnapshots
            }
        }

        return FolderSyncSummary(
            syncedSources = discovered.keys.toList(),
            scannedFiles = scanned
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun loadFromDisk(): Map<TrackerSourceId, CompanionAppSnapshot> {
        readValidJson(storeFile)?.let { return it }
        readValidJson(backupFile)?.let { return it }
        return emptyMap()
    }

    private fun readValidJson(target: File): Map<TrackerSourceId, CompanionAppSnapshot>? {
        if (!target.exists() || target.length() == 0L) return null
        return try {
            decodeAll(target.readText(Charsets.UTF_8))
        } catch (_: IOException) {
            null
        }
    }

    private fun persistLocked(map: Map<TrackerSourceId, CompanionAppSnapshot>) {
        val payload = encodeAll(map)
        storeFile.parentFile?.mkdirs()
        tempFile.writeText(payload, Charsets.UTF_8)
        if (readValidJson(storeFile) != null) {
            try {
                storeFile.copyTo(backupFile, overwrite = true)
            } catch (_: IOException) {
                // Best-effort backup
            }
        }
        if (!tempFile.renameTo(storeFile)) {
            storeFile.writeText(payload, Charsets.UTF_8)
            tempFile.delete()
        }
    }

    companion object {
        private const val FILE_NAME = "companion_overview_v1.json"

        @Volatile
        private var instance: CompanionDataRepository? = null

        fun getInstance(context: Context): CompanionDataRepository {
            return instance ?: synchronized(this) {
                instance ?: CompanionDataRepository(
                    File(context.applicationContext.filesDir, FILE_NAME)
                ).also { instance = it }
            }
        }

        internal fun encodeAll(map: Map<TrackerSourceId, CompanionAppSnapshot>): String {
            val sb = StringBuilder(512)
            sb.append("{\"version\":1,\"sources\":[")
            map.values.sortedBy { it.source.ordinal }.forEachIndexed { idx, snap ->
                if (idx > 0) sb.append(',')
                sb.append("{\"source\":")
                OverviewJson.appendString(sb, snap.source.storageKey)
                sb.append(",\"importedAt\":").append(snap.importedAtEpochMillis)
                if (snap.sourceFileName != null) {
                    sb.append(",\"fileName\":")
                    OverviewJson.appendString(sb, snap.sourceFileName)
                }
                sb.append(",\"totalLibraryCount\":").append(snap.totalLibraryCount)
                sb.append(",\"isLive\":").append(snap.isLive)
                sb.append(",\"days\":[")
                snap.dailyBuckets.values.sortedBy { it.date }.forEachIndexed { dIdx, b ->
                    if (dIdx > 0) sb.append(',')
                    sb.append("{\"d\":")
                    OverviewJson.appendString(sb, b.date)
                    sb.append(",\"p\":").append(b.primaryValue)
                    sb.append(",\"s\":").append(b.secondaryValue)
                    sb.append(",\"e\":").append(b.eventCount)
                    if (b.extraMetrics.isNotEmpty()) {
                        sb.append(",\"m\":{")
                        b.extraMetrics.entries.forEachIndexed { index, (metric, value) ->
                            if (index > 0) sb.append(',')
                            OverviewJson.appendString(sb, metric.storageKey)
                            sb.append(':').append(value)
                        }
                        sb.append('}')
                    }
                    sb.append('}')
                }
                sb.append("]}")
            }
            sb.append("]}")
            return sb.toString()
        }

        internal fun decodeAll(text: String): Map<TrackerSourceId, CompanionAppSnapshot>? {
            val root = OverviewJson.parseObject(text) ?: return null
            val sources = root["sources"] as? List<*> ?: return null
            val result = linkedMapOf<TrackerSourceId, CompanionAppSnapshot>()
            for (item in sources) {
                val map = item as? Map<*, *> ?: continue
                val source = TrackerSourceId.fromStorageKey(map["source"] as? String) ?: continue
                val importedAt = (map["importedAt"] as? Number)?.toLong() ?: 0L
                val fileName = map["fileName"] as? String
                val totalLib = (map["totalLibraryCount"] as? Number)?.toInt() ?: 0
                val isLive = (map["isLive"] as? Boolean) ?: false
                val daysRaw = map["days"] as? List<*> ?: emptyList<Any?>()
                val buckets = linkedMapOf<String, CompanionDailyBucket>()
                for (dayObj in daysRaw) {
                    val dMap = dayObj as? Map<*, *> ?: continue
                    val date = dMap["d"] as? String ?: continue
                    val p = (dMap["p"] as? Number)?.toDouble() ?: 0.0
                    val s = (dMap["s"] as? Number)?.toDouble() ?: 0.0
                    val e = (dMap["e"] as? Number)?.toInt() ?: 0
                    val extras = CompanionBackupImporter.decodeExtraMetrics(dMap["m"], source)
                    buckets[date] = CompanionDailyBucket(date, p, s, e, extras)
                }
                result[source] = CompanionAppSnapshot(
                    source = source,
                    importedAtEpochMillis = importedAt,
                    sourceFileName = fileName,
                    totalLibraryCount = totalLib,
                    dailyBuckets = buckets,
                    isLive = isLive
                )
            }
            return result
        }
    }
}
