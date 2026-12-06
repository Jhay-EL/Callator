package com.callator.ui.screens

import android.provider.CallLog
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.callator.data.CallDirection
import com.callator.data.CallHistoryStore
import com.callator.data.SavedCallRecord
import com.callator.telecom.RecentCallItem
import com.callator.ui.components.CallRecordDetailSheet
import java.text.DateFormat
import java.util.Date

private data class RecentDisplayRow(
    val number: String,
    val name: String?,
    val callLogType: Int,
    val timestampMillis: Long,
    val durationSeconds: Long,
    val savedRecord: SavedCallRecord?
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecentsScreen(
    calls: List<RecentCallItem>,
    savedRecords: List<SavedCallRecord>,
    callHistoryStore: CallHistoryStore,
    onCallNumber: (String) -> Unit,
    onDeleteSavedRecord: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    var selectedRecord by remember { mutableStateOf<SavedCallRecord?>(null) }

    val filterLabels = listOf("All Calls", "Transcripts & Audio")
    val filterInteractions = remember { List(2) { MutableInteractionSource() } }

    val mergedRows = remember(calls, savedRecords, filterIndex) {
        if (filterIndex == 1) {
            savedRecords.map { rec ->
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
                    savedRecord = rec
                )
            }
        } else {
            val matchedIds = HashSet<String>()
            val systemRows = calls.map { item ->
                val match = callHistoryStore.findMatchForSystemCall(item.number, item.timestampMillis)
                if (match != null) matchedIds.add(match.id)
                RecentDisplayRow(
                    number = item.number,
                    name = item.name ?: match?.callerName,
                    callLogType = item.type,
                    timestampMillis = item.timestampMillis,
                    durationSeconds = item.durationSeconds,
                    savedRecord = match
                )
            }
            val unmatchedSaved = savedRecords
                .filterNot { matchedIds.contains(it.id) }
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
                        savedRecord = rec
                    )
                }
            (systemRows + unmatchedSaved).sortedByDescending { it.timestampMillis }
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
            onDelete = onDeleteSavedRecord
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        ButtonGroup(
            overflowIndicator = { menuState ->
                ButtonGroupDefaults.OverflowIndicator(menuState = menuState)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            filterLabels.forEachIndexed { index, label ->
                customItem(
                    buttonGroupContent = {
                        ToggleButton(
                            checked = filterIndex == index,
                            onCheckedChange = { if (it) filterIndex = index },
                            shapes = if (index == 0) {
                                ButtonGroupDefaults.connectedLeadingButtonShapes()
                            } else {
                                ButtonGroupDefaults.connectedTrailingButtonShapes()
                            },
                            interactionSource = filterInteractions[index],
                            modifier = Modifier
                                .weight(1f)
                                .animateWidth(filterInteractions[index])
                        ) {
                            Text(label, maxLines = 1)
                        }
                    },
                    menuContent = {
                        DropdownMenuItem(text = { Text(label) }, onClick = { filterIndex = index })
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (mergedRows.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 96.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(MaterialShapes.Clover4Leaf.toShape())
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (filterIndex == 1) Icons.Default.Subtitles else Icons.Default.Call,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Text(
                        text = if (filterIndex == 1) "No saved transcripts or audio" else "No recent calls yet",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(top = 14.dp)
                    )
                    Text(
                        text = if (filterIndex == 1) {
                            "Translated captions and recorded calls appear here after a call."
                        } else {
                            "Call logs appear here once Call Log permission is granted."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 24.dp, end = 24.dp)
                    )
                }
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            itemsIndexed(mergedRows) { index, row ->
                val isMissed = row.callLogType == CallLog.Calls.MISSED_TYPE
                val avatarShape = when (row.callLogType) {
                    CallLog.Calls.MISSED_TYPE -> MaterialShapes.SoftBurst.toShape()
                    CallLog.Calls.OUTGOING_TYPE -> MaterialShapes.Cookie6Sided.toShape()
                    else -> MaterialShapes.Clover4Leaf.toShape()
                }
                val icon = when (row.callLogType) {
                    CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Filled.CallMade
                    CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Filled.CallMissed
                    else -> Icons.AutoMirrored.Filled.CallReceived
                }
                val badgeContainer = if (isMissed) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.secondaryContainer
                }
                val badgeContent = if (isMissed) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSecondaryContainer
                }

                val saved = row.savedRecord

                SegmentedListItem(
                    onClick = {
                        if (saved != null) {
                            selectedRecord = saved
                        } else {
                            onCallNumber(row.number)
                        }
                    },
                    shapes = ListItemDefaults.segmentedShapes(index, mergedRows.size),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    leadingContent = {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(avatarShape)
                                .background(badgeContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = badgeContent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val timeLabel = DateFormat.getTimeInstance(DateFormat.SHORT)
                                .format(Date(row.timestampMillis))
                            val sub = buildString {
                                if (!row.name.isNullOrBlank()) {
                                    append(row.number)
                                    append(" • ")
                                }
                                append(timeLabel)
                                if (row.durationSeconds > 0) {
                                    append(" • ")
                                    append(row.durationSeconds)
                                    append("s")
                                }
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            if (saved != null && (saved.hasTranscript || saved.hasRecording)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (saved.hasTranscript) {
                                        SavedBadgePill(
                                            icon = Icons.Default.Subtitles,
                                            text = "Transcript (${saved.captions.size})"
                                        )
                                    }
                                    if (saved.hasRecording) {
                                        SavedBadgePill(
                                            icon = Icons.Default.GraphicEq,
                                            text = "Audio"
                                        )
                                    }
                                }
                            }
                        }
                    },
                    trailingContent = {
                        FilledTonalIconButton(onClick = { onCallNumber(row.number) }) {
                            Icon(Icons.Default.Call, contentDescription = "Call ${row.number}")
                        }
                    }
                ) {
                    Text(
                        text = row.name?.takeIf { it.isNotBlank() } ?: row.number,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedBadgePill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
    }
}
