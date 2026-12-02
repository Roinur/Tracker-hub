package com.roinur.trackerhub.backup.drive

import com.roinur.trackerhub.backup.BackupJsonWriter
import com.roinur.trackerhub.counter.CounterBackupCodec
import com.roinur.trackerhub.counter.CounterItem
import org.json.JSONObject
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.Writer
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant

/** Cloud restore is a whole-installation restore with SHA-256 envelope integrity. */
internal object TrackerHubCloudBackup {
    const val FORMAT = "TRACKER_HUB_CLOUD_BACKUP_V1"
    const val MAX_BYTES = 20 * 1024 * 1024

    data class Decoded(
        val inspection: CounterBackupCodec.BackupInspectionResult,
        val payload: String,
        val fingerprint: String
    )

    data class Prepared(val file: File, val checksum: String, val fingerprint: String)

    fun snapshotJson(
        counters: List<CounterItem>,
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ): JSONObject {
        val (bytes, _) = CounterBackupCodec.exportJsonToBytes(
            counters = counters,
            overviewPreferences = overviewPreferences
        )
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }

    fun prepare(
        counters: List<CounterItem>,
        directory: File,
        fingerprintValue: String = fingerprint(counters),
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ): Prepared {
        val root = snapshotJson(counters, overviewPreferences)
        val payload = File.createTempFile("drive-payload-", ".tmp", directory)
        var envelope: File? = null
        try {
            boundedWriter(payload).use { BackupJsonWriter.write(root, it, prettyPrint = false) }
            val payloadHash = fileChecksum(payload)
            envelope = File.createTempFile("drive-upload-", ".json", directory)
            val metadata = JSONObject()
                .put("format", FORMAT)
                .put("restore_scope", "full_backup")
                .put("created_at", Instant.now().toString())
                .put("sha256", payloadHash)
            boundedWriter(envelope).use { writer ->
                writer.write(metadata.toString().dropLast(1))
                writer.write(",\"payload\":")
                payload.reader(Charsets.UTF_8).use { BackupJsonWriter.quoted(it, writer) }
                writer.write("}")
            }
            return Prepared(envelope, fileChecksum(envelope), fingerprintValue)
        } catch (error: Throwable) {
            envelope?.delete()
            throw error
        } finally {
            payload.delete()
        }
    }

    private fun boundedWriter(file: File): Writer = object : FilterOutputStream(file.outputStream()) {
        private var count = 0L
        private fun count(length: Int) {
            count += length
            require(count <= MAX_BYTES) {
                "Molnbackupen överstiger gränsen på 20 MB. Tidigare backuper är oförändrade."
            }
        }
        override fun write(value: Int) { count(1); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { count(length); out.write(bytes, offset, length) }
    }.bufferedWriter(Charsets.UTF_8)

    fun fileChecksum(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return hex(digest.digest())
    }

    fun encode(
        counters: List<CounterItem>,
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ): String {
        val (bytes, _) = CounterBackupCodec.exportJsonToBytes(
            counters = counters,
            overviewPreferences = overviewPreferences
        )
        val payload = bytes.toString(Charsets.UTF_8)
        return JSONObject()
            .put("format", FORMAT)
            .put("restore_scope", "full_backup")
            .put("created_at", Instant.now().toString())
            .put("sha256", sha256(payload))
            .put("payload", payload)
            .toString()
            .also {
                require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) {
                    "Molnbackupen överstiger gränsen på 20 MB."
                }
            }
    }

    fun decode(text: String): Decoded {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Molnbackupen är för stor." }
        val envelope = JSONObject(text)
        require(envelope.getString("format") == FORMAT && envelope.getString("restore_scope") == "full_backup") {
            "Det här är inte en fullständig Tracker Hub-molnbackup."
        }
        val payload = envelope.getString("payload")
        require(sha256(payload) == envelope.getString("sha256")) {
            "Kontrollsumman för molnbackupen stämde inte. Inget återställdes."
        }
        val inspection = CounterBackupCodec.inspectBackupBytes(payload.toByteArray(Charsets.UTF_8))
        return Decoded(inspection, payload, fingerprint(inspection.counters, inspection.overviewPreferences))
    }

    fun sha256(text: String): String = digest { it.write(text) }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun digest(write: (Writer) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val discard = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        }
        DigestOutputStream(discard, digest).bufferedWriter(Charsets.UTF_8).use(write)
        return hex(digest.digest())
    }

    fun fingerprint(
        counters: List<CounterItem>,
        overviewPreferences: CounterBackupCodec.OverviewBackupPreferences? = null
    ): String {
        val root = snapshotJson(counters, overviewPreferences)
        return digest {
            BackupJsonWriter.write(
                root,
                it,
                sortKeys = true,
                excludedRootKeys = setOf("exportedAt", "generationId")
            )
        }
    }
}
