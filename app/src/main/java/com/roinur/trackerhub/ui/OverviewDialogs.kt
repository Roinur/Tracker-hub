package com.roinur.trackerhub.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roinur.trackerhub.R
import com.roinur.trackerhub.counter.CounterItem
import com.roinur.trackerhub.overview.CompanionAppSnapshot
import com.roinur.trackerhub.overview.EvaluatedRelation
import com.roinur.trackerhub.overview.HealthConnectAvailability
import com.roinur.trackerhub.overview.HealthConnectStatus
import com.roinur.trackerhub.overview.OverviewMetricId
import com.roinur.trackerhub.overview.OverviewRecapPngRenderer
import com.roinur.trackerhub.overview.OverviewSourceSummary
import com.roinur.trackerhub.overview.OverviewSummary
import com.roinur.trackerhub.overview.RelationSeriesOption
import com.roinur.trackerhub.overview.RelationWindow
import com.roinur.trackerhub.overview.SavedRelationSpec
import com.roinur.trackerhub.overview.TrackerSourceId
import com.roinur.trackerhub.overview.evaluateSavedRelation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale

@Composable
internal fun AddRelationDialog(
    options: List<RelationSeriesOption>,
    existingRelations: List<SavedRelationSpec>,
    window: RelationWindow,
    today: LocalDate,
    onWindowChange: (RelationWindow) -> Unit,
    onDismiss: () -> Unit,
    onAddRelation: (SavedRelationSpec) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val optionsByKey = remember(options) { options.associateBy { it.key } }
    var firstKey by remember { mutableStateOf<String?>(null) }
    var secondKey by remember { mutableStateOf<String?>(null) }
    var activeSlot by remember { mutableIntStateOf(0) } // 0 = A, 1 = B

    val previewSpec = remember(firstKey, secondKey) {
        val a = firstKey
        val b = secondKey
        if (a != null && b != null && a != b) SavedRelationSpec(a, b) else null
    }
    val previewEval = remember(previewSpec, optionsByKey, window, today, isSwedish) {
        previewSpec?.let { evaluateSavedRelation(it, optionsByKey, window, today, isSwedish) }
    }
    val alreadySaved = remember(previewSpec, existingRelations) {
        previewSpec != null && existingRelations.any {
            (it.firstKey == previewSpec.firstKey && it.secondKey == previewSpec.secondKey) ||
                (it.firstKey == previewSpec.secondKey && it.secondKey == previewSpec.firstKey)
        }
    }

    val groupedOptions = remember(options) {
        TrackerSourceId.entries.mapNotNull { source ->
            val items = options.filter { it.source == source }
            if (items.isEmpty()) null else source to items
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = tr("Ny relation", "New relationship"),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Slot selector: [A] <-> [B]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RelationSlotChip(
                        slotLabel = "A",
                        option = firstKey?.let { optionsByKey[it] },
                        active = activeSlot == 0,
                        onClick = { activeSlot = 0 },
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "↔",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    RelationSlotChip(
                        slotLabel = "B",
                        option = secondKey?.let { optionsByKey[it] },
                        active = activeSlot == 1,
                        onClick = { activeSlot = 1 },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Period window selector inside dialog
                RelationWindowBar(
                    selected = window,
                    onSelect = onWindowChange
                )

                // Live preview card once both A and B are picked
                if (previewEval != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RelationResultBody(
                                evaluated = previewEval,
                                isSwedish = isSwedish
                            )
                            if (alreadySaved) {
                                Text(
                                    text = tr("Den här relationen finns redan sparad.", "This relationship is already saved."),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = if (activeSlot == 0) {
                            tr("Välj mätvärde A nedan.", "Select metric A below.")
                        } else {
                            tr("Välj nu mätvärde B att jämföra med.", "Now select metric B to compare against.")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (groupedOptions.isEmpty()) {
                    Text(
                        text = tr("Ingen daglig historik tillgänglig ännu.", "No daily history available yet."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    groupedOptions.forEach { (source, items) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(Color(source.accentArgb))
                                )
                                Text(
                                    text = source.label(isSwedish),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            items.forEach { option ->
                                val isA = firstKey == option.key
                                val isB = secondKey == option.key
                                val daysCount = option.valuesByDate.size
                                Surface(
                                    onClick = {
                                        if (activeSlot == 0) {
                                            if (secondKey == option.key) secondKey = null
                                            firstKey = option.key
                                            activeSlot = 1
                                        } else {
                                            if (firstKey == option.key) firstKey = null
                                            secondKey = option.key
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (isA || isB) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    } else {
                                        Color.Transparent
                                    }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = option.label(isSwedish),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (isA || isB) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = MaterialTheme.colorScheme.primary
                                            ) {
                                                Text(
                                                    text = if (isA) "A" else "B",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onPrimary,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = "${daysCount}d",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("Avbryt", "Cancel")) }
        },
        confirmButton = {
            Button(
                onClick = { previewSpec?.let(onAddRelation) },
                enabled = previewSpec != null && !alreadySaved
            ) {
                Text(tr("Lägg till", "Add"))
            }
        }
    )
}

@Composable
private fun RelationSlotChip(
    slotLabel: String,
    option: RelationSeriesOption?,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isSwedish = LocalIsSwedish.current
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (active) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (active) 1.5.dp else 1.dp,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = slotLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = option?.label(isSwedish) ?: tr("Välj…", "Choose…"),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (option != null) FontWeight.SemiBold else FontWeight.Normal,
                color = if (option != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun RelationWindowBar(
    selected: RelationWindow,
    onSelect: (RelationWindow) -> Unit,
    modifier: Modifier = Modifier
) {
    val isSwedish = LocalIsSwedish.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(16.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        RelationWindow.entries.forEach { win ->
            val active = win == selected
            Surface(
                onClick = { onSelect(win) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(13.dp),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            ) {
                Text(
                    text = win.label(isSwedish),
                    modifier = Modifier.padding(vertical = 6.dp),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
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
internal fun RelationResultBody(
    evaluated: EvaluatedRelation,
    isSwedish: Boolean
) {
    val locale = if (isSwedish) Locale.forLanguageTag("sv-SE") else Locale.ENGLISH
    val rFormatted = evaluated.coefficient?.let { r ->
        val nf = NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        val sign = if (r > 0.005) "+" else if (r < -0.005) "−" else ""
        "r = $sign${nf.format(kotlin.math.abs(r))}"
    }
    val rColor = when {
        evaluated.coefficient == null -> MaterialTheme.colorScheme.onSurfaceVariant
        evaluated.coefficient >= 0.35 -> Color(0xFF66BB6A)
        evaluated.coefficient <= -0.35 -> Color(0xFFE07A74)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = evaluated.strengthLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = rColor,
            modifier = Modifier.weight(1f)
        )
        if (rFormatted != null) {
            Text(
                text = rFormatted,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = rColor
            )
        }
    }

    if (evaluated.coefficient != null) {
        CorrelationMeterBar(
            coefficient = evaluated.coefficient.toFloat(),
            barColor = rColor,
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        )
    }

    evaluated.comparisonSummary?.let { text ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }

    Text(
        text = tr(
            isSwedish,
            "${evaluated.sharedDays} gemensamma dagar",
            "${evaluated.sharedDays} shared days"
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun CorrelationMeterBar(
    coefficient: Float,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val centerTickColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = modifier) {
        val r = size.height / 2f
        drawRoundRect(trackColor, Offset.Zero, size, CornerRadius(r))
        val midX = size.width / 2f
        val clamped = coefficient.coerceIn(-1f, 1f)
        val span = (size.width / 2f) * kotlin.math.abs(clamped)
        if (span > 1f) {
            val left = if (clamped >= 0f) midX else midX - span
            drawRoundRect(barColor, Offset(left, 0f), Size(span, size.height), CornerRadius(r))
        }
        drawLine(centerTickColor, Offset(midX, 0f), Offset(midX, size.height), strokeWidth = 1.5.dp.toPx())
    }
}

@Composable
internal fun RecapExportDialog(
    summary: OverviewSummary,
    showPercent: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSaveImage: () -> Unit,
    onShareImage: () -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    val preview by produceState<ImageBitmap?>(null, summary, isSwedish, showPercent) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                OverviewRecapPngRenderer.renderBitmap(summary, isSwedish, showPercent).asImageBitmap()
            }.getOrNull()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Exportera sammanställning", "Export summary"), fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1080f / 1350f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = preview
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = summary.periodLabel,
                            modifier = Modifier.fillMaxWidth(),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onSaveImage, enabled = !busy) {
                Text(tr("Spara bild", "Save image"))
            }
        },
        confirmButton = {
            Button(onClick = onShareImage, enabled = !busy) {
                Text(tr("Dela bild", "Share image"))
            }
        }
    )
}

@Composable
internal fun OverviewSourcesDialog(
    summaries: List<OverviewSourceSummary>,
    hasBackupFolder: Boolean,
    syncBusy: Boolean,
    healthConnectStatus: HealthConnectStatus,
    onConnectHealthConnect: () -> Unit,
    onImportBackup: () -> Unit,
    onPickFolder: () -> Unit,
    onSyncFolder: () -> Unit,
    onRefreshLive: () -> Unit,
    onRemoveSource: (TrackerSourceId) -> Unit,
    onOpenApp: (TrackerSourceId) -> Unit,
    onDismiss: () -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Datakällor", "Data sources"), fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                summaries.forEachIndexed { index, item ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onOpenApp(item.source) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SourceIconBadge(source = item.source)
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = item.source.label(isSwedish),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (item.isLive) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = Color(0xFF43A047).copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = "Live",
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF43A047),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = item.headlineValue,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (item.connected) FontWeight.Medium else FontWeight.Normal,
                                color = if (item.connected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (item.source == TrackerSourceId.HEALTH && !item.connected) {
                                    when (healthConnectStatus.availability) {
                                        HealthConnectAvailability.AVAILABLE ->
                                            tr("Anslut för sömn, HRV, puls & steg", "Connect for sleep, HRV, heart rate & steps")
                                        HealthConnectAvailability.UPDATE_REQUIRED ->
                                            tr("Installera eller uppdatera Health Connect", "Install or update Health Connect")
                                        HealthConnectAvailability.UNAVAILABLE ->
                                            tr("Health Connect stöds inte på den här enheten", "Health Connect is unavailable on this device")
                                    }
                                } else {
                                    item.subtitle
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = if (item.source == TrackerSourceId.SAUCE) 4 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (item.source == TrackerSourceId.HEALTH) {
                            when {
                                healthConnectStatus.availability == HealthConnectAvailability.UNAVAILABLE -> Unit
                                healthConnectStatus.availability == HealthConnectAvailability.UPDATE_REQUIRED -> {
                                    OutlinedButton(
                                        onClick = onConnectHealthConnect,
                                        enabled = !syncBusy,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text(tr("Installera", "Install"), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                !healthConnectStatus.hasAnyReadPermission -> {
                                    Button(
                                        onClick = onConnectHealthConnect,
                                        enabled = !syncBusy,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text(tr("Anslut", "Connect"), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                !healthConnectStatus.hasAllMetricPermissions || !healthConnectStatus.hasHistoryPermission -> {
                                    OutlinedButton(
                                        onClick = onConnectHealthConnect,
                                        enabled = !syncBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(tr("Behörighet", "Access"), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                else -> {
                                    TextButton(
                                        onClick = onConnectHealthConnect,
                                        enabled = !syncBusy,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(tr("Hantera", "Manage"), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        } else if (!item.isLive) {
                            if (item.connected) {
                                TextButton(
                                    onClick = { onRemoveSource(item.source) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(tr("Rensa", "Clear"), style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onImportBackup,
                                    enabled = !syncBusy,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(tr("Koppla", "Link"), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                if (syncBusy) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = tr("Synkar tracker-data…", "Syncing tracker data…"),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onImportBackup,
                        enabled = !syncBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(tr("Läs in backup", "Import backup"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = if (hasBackupFolder) onSyncFolder else onPickFolder,
                        enabled = !syncBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (hasBackupFolder) tr("Synka mapp", "Sync folder") else tr("Backup-mapp", "Backup folder"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (hasBackupFolder) {
                    TextButton(
                        onClick = onPickFolder,
                        enabled = !syncBusy,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(tr("Byt backup-mapp", "Change backup folder"))
                    }
                }

                Text(
                    text = tr(
                        "Appar med stöd för livesynk och Google Health Connect läses automatiskt lokalt på enheten.",
                        "Apps with live sync and Google Health Connect are read automatically on-device."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onRefreshLive, enabled = !syncBusy) {
                Text(tr("Uppdatera", "Refresh"))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("Stäng", "Close")) }
        }
    )
}

@Composable
private fun SourceIconBadge(source: TrackerSourceId) {
    if (source == TrackerSourceId.HEALTH) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(source.accentArgb)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_health_connect),
                contentDescription = source.labelSv,
                modifier = Modifier.size(24.dp)
            )
        }
        return
    }
    val iconRes = when (source) {
        TrackerSourceId.COUNTERS -> R.drawable.tracker_hub_icon
        TrackerSourceId.BOOK -> R.drawable.hub_book_icon
        TrackerSourceId.CAFFEINE -> R.drawable.hub_caffeine_icon
        TrackerSourceId.SAUCE -> R.drawable.hub_sauce_icon
        TrackerSourceId.STOCK -> R.drawable.hub_stock_icon
        TrackerSourceId.MAP -> R.drawable.hub_map_icon
        TrackerSourceId.HEALTH -> R.drawable.ic_health_connect
    }
    Image(
        painter = painterResource(iconRes),
        contentDescription = source.labelSv,
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp)),
        contentScale = ContentScale.Crop
    )
}

@Composable
internal fun OverviewCustomizeDialog(
    counters: List<CounterItem>,
    companionSnapshots: Map<TrackerSourceId, CompanionAppSnapshot>,
    initialMetrics: Set<String>,
    initialPinnedCounterIds: Set<String>,
    includeSauce: Boolean = true,
    onDismiss: () -> Unit,
    onSave: (Set<String>, Set<String>) -> Unit
) {
    val isSwedish = LocalIsSwedish.current
    var selectedMetrics by remember { mutableStateOf(initialMetrics) }
    var pinnedCounters by remember { mutableStateOf(initialPinnedCounterIds) }

    fun toggleMetric(key: String) {
        selectedMetrics = if (key in selectedMetrics) selectedMetrics - key else selectedMetrics + key
    }

    fun toggleCounter(id: String) {
        pinnedCounters = if (id in pinnedCounters) pinnedCounters - id else pinnedCounters + id
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = tr("Anpassa sammanställning", "Customize overview"),
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = tr(
                        "Välj vilka datapunkter från varje tracker-app som ska synas i din översikt.",
                        "Choose which datapoints from each tracker app appear in your overview."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                TrackerSourceId.entries
                    .filter { includeSauce || it != TrackerSourceId.SAUCE }
                    .forEach { source ->
                    val sourceMetrics = OverviewMetricId.entries.filter { it.source == source }
                    val connected = source == TrackerSourceId.COUNTERS || companionSnapshots.containsKey(source)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Color(source.accentArgb))
                            )
                            Text(
                                text = source.label(isSwedish),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!connected) {
                                Text(
                                    text = tr("(ej kopplad ännu)", "(not linked yet)"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        sourceMetrics.forEach { metric ->
                            val checked = metric.storageKey in selectedMetrics
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { toggleMetric(metric.storageKey) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { toggleMetric(metric.storageKey) }
                                )
                                Text(
                                    text = metric.label(isSwedish),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }

                if (counters.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Text(
                        text = tr("Fäst enskilda räknare", "Pin individual counters"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    counters.forEach { counter ->
                        val checked = counter.id in pinnedCounters
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { toggleCounter(counter.id) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { toggleCounter(counter.id) }
                            )
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(counterAccentColor(counter.colorIndex))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = counter.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(selectedMetrics, pinnedCounters) }) {
                Text(tr("Spara", "Save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("Avbryt", "Cancel"))
            }
        }
    )
}
