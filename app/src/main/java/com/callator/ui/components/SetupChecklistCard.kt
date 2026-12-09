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
import com.callator.network.Gemma4ModelStatus
import com.callator.network.OnDeviceLocalStatus
import com.callator.shizuku.ShizukuStatus
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

internal enum class HealthLevel {
    GREEN,
    ORANGE,
    RED
}

internal data class SetupChecklistSummary(
    val healthLevel: HealthLevel,
    val statusSummary: String,
    val gemmaTitle: String?,
    val gemmaSubtitle: String?,
    val gemmaActionLabel: String?,
    val gemmaOk: Boolean,
    val gemmaCritical: Boolean,
)

internal fun evaluateSetupChecklist(
    isDefaultDialer: Boolean,
    shizukuStatus: ShizukuStatus,
    hasAllPermissions: Boolean,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    usesGemma4: Boolean,
    gemma4Status: Gemma4ModelStatus,
): SetupChecklistSummary {
    val shizukuReady = shizukuStatus == ShizukuStatus.READY
    val localModelsReady = onDeviceLocalStatus is OnDeviceLocalStatus.Ready
    val localModelsFatal =
        (onDeviceLocalStatus is OnDeviceLocalStatus.Unavailable) ||
            (onDeviceLocalStatus is OnDeviceLocalStatus.Error)

    val showGemmaEntry = usesGemma4 ||
        (gemma4Status is Gemma4ModelStatus.WarmReady) ||
        (gemma4Status is Gemma4ModelStatus.Initializing) ||
        (gemma4Status is Gemma4ModelStatus.Transferring)
    val requireGemmaReady = usesGemma4 ||
        (gemma4Status is Gemma4ModelStatus.Initializing) ||
        (gemma4Status is Gemma4ModelStatus.Transferring)

    val gemmaOk = gemma4Status is Gemma4ModelStatus.WarmReady
    val gemmaCritical = usesGemma4 && (gemma4Status is Gemma4ModelStatus.Error)

    val (gemmaTitle, gemmaSubtitle, gemmaActionLabel) = when (gemma4Status) {
        is Gemma4ModelStatus.WarmReady -> Triple(
            "Gemma 4 Loaded Completely",
            "Warm in memory (${gemma4Status.backendLabel})",
            null,
        )
        is Gemma4ModelStatus.Initializing -> Triple(
            "Gemma 4 Initializing...",
            "Loading model into GPU & audio memory",
            null,
        )
        is Gemma4ModelStatus.Transferring -> Triple(
            "Preparing Gemma 4...",
            gemma4Status.summary,
            null,
        )
        is Gemma4ModelStatus.Checking -> Triple(
            "Checking Gemma 4...",
            "Verifying local Gemma-4-E2B model",
            null,
        )
        is Gemma4ModelStatus.ReadyOnDisk -> Triple(
            "Gemma 4 Not Loaded",
            "On device · Tap Load or start a call to initialize",
            "Load",
        )
        is Gemma4ModelStatus.NotDownloaded -> Triple(
            "Gemma 4 Not Ready",
            "Not downloaded · Open Settings → Live Translation",
            "Refresh",
        )
        is Gemma4ModelStatus.Error -> Triple(
            "Gemma 4 Error",
            gemma4Status.message,
            "Retry",
        )
    }

    val baseAllOk = isDefaultDialer && hasAllPermissions && shizukuReady && localModelsReady
    val anyBaseCritical = localModelsFatal ||
        (shizukuStatus == ShizukuStatus.NOT_INSTALLED) ||
        (listOf(isDefaultDialer, hasAllPermissions, shizukuReady, localModelsReady).count { it } <= 1)

    val healthLevel = when {
        anyBaseCritical || (requireGemmaReady && gemmaCritical) -> HealthLevel.RED
        baseAllOk && (!requireGemmaReady || gemmaOk) -> HealthLevel.GREEN
        else -> HealthLevel.ORANGE
    }

    val statusSummary = when (healthLevel) {
        HealthLevel.GREEN -> if (usesGemma4 && gemmaOk) {
            "Gemma 4 Loaded & Ready"
        } else {
            "Configured & Ready"
        }
        HealthLevel.ORANGE -> when {
            requireGemmaReady && (gemma4Status is Gemma4ModelStatus.Initializing) ->
                "Gemma 4 Loading..."
            requireGemmaReady && (gemma4Status is Gemma4ModelStatus.Transferring) ->
                "Preparing Gemma 4..."
            usesGemma4 && !gemmaOk ->
                "Gemma 4 Not Ready"
            else ->
                "Setup Needs Attention"
        }
        HealthLevel.RED -> "Not Configured"
    }

    return SetupChecklistSummary(
        healthLevel = healthLevel,
        statusSummary = statusSummary,
        gemmaTitle = if (showGemmaEntry) gemmaTitle else null,
        gemmaSubtitle = if (showGemmaEntry) gemmaSubtitle else null,
        gemmaActionLabel = if (showGemmaEntry) gemmaActionLabel else null,
        gemmaOk = gemmaOk,
        gemmaCritical = gemmaCritical,
    )
}

private data class ChecklistEntry(
    val ok: Boolean,
    val isCritical: Boolean,
    val title: String,
    val subtitle: String,
    val actionLabel: String?,
    val onAction: () -> Unit,
)

@Composable
fun SetupStatusIndicator(
    isDefaultDialer: Boolean,
    shizukuStatus: ShizukuStatus,
    hasAllPermissions: Boolean,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    usesGemma4: Boolean = false,
    gemma4Status: Gemma4ModelStatus = Gemma4ModelStatus.Checking,
    onRequestDefaultDialer: () -> Unit,
    onRequestPermissions: () -> Unit,
    onGrantShizuku: () -> Unit,
    onRefreshShizuku: () -> Unit,
    onPrepareOnDeviceLocal: () -> Unit,
    onPrepareGemma4: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(value = false) }

    val shizukuReady = shizukuStatus == ShizukuStatus.READY
    val localModelsReady = onDeviceLocalStatus is OnDeviceLocalStatus.Ready
    val localModelsFatal =
        (onDeviceLocalStatus is OnDeviceLocalStatus.Unavailable) ||
            (onDeviceLocalStatus is OnDeviceLocalStatus.Error)

    val summary = evaluateSetupChecklist(
        isDefaultDialer = isDefaultDialer,
        shizukuStatus = shizukuStatus,
        hasAllPermissions = hasAllPermissions,
        onDeviceLocalStatus = onDeviceLocalStatus,
        usesGemma4 = usesGemma4,
        gemma4Status = gemma4Status,
    )
    val healthLevel = summary.healthLevel

    val indicatorColor = when (healthLevel) {
        HealthLevel.GREEN -> Color(0xFF22C55E)
        HealthLevel.ORANGE -> Color(0xFFF59E0B)
        HealthLevel.RED -> Color(0xFFEF4444)
    }
    val statusSummary = summary.statusSummary

    var showGreenIndicator by remember { mutableStateOf(value = true) }
    LaunchedEffect(healthLevel, usesGemma4, gemma4Status) {
        if (healthLevel == HealthLevel.GREEN) {
            showGreenIndicator = true
            if (!(usesGemma4 && (gemma4Status is Gemma4ModelStatus.WarmReady))) {
                delay(3.seconds)
                showGreenIndicator = false
            }
        } else {
            showGreenIndicator = true
        }
    }
    val showIndicator = (healthLevel != HealthLevel.GREEN) ||
        (usesGemma4 && (gemma4Status is Gemma4ModelStatus.WarmReady)) ||
        showGreenIndicator ||
        expanded

    val (shizukuTitle, shizukuSubtitle, shizukuActionLabel, shizukuAction) = when (shizukuStatus) {
        ShizukuStatus.READY -> Quad("Shizuku active", "Authorized for caller downlink", null) {}
        ShizukuStatus.PERMISSION_REQUIRED -> Quad(
            "Authorize Shizuku",
            "Grant Callator permission",
            "Authorize",
            onGrantShizuku,
        )

        ShizukuStatus.NOT_RUNNING -> Quad(
            "Shizuku not running",
            "Start via Wireless Debugging",
            "Refresh",
            onRefreshShizuku,
        )

        ShizukuStatus.NOT_INSTALLED -> Quad(
            "Shizuku not installed",
            "Required for caller-only audio",
            "Refresh",
            onRefreshShizuku,
        )
    }

    val items = buildList {
        add(
            ChecklistEntry(
                ok = isDefaultDialer,
                isCritical = false,
                title = if (isDefaultDialer) "Default Phone App" else "Set Default Phone App",
                subtitle = if (isDefaultDialer) "Active" else "Needed for in-call translation & AI",
                actionLabel = if (isDefaultDialer) null else "Set",
                onAction = onRequestDefaultDialer,
            ),
        )
        add(
            ChecklistEntry(
                ok = hasAllPermissions,
                isCritical = false,
                title = if (hasAllPermissions) "Permissions" else "Phone & Notifications",
                subtitle = if (hasAllPermissions) "Granted" else "Contacts, calls & alerts",
                actionLabel = if (hasAllPermissions) null else "Grant",
                onAction = onRequestPermissions,
            ),
        )
        add(
            ChecklistEntry(
                ok = shizukuReady,
                isCritical = shizukuStatus == ShizukuStatus.NOT_INSTALLED,
                title = shizukuTitle,
                subtitle = shizukuSubtitle,
                actionLabel = shizukuActionLabel,
                onAction = shizukuAction,
            ),
        )
        add(
            ChecklistEntry(
                ok = localModelsReady,
                isCritical = localModelsFatal,
                title = when (onDeviceLocalStatus) {
                    is OnDeviceLocalStatus.Ready -> "Offline AI Models Ready"
                    is OnDeviceLocalStatus.Downloadable -> "Offline AI Models Needed"
                    is OnDeviceLocalStatus.Downloading -> "Downloading Offline Models..."
                    OnDeviceLocalStatus.Checking -> "Checking Offline Models..."
                    is OnDeviceLocalStatus.Unavailable, is OnDeviceLocalStatus.Error -> "Offline AI Unavailable"
                },
                subtitle = when (onDeviceLocalStatus) {
                    is OnDeviceLocalStatus.Ready ->
                        "${onDeviceLocalStatus.asrModeLabel} · ${onDeviceLocalStatus.translatorLabel}"
                    is OnDeviceLocalStatus.Downloadable -> onDeviceLocalStatus.summary
                    is OnDeviceLocalStatus.Downloading -> onDeviceLocalStatus.summary
                    OnDeviceLocalStatus.Checking -> "Verifying local speech & IT→EN pack"
                    is OnDeviceLocalStatus.Unavailable -> onDeviceLocalStatus.reason
                    is OnDeviceLocalStatus.Error -> onDeviceLocalStatus.message
                },
                actionLabel = when (onDeviceLocalStatus) {
                    is OnDeviceLocalStatus.Downloadable -> "Download"
                    is OnDeviceLocalStatus.Unavailable, is OnDeviceLocalStatus.Error -> "Retry"
                    else -> null
                },
                onAction = onPrepareOnDeviceLocal,
            ),
        )
        val gemmaTitle = summary.gemmaTitle
        val gemmaSubtitle = summary.gemmaSubtitle
        if ((gemmaTitle != null) && (gemmaSubtitle != null)) {
            add(
                ChecklistEntry(
                    ok = summary.gemmaOk,
                    isCritical = summary.gemmaCritical,
                    title = gemmaTitle,
                    subtitle = gemmaSubtitle,
                    actionLabel = summary.gemmaActionLabel,
                    onAction = onPrepareGemma4,
                ),
            )
        }
    }

    AnimatedVisibility(
        visible = showIndicator,
        enter = fadeIn() + expandHorizontally(),
        exit = fadeOut() + shrinkHorizontally(),
        modifier = modifier,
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
                    },
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(indicatorColor),
                )
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                shape = MaterialTheme.shapes.extraLarge,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.widthIn(min = 310.dp, max = 360.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(indicatorColor),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = statusSummary,
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    items.forEachIndexed { index, (ok, isCritical, title, subtitle, actionLabel, onAction) ->
                        val icon = when {
                            ok -> Icons.Default.CheckCircle
                            isCritical -> Icons.Default.Error
                            else -> Icons.Default.Warning
                        }
                        val tint = when {
                            ok -> Color(0xFF22C55E)
                            isCritical -> Color(0xFFEF4444)
                            else -> Color(0xFFF59E0B)
                        }

                        SegmentedListItem(
                            onClick = {
                                if (actionLabel != null) {
                                    expanded = false
                                    onAction()
                                }
                            },
                            enabled = actionLabel != null,
                            shapes = ListItemDefaults.segmentedShapes(index, items.size),
                            colors = ListItemDefaults.segmentedColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                            leadingContent = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            trailingContent = if (actionLabel != null) {
                                {
                                    FilledTonalButton(
                                        onClick = {
                                            expanded = false
                                            onAction()
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = actionLabel,
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                            } else null,
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
