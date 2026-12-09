package com.callator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapCalls
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callator.telecom.ActiveCallState
import com.callator.telecom.CallUiStatus

private data class CallControlTileSpec(
    val icon: ImageVector,
    val label: String,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val holdToActivate: Boolean = false,
    val activeContainerColor: Color? = null,
    val activeContentColor: Color? = null,
    val onClick: () -> Unit = {},
    val onHoldChanged: ((Boolean) -> Unit)? = null,
)

/**
 * Primary phone call screen (Page 0): displays caller identity, timer, optional Add-to-Contact
 * pill for unsaved numbers, conference/swap bar, in-call action tiles (including Bluetooth only
 * when a headset is connected), and the End Call button.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InCallPrimaryPage(
    call: ActiveCallState?,
    elapsedSeconds: Long,
    isTranslating: Boolean,
    isRecording: Boolean,
    onToggleMute: () -> Unit,
    onOpenKeypad: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onToggleBluetooth: () -> Unit,
    onToggleHold: () -> Unit,
    onOpenAddCall: () -> Unit,
    onMergeCalls: () -> Unit,
    onSwapCalls: () -> Unit,
    onToggleTranslate: () -> Unit,
    onToggleRecord: () -> Unit,
    onSendMessage: () -> Unit,
    onAddToContacts: () -> Unit,
    onSetLowSignal: (Boolean) -> Unit,
    onHangup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(Unit) {
        onDispose { onSetLowSignal(false) }
    }
    val displayName = call?.callerName?.takeIf { it.isNotBlank() }
        ?: call?.phoneNumber?.takeIf { it.isNotBlank() }
        ?: "Call Ended"
    val secondaryNumber = call?.phoneNumber?.takeIf {
        it.isNotBlank() && (it != displayName)
    }
    val showAddToContacts = (call != null) &&
        !call.isKnownContact &&
        !call.isConference &&
        call.phoneNumber.isNotBlank() &&
        (call.phoneNumber != "Unknown") &&
        (call.status != CallUiStatus.DISCONNECTED)
    val canMessage = (call != null) &&
        !call.isConference &&
        call.phoneNumber.isNotBlank() &&
        (call.phoneNumber != "Unknown")

    val initials = remember(call?.callerName) {
        call?.callerName
            ?.trim()
            ?.split(Regex("\\s+"))
            ?.asSequence()
            ?.filter { it.isNotEmpty() }
            ?.take(2)
            ?.mapNotNull { it.firstOrNull()?.uppercaseChar() }
            ?.joinToString("")
            .orEmpty()
    }

    val statusText = when {
        call == null -> "Disconnected"
        call.isConference && (call.status == CallUiStatus.ACTIVE) ->
            "Conference · ${call.conferenceParticipantCount} calls · ${formatCallDuration(elapsedSeconds)}"
        call.status == CallUiStatus.ACTIVE -> formatCallDuration(elapsedSeconds)
        call.status == CallUiStatus.DIALING -> "Calling..."
        call.status == CallUiStatus.HOLDING -> "On Hold"
        call.status == CallUiStatus.RINGING -> "Incoming Call"
        else -> "Disconnected"
    }

    val isMuted = call?.isMuted == true
    val isSpeakerOn = call?.isSpeakerOn == true
    val isOnHold = call?.isOnHold == true
    val canHold = (call?.canHold == true) || isOnHold
    val isBluetoothAvailable = call?.isBluetoothAvailable == true
    val isBluetoothOn = call?.isBluetoothOn == true
    val canMerge = call?.canMergeCalls == true
    val isLowSignalActive = call?.isLowSignalActive == true
    val canLowSignal = (call != null) && (call.status != CallUiStatus.DISCONNECTED)
    val bluetoothLabel = call?.bluetoothDeviceName
        ?.takeIf { it.isNotBlank() && (it.length <= 12) }
        ?: "Bluetooth"

    val muteTile = CallControlTileSpec(
        icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
        label = if (isMuted) "Unmute" else "Mute",
        active = isMuted,
        onClick = onToggleMute,
    )
    val keypadTile = CallControlTileSpec(
        icon = Icons.Default.Dialpad,
        label = "Keypad",
        onClick = onOpenKeypad,
    )
    val speakerTile = CallControlTileSpec(
        icon = Icons.AutoMirrored.Filled.VolumeUp,
        label = "Speaker",
        active = isSpeakerOn,
        onClick = onToggleSpeaker,
    )
    val bluetoothTile = CallControlTileSpec(
        icon = Icons.Default.Bluetooth,
        label = bluetoothLabel,
        active = isBluetoothOn,
        activeContainerColor = Color(0xFF2563EB),
        activeContentColor = Color.White,
        onClick = onToggleBluetooth,
    )
    val holdTile = CallControlTileSpec(
        icon = if (isOnHold) Icons.Default.PlayArrow else Icons.Default.Pause,
        label = if (isOnHold) "Resume" else "Hold",
        active = isOnHold,
        enabled = canHold,
        onClick = onToggleHold,
    )
    val addOrMergeTile = if (canMerge) {
        CallControlTileSpec(
            icon = Icons.AutoMirrored.Filled.CallMerge,
            label = "Merge",
            active = true,
            activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
            activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            onClick = onMergeCalls,
        )
    } else {
        CallControlTileSpec(
            icon = Icons.Default.AddIcCall,
            label = "Add call",
            onClick = onOpenAddCall,
        )
    }
    val translateTile = CallControlTileSpec(
        icon = Icons.Default.Translate,
        label = "Translate",
        active = isTranslating,
        activeContainerColor = MaterialTheme.colorScheme.primary,
        activeContentColor = MaterialTheme.colorScheme.onPrimary,
        onClick = onToggleTranslate,
    )
    val recordTile = CallControlTileSpec(
        icon = if (isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
        label = if (isRecording) "Stop rec" else "Record",
        active = isRecording,
        activeContainerColor = Color(0xFFDC2626),
        activeContentColor = Color.White,
        onClick = onToggleRecord,
    )
    val messageTile = CallControlTileSpec(
        icon = Icons.AutoMirrored.Filled.Message,
        label = "Message",
        enabled = canMessage,
        onClick = onSendMessage,
    )
    val lowSignalTile = CallControlTileSpec(
        icon = Icons.Default.SignalCellularOff,
        label = "Low signal",
        active = isLowSignalActive,
        enabled = canLowSignal,
        holdToActivate = true,
        activeContainerColor = Color(0xFFF59E0B),
        activeContentColor = Color.Black,
        onHoldChanged = onSetLowSignal,
    )

    val tileRows = if (isBluetoothAvailable) {
        listOf(
            listOf(muteTile, speakerTile, bluetoothTile),
            listOf(keypadTile, holdTile, addOrMergeTile),
            listOf(translateTile, recordTile, messageTile, lowSignalTile),
        )
    } else {
        listOf(
            listOf(muteTile, keypadTile, speakerTile),
            listOf(holdTile, addOrMergeTile, translateTile),
            listOf(recordTile, messageTile, lowSignalTile),
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Secondary / Held Call Banner when adding or swapping calls
        if (!call?.secondaryCallLabel.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = buildString {
                            append(
                                if (call.secondaryCallStatus == CallUiStatus.HOLDING) {
                                    "On hold: "
                                } else {
                                    "Other call: "
                                },
                            )
                            append(call.secondaryCallLabel)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (call.canSwapCalls) {
                        Surface(
                            onClick = onSwapCalls,
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SwapCalls,
                                    contentDescription = "Swap calls",
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "Swap",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    if (canMerge) {
                        Surface(
                            onClick = onOpenAddCall,
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = "+ Call",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.30f))
        Spacer(modifier = Modifier.height(8.dp))

        // Caller Identity & Timer Hero
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                color = if (isOnHold) {
                    Color(0xFFF59E0B).copy(alpha = 0.2f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                shape = RoundedCornerShape(50),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = if (isOnHold) {
                            Color(0xFFFBBF24)
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    if (isRecording) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFDC2626)),
                        )
                    }
                    if (isTranslating) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF22C55E)),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(72.dp),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                    when {
                        call?.isConference == true -> Icon(
                            imageVector = Icons.Default.Group,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(34.dp),
                        )
                        initials.isNotEmpty() -> Text(
                            text = initials,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        else -> Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = displayName,
                style = MaterialTheme.typography.headlineMediumEmphasized,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp),
            )

            if (secondaryNumber != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = secondaryNumber,
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (showAddToContacts) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    onClick = onAddToContacts,
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PersonAdd,
                            contentDescription = "Add to contacts",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Add to contacts",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.34f))
        Spacer(modifier = Modifier.height(12.dp))

        // Control Grid Card (One UI style circular tiles)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                tileRows.forEach { rowTiles ->
                    val buttonSize = if (rowTiles.size >= 4) 52.dp else 56.dp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.Top,
                    ) {
                        rowTiles.forEach { spec ->
                            CallActionGridButton(
                                spec = spec,
                                buttonSize = buttonSize,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Prominent End Call Button
        Button(
            onClick = onHangup,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFDC2626),
                contentColor = Color.White,
            ),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(width = 76.dp, height = 62.dp),
        ) {
            Icon(
                imageVector = Icons.Default.CallEnd,
                contentDescription = "End Call",
                modifier = Modifier.size(30.dp),
            )
        }

        Spacer(modifier = Modifier.weight(0.36f))
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun CallActionGridButton(
    spec: CallControlTileSpec,
    buttonSize: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val containerColor = when {
        !spec.enabled -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.35f)
        spec.active -> spec.activeContainerColor ?: MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        !spec.enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        spec.active -> spec.activeContentColor ?: MaterialTheme.colorScheme.surface
        else -> MaterialTheme.colorScheme.onSurface
    }
    val labelColor = when {
        !spec.enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        spec.active && (spec.activeContainerColor != null) -> spec.activeContainerColor
        else -> MaterialTheme.colorScheme.onSurface
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (spec.holdToActivate && (spec.onHoldChanged != null)) {
            Surface(
                shape = CircleShape,
                color = containerColor,
                contentColor = contentColor,
                modifier = Modifier
                    .size(buttonSize)
                    .pointerInput(spec.enabled) {
                        if (!spec.enabled) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            spec.onHoldChanged.invoke(true)
                            waitForUpOrCancellation()
                            spec.onHoldChanged.invoke(false)
                        }
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = spec.icon,
                        contentDescription = "${spec.label} (hold to activate)",
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        } else {
            Surface(
                onClick = spec.onClick,
                enabled = spec.enabled,
                shape = CircleShape,
                color = containerColor,
                contentColor = contentColor,
                modifier = Modifier.size(buttonSize),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = spec.icon,
                        contentDescription = spec.label,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
        Text(
            text = spec.label,
            style = MaterialTheme.typography.labelSmall,
            color = labelColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
