package com.roinur.trackerhub.backup

import com.roinur.trackerhub.backup.drive.DriveBackupConflictException
import com.roinur.trackerhub.backup.drive.DriveBackupFile
import com.roinur.trackerhub.backup.drive.DriveBackupPolicy
import com.roinur.trackerhub.backup.drive.DriveBackupRepository
import com.roinur.trackerhub.backup.drive.DriveBackupTransport
import com.roinur.trackerhub.backup.drive.DriveDownloadChecksum
import com.roinur.trackerhub.backup.drive.DriveEnableDecision
import com.roinur.trackerhub.backup.drive.DriveInstallationLineage
import com.roinur.trackerhub.backup.drive.DriveLocalSummary
import com.roinur.trackerhub.backup.drive.TrackerHubCloudBackup
import com.roinur.trackerhub.counter.CounterBackupCodec
import com.roinur.trackerhub.counter.CounterEvent
import com.roinur.trackerhub.counter.CounterItem
import com.roinur.trackerhub.counter.CounterMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DriveAndLocalBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleCounters(todayCount: Int = 3): List<CounterItem> = listOf(
        CounterItem(
            id = "c1",
            name = "Vatten",
            mode = CounterMode.DAILY_RESET,
            colorIndex = 2,
            createdAtEpochMillis = 1_775_000_000_000L,
            updatedAtEpochMillis = 1_775_100_000_000L,
            dailyCounts = mapOf("2026-04-01" to 2, "2026-04-02" to todayCount),
            events = listOf(CounterEvent(1_775_100_000_000L, 1)),
            excludedStatsDates = setOf("2026-03-31")
        )
    )

    @Test
    fun localBackupRetentionRotatesFiveVersionsAndDropsOldest() {
        val dir = tempFolder.newFolder("rolling")
        File(dir, PROCEDURAL_BACKUP_CURRENT_FILENAME).writeText("v0")
        File(dir, "trackerhub_backup_previous_1.json").writeText("v1")
        File(dir, "trackerhub_backup_previous_2.json").writeText("v2")
        File(dir, "trackerhub_backup_previous_3.json").writeText("v3")
        File(dir, "trackerhub_backup_previous_4.json").writeText("v4")

        val files = dir.listFiles().orEmpty().associateBy { it.name }
        val rotated = LocalBackupRetention.rotate(
            find = { files[it] },
            delete = { assertTrue(it.delete()) },
            rename = { old, name -> File(dir, name).also { assertTrue(old.renameTo(it)) } }
        )

        assertEquals("trackerhub_backup_previous_1.json", rotated?.name)
        assertFalse(File(dir, PROCEDURAL_BACKUP_CURRENT_FILENAME).exists())
        assertEquals("v0", File(dir, "trackerhub_backup_previous_1.json").readText())
        assertEquals("v1", File(dir, "trackerhub_backup_previous_2.json").readText())
        assertEquals("v2", File(dir, "trackerhub_backup_previous_3.json").readText())
        assertEquals("v3", File(dir, "trackerhub_backup_previous_4.json").readText())
    }

    @Test
    fun cloudBackupEnvelopeRoundTripTamperDetectionAndStableFingerprint() {
        val counters = sampleCounters(4)
        val encoded = TrackerHubCloudBackup.encode(counters)
        val decoded = TrackerHubCloudBackup.decode(encoded)

        assertEquals(1, decoded.inspection.counters.size)
        assertEquals("Vatten", decoded.inspection.counters.single().name)
        assertEquals(4, decoded.inspection.counters.single().dailyCounts["2026-04-02"])
        assertEquals(listOf(CounterEvent(1_775_100_000_000L, 1)), decoded.inspection.counters.single().events)

        // Fingerprint must be deterministic even if encoded at a different timestamp.
        val fp1 = TrackerHubCloudBackup.fingerprint(counters)
        val fp2 = TrackerHubCloudBackup.fingerprint(sampleCounters(4))
        val fpChanged = TrackerHubCloudBackup.fingerprint(sampleCounters(5))
        assertEquals(fp1, fp2)
        assertEquals(fp1, decoded.fingerprint)
        assertNotEquals(fp1, fpChanged)

        // Tampering with payload breaks SHA-256 verification.
        val tampered = encoded.replace("Vatten", "Kaffe")
        try {
            TrackerHubCloudBackup.decode(tampered)
            fail("Expected tampered cloud backup to fail SHA-256 verification")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Kontrollsumman"))
        }
    }

    @Test
    fun driveRepositoryVerifiesReadBackAndPreservesPredecessorAndDetectsConflicts() {
        val transport = FakeDriveTransport()
        val repo = DriveBackupRepository(transport)

        val v1Text = TrackerHubCloudBackup.encode(sampleCounters(1))
        val v1 = repo.publish(v1Text, expectedLatestId = "", writerId = "install-a")
        assertEquals(listOf(v1.id), transport.listVerified().map { it.id })

        // Failed read-back deletes pending upload and leaves verified v1 untouched.
        transport.corruptNextDownload = true
        val v2Bad = TrackerHubCloudBackup.encode(sampleCounters(2))
        try {
            repo.publish(v2Bad, expectedLatestId = v1.id, writerId = "install-a")
            fail("Expected read-back mismatch failure")
        } catch (_: IllegalStateException) {
            // Expected
        }
        assertEquals(listOf(v1.id), transport.listVerified().map { it.id })
        assertEquals(1, transport.totalStoredCount())

        // Publish v2 and v3: v3 keeps direct predecessor v2 and prunes v1.
        val v2 = repo.publish(TrackerHubCloudBackup.encode(sampleCounters(2)), expectedLatestId = v1.id, writerId = "install-a")
        val v3 = repo.publish(TrackerHubCloudBackup.encode(sampleCounters(3)), expectedLatestId = v2.id, writerId = "install-a")
        assertEquals(listOf(v3.id, v2.id), transport.listVerified().map { it.id })

        // Stale expectedLatestId triggers conflict without mutating Drive.
        try {
            repo.publish(TrackerHubCloudBackup.encode(sampleCounters(9)), expectedLatestId = v2.id, writerId = "install-b")
            fail("Expected conflict when expectedLatestId is stale")
        } catch (conflict: DriveBackupConflictException) {
            assertEquals(v3.id, conflict.remoteFiles.first().id)
        }
    }

    @Test
    fun overviewPreferencesAndSavedRelationsRoundTripInJsonAndCloudBackup() {
        val counters = sampleCounters(3)
        val prefs = CounterBackupCodec.OverviewBackupPreferences(
            enabledMetrics = setOf("caffeine_mg", "health_sleep_min", "counters_total"),
            pinnedCounterIds = setOf("c1"),
            savedRelations = listOf("metric:caffeine_mg|metric:health_sleep_min", "counter:c1|metric:health_steps"),
            relationWindow = "DAYS_30"
        )

        val (jsonBytes, _) = CounterBackupCodec.exportJsonToBytes(counters = counters, overviewPreferences = prefs)
        val inspected = CounterBackupCodec.inspectBackupBytes(jsonBytes)
        assertEquals(prefs, inspected.overviewPreferences)

        // Legacy JSON backup without overviewPreferences stays compatible.
        val (legacyBytes, _) = CounterBackupCodec.exportJsonToBytes(counters = counters, overviewPreferences = null)
        assertEquals(null, CounterBackupCodec.inspectBackupBytes(legacyBytes).overviewPreferences)

        // Cloud backup includes overviewPreferences in payload and fingerprint.
        val encoded = TrackerHubCloudBackup.encode(counters, prefs)
        val decoded = TrackerHubCloudBackup.decode(encoded)
        assertEquals(prefs, decoded.inspection.overviewPreferences)
        assertEquals(TrackerHubCloudBackup.fingerprint(counters, prefs), decoded.fingerprint)

        val changedPrefs = prefs.copy(savedRelations = prefs.savedRelations + "metric:book_pages|metric:health_sleep_min")
        assertNotEquals(
            TrackerHubCloudBackup.fingerprint(counters, prefs),
            TrackerHubCloudBackup.fingerprint(counters, changedPrefs)
        )
    }

    @Test
    fun drivePolicyRequiresOptInWhenFreshInstallFindsExistingBackups() {
        val remote = listOf(
            DriveBackupFile(id = "r1", name = "trackerhub-backup-1.json", createdAt = "2026-04-02T10:00:00Z")
        )
        val decision = DriveBackupPolicy.evaluateEnable(
            lineage = DriveInstallationLineage(expectedLatestId = "", lineageEstablished = false),
            remoteFiles = remote,
            localSummary = DriveLocalSummary(counterCount = 0, activeDayCount = 0)
        )
        assertTrue(decision is DriveEnableDecision.RequireExistingBackupOptIn)
    }

    private class FakeDriveTransport : DriveBackupTransport {
        private var nextId = 1
        private val files = linkedMapOf<String, Stored>()
        var corruptNextDownload = false

        private data class Stored(
            val file: DriveBackupFile,
            val text: String,
            val verified: Boolean
        )

        fun totalStoredCount(): Int = files.size

        override fun listVerified(): List<DriveBackupFile> =
            files.values.filter { it.verified }.map { it.file }.reversed()

        override fun uploadPending(text: String, parentId: String, writerId: String): DriveBackupFile {
            val id = "f${nextId++}"
            val file = DriveBackupFile(
                id = id,
                name = "trackerhub-backup-$id.json",
                createdAt = "2026-04-02T10:00:0${nextId}Z",
                parentId = parentId,
                writerId = writerId
            )
            files[id] = Stored(file, text, verified = false)
            return file
        }

        override fun uploadPending(file: File, parentId: String, writerId: String): DriveBackupFile =
            uploadPending(file.readText(Charsets.UTF_8), parentId, writerId)

        override fun download(id: String): String {
            val stored = files[id] ?: error("Missing file $id")
            if (corruptNextDownload) {
                corruptNextDownload = false
                return stored.text + "corrupted"
            }
            return stored.text
        }

        override fun downloadChecksum(id: String): DriveDownloadChecksum {
            val text = download(id)
            return DriveDownloadChecksum(
                bytes = text.toByteArray(Charsets.UTF_8).size.toLong(),
                sha256 = TrackerHubCloudBackup.sha256(text)
            )
        }

        override fun markVerified(id: String, parentId: String, writerId: String) {
            val stored = files[id] ?: error("Missing file $id")
            files[id] = stored.copy(
                file = stored.file.copy(parentId = parentId, writerId = writerId),
                verified = true
            )
        }

        override fun delete(id: String) {
            files.remove(id)
        }
    }
}
