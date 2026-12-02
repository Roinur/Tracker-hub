package com.roinur.trackerhub.overview

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Reads aggregate-only snapshots from the signed, installed companion apps. */
object LiveCompanionSync {
    private data class Provider(val packageName: String, val digest: String) {
        val authority = "$packageName.trackerhub.stats"
    }

    private val providers = mapOf(
        TrackerSourceId.CAFFEINE to listOf(Provider("com.roinur.caffeinetracker", "70a6e8e70f5e81b373bc7b2effd94ef3e3491bb45ace2881c24b2e62e3b782c0")),
        TrackerSourceId.BOOK to listOf(
            Provider("com.roinur.booktracker", "6f3a9cc222c2d490b752e4e6031a4040eb746eb1cbdd14c03f51930c166860b6"),
            Provider("com.roinur.booktracker.debug", "28b950f51c39412f152458ba9cc5dadd0c2095a33ba1e30f8cfcdb94f0d37856")
        ),
        TrackerSourceId.SAUCE to listOf(Provider(
            "com.roinur.saucetracker", "3d93101924ef2ce765c5ddfb955dbd688d82691fe31d2a4a2560386d441a9601"
        )),
        TrackerSourceId.STOCK to listOf(Provider("com.roinur.stocktracker", "3d93101924ef2ce765c5ddfb955dbd688d82691fe31d2a4a2560386d441a9601")),
        TrackerSourceId.MAP to listOf(Provider("com.roinur.maptracker", "a50e8b4fbf428eb5c5390cad3069673f11ac255823165c958bd7c6d4bc408492"))
    )

    suspend fun syncAll(
        context: Context,
        repository: CompanionDataRepository,
        includeSauce: Boolean = true
    ): List<TrackerSourceId> = withContext(Dispatchers.IO) {
        val activeProviders = if (includeSauce) providers else providers.filterKeys { it != TrackerSourceId.SAUCE }
        val synced = coroutineScope {
            activeProviders.map { (source, authorities) ->
                async {
                    for (provider in authorities) {
                        val snapshot = queryAuthority(context, provider, expectedSource = source)
                        if (snapshot != null) {
                            return@async snapshot.copy(isLive = true)
                        }
                    }
                    null
                }
            }.awaitAll().filterNotNull()
        }
        repository.replaceLiveSnapshots(synced)
        synced.map { it.source }
    }

    private fun queryAuthority(
        context: Context,
        provider: Provider,
        expectedSource: TrackerSourceId
    ): CompanionAppSnapshot? {
        return runCatching {
            if (!isTrustedProvider(context.packageManager, provider)) return null
            val uri = Uri.parse("content://${provider.authority}")
            val result = context.contentResolver.call(uri, "get_overview_snapshot", null, null)
                ?: return null
            val json = result.getString("json")?.takeIf { it.length <= 240_000 } ?: return null
            val parsed = CompanionBackupImporter.importLiveSnapshot(json) ?: return null
            if (parsed.source == expectedSource) parsed else null
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun isTrustedProvider(manager: PackageManager, provider: Provider): Boolean {
        val resolved = manager.resolveContentProvider(provider.authority, 0) ?: return false
        if (resolved.packageName != provider.packageName) return false
        val digest = provider.digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (Build.VERSION.SDK_INT >= 28) {
            return manager.hasSigningCertificate(provider.packageName, digest, PackageManager.CERT_INPUT_SHA256)
        }
        val signatures = manager.getPackageInfo(provider.packageName, PackageManager.GET_SIGNATURES).signatures
        return signatures?.any { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).contentEquals(digest) } == true
    }
}
