package com.callator.ui.screens

import android.provider.CallLog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.data.CallDirection
import com.callator.data.CallHistoryStore
import com.callator.data.SavedCallRecord
import com.callator.telecom.RecentCallItem
import com.callator.ui.components.CallRecordDetailSheet
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

enum class RecentsFilter(val label: String) {
    ALL("All calls"),
    TRANSCRIPTS_AUDIO("Transcripts & Audio"),
}

private data class RecentDisplayRow(
    val number: String,
    val name: String?,
    val callLogType: Int,
    val timestampMillis: Long,
    val durationSeconds: Long,
    val savedRecord: SavedCallRecord?,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecentsScreen(
    calls: List<RecentCallItem>,
    savedRecords: List<SavedCallRecord>,
    callHistoryStore: CallHistoryStore,
    selectedFilter: RecentsFilter,
    onCallNumber: (String) -> Unit,
    onDeleteSavedRecord: (String) -> Unit,
    modifier: Modifier = Modifier,
    onHeaderCollapsedChange: (Boolean) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    var selectedRecord by remember { mutableStateOf<SavedCallRecord?>(null) }

    val isHeaderCollapsed by remember {
        derivedStateOf {
            (listState.firstVisibleItemIndex > 0) || (listState.firstVisibleItemScrollOffset > 90)
        }
    }

    LaunchedEffect(isHeaderCollapsed) {
        onHeaderCollapsedChange(isHeaderCollapsed)
    }

    val mergedRows = remember(calls, savedRecords, selectedFilter) {
        if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
            savedRecords.asSequence()
                .map { rec ->
                    RecentDisplayRow(
                        number = rec.phoneNumber,
                        name = rec.callerName,
                        callLogType = if (rec.direction == CallDirection.OUTGOING) {
                            CallLog.Calls.OUTGOING_TYPE
                        } else {
                            CallLog.Calls.INCOMING_TYPE
                        },
                        timestampMillis = rec.startedAtMillis,
                        durationSeconds = rec.durationSeconds,
                        savedRecord = rec,
                    )
                }
                .sortedByDescending { (_, _, _, timestampMillis) -> timestampMillis }
                .toList()
        } else {
            val matchedIds = HashSet<String>()
            val systemRows = calls.map { (number, name, type, timestampMillis, durationSeconds) ->
                val match = callHistoryStore.findMatchForSystemCall(number, timestampMillis)
                match?.let { (id) -> matchedIds.add(id) }
                RecentDisplayRow(
                    number = number,
                    name = name ?: match?.callerName,
                    callLogType = type,
                    timestampMillis = timestampMillis,
                    durationSeconds = durationSeconds,
                    savedRecord = match,
                )
            }
            val unmatchedSaved = savedRecords
                .asSequence()
                .filterNot { (id) -> matchedIds.contains(id) }
                .map { rec ->
                    RecentDisplayRow(
                        number = rec.phoneNumber,
                        name = rec.callerName,
                        callLogType = if (rec.direction == CallDirection.OUTGOING) {
                            CallLog.Calls.OUTGOING_TYPE
                        } else {
                            CallLog.Calls.INCOMING_TYPE
                        },
                        timestampMillis = rec.startedAtMillis,
                        durationSeconds = rec.durationSeconds,
                        savedRecord = rec,
                    )
                }
                .toList()
            (systemRows + unmatchedSaved).sortedByDescending { (_, _, _, timestampMillis) -> timestampMillis }
        }
    }

    selectedRecord?.let { record ->
        CallRecordDetailSheet(
            record = record,
            onDismiss = { selectedRecord = null },
            onCallBack = { number ->
                selectedRecord = null
                onCallNumber(number)
            },
            onDelete = onDeleteSavedRecord,
        )
    }

    if (mergedRows.isEmpty()) {
        LaunchedEffect(Unit) {
            onHeaderCollapsedChange(false)
        }
        Column(modifier = modifier.fillMaxSize()) {
            OneUiLargePhoneHeader(
                subtitle = if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                    "Transcripts & Audio"
                } else null,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 112.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(MaterialShapes.Clover4Leaf.toShape())
                            .background(MaterialTheme.colorScheme.surfaceContainerLow),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                                Icons.Default.Subtitles
                            } else {
                                Icons.Default.Call
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        text = if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                            "No saved transcripts or audio"
                        } else {
                            "No recent calls yet"
                        },
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(top = 14.dp),
                    )
                    Text(
                        text = if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                            "Translated captions and recorded calls appear here after a call."
                        } else {
                            "Call logs appear here once Call Log permission is granted."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 24.dp, end = 24.dp),
                    )
                }
            }
        }
        return
    }

    val groupedByDay = remember(mergedRows) {
        mergedRows.groupBy { (_, _, _, timestampMillis) -> formatDayBucket(timestampMillis) }
            .entries
            .map { (key, value) -> key to value }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 132.dp),
    ) {
        item(key = "oneui_phone_header") {
            OneUiLargePhoneHeader(
                subtitle = if (selectedFilter == RecentsFilter.TRANSCRIPTS_AUDIO) {
                    "Transcripts & Audio"
                } else null,
            )
        }

        groupedByDay.forEachIndexed { groupIndex, (dayLabel, dayRows) ->
            item(key = "day_header_${groupIndex}_$dayLabel") {
                Text(
                    text = dayLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
                )
            }

            itemsIndexed(
                items = dayRows,
                key = { index, (number, _, _, timestampMillis, _, savedRecord) ->
                    "recent_${groupIndex}_${index}_${timestampMillis}_${number}_${savedRecord?.id.orEmpty()}"
                },
            ) { index, row ->
                val cornerRadius = 26.dp
                val itemShape = when {
                    dayRows.size == 1 -> RoundedCornerShape(cornerRadius)
                    index == 0 -> RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
                    index == dayRows.lastIndex -> RoundedCornerShape(
                        bottomStart = cornerRadius,
                        bottomEnd = cornerRadius,
                    )
                    else -> RectangleShape
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = itemShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (index > 0) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                modifier = Modifier.padding(horizontal = 18.dp),
                            )
                        }
                        OneUiRecentRow(row = row) {
                            if (row.savedRecord != null) {
                                selectedRecord = row.savedRecord
                            } else {
                                onCallNumber(row.number)
                            }
                        }
                    }
                }
            }

            if (groupIndex < groupedByDay.lastIndex) {
                item(key = "day_spacer_${groupIndex}_$dayLabel") {
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }
        }
    }
}

@Composable
private fun OneUiLargePhoneHeader(subtitle: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 28.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Phone",
            style = MaterialTheme.typography.headlineLargeEmphasized.copy(
                fontSize = 32.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun OneUiRecentRow(
    row: RecentDisplayRow,
    onClick: () -> Unit,
) {
    val isMissed = row.callLogType == CallLog.Calls.MISSED_TYPE
    val directionIcon = when (row.callLogType) {
        CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Filled.CallMade
        CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Filled.CallMissed
        else -> Icons.AutoMirrored.Filled.CallReceived
    }
    val directionTint = when (row.callLogType) {
        CallLog.Calls.OUTGOING_TYPE -> MaterialTheme.colorScheme.primary
        CallLog.Calls.MISSED_TYPE -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val titleText = row.name?.takeIf { it.isNotBlank() } ?: row.number
    val timeLabel = remember(row.timestampMillis) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(row.timestampMillis))
    }
    val saved = row.savedRecord

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = directionIcon,
            contentDescription = null,
            tint = directionTint,
            modifier = Modifier.size(16.dp),
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = titleText,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!row.name.isNullOrBlank() || (row.durationSeconds > 0L)) {
                val meta = buildString {
                    if (!row.name.isNullOrBlank()) append(row.number)
                    if (row.durationSeconds > 0L) {
                        if (isNotEmpty()) append(" • ")
                        append("${row.durationSeconds}s")
                    }
                }
                if (meta.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = if (isMissed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if ((saved != null) && (saved.hasTranscript || saved.hasRecording)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (saved.hasTranscript) {
                        SavedMiniBadge(icon = Icons.Default.Subtitles)
                    }
                    if (saved.hasRecording) {
                        SavedMiniBadge(icon = Icons.Default.GraphicEq)
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedMiniBadge(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier
                .padding(3.dp)
                .size(11.dp),
        )
    }
}

private fun formatDayBucket(timestampMillis: Long): String {
    val target = Calendar.getInstance().apply { timeInMillis = timestampMillis }
    val today = Calendar.getInstance()
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    return when {
        sameDay(target, today) -> "Today"
        sameDay(target, yesterday) -> "Yesterday"
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(timestampMillis))
    }
}

private fun sameDay(a: Calendar, b: Calendar): Boolean {
    return (a[Calendar.YEAR] == b[Calendar.YEAR]) &&
        (a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR])
}
