package com.roinur.trackerhub.ui.settings

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.roinur.trackerhub.backup.drive.CloudBackupSnapshots
import com.roinur.trackerhub.backup.drive.DriveBackupConflictException
import com.roinur.trackerhub.backup.drive.DriveBackupFile
import com.roinur.trackerhub.backup.drive.DriveBackupPolicy
import com.roinur.trackerhub.backup.drive.DriveBackupRetention
import com.roinur.trackerhub.backup.drive.DriveBackupState
import com.roinur.trackerhub.backup.drive.DriveBackupSync
import com.roinur.trackerhub.backup.drive.DriveEnableDecision
import com.roinur.trackerhub.backup.drive.DriveExistingBackupOptInRequiredException
import com.roinur.trackerhub.backup.drive.DriveVersionRole
import com.roinur.trackerhub.backup.drive.GoogleDriveTransport
import com.roinur.trackerhub.ui.LocalIsSwedish
import com.roinur.trackerhub.ui.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DriveBackupSettings(
    allowed: Boolean,
    onRestore: (String) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val context = LocalContext.current
    val state = remember(context) { DriveBackupState(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }

    DisposableEffect(state) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
        state.preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { state.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val account = remember(revision) { state.account }
    val enabled = remember(revision) { state.enabled }
    val wifiOnly = remember(revision) { state.wifiOnly }
    val statusText = remember(revision) { state.status }
    val lastSuccess = remember(revision) { state.lastSuccess }
    val expectedLatestId = remember(revision) { state.expectedLatestId }
    val lineageEstablished = remember(revision) { state.lineageEstablished }
    val conflictPending = remember(revision) { state.conflictPending }
    val discoveredRemoteCount = remember(revision) { state.discoveredRemoteCount }
    val discoveredRemoteLatestAt = remember(revision) { state.discoveredRemoteLatestAt }

    var busy by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<DriveBackupFile>>(emptyList()) }
    var showBackups by rememberSaveable { mutableStateOf(false) }
    var confirmSimpleEnable by remember { mutableStateOf(false) }
    var pendingSimpleRemoteFiles by remember { mutableStateOf<List<DriveBackupFile>>(emptyList()) }
    var existingBackupPrompt by remember { mutableStateOf<DriveEnableDecision.RequireExistingBackupOptIn?>(null) }
    var existingOverrideChecked by remember { mutableStateOf(false) }
    var conflictPrompt by remember { mutableStateOf<DriveEnableDecision.ResolveConflictFirst?>(null) }
    var conflictEnableAfterResolve by remember { mutableStateOf(false) }
    var conflictOverrideChecked by remember { mutableStateOf(false) }
    var selectedAccount by rememberSaveable { mutableStateOf("") }
    val client = remember(context) { Identity.getAuthorizationClient(context) }

    fun t(sv: String, en: String): String = tr(isSwedish, sv, en)

    fun error(err: Exception) {
        if (err is kotlinx.coroutines.CancellationException) throw err
        state.status(
            if (err is com.google.android.gms.common.api.ApiException) {
                t("Google-inloggning misslyckades (kod ${err.statusCode}).", "Google sign-in failed (code ${err.statusCode}).")
            } else {
                err.message ?: t("Drive-åtgärden misslyckades.", "Drive action failed.")
            }
        )
        busy = false
    }

    fun perform(action: (GoogleDriveTransport, String) -> Unit) {
        val target = state.account
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val token = DriveBackupSync.authorize(context, target)
                    check(state.account == target) { t("Google-kontot ändrades.", "Google account changed.") }
                    action(GoogleDriveTransport(token, context.packageName), token)
                }
            } catch (exception: Exception) {
                error(exception)
            } finally {
                busy = false
            }
        }
    }

    fun openVerifiedBackups() {
        perform { transport, _ ->
            val discovered = transport.listVerified()
            scope.launch { files = discovered; showBackups = true }
        }
    }

    fun openConflictResolution(enableAfterResolve: Boolean) {
        perform { transport, _ ->
            val discovered = transport.listVerified()
            val competing = DriveBackupRetention.detectUnacknowledgedCompeting(
                verifiedFiles = discovered,
                expectedLatestId = discovered.firstOrNull()?.id.orEmpty(),
                acknowledgedCompetingIds = state.acknowledgedCompetingIds
            )
            scope.launch {
                files = discovered
                conflictEnableAfterResolve = enableAfterResolve
                conflictOverrideChecked = false
                conflictPrompt = DriveEnableDecision.ResolveConflictFirst(
                    expectedLatestId = state.expectedLatestId,
                    remoteFiles = discovered,
                    competingFiles = competing
                )
            }
        }
    }

    fun uploadNow(transport: GoogleDriveTransport, token: String, targetAccount: String) {
        try {
            val uploaded = DriveBackupSync.upload(context, token, targetAccount, force = true)
            if (uploaded?.hasCompetingVersions == true) {
                val discovered = runCatching { transport.listVerified() }.getOrDefault(emptyList())
                val competing = DriveBackupRetention.detectUnacknowledgedCompeting(
                    verifiedFiles = discovered,
                    expectedLatestId = discovered.firstOrNull()?.id.orEmpty(),
                    acknowledgedCompetingIds = state.acknowledgedCompetingIds
                )
                scope.launch {
                    files = discovered
                    conflictEnableAfterResolve = false
                    conflictOverrideChecked = false
                    conflictPrompt = DriveEnableDecision.ResolveConflictFirst(
                        expectedLatestId = uploaded.id,
                        remoteFiles = discovered,
                        competingFiles = competing
                    )
                }
            }
        } catch (conflict: DriveBackupConflictException) {
            scope.launch {
                files = conflict.remoteFiles
                conflictEnableAfterResolve = false
                conflictOverrideChecked = false
                conflictPrompt = DriveEnableDecision.ResolveConflictFirst(
                    expectedLatestId = conflict.expectedLatestId,
                    remoteFiles = conflict.remoteFiles,
                    competingFiles = conflict.competingFiles
                )
            }
        } catch (optIn: DriveExistingBackupOptInRequiredException) {
            scope.launch {
                files = optIn.remoteFiles
                existingOverrideChecked = false
                existingBackupPrompt = DriveEnableDecision.RequireExistingBackupOptIn(
                    remoteFiles = optIn.remoteFiles,
                    localSummary = optIn.localSummary
                )
            }
        }
    }

    fun accept(result: AuthorizationResult) {
        val token = result.accessToken
        if (token.isNullOrBlank() || GoogleDriveTransport.SCOPE !in result.grantedScopes) {
            state.status(t("Drive-behörighet nekades.", "Drive permission was denied."))
            busy = false
            return
        }
        scope.launch {
            try {
                val discovered = withContext(Dispatchers.IO) {
                    GoogleDriveTransport(token, context.packageName).listVerified()
                }
                if (state.account != selectedAccount) {
                    state.resetAccountSyncState(selectedAccount)
                    DriveBackupSync.syncSchedule(context)
                } else {
                    state.preferences.edit().putString("account", selectedAccount).apply()
                }
                val remoteLatestAt = discovered.firstOrNull()?.createdAt.orEmpty()
                state.preferences.edit()
                    .putInt("discovered_remote_count", discovered.size)
                    .putString("discovered_remote_latest_at", remoteLatestAt)
                    .apply()
                files = discovered
                val drifted = state.lineageEstablished && (
                    (discovered.isEmpty() && state.expectedLatestId.isNotBlank()) ||
                        (discovered.isNotEmpty() && (
                            discovered.first().id != state.expectedLatestId ||
                                DriveBackupRetention.detectUnacknowledgedCompeting(
                                    verifiedFiles = discovered,
                                    expectedLatestId = discovered.first().id,
                                    acknowledgedCompetingIds = state.acknowledgedCompetingIds
                                ).isNotEmpty()
                            ))
                    )
                if (drifted) {
                    val conflictMsg = t("Molnbackupen har ändrats på en annan enhet.", "Cloud backup changed on another device.")
                    state.preferences.edit()
                        .putBoolean("conflict_pending", true)
                        .putString("conflict_message", conflictMsg)
                        .putString("status", conflictMsg)
                        .apply()
                } else {
                    state.status(
                        if (discovered.isEmpty()) t("Ansluten. Ingen molnbackup hittades ännu.", "Connected. No cloud backup found yet.")
                        else t("Ansluten. Hittade ${discovered.size} verifierad(e) molnbackup(er).", "Connected. Found ${discovered.size} verified cloud backup(s).")
                    )
                }
            } catch (exception: Exception) {
                error(exception)
            } finally {
                busy = false
            }
        }
    }

    val resolution = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            state.status(t("Google-inloggning avbröts.", "Google authorization was cancelled."))
            busy = false
        } else try {
            accept(client.getAuthorizationResultFromIntent(result.data))
        } catch (exception: Exception) {
            error(exception)
        }
    }

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result.resultCode != Activity.RESULT_OK || name.isNullOrBlank()) {
            busy = false
        } else {
            selectedAccount = name
            val request = AuthorizationRequest.builder()
                .setAccount(Account(name, "com.google"))
                .setRequestedScopes(listOf(Scope(GoogleDriveTransport.SCOPE)))
                .build()
            client.authorize(request).addOnSuccessListener { authorization ->
                try {
                    if (authorization.hasResolution()) {
                        authorization.pendingIntent?.let {
                            resolution.launch(IntentSenderRequest.Builder(it.intentSender).build())
                        } ?: run {
                            busy = false
                            state.status(t("Kunde inte öppna Googles behörighetsdialog.", "Could not open Google consent dialog."))
                        }
                    } else {
                        accept(authorization)
                    }
                } catch (exception: Exception) {
                    error(exception)
                }
            }.addOnFailureListener { error(it) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = t(
                "Verifierad molnbackup i din privata Google Drive-mapp (\"Tracker Hub Backups\"). Samma system med kontrolläsning och konfliktskydd som Sauce Tracker.",
                "Verified cloud backup in your private Google Drive folder (\"Tracker Hub Backups\"). Same read-back verification and conflict protection as Sauce Tracker."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (allowed && account.isNotBlank()) {
            Text(account, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Text(
            text = if (allowed) {
                statusText.ifBlank { t("Ej ansluten till Google Drive.", "Not connected to Google Drive.") }
            } else {
                t("Tillfälligt otillgänglig.", "Temporarily unavailable.")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (allowed) {
            Text(
                text = t(
                    "Senast verifierad: ${lastSuccess.ifBlank { "Aldrig" }}",
                    "Last verified: ${lastSuccess.ifBlank { "Never" }}"
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)))

        if (allowed && account.isNotBlank() && conflictPending) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = t("Konflikt i molnbackupen", "Cloud backup conflict"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = t(
                            "En nyare eller konkurrerande backup finns på Google Drive. Granska och återställ eller bekräfta att du vill behålla telefonens data.",
                            "A newer or competing backup exists on Google Drive. Review and restore or confirm keeping this device's data."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    SettingsActionButton(
                        primary = true,
                        onClick = { openVerifiedBackups() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Granska och återställ", "Review and restore")) }
                    SettingsActionButton(
                        onClick = { openConflictResolution(enableAfterResolve = !enabled) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Lös konflikt", "Resolve conflict")) }
                }
            }
        } else if (allowed && account.isNotBlank() && !lineageEstablished && discoveredRemoteCount > 0) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = t("Befintlig molnbackup hittades", "Existing cloud backup found"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = t(
                            "Hittade $discoveredRemoteCount backup(er) på Drive (senaste: $discoveredRemoteLatestAt). Återställ först om detta är en ny telefon.",
                            "Found $discoveredRemoteCount backup(s) on Drive (latest: $discoveredRemoteLatestAt). Restore first if this is a new phone."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    SettingsActionButton(
                        primary = true,
                        onClick = { openVerifiedBackups() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Återställ först (rekommenderas)", "Restore first (recommended)")) }
                }
            }
        }

        SettingsActionButton(
            onClick = {
                busy = true
                try {
                    chooser.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null))
                } catch (exception: Exception) {
                    error(exception)
                }
            },
            enabled = allowed && !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (account.isBlank()) t("Anslut Google Drive", "Connect Google Drive")
                else t("Byt / återanslut konto", "Switch / reconnect account")
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Automatisk molnbackup", "Automatic cloud backup"), Modifier.weight(1f))
            Switch(
                checked = enabled,
                enabled = allowed && !busy && account.isNotBlank(),
                onCheckedChange = { on ->
                    if (on) {
                        perform { transport, _ ->
                            val discovered = transport.listVerified()
                            val localSummary = CloudBackupSnapshots.localSummary(context)
                            val decision = DriveBackupPolicy.evaluateEnable(localSummary, discovered, state.toLineage())
                            scope.launch {
                                files = discovered
                                when (decision) {
                                    is DriveEnableDecision.AllowFirstBackup -> {
                                        pendingSimpleRemoteFiles = emptyList()
                                        confirmSimpleEnable = true
                                    }
                                    is DriveEnableDecision.AllowEstablishedSync -> {
                                        pendingSimpleRemoteFiles = discovered
                                        confirmSimpleEnable = true
                                    }
                                    is DriveEnableDecision.RequireExistingBackupOptIn -> {
                                        existingOverrideChecked = false
                                        existingBackupPrompt = decision
                                    }
                                    is DriveEnableDecision.ResolveConflictFirst -> {
                                        conflictEnableAfterResolve = true
                                        conflictOverrideChecked = false
                                        conflictPrompt = decision
                                    }
                                }
                            }
                        }
                    } else {
                        state.preferences.edit().putBoolean("enabled", false).apply()
                        DriveBackupSync.syncSchedule(context)
                        state.status(t("Automatisk molnbackup pausad.", "Automatic cloud backup paused."))
                    }
                }
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Endast via Wi-Fi", "Wi-Fi only"), Modifier.weight(1f))
            Switch(
                checked = wifiOnly,
                enabled = allowed && !busy,
                onCheckedChange = {
                    state.preferences.edit().putBoolean("wifi_only", it).apply()
                    DriveBackupSync.syncSchedule(context)
                    if (state.enabled && !state.conflictPending) DriveBackupSync.enqueue(context, replace = true)
                }
            )
        }

        SettingsActionButton(
            primary = true,
            onClick = {
                if (conflictPending) {
                    openConflictResolution(enableAfterResolve = false)
                } else {
                    perform { transport, token -> uploadNow(transport, token, account) }
                }
            },
            enabled = allowed && !busy && enabled,
            modifier = Modifier.fillMaxWidth()
        ) { Text(t("Säkerhetskopiera nu", "Back up now")) }

        SettingsActionButton(
            onClick = { openVerifiedBackups() },
            enabled = allowed && !busy && account.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text(t("Återställ från Drive", "Restore from Drive")) }

        if (account.isNotBlank()) {
            SettingsActionButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    DriveBackupSync.clearPendingRestore()
                    state.resetAccountSyncState(newAccount = null)
                    DriveBackupSync.syncSchedule(context)
                    files = emptyList()
                },
                enabled = allowed && !busy
            ) { Text(t("Koppla bort Google Drive", "Disconnect Google Drive")) }
        }

        Text(
            text = t(
                "Varje uppladdning verifieras med SHA-256 innan den aktiveras och minst föregående version behålls alltid.",
                "Every upload is verified with SHA-256 before activation and at least the previous version is always kept."
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (confirmSimpleEnable && allowed) {
        AlertDialog(
            onDismissRequest = { confirmSimpleEnable = false },
            title = { Text(t("Aktivera Google Drive-backup?", "Enable Google Drive backup?")) },
            text = {
                Text(
                    t(
                        "Tracker Hub laddar upp ändringar automatiskt och kör en bakgrundskontroll varje timme. Tidigare versioner behålls alltid.",
                        "Tracker Hub will upload changes automatically and run an hourly check. Previous verified versions are always preserved."
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val snapshotFiles = pendingSimpleRemoteFiles
                        confirmSimpleEnable = false
                        perform { _, _ ->
                            DriveBackupSync.enableFromDecision(
                                context = context,
                                expectedAccount = account,
                                remoteFiles = snapshotFiles,
                                deliberateOverride = false
                            )
                        }
                    },
                    enabled = allowed && !busy
                ) { Text(t("Aktivera", "Enable")) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSimpleEnable = false }) { Text(t("Avbryt", "Cancel")) }
            }
        )
    }

    existingBackupPrompt?.takeIf { allowed }?.let { prompt ->
        val latestAt = prompt.remoteFiles.firstOrNull()?.createdAt.orEmpty()
        AlertDialog(
            onDismissRequest = { existingBackupPrompt = null },
            title = { Text(t("Befintlig backup i Drive", "Existing backup on Drive")) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (prompt.localSummary.isEmptyOrFresh) {
                            t(
                                "Det finns redan ${prompt.remoteFiles.size} backup(er) på Drive (senaste: $latestAt) och den här mobilen har inga räknare ännu. Återställ först för att inte ersätta dina data.",
                                "There are already ${prompt.remoteFiles.size} backup(s) on Drive (latest: $latestAt) and this phone has no counters yet. Restore first to avoid replacing your data."
                            )
                        } else {
                            t(
                                "Det finns ${prompt.remoteFiles.size} backup(er) på Drive (senaste: $latestAt) och ${prompt.localSummary.counterCount} lokala räknare. Välj om du vill återställa eller skriva en ny version från den här mobilen.",
                                "There are ${prompt.remoteFiles.size} backup(s) on Drive (latest: $latestAt) and ${prompt.localSummary.counterCount} local counters. Choose whether to restore or upload a new version from this phone."
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    SettingsActionButton(
                        primary = true,
                        onClick = {
                            existingBackupPrompt = null
                            files = prompt.remoteFiles
                            showBackups = true
                        },
                        enabled = allowed && !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Återställ först (rekommenderas)", "Restore first (recommended)")) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { existingOverrideChecked = !existingOverrideChecked }
                    ) {
                        Checkbox(
                            checked = existingOverrideChecked,
                            onCheckedChange = { existingOverrideChecked = it }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = t(
                                "Jag förstår och vill börja spara den här mobilens data som ny huvudversion i Drive.",
                                "I understand and want to start backing up this phone's data as the new Drive version."
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    SettingsActionButton(
                        destructive = true,
                        onClick = {
                            existingBackupPrompt = null
                            perform { _, _ ->
                                DriveBackupSync.enableFromDecision(
                                    context = context,
                                    expectedAccount = account,
                                    remoteFiles = prompt.remoteFiles,
                                    deliberateOverride = true
                                )
                            }
                        },
                        enabled = allowed && !busy && existingOverrideChecked,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Använd den här mobilens data", "Use this phone's data")) }
                }
            },
            confirmButton = {
                TextButton(onClick = { existingBackupPrompt = null }) { Text(t("Avbryt", "Cancel")) }
            }
        )
    }

    conflictPrompt?.takeIf { allowed }?.let { prompt ->
        val latestAt = prompt.remoteFiles.firstOrNull()?.createdAt.orEmpty()
        AlertDialog(
            onDismissRequest = { conflictPrompt = null },
            title = { Text(t("Lös backupkonflikt", "Resolve backup conflict")) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (prompt.remoteFiles.isEmpty()) {
                            t(
                                "Den tidigare molnbackupen saknas i Google Drive. Bekräfta att du vill ladda upp den här mobilens data på nytt.",
                                "The previous cloud backup is missing from Google Drive. Confirm uploading this phone's data anew."
                            )
                        } else {
                            t(
                                "Drive har ${prompt.remoteFiles.size} verifierad(e) version(er) (senaste: $latestAt) som inte matchar den här mobilen. Återställ eller bekräfta att telefonens data ska bli nyaste version.",
                                "Drive has ${prompt.remoteFiles.size} verified version(s) (latest: $latestAt) that do not match this phone. Restore or confirm making this phone's data the latest version."
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (prompt.remoteFiles.isNotEmpty()) {
                        SettingsActionButton(
                            primary = true,
                            onClick = {
                                conflictPrompt = null
                                files = prompt.remoteFiles
                                showBackups = true
                            },
                            enabled = allowed && !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(t("Granska och återställ", "Review and restore")) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { conflictOverrideChecked = !conflictOverrideChecked }
                    ) {
                        Checkbox(
                            checked = conflictOverrideChecked,
                            onCheckedChange = { conflictOverrideChecked = it }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = t(
                                "Behåll den här mobilens data och ladda upp som nyaste version.",
                                "Keep this phone's data and upload it as the latest version."
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    SettingsActionButton(
                        destructive = true,
                        onClick = {
                            val enableAfter = conflictEnableAfterResolve
                            conflictPrompt = null
                            perform { transport, token ->
                                DriveBackupSync.resolveConflictKeepLocal(
                                    context = context,
                                    expectedAccount = account,
                                    remoteFiles = prompt.remoteFiles
                                )
                                if (enableAfter) {
                                    DriveBackupSync.enableFromDecision(
                                        context = context,
                                        expectedAccount = account,
                                        remoteFiles = prompt.remoteFiles,
                                        deliberateOverride = true
                                    )
                                } else if (state.enabled) {
                                    uploadNow(transport, token, account)
                                }
                            }
                        },
                        enabled = allowed && !busy && conflictOverrideChecked,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(t("Behåll lokala data", "Keep local data")) }
                }
            },
            confirmButton = {
                TextButton(onClick = { conflictPrompt = null }) { Text(t("Avbryt", "Cancel")) }
            }
        )
    }

    if (showBackups && allowed) {
        val classified = remember(files, expectedLatestId) {
            DriveBackupRetention.classify(files, expectedLatestId)
        }
        AlertDialog(
            onDismissRequest = { showBackups = false },
            title = { Text(t("Verifierade Drive-backuper", "Verified Drive backups")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (classified.isEmpty()) {
                        Text(t("Inga verifierade backuper hittades på Google Drive.", "No verified backups found on Google Drive."))
                    }
                    classified.forEach { entry ->
                        val roleLabel = when (entry.role) {
                            DriveVersionRole.LATEST -> t("Senaste", "Latest")
                            DriveVersionRole.PREDECESSOR -> t("Föregående", "Previous")
                            DriveVersionRole.COMPETING -> t("Konkurrerande version", "Competing version")
                            DriveVersionRole.OLDER -> t("Äldre version", "Older version")
                        }
                        OutlinedButton(
                            enabled = allowed && !busy,
                            onClick = {
                                showBackups = false
                                perform { transport, _ ->
                                    val payload = DriveBackupSync.downloadForRestore(context, transport, account, entry.file.id)
                                    scope.launch { onRestore(payload) }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(roleLabel, fontWeight = FontWeight.SemiBold)
                                Text(entry.file.createdAt, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackups = false }) { Text(t("Stäng", "Close")) }
            }
        )
    }
}
