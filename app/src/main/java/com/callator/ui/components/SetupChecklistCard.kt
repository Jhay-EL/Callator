package com.callator.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.callator.shizuku.ShizukuStatus
import kotlinx.coroutines.delay

private enum class HealthLevel {
    GREEN,
    ORANGE,
    RED
}

private data class ChecklistEntry(
    val ok: Boolean,
    val isCritical: Boolean,
    val title: String,
    val subtitle: String,
    val actionLabel: String?,
    val onAction: () -> Unit
)

@Composable
fun SetupStatusIndicator(
    isDefaultDialer: Boolean,
    shizukuStatus: ShizukuStatus,
    hasAllPermissions: Boolean,
    onDeviceLocalStatus: com.callator.network.OnDeviceLocalStatus,
    onRequestDefaultDialer: () -> Unit,
    onRequestPermissions: () -> Unit,
    onGrantShizuku: () -> Unit,
    onRefreshShizuku: () -> Unit,
    onPrepareOnDeviceLocal: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    val shizukuReady = shizukuStatus == ShizukuStatus.READY
    val localModelsReady = onDeviceLocalStatus is com.callator.network.OnDeviceLocalStatus.Ready
    val localModelsFatal =
        onDeviceLocalStatus is com.callator.network.OnDeviceLocalStatus.Unavailable ||
            onDeviceLocalStatus is com.callator.network.OnDeviceLocalStatus.Error
    val passedCount = listOf(isDefaultDialer, hasAllPermissions, shizukuReady, localModelsReady).count { it }
    val healthLevel = when {
        passedCount == 4 -> HealthLevel.GREEN
        localModelsFatal || shizukuStatus == ShizukuStatus.NOT_INSTALLED || passedCount <= 1 -> HealthLevel.RED
        else -> HealthLevel.ORANGE
    }

    val indicatorColor = when (healthLevel) {
        HealthLevel.GREEN -> Color(0xFF22C55E)
        HealthLevel.ORANGE -> Color(0xFFF59E0B)
        HealthLevel.RED -> Color(0xFFEF4444)
    }
    val statusSummary = when (healthLevel) {
        HealthLevel.GREEN -> "Configured & Ready"
        HealthLevel.ORANGE -> "Setup Needs Attention"
        HealthLevel.RED -> "Not Configured"
    }

    var showGreenIndicator by remember { mutableStateOf(true) }
    LaunchedEffect(healthLevel) {
        if (healthLevel == HealthLevel.GREEN) {
            showGreenIndicator = true
            delay(3_000L)
            showGreenIndicator = false
        } else {
            showGreenIndicator = true
        }
    }
    val showIndicator = healthLevel != HealthLevel.GREEN || showGreenIndicator || expanded

    val (shizukuTitle, shizukuSubtitle, shizukuActionLabel, shizukuAction) = when (shizukuStatus) {
        ShizukuStatus.READY -> Quad("Shizuku active", "Authorized for caller downlink", null, {})
        ShizukuStatus.PERMISSION_REQUIRED -> Quad(
            "Authorize Shizuku",
            "Grant Callator permission",
            "Authorize",
            onGrantShizuku
        )

        ShizukuStatus.NOT_RUNNING -> Quad(
            "Shizuku not running",
            "Start via Wireless Debugging",
            "Refresh",
            onRefreshShizuku
        )

        ShizukuStatus.NOT_INSTALLED -> Quad(
            "Shizuku not installed",
            "Required for caller-only audio",
            "Refresh",
            onRefreshShizuku
        )
    }

    val items = listOf(
        ChecklistEntry(
            ok = isDefaultDialer,
            isCritical = false,
            title = if (isDefaultDialer) "Default Phone App" else "Set Default Phone App",
            subtitle = if (isDefaultDialer) "Active" else "Needed for in-call translation & AI",
            actionLabel = if (isDefaultDialer) null else "Set",
            onAction = onRequestDefaultDialer
        ),
        ChecklistEntry(
            ok = hasAllPermissions,
            isCritical = false,
            title = if (hasAllPermissions) "Permissions" else "Phone & Notifications",
            subtitle = if (hasAllPermissions) "Granted" else "Contacts, calls & alerts",
            actionLabel = if (hasAllPermissions) null else "Grant",
            onAction = onRequestPermissions
        ),
        ChecklistEntry(
            ok = shizukuReady,
            isCritical = shizukuStatus == ShizukuStatus.NOT_INSTALLED,
            title = shizukuTitle,
            subtitle = shizukuSubtitle,
            actionLabel = shizukuActionLabel,
            onAction = shizukuAction
        ),
        ChecklistEntry(
            ok = localModelsReady,
            isCritical = localModelsFatal,
            title = when (onDeviceLocalStatus) {
                is com.callator.network.OnDeviceLocalStatus.Ready -> "Offline AI Models Ready"
                is com.callator.network.OnDeviceLocalStatus.Downloadable -> "Offline AI Models Needed"
                is com.callator.network.OnDeviceLocalStatus.Downloading -> "Downloading Offline Models..."
                com.callator.network.OnDeviceLocalStatus.Checking -> "Checking Offline Models..."
                is com.callator.network.OnDeviceLocalStatus.Unavailable,
                is com.callator.network.OnDeviceLocalStatus.Error -> "Offline AI Unavailable"
            },
            subtitle = when (onDeviceLocalStatus) {
                is com.callator.network.OnDeviceLocalStatus.Ready ->
                    "${onDeviceLocalStatus.asrModeLabel} · ${onDeviceLocalStatus.translatorLabel}"
                is com.callator.network.OnDeviceLocalStatus.Downloadable -> onDeviceLocalStatus.summary
                is com.callator.network.OnDeviceLocalStatus.Downloading -> onDeviceLocalStatus.summary
                com.callator.network.OnDeviceLocalStatus.Checking -> "Verifying local speech & IT→EN pack"
                is com.callator.network.OnDeviceLocalStatus.Unavailable -> onDeviceLocalStatus.reason
                is com.callator.network.OnDeviceLocalStatus.Error -> onDeviceLocalStatus.message
            },
            actionLabel = when (onDeviceLocalStatus) {
                is com.callator.network.OnDeviceLocalStatus.Downloadable -> "Download"
                is com.callator.network.OnDeviceLocalStatus.Unavailable,
                is com.callator.network.OnDeviceLocalStatus.Error -> "Retry"
                else -> null
            },
            onAction = onPrepareOnDeviceLocal
        )
    )

    AnimatedVisibility(
        visible = showIndicator,
        enter = fadeIn() + expandHorizontally(),
        exit = fadeOut() + shrinkHorizontally(),
        modifier = modifier
    ) {
        Box {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "App status: $statusSummary" }
                    .clickable {
                        onRefreshShizuku()
                        expanded = true
                    }
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(indicatorColor)
                )
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.widthIn(min = 310.dp, max = 360.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(indicatorColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = statusSummary,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    items.forEachIndexed { index, entry ->
                        val icon = when {
                            entry.ok -> Icons.Default.CheckCircle
                            entry.isCritical -> Icons.Default.Error
                            else -> Icons.Default.Warning
                        }
                        val tint = when {
                            entry.ok -> Color(0xFF22C55E)
                            entry.isCritical -> Color(0xFFEF4444)
                            else -> Color(0xFFF59E0B)
                        }

                        SegmentedListItem(
                            onClick = {
                                if (entry.actionLabel != null) {
                                    expanded = false
                                    entry.onAction()
                                }
                            },
                            enabled = entry.actionLabel != null,
                            shapes = ListItemDefaults.segmentedShapes(index, items.size),
                            colors = ListItemDefaults.segmentedColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            leadingContent = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = entry.subtitle,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            },
                            trailingContent = if (entry.actionLabel != null) {
                                {
                                    FilledTonalButton(
                                        onClick = {
                                            expanded = false
                                            entry.onAction()
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = entry.actionLabel,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                }
                            } else null
                        ) {
                            Text(
                                text = entry.title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
