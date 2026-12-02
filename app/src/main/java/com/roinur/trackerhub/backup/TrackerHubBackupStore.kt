package com.roinur.trackerhub.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import com.roinur.trackerhub.counter.CounterBackupCodec
import com.roinur.trackerhub.counter.CounterItem
import java.io.File
import java.io.IOException

/** Same validate-before-rotate policy and five-version retention as Sauce Tracker. */
class TrackerHubBackupStore(private val context: Context) {
    private val directory = File(context.applicationContext.filesDir, "backups").apply { mkdirs() }
    private val prefs = context.applicationContext.getSharedPreferences("trackerhub_backup_location", Context.MODE_PRIVATE)

    var folder: String?
        get() = prefs.getString("tree", null)
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove("tree") else putString("tree", value)
            }.apply()
        }

    fun checkpoint(
        counters: List<CounterItem>,
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ) {
        val (bytes, _) = CounterBackupCodec.exportJsonToBytes(
            counters = counters,
            overviewPreferences = overviewPreferences
        )
        val text = bytes.toString(Charsets.UTF_8)
        val pending = File(directory, "pending.json")
        try {
            pending.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            val readBack = pending.readText(Charsets.UTF_8)
            check(readBack == text && isValidBackupText(readBack, counters.size)) {
                "Backupens kontrolläsning misslyckades."
            }
            val files = directory.listFiles().orEmpty().associateBy { it.name }
            val rotated = LocalBackupRetention.rotate(
                find = { files[it] },
                delete = { check(it.delete()) { "Kunde inte rotera äldsta backupen." } },
                rename = { old, name ->
                    File(directory, name).also { check(old.renameTo(it)) { "Kunde inte rotera backupen." } }
                }
            )
            val current = File(directory, PROCEDURAL_BACKUP_CURRENT_FILENAME)
            if (!pending.renameTo(current)) {
                rotated?.renameTo(current)
                throw IOException("Kunde inte spara den kontrollerade backupen.")
            }
        } catch (e: Throwable) {
            pending.delete()
            throw e
        }
        folder?.let { uri ->
            writeRollingProceduralBackup(context, Uri.parse(uri), text) { candidate ->
                isValidBackupText(candidate, counters.size)
            }
        }
    }

    fun preserveBeforeRestore(
        counters: List<CounterItem>,
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ) {
        val (bytes, _) = CounterBackupCodec.exportJsonToBytes(
            counters = counters,
            overviewPreferences = overviewPreferences
        )
        val text = bytes.toString(Charsets.UTF_8)
        check(isValidBackupText(text, counters.size)) {
            "Kunde inte verifiera säkerhetskopian före återställning."
        }
        val atomic = AtomicFile(File(directory, "before_restore.json"))
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        check(isValidBackupText(atomic.readFully().toString(Charsets.UTF_8), counters.size))
    }

    fun available(): List<File> = directory.listFiles().orEmpty()
        .filter {
            it.name == PROCEDURAL_BACKUP_CURRENT_FILENAME ||
                it.name in LocalBackupRetention.previousNames ||
                it.name == "before_restore.json"
        }
        .sortedByDescending { it.lastModified() }

    private fun isValidBackupText(text: String, expectedCount: Int): Boolean {
        val inspected = runCatching {
            CounterBackupCodec.inspectBackupBytes(text.toByteArray(Charsets.UTF_8))
        }.getOrNull() ?: return false
        return inspected.counters.size == expectedCount
    }
}

internal fun resolveExistingBackupContainerUri(context: Context, treeUri: Uri): Uri? {
    val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
    context.contentResolver.query(
        children,
        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null
    )?.use { c ->
        while (c.moveToNext()) {
            if (c.getString(1) == "Tracker Hub") {
                return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
            }
        }
    }
    return null
}

internal fun resolveOrCreateBackupContainerUri(context: Context, treeUri: Uri): Uri {
    resolveExistingBackupContainerUri(context, treeUri)?.let { return it }
    val root = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    return DocumentsContract.createDocument(
        context.contentResolver,
        root,
        DocumentsContract.Document.MIME_TYPE_DIR,
        "Tracker Hub"
    ) ?: throw IOException("Kunde inte skapa backupmappen.")
}
