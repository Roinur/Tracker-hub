package com.roinur.trackerhub.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.IOException

internal const val PROCEDURAL_BACKUP_CURRENT_FILENAME = "trackerhub_backup.json"
internal const val PROCEDURAL_BACKUP_PREVIOUS_1_FILENAME = "trackerhub_backup_previous_1.json"
internal const val PROCEDURAL_BACKUP_PREVIOUS_2_FILENAME = "trackerhub_backup_previous_2.json"
internal const val PROCEDURAL_BACKUP_PREVIOUS_3_FILENAME = "trackerhub_backup_previous_3.json"
internal const val PROCEDURAL_BACKUP_PREVIOUS_4_FILENAME = "trackerhub_backup_previous_4.json"
private const val PROCEDURAL_BACKUP_PENDING_FILENAME = "trackerhub_backup_pending.json"
private const val MAX_ROLLING_BYTES = 20 * 1024 * 1024

private data class ProceduralBackupDocument(
    val uri: Uri,
    val displayName: String
)

internal fun readCurrentProceduralBackupTextOrNull(context: Context, treeUri: Uri): String? {
    val rootUri = resolveExistingBackupContainerUri(context.applicationContext, treeUri) ?: return null
    val current = listProceduralBackupDocuments(context, treeUri, rootUri)
        .firstOrNull { it.displayName == PROCEDURAL_BACKUP_CURRENT_FILENAME }
        ?: return null
    return runCatching { readProceduralBackupText(context, current.uri) }.getOrNull()
}

internal fun writeRollingProceduralBackup(
    context: Context,
    treeUri: Uri,
    text: String,
    validator: (String) -> Boolean
) {
    val appContext = context.applicationContext
    val rootUri = resolveOrCreateBackupContainerUri(appContext, treeUri)
    var documents = listProceduralBackupDocuments(appContext, treeUri, rootUri)
    documents.firstOrNull { it.displayName == PROCEDURAL_BACKUP_PENDING_FILENAME }?.let { stale ->
        DocumentsContract.deleteDocument(appContext.contentResolver, stale.uri)
    }

    val pendingUri = DocumentsContract.createDocument(
        appContext.contentResolver,
        rootUri,
        "application/json",
        PROCEDURAL_BACKUP_PENDING_FILENAME
    ) ?: throw IOException("Kunde inte skapa temporär lokal backupfil.")

    try {
        writeProceduralBackupText(appContext, pendingUri, text)
        val verifiedText = readProceduralBackupText(appContext, pendingUri)
        if (verifiedText != text || !validator(verifiedText)) {
            throw IOException("Den nya lokala backupen klarade inte kontrolläsningen.")
        }

        documents = listProceduralBackupDocuments(appContext, treeUri, rootUri)
        val byName = documents.associateBy { it.displayName }
        val rotatedCurrentUri = LocalBackupRetention.rotate(
            find = { byName[it] },
            delete = { old ->
                if (!DocumentsContract.deleteDocument(appContext.contentResolver, old.uri)) {
                    throw IOException("Kunde inte rotera äldsta lokala backupen.")
                }
            },
            rename = { old, nextName ->
                ProceduralBackupDocument(renameProceduralBackup(appContext, old, nextName), nextName)
            }
        )?.uri

        try {
            val installedCurrent = DocumentsContract.renameDocument(
                appContext.contentResolver,
                pendingUri,
                PROCEDURAL_BACKUP_CURRENT_FILENAME
            )
            if (installedCurrent == null) {
                throw IOException("Kunde inte spara den validerade backupen som aktuell.")
            }
        } catch (failure: Throwable) {
            if (rotatedCurrentUri != null) {
                runCatching {
                    DocumentsContract.renameDocument(
                        appContext.contentResolver,
                        rotatedCurrentUri,
                        PROCEDURAL_BACKUP_CURRENT_FILENAME
                    ) ?: throw IOException("Kunde inte återställa föregående backup efter rotationsfel.")
                }.getOrElse { restoreFailure ->
                    failure.addSuppressed(restoreFailure)
                }
            }
            throw failure
        }
    } catch (failure: Throwable) {
        runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, pendingUri) }
        throw failure
    }
}

private fun renameProceduralBackup(
    context: Context,
    document: ProceduralBackupDocument,
    nextName: String
): Uri {
    return DocumentsContract.renameDocument(context.contentResolver, document.uri, nextName)
        ?: throw IOException("Kunde inte rotera ${document.displayName} till $nextName.")
}

private fun listProceduralBackupDocuments(
    context: Context,
    treeUri: Uri,
    rootUri: Uri
): List<ProceduralBackupDocument> {
    val rootDocumentId = DocumentsContract.getDocumentId(rootUri)
    if (rootDocumentId.isBlank()) throw IOException("Ogiltig backupmapp.")
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocumentId)
    val rows = mutableListOf<ProceduralBackupDocument>()
    context.contentResolver.query(
        childrenUri,
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        ),
        null,
        null,
        null
    )?.use { cursor ->
        val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        if (idIndex < 0 || nameIndex < 0) return@use
        while (cursor.moveToNext()) {
            val id = cursor.getString(idIndex).orEmpty()
            val name = cursor.getString(nameIndex).orEmpty()
            if (id.isNotBlank() && name.isNotBlank()) {
                rows += ProceduralBackupDocument(
                    uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                    displayName = name
                )
            }
        }
    }
    return rows
}

private fun readProceduralBackupText(context: Context, uri: Uri): String {
    return context.contentResolver.openInputStream(uri)?.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > MAX_ROLLING_BYTES) throw IOException("Backupfilen överskrider maxstorleken.")
            out.write(buf, 0, read)
        }
        out.toByteArray().toString(Charsets.UTF_8)
    } ?: throw IOException("Kunde inte läsa den lokala backupfilen.")
}

private fun writeProceduralBackupText(context: Context, uri: Uri, text: String) {
    val output = context.contentResolver.openOutputStream(uri, "wt")
        ?: context.contentResolver.openOutputStream(uri, "w")
        ?: throw IOException("Kunde inte skriva den lokala backupfilen.")
    output.use { stream ->
        stream.write(text.toByteArray(Charsets.UTF_8))
        stream.flush()
    }
}
