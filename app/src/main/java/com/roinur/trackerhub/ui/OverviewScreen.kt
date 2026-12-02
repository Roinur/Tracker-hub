package com.roinur.trackerhub.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.roinur.trackerhub.counter.CounterRepository
import com.roinur.trackerhub.overview.CompanionDataRepository
import com.roinur.trackerhub.overview.EvaluatedRelation
import com.roinur.trackerhub.overview.HealthConnectStatus
import com.roinur.trackerhub.overview.OverviewAggregator
import com.roinur.trackerhub.overview.OverviewMetricId
import com.roinur.trackerhub.overview.OverviewPeriod
import com.roinur.trackerhub.overview.OverviewRecapPngRenderer
import com.roinur.trackerhub.overview.OverviewSummary
import com.roinur.trackerhub.overview.RelationWindow
import com.roinur.trackerhub.overview.SavedRelationSpec
import com.roinur.trackerhub.overview.TrackerSourceId
import com.roinur.trackerhub.overview.evaluateSavedRelation
import com.roinur.trackerhub.settings.TrackerHubSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun OverviewTabScreen(
    counterRepository: CounterRepository,
    companionRepository: CompanionDataRepository,
    settings: TrackerHubSettings,
    resumeTick: Int,
    syncBusy: Boolean,
    healthConnectStatus: HealthConnectStatus,
    onConnectHealthConnect: () -> Unit,
    onEnabledMetricsChange: (Set<String>) -> Unit,
    onPinnedCountersChange: (Set<String>) -> Unit,
    onSavedRelationsChange: (List<String>) -> Unit,
    onRelationWindowChange: (String) -> Unit,
    onImportCompanionBackup: () -> Unit,
    onPickBackupFolder: () -> Unit,
    onSyncBackupFolder: () -> Unit,
    onRefreshLive: () -> Unit,
    onRemoveCompanionSource: (TrackerSourceId) -> Unit,
    onOpenSourceApp: (TrackerSourceId) -> Unit,
    onOpenCounter: (String) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val counterState by counterRepository.state.collectAsState()
    val companionSnapshots by companionRepository.snapshots.collectAsState()
    val today = remember(resumeTick, counterState.lastObservedDate) { counterRepository.currentDate() }

    var periodName by rememberSaveable { mutableStateOf(OverviewPeriod.WEEK.name) }
    var anchorEpochDay by rememberSaveable { mutableStateOf(today.toEpochDay()) }
    var showCustomizeDialog by rememberSaveable { mutableStateOf(false) }
    var showSources by rememberSaveable { mutableStateOf(false) }
    var showInsights by rememberSaveable { mutableStateOf(false) }
    var showAddRelation by rememberSaveable { mutableStateOf(false) }
    var showDayPicker by rememberSaveable { mutableStateOf(false) }
    var showPercent by rememberSaveable { mutableStateOf(true) }
    var showRecap by rememberSaveable { mutableStateOf(false) }
    var recapBusy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val period = OverviewPeriod.entries.firstOrNull { it.name == periodName } ?: OverviewPeriod.WEEK
    val relationWindow = RelationWindow.fromKey(settings.overviewRelationWindow)
    val anchorDate = remember(anchorEpochDay, today) {
        val candidate = LocalDate.ofEpochDay(anchorEpochDay)
        if (candidate.isAfter(today)) today else candidate
    }

    val summary = remember(
        counterState,
        companionSnapshots,
        settings.overviewEnabledMetrics,
        settings.overviewPinnedCounterIds,
        settings.sauceTrackerEnabled,
        period,
        anchorDate,
        today,
        isSwedish
    ) {
        OverviewAggregator.build(
            counterState = counterState,
            companionSnapshots = companionSnapshots,
            enabledMetricKeys = settings.overviewEnabledMetrics,
            pinnedCounterIds = settings.overviewPinnedCounterIds,
            period = period,
            anchorDate = anchorDate,
            today = today,
            isSwedish = isSwedish,
            includeSauce = settings.sauceTrackerEnabled
        )
    }

    val savedRelationSpecs = remember(settings.overviewSavedRelations) {
        settings.overviewSavedRelations.mapNotNull(SavedRelationSpec::decode)
    }
    val evaluatedRelations = remember(savedRelationSpecs, summary.allRelationOptions, relationWindow, today, isSwedish) {
        val byKey = summary.allRelationOptions.associateBy { it.key }
        savedRelationSpecs.mapNotNull { spec ->
            evaluateSavedRelation(spec, byKey, relationWindow, today, isSwedish)
        }
    }

    fun exportRecap(destination: Uri?) {
        if (recapBusy) return
        recapBusy = true
        scope.launch {
            try {
                val sharedUri = withContext(Dispatchers.IO) {
                    if (destination == null) {
                        val image = OverviewRecapPngRenderer.writeTempSharePng(context, summary, isSwedish, showPercent)
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", image)
                    } else {
                        checkNotNull(context.contentResolver.openOutputStream(destination)).use {
                            OverviewRecapPngRenderer.writePngToStream(summary, isSwedish, it, showPercent)
                        }
                        null
                    }
                }
                if (sharedUri != null) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, sharedUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, null))
                } else {
                    Toast.makeText(context, tr(isSwedish, "Bilden sparades", "Image saved"), Toast.LENGTH_SHORT).show()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, tr(isSwedish, "Kunde inte exportera bilden", "Could not export image"), Toast.LENGTH_LONG).show()
            } finally {
                recapBusy = false
            }
        }
    }

    val saveRecap = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) exportRecap(uri)
    }

    val openDay: (LocalDate) -> Unit = { date ->
        periodName = OverviewPeriod.DAY.name
        anchorEpochDay = date.toEpochDay()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "overview-top-pad") {
            Spacer(modifier = Modifier.height(6.dp))
        }

        item(key = "overview-period-selector") {
            OverviewPeriodBar(
                selected = period,
                onSelect = { next ->
                    periodName = next.name
                    if (next == OverviewPeriod.ALL) {
                        anchorEpochDay = today.toEpochDay()
                    }
                }
            )
        }

        if (period != OverviewPeriod.ALL) {
            item(key = "overview-date-nav") {
                OverviewDateNavigator(
                    label = summary.periodLabel,
                    canStepForward = summary.canStepForward,
                    isCurrentPeriod = summary.isCurrentPeriod,
                    canPickDate = period == OverviewPeriod.DAY,
                    onPickDate = { showDayPicker = true },
                    onPrevious = {
                        anchorEpochDay = OverviewAggregator.stepAnchor(period, anchorDate, -1, today).toEpochDay()
                    },
                    onNext = {
                        anchorEpochDay = OverviewAggregator.stepAnchor(period, anchorDate, +1, today).toEpochDay()
                    },
                    onJumpToday = {
                        anchorEpochDay = today.toEpochDay()
                    }
                )
            }
        }

        item(key = "overview-pulse-hero") {
            AnimatedContent(
                targetState = summary,
                transitionSpec = {
                    (fadeIn(tween(140, easing = FastOutSlowInEasing)) togetherWith
                        fadeOut(tween(100, easing = FastOutSlowInEasing)))
                        .using(null)
                },
                label = "OverviewPulseTransition"
            ) { current ->
                OverviewPulseCard(summary = current, today = today, onOpenDay = openDay)
            }
        }

        item(key = "overview-kpi-header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("Din sammanställning", "Your summary"),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val changeLabel = if (showPercent) {
                    tr("Visa ändring i enheter", "Show change in units")
                } else {
                    tr("Visa ändring i procent", "Show percentage change")
                }
                TextButton(
                    onClick = { showPercent = !showPercent },
                    modifier = Modifier.semantics { contentDescription = changeLabel },
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text(if (showPercent) "%" else tr("st", "units")) }
                TextButton(onClick = { showCustomizeDialog = true }) { Text(tr("Anpassa", "Customize")) }
            }
        }

        val sources = summary.kpiTiles.filter { it.connected }.groupBy { it.source }.toList()
        if (sources.isEmpty()) {
            item(key = "overview-empty-kpis") {
                Text(
                    tr(
                        "Välj statistik från dina datakällor under Anpassa.",
                        "Choose metrics from your data sources in Customize."
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        items(sources.size, key = { index -> sources[index].first.name }) { index ->
            val (source, metrics) = sources[index]
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenSourceApp(source) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(source.accentArgb))
                    )
                    Text(
                        text = source.label(isSwedish),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                metrics.forEach { tile ->
                    val deltaText = if (showPercent) tile.deltaLabel else tile.absoluteDeltaLabel
                    val neutralDelta = tile.source == TrackerSourceId.CAFFEINE ||
                        tile.id == OverviewMetricId.HEALTH_RESTING_HR.storageKey ||
                        tile.id == OverviewMetricId.HEALTH_HEART_RATE.storageKey ||
                        tile.id == OverviewMetricId.HEALTH_BEDTIME.storageKey ||
                        tile.id == OverviewMetricId.HEALTH_WAKE_TIME.storageKey
                    val deltaColor = when {
                        deltaText.isNullOrBlank() || neutralDelta ->
                            MaterialTheme.colorScheme.onSurfaceVariant
                        deltaText.startsWith("+") -> Color(0xFF66BB6A)
                        deltaText.startsWith("−") || deltaText.startsWith("-") -> Color(0xFFE07A74)
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (tile.id.startsWith("counter:")) {
                                    onOpenCounter(tile.id.removePrefix("counter:"))
                                } else {
                                    onOpenSourceApp(tile.source)
                                }
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(tile.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        deltaText?.let {
                            Text(it, style = MaterialTheme.typography.labelMedium, color = deltaColor)
                        }
                        Text(tile.value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        tile.trailingDetail?.let { detail ->
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                }
            }
        }

        item(key = "overview-more") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showInsights) {
                    FilledTonalButton(onClick = { showInsights = false }) {
                        Text(tr("Insikter", "Insights"))
                    }
                } else {
                    OutlinedButton(onClick = { showInsights = true }) {
                        Text(tr("Insikter", "Insights"))
                    }
                }
                OutlinedButton(onClick = { showRecap = true }, enabled = !recapBusy) {
                    Text(tr("Exportera", "Export"))
                }
                TextButton(onClick = { showSources = true }) {
                    Text(tr("Datakällor", "Data sources"))
                }
            }
        }

        if (showInsights) {
            item(key = "overview-insights") {
                OverviewInsightsSection(
                    summary = summary,
                    relationWindow = relationWindow,
                    savedSpecs = savedRelationSpecs,
                    evaluatedRelations = evaluatedRelations,
                    onRelationWindowChange = { onRelationWindowChange(it.name) },
                    onAddRelation = { showAddRelation = true },
                    onQuickSaveRelation = { spec ->
                        val encoded = spec.encode()
                        if (encoded !in settings.overviewSavedRelations) {
                            onSavedRelationsChange(settings.overviewSavedRelations + encoded)
                        }
                    },
                    onRemoveRelation = { spec ->
                        onSavedRelationsChange(
                            settings.overviewSavedRelations.filterNot { it == spec.encode() }
                        )
                    },
                    onOpenDay = openDay
                )
            }
        }

        item(key = "overview-bottom-pad") {
            Spacer(modifier = Modifier.height(78.dp))
        }
    }

    if (showSources) {
        OverviewSourcesDialog(
            summaries = summary.sourceSummaries,
            hasBackupFolder = !settings.overviewBackupTreeUri.isNullOrBlank(),
            syncBusy = syncBusy,
            healthConnectStatus = healthConnectStatus,
            onConnectHealthConnect = onConnectHealthConnect,
            onImportBackup = onImportCompanionBackup,
            onPickFolder = onPickBackupFolder,
            onSyncFolder = onSyncBackupFolder,
            onRefreshLive = onRefreshLive,
            onRemoveSource = onRemoveCompanionSource,
            onOpenApp = onOpenSourceApp,
            onDismiss = { showSources = false }
        )
    }

    if (showRecap) {
        RecapExportDialog(
            summary = summary,
            showPercent = showPercent,
            busy = recapBusy,
            onDismiss = { showRecap = false },
            onSaveImage = {
                showRecap = false
                saveRecap.launch("trackerhub-${summary.startDate ?: today}.png")
            },
            onShareImage = {
                showRecap = false
                exportRecap(null)
            }
        )
    }

    if (showAddRelation) {
        AddRelationDialog(
            options = summary.allRelationOptions,
            existingRelations = savedRelationSpecs,
            window = relationWindow,
            today = today,
            onWindowChange = { onRelationWindowChange(it.name) },
            onDismiss = { showAddRelation = false },
            onAddRelation = { spec ->
                onSavedRelationsChange(settings.overviewSavedRelations + spec.encode())
                showAddRelation = false
            }
        )
    }

    if (showCustomizeDialog) {
        OverviewCustomizeDialog(
            counters = counterState.counters,
            companionSnapshots = if (settings.sauceTrackerEnabled) companionSnapshots else companionSnapshots - TrackerSourceId.SAUCE,
            initialMetrics = settings.overviewEnabledMetrics,
            initialPinnedCounterIds = settings.overviewPinnedCounterIds,
            includeSauce = settings.sauceTrackerEnabled,
            onDismiss = { showCustomizeDialog = false },
            onSave = { metrics, pinnedCounters ->
                onEnabledMetricsChange(metrics)
                onPinnedCountersChange(pinnedCounters)
                showCustomizeDialog = false
            }
        )
    }

    if (showDayPicker) {
        val initialMillis = remember(anchorDate) {
            anchorDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        }
        val todayUtcMillis = remember(today) {
            today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - 1L
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialMillis,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= todayUtcMillis
                override fun isSelectableYear(year: Int): Boolean = year <= today.year
            }
        )
        LaunchedEffect(datePickerState.selectedDateMillis, datePickerState.displayMode) {
            val pickedMillis = datePickerState.selectedDateMillis ?: return@LaunchedEffect
            if (datePickerState.displayMode == DisplayMode.Picker && pickedMillis != initialMillis) {
                val pickedDate = Instant.ofEpochMilli(pickedMillis).atZone(ZoneOffset.UTC).toLocalDate()
                anchorEpochDay = if (pickedDate.isAfter(today)) today.toEpochDay() else pickedDate.toEpochDay()
                showDayPicker = false
            }
        }
        DatePickerDialog(
            onDismissRequest = { showDayPicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val pickedDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                            anchorEpochDay = if (pickedDate.isAfter(today)) today.toEpochDay() else pickedDate.toEpochDay()
                        }
                        showDayPicker = false
                    }
                ) {
                    Text(tr("Välj", "Select"))
                }
            },
            dismissButton = {
                Row {
                    if (anchorDate != today) {
                        TextButton(
                            onClick = {
                                anchorEpochDay = today.toEpochDay()
                                showDayPicker = false
                            }
                        ) {
                            Text(tr("Idag", "Today"))
                        }
                    }
                    TextButton(onClick = { showDayPicker = false }) {
                        Text(tr("Avbryt", "Cancel"))
                    }
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

@Composable
private fun OverviewInsightsSection(
    summary: OverviewSummary,
    relationWindow: RelationWindow,
    savedSpecs: List<SavedRelationSpec>,
    evaluatedRelations: List<EvaluatedRelation>,
    onRelationWindowChange: (RelationWindow) -> Unit,
    onAddRelation: () -> Unit,
    onQuickSaveRelation: (SavedRelationSpec) -> Unit,
    onRemoveRelation: (SavedRelationSpec) -> Unit,
    onOpenDay: (LocalDate) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val locale = if (isSwedish) Locale.forLanguageTag("sv-SE") else Locale.ENGLISH
    val monthFmt = remember(locale) { DateTimeFormatter.ofPattern("MMM", locale) }
    var selectedDate by remember(summary.heatmapWeeks) { mutableStateOf<LocalDate?>(null) }
    val activeColor = MaterialTheme.colorScheme.primary
    val emptyColor = MaterialTheme.colorScheme.surfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. 52-week heatmap card with month labels + Open day jump
        if (summary.heatmapWeeks.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = tr("Aktivitet de senaste 52 veckorna", "Activity over the last 52 weeks"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    LazyRow(
                        state = rememberLazyListState(
                            initialFirstVisibleItemIndex = (summary.heatmapWeeks.size - 1).coerceAtLeast(0)
                        ),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(summary.heatmapWeeks.size) { index ->
                            val week = summary.heatmapWeeks[index]
                            val firstDay = week.firstOrNull()?.date
                            val prevFirstDay = summary.heatmapWeeks.getOrNull(index - 1)?.firstOrNull()?.date
                            val showMonth = firstDay != null && (index == 0 || prevFirstDay?.month != firstDay.month)
                            Column(
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Text(
                                    text = if (showMonth) {
                                        firstDay!!.format(monthFmt).replace(".", "").take(3)
                                            .replaceFirstChar { it.uppercase(locale) }
                                    } else {
                                        ""
                                    },
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.height(13.dp)
                                )
                                week.forEach { day ->
                                    val color = when {
                                        day.isFuture -> Color.Transparent
                                        day.intensityLevel == 0 -> emptyColor
                                        else -> activeColor.copy(alpha = 0.18f + 0.2f * day.intensityLevel)
                                    }
                                    Box(
                                        Modifier
                                            .size(11.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(color)
                                            .clickable(enabled = !day.isFuture, onClickLabel = day.date.toString()) {
                                                selectedDate = day.date
                                            }
                                    )
                                }
                            }
                        }
                    }
                    selectedDate?.let { date ->
                        val day = summary.heatmapWeeks.asSequence().flatten().firstOrNull { it.date == date }
                        if (day != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = tr("$date · ${day.totalEvents} loggar", "$date · ${day.totalEvents} logs"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = { onOpenDay(date) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(tr("Visa dag", "Open day"), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Saved Relations directly below the heatmap
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = tr("Relationer", "Relationships"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FilledTonalButton(
                    onClick = onAddRelation,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(tr("+ Lägg till", "+ Add"), style = MaterialTheme.typography.labelMedium)
                }
            }

            if (evaluatedRelations.isNotEmpty()) {
                RelationWindowBar(
                    selected = relationWindow,
                    onSelect = onRelationWindowChange
                )
                evaluatedRelations.forEach { evaluated ->
                    SavedRelationCard(
                        evaluated = evaluated,
                        onRemove = { onRemoveRelation(evaluated.spec) }
                    )
                }
            } else {
                Card(
                    onClick = onAddRelation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = tr("Jämför två mätvärden över tid", "Compare two metrics over time"),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = tr(
                                "Lägg till t.ex. Lästid ↔ Koffeinintag eller en av dina räknare. Dina sparade relationer ligger kvar här under kartan.",
                                "Add pairs like Reading time ↔ Caffeine intake or one of your counters. Saved relationships stay right here below the heatmap."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 3. Automatic period patterns
        if (summary.insights.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = tr("Mönster", "Patterns"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    summary.insights.forEach { insight ->
                        val spec = insight.relationSpec
                        val alreadySaved = spec != null && savedSpecs.any {
                            (it.firstKey == spec.firstKey && it.secondKey == spec.secondKey) ||
                                (it.firstKey == spec.secondKey && it.secondKey == spec.firstKey)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(insight.accentArgb))
                            )
                            Text(
                                text = insight.text,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (spec != null && !alreadySaved) {
                                Surface(
                                    onClick = { onQuickSaveRelation(spec) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Text(
                                        text = tr("+ Spara", "+ Save"),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedRelationCard(
    evaluated: EvaluatedRelation,
    onRemove: () -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(evaluated.first.accentArgb))
                    )
                    Text(
                        text = evaluated.first.label(isSwedish),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "↔",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(evaluated.second.accentArgb))
                    )
                    Text(
                        text = evaluated.second.label(isSwedish),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Surface(
                    onClick = onRemove,
                    shape = CircleShape,
                    color = Color.Transparent,
                    modifier = Modifier.semantics {
                        contentDescription = if (isSwedish) "Ta bort relation" else "Remove relationship"
                    }
                ) {
                    Box(modifier = Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "×",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            RelationResultBody(
                evaluated = evaluated,
                isSwedish = isSwedish
            )
        }
    }
}

@Composable
private fun OverviewPeriodBar(
    selected: OverviewPeriod,
    onSelect: (OverviewPeriod) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(20.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        OverviewPeriod.entries.forEach { period ->
            val active = period == selected
            Surface(
                onClick = { onSelect(period) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(16.dp),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            ) {
                Text(
                    text = period.label(isSwedish),
                    modifier = Modifier.padding(vertical = 8.dp),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun OverviewDateNavigator(
    label: String,
    canStepForward: Boolean,
    isCurrentPeriod: Boolean,
    canPickDate: Boolean = false,
    onPickDate: () -> Unit = {},
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onJumpToday: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        OverviewDateArrow(false, true, onPrevious)

        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (canPickDate) {
                val pickDesc = tr("Välj datum", "Pick date")
                val chevronTint = MaterialTheme.colorScheme.onSurfaceVariant
                Surface(
                    onClick = onPickDate,
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.semantics { contentDescription = pickDesc }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Canvas(Modifier.size(10.dp)) {
                            val chevron = Path().apply {
                                moveTo(1.5.dp.toPx(), 3.dp.toPx())
                                lineTo(center.x, 7.dp.toPx())
                                lineTo(size.width - 1.5.dp.toPx(), 3.dp.toPx())
                            }
                            drawPath(
                                chevron,
                                chevronTint,
                                style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!isCurrentPeriod) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    onClick = onJumpToday,
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = tr("Idag", "Today"),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }

        OverviewDateArrow(true, canStepForward, onNext)
    }
}

@Composable
private fun OverviewDateArrow(forward: Boolean, enabled: Boolean, action: () -> Unit) {
    val label = if (forward) tr("Nästa period", "Next period") else tr("Föregående period", "Previous period")
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f)
    Surface(
        modifier = Modifier.semantics { contentDescription = label },
        onClick = action,
        enabled = enabled,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(15.dp)) {
                val dx = 3.dp.toPx() * (if (forward) 1f else -1f)
                val dy = 4.dp.toPx()
                val chevron = Path().apply {
                    moveTo(center.x - dx, center.y - dy)
                    lineTo(center.x + dx, center.y)
                    lineTo(center.x - dx, center.y + dy)
                }
                drawPath(chevron, tint, style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
