package com.callator.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.data.AiContextProfile
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallAudioSourceOption
import com.callator.data.CallIntentionPreset
import com.callator.network.ConnectionPhase
import com.callator.network.Gemma4ModelStatus
import com.callator.network.ReplySuggestion
import com.callator.service.CaptionEntry
import com.callator.service.SuggestionTurnGroup
import com.callator.telecom.ActiveCallState
import com.callator.telecom.CallUiStatus
import kotlin.math.abs

internal const val DEFAULT_SPLIT_RATIO = 0.5f
internal const val MIN_SPLIT_RATIO = 0.22f
internal const val MAX_SPLIT_RATIO = 0.78f
internal const val EXPANDED_BOTTOM_SPLIT_RATIO = 0.30f
internal const val EXPANDED_TOP_SPLIT_RATIO = 0.70f
internal const val CENTER_SNAP_THRESHOLD = 0.035f

internal fun clampSplitRatio(ratio: Float): Float =
    ratio.coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)

internal fun snapSplitRatioIfNearCenter(ratio: Float): Float {
    val clamped = clampSplitRatio(ratio)
    return if (abs(clamped - DEFAULT_SPLIT_RATIO) <= CENTER_SNAP_THRESHOLD) {
        DEFAULT_SPLIT_RATIO
    } else {
        clamped
    }
}

internal fun nextSplitRatioOnTap(currentRatio: Float): Float = when {
    currentRatio in 0.45f..0.55f -> EXPANDED_BOTTOM_SPLIT_RATIO
    currentRatio < 0.45f -> EXPANDED_TOP_SPLIT_RATIO
    else -> DEFAULT_SPLIT_RATIO
}

/**
 * Secondary in-call screen (Page 1, reached by swiping left): maximizes screen height for the
 * Live Translation container and AI Reply Suggestion container only.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun InCallTranslateAiPage(
    call: ActiveCallState?,
    isTranslating: Boolean,
    phase: ConnectionPhase,
    statusNote: String?,
    errorMessage: String?,
    audioWarning: String?,
    captions: List<CaptionEntry>,
    showOriginalSpeech: Boolean,
    localTtsPlaybackEnabled: Boolean,
    currentAudioSource: CallAudioSourceOption,
    usesGemma4: Boolean,
    gemma4Status: Gemma4ModelStatus,
    suggestions: List<ReplySuggestion>,
    suggestionHistory: List<SuggestionTurnGroup>,
    isSuggesting: Boolean,
    suggestionError: String?,
    aiSuggestionsEnabled: Boolean,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onClearIntention: () -> Unit,
    onOpenIntentionSheet: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: () -> Unit,
    onToggleTranslate: () -> Unit,
    onSwitchToVoiceCallAndRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(captions.size, captions.lastOrNull()?.translatedEnglish) {
        if (captions.isNotEmpty()) {
            listState.animateScrollToItem(captions.lastIndex)
        }
    }

    val gemmaLoadingOrNotReady = usesGemma4 &&
        (gemma4Status !is Gemma4ModelStatus.WarmReady) &&
        (gemma4Status !is Gemma4ModelStatus.Error)
    val gemmaActivelyLoading = usesGemma4 &&
        ((gemma4Status is Gemma4ModelStatus.Initializing) || (gemma4Status is Gemma4ModelStatus.Transferring))
    val gemmaLoaded = usesGemma4 && (gemma4Status is Gemma4ModelStatus.WarmReady)

    val orangeBadgeBg = Color(0xFFF59E0B).copy(alpha = 0.20f)
    val orangeBadgeFg = Color(0xFFFBBF24)

    val badgeContainer by animateColorAsState(
        targetValue = when {
            phase == ConnectionPhase.READY && !gemmaActivelyLoading -> MaterialTheme.colorScheme.primaryContainer
            phase == ConnectionPhase.ERROR || (usesGemma4 && (gemma4Status is Gemma4ModelStatus.Error)) ->
                MaterialTheme.colorScheme.errorContainer
            phase == ConnectionPhase.CONNECTING || gemmaLoadingOrNotReady -> orangeBadgeBg
            phase == ConnectionPhase.DISCONNECTED && gemmaLoaded -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHighest
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "translate_page_badge_bg",
    )
    val badgeContent by animateColorAsState(
        targetValue = when {
            phase == ConnectionPhase.READY && !gemmaActivelyLoading -> MaterialTheme.colorScheme.onPrimaryContainer
            phase == ConnectionPhase.ERROR || (usesGemma4 && (gemma4Status is Gemma4ModelStatus.Error)) ->
                MaterialTheme.colorScheme.onErrorContainer
            phase == ConnectionPhase.CONNECTING || gemmaLoadingOrNotReady -> orangeBadgeFg
            phase == ConnectionPhase.DISCONNECTED && gemmaLoaded -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "translate_page_badge_fg",
    )

    var splitRatio by remember { mutableFloatStateOf(DEFAULT_SPLIT_RATIO) }
    var isDraggingDivider by remember { mutableStateOf(false) }
    var containerHeightPx by remember { mutableFloatStateOf(0f) }
    val dividerHeightDp = 24.dp
    val dividerHeightPx = with(LocalDensity.current) { dividerHeightDp.toPx() }
    val haptic = LocalHapticFeedback.current

    val animatedSplitRatio by animateFloatAsState(
        targetValue = splitRatio,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "translate_ai_split_ratio",
    )
    val effectiveSplitRatio = (if (isDraggingDivider) splitRatio else animatedSplitRatio)
        .coerceIn(MIN_SPLIT_RATIO, MAX_SPLIT_RATIO)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .onSizeChanged { size -> containerHeightPx = size.height.toFloat() },
    ) {
        // 1. Live Translation Container (resizable when AI Reply is enabled)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .weight(if (aiSuggestionsEnabled) effectiveSplitRatio else 1f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Surface(
                        onClick = onToggleTranslate,
                        color = if (isTranslating) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shape = RoundedCornerShape(50),
                        modifier = Modifier.size(34.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Translate,
                                contentDescription = if (isTranslating) "Stop Live Translation" else "Start Live Translation",
                                tint = if (isTranslating) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            onClick = onToggleLocalTtsPlayback,
                            color = if (localTtsPlaybackEnabled) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "Toggle spoken TTS",
                                    tint = if (localTtsPlaybackEnabled) {
                                        MaterialTheme.colorScheme.onTertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (localTtsPlaybackEnabled) "TTS On" else "TTS",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (localTtsPlaybackEnabled) {
                                        MaterialTheme.colorScheme.onTertiaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    softWrap = false,
                                    maxLines = 1,
                                )
                            }
                        }

                        Surface(
                            color = badgeContainer,
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.height(32.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if ((phase == ConnectionPhase.CONNECTING) || gemmaActivelyLoading) {
                                    LoadingIndicator(
                                        color = badgeContent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = when {
                                        gemmaActivelyLoading -> "LOADING GEMMA"
                                        phase == ConnectionPhase.READY -> "LIVE"
                                        phase == ConnectionPhase.CONNECTING -> "CONNECTING"
                                        phase == ConnectionPhase.ERROR ||
                                            (usesGemma4 && (gemma4Status is Gemma4ModelStatus.Error)) -> "ERROR"
                                        gemmaLoaded -> "READY"
                                        gemmaLoadingOrNotReady -> "NOT READY"
                                        else -> "OFF"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeContent,
                                    softWrap = false,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = phase == ConnectionPhase.READY) {
                    Column {
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearWavyProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (!statusNote.isNullOrBlank() && (phase != ConnectionPhase.READY)) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = statusNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = errorMessage,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = onToggleTranslate,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Retry")
                                }
                                if (currentAudioSource == CallAudioSourceOption.VOICE_DOWNLINK) {
                                    FilledTonalButton(
                                        onClick = onSwitchToVoiceCallAndRetry,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("Try VOICE_CALL")
                                    }
                                }
                            }
                        }
                    }
                }

                if (!audioWarning.isNullOrBlank() && errorMessage.isNullOrBlank() && captions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = audioWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.weight(1f),
                            )
                            if (currentAudioSource == CallAudioSourceOption.VOICE_DOWNLINK) {
                                FilledTonalButton(
                                    onClick = onSwitchToVoiceCallAndRetry,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text("Try VOICE_CALL", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (captions.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        ) {
                            Text(
                                text = when {
                                    !audioWarning.isNullOrBlank() ->
                                        audioWarning
                                    phase == ConnectionPhase.CONNECTING ->
                                        "Preparing on-device Italian→English translator..."
                                    isTranslating ->
                                        "Listening to caller..."
                                    call?.status == CallUiStatus.DIALING ->
                                        "Calling... Choose an intention in the dropdown below to prepare your opening."
                                    else ->
                                        "Tap Translate above to start caller-only English captions."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (!audioWarning.isNullOrBlank()) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = TextAlign.Center,
                            )
                            if (!audioWarning.isNullOrBlank() && (currentAudioSource == CallAudioSourceOption.VOICE_DOWNLINK)) {
                                FilledTonalButton(
                                    onClick = onSwitchToVoiceCallAndRetry,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Try VOICE_CALL")
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(captions, key = { (id) -> id }) { (_, translatedEnglish, originalSpeech, isFinal) ->
                            val liveDraft = !isFinal
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = MaterialTheme.shapes.large,
                                border = if (liveDraft) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(
                                        fadeInSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                        placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                                    ),
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                    if (showOriginalSpeech && originalSpeech.isNotBlank()) {
                                        Text(
                                            text = originalSpeech.trim(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                    }
                                    Text(
                                        text = translatedEnglish.ifBlank { "..." }.trim(),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (liveDraft) {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (aiSuggestionsEnabled) {
            ResizableSplitDivider(
                isDragging = isDraggingDivider,
                heightDp = dividerHeightDp,
                onTap = {
                    splitRatio = nextSplitRatioOnTap(splitRatio)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                onDragStart = {
                    isDraggingDivider = true
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                onDragDelta = { dragAmountPx ->
                    val usableHeight = (containerHeightPx - dividerHeightPx).coerceAtLeast(1f)
                    splitRatio = clampSplitRatio(splitRatio + (dragAmountPx / usableHeight))
                },
                onDragEnd = {
                    isDraggingDivider = false
                    val snapped = snapSplitRatioIfNearCenter(splitRatio)
                    if ((snapped == DEFAULT_SPLIT_RATIO) && (splitRatio != DEFAULT_SPLIT_RATIO)) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    splitRatio = snapped
                },
            )
        } else {
            Spacer(modifier = Modifier.height(10.dp))
        }

        // 2. AI Reply Suggestion Container (resizable when enabled)
        AiReplySuggestionCard(
            aiContextProfiles = aiContextProfiles,
            activeProfileId = activeProfileId,
            activeProfileTitle = activeProfileTitle,
            intentionPresets = intentionPresets,
            activeIntention = activeIntention,
            activeIntentionId = activeIntentionId,
            suggestions = suggestions,
            suggestionHistory = suggestionHistory,
            isSuggesting = isSuggesting,
            suggestionError = suggestionError,
            suggestionLanguage = suggestionLanguage,
            suggestionTone = suggestionTone,
            aiSuggestionsEnabled = aiSuggestionsEnabled,
            isTranslating = isTranslating,
            canSuggest = aiSuggestionsEnabled,
            onSelectAiContextProfile = onSelectAiContextProfile,
            onSelectAiSuggestionTone = onSelectAiSuggestionTone,
            onSelectIntentionPreset = onSelectIntentionPreset,
            onClearIntention = onClearIntention,
            onOpenIntentionSheet = onOpenIntentionSheet,
            onRequestSuggestion = onRequestSuggestion,
            onToggleAiSuggestions = onToggleAiSuggestions,
            modifier = if (aiSuggestionsEnabled) {
                Modifier
                    .fillMaxWidth()
                    .weight(1f - effectiveSplitRatio)
            } else {
                Modifier.fillMaxWidth()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ResizableSplitDivider(
    isDragging: Boolean,
    heightDp: androidx.compose.ui.unit.Dp,
    onTap: () -> Unit,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
) {
    val lineColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "split_divider_line_color",
    )
    val pillColor by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "split_divider_pill_color",
    )
    val pillWidth by animateDpAsState(
        targetValue = if (isDragging) 58.dp else 44.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "split_divider_pill_width",
    )
    val pillHeight by animateDpAsState(
        targetValue = if (isDragging) 5.dp else 4.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "split_divider_pill_height",
    )

    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp)
            .semantics {
                contentDescription = "Resize live translation and AI reply panels"
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentOnTap() })
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { currentOnDragStart() },
                    onDragEnd = { currentOnDragEnd() },
                    onDragCancel = { currentOnDragEnd() },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDragDelta(dragAmount)
                    },
                )
            },
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = lineColor,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
        )
        Box(
            modifier = Modifier
                .width(pillWidth)
                .height(pillHeight)
                .clip(CircleShape)
                .background(pillColor),
        )
    }
}

@Composable
internal fun SuggestionItemCard(
    item: ReplySuggestion,
    suggestionLanguage: AiSuggestionLanguage,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when (suggestionLanguage) {
                AiSuggestionLanguage.BILINGUAL_IT_EN -> {
                    Text(
                        text = item.italian.ifBlank { item.english },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (item.english.isNotBlank() && item.italian.isNotBlank()) {
                        Text(
                            text = item.english,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                AiSuggestionLanguage.ITALIAN_ONLY -> {
                    Text(
                        text = item.italian.ifBlank { item.english },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                AiSuggestionLanguage.ENGLISH_ONLY -> {
                    Text(
                        text = item.english.ifBlank { item.italian },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
internal fun AiContextAndToneDropdownChip(
    profiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    selectedTone: AiSuggestionTone,
    onSelectProfile: (String) -> Unit,
    onSelectTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    modifier: Modifier = Modifier,
    intentionPresets: List<CallIntentionPreset> = emptyList(),
    activeIntention: String = "",
    activeIntentionId: String? = null,
    includeIntentionsInDropdown: Boolean = true,
    onClearIntention: () -> Unit = {},
    onOpenIntentionSheet: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(value = false) }
    val activeIntentionLabel = remember(activeIntention, activeIntentionId, intentionPresets) {
        if (activeIntention.isBlank()) {
            null
        } else {
            intentionPresets.firstOrNull {
                (it.id == activeIntentionId) ||
                    it.effectivePrompt.equals(activeIntention, ignoreCase = true)
            }?.title ?: activeIntention.trim().let { raw ->
                if (raw.length > 18) "${raw.take(18)}…" else raw
            }
        }
    }
    val hasActiveIntention = includeIntentionsInDropdown && (activeIntentionLabel != null)
    val chipText = buildString {
        append(activeProfileTitle.ifBlank { "Notes" })
        append(" · ")
        append(activeIntentionLabel ?: selectedTone.chipLabel)
    }

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(50),
            color = if (hasActiveIntention) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.height(32.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(start = 10.dp, end = 8.dp),
            ) {
                if (hasActiveIntention) {
                    Icon(
                        imageVector = Icons.Default.Flag,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = chipText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (hasActiveIntention) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = "Select Call Intention, AI Notes, and Tone",
                    tint = if (hasActiveIntention) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(22.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(min = 252.dp, max = 296.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Reply Tone",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AiSuggestionTone.entries.forEach { tone ->
                        val isSelected = tone == selectedTone
                        Surface(
                            onClick = {
                                expanded = false
                                onSelectTone(tone)
                            },
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = tone.chipLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                if (includeIntentionsInDropdown) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Intention",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (activeIntention.isNotBlank()) {
                                Surface(
                                    onClick = {
                                        expanded = false
                                        onClearIntention()
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                                ) {
                                    Text(
                                        text = "Clear",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    expanded = false
                                    onOpenIntentionSheet()
                                },
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Text(
                                    text = if (activeIntention.isNotBlank()) "Edit" else "Custom",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }

                    val matchesPreset = intentionPresets.any {
                        (it.id == activeIntentionId) ||
                            (activeIntention.isNotBlank() &&
                                it.effectivePrompt.equals(activeIntention, ignoreCase = true))
                    }
                    if (activeIntention.isNotBlank() && !matchesPreset) {
                        CompactDropdownOptionRow(
                            label = activeIntention,
                            selected = true,
                        ) {
                            expanded = false
                            onOpenIntentionSheet()
                        }
                    }

                    intentionPresets.forEach { preset ->
                        val isSelected = (preset.id == activeIntentionId) ||
                            (activeIntention.isNotBlank() &&
                                activeIntention.equals(preset.effectivePrompt, ignoreCase = true))
                        CompactDropdownOptionRow(
                            label = preset.title,
                            selected = isSelected,
                        ) {
                            expanded = false
                            if (isSelected) onClearIntention() else onSelectIntentionPreset(preset)
                        }
                    }
                }

                if (profiles.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                    Text(
                        text = "AI Notes",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                    profiles.forEach { (id, title) ->
                        CompactDropdownOptionRow(
                            label = title,
                            selected = id == activeProfileId,
                        ) {
                            expanded = false
                            onSelectProfile(id)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactDropdownOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            Color.Transparent
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AiReplySuggestionCard(
    aiContextProfiles: List<AiContextProfile>,
    activeProfileId: String,
    activeProfileTitle: String,
    intentionPresets: List<CallIntentionPreset>,
    activeIntention: String,
    activeIntentionId: String?,
    suggestions: List<ReplySuggestion>,
    suggestionHistory: List<SuggestionTurnGroup>,
    isSuggesting: Boolean,
    suggestionError: String?,
    suggestionLanguage: AiSuggestionLanguage,
    suggestionTone: AiSuggestionTone,
    aiSuggestionsEnabled: Boolean,
    isTranslating: Boolean,
    canSuggest: Boolean,
    onSelectAiContextProfile: (String) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectIntentionPreset: (CallIntentionPreset) -> Unit,
    onClearIntention: () -> Unit,
    onOpenIntentionSheet: () -> Unit,
    onRequestSuggestion: () -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val suggestionListState = rememberLazyListState()

    val displayGroups = remember(suggestionHistory, suggestions) {
        if (suggestionHistory.isNotEmpty()) {
            suggestionHistory
        } else if (suggestions.isNotEmpty()) {
            listOf(
                SuggestionTurnGroup(
                    id = "latest",
                    triggerPrompt = "Suggested reply",
                    suggestions = suggestions,
                ),
            )
        } else {
            emptyList()
        }
    }

    LaunchedEffect(
        displayGroups.size,
        displayGroups.lastOrNull()?.suggestions?.size,
        aiSuggestionsEnabled,
    ) {
        if (aiSuggestionsEnabled && displayGroups.isNotEmpty()) {
            suggestionListState.animateScrollToItem(displayGroups.lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (aiSuggestionsEnabled) Modifier.fillMaxSize() else Modifier)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    AiContextAndToneDropdownChip(
                        profiles = aiContextProfiles,
                        activeProfileId = activeProfileId,
                        activeProfileTitle = activeProfileTitle,
                        selectedTone = suggestionTone,
                        intentionPresets = intentionPresets,
                        activeIntention = activeIntention,
                        activeIntentionId = activeIntentionId,
                        includeIntentionsInDropdown = true,
                        onSelectProfile = onSelectAiContextProfile,
                        onSelectTone = onSelectAiSuggestionTone,
                        onSelectIntentionPreset = onSelectIntentionPreset,
                        onClearIntention = onClearIntention,
                        onOpenIntentionSheet = onOpenIntentionSheet,
                    )
                }

                if (aiSuggestionsEnabled) {
                    Surface(
                        onClick = onRequestSuggestion,
                        enabled = canSuggest,
                        shape = CircleShape,
                        color = if (canSuggest) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Generate reply suggestion",
                                tint = if (canSuggest) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                },
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Surface(
                        onClick = { onToggleAiSuggestions(false) },
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }
                } else {
                    Surface(
                        onClick = { onToggleAiSuggestions(true) },
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        ) {
                            Text(
                                text = "Turn On",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (aiSuggestionsEnabled) {
                if (isSuggesting) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LoadingIndicator(modifier = Modifier.size(16.dp))
                        Text(
                            text = if (displayGroups.isEmpty()) "Thinking..." else "Updating...",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (!isSuggesting && (suggestionError != null)) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = suggestionError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                if (displayGroups.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = when {
                                isSuggesting -> "Generating reply ideas..."
                                isTranslating ->
                                    "AI Reply is active — replies for each caller sentence appear here, or tap the refresh icon."
                                else ->
                                    "AI Reply is active — tap the refresh icon or turn on Live Translate."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                } else {
                    LazyColumn(
                        state = suggestionListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(displayGroups, key = { (id) -> id }) { (_, triggerPrompt, groupSuggestions) ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = when {
                                        (triggerPrompt == "Call opening") ||
                                            triggerPrompt.startsWith("Opening · ") ->
                                            triggerPrompt
                                        else -> "Caller: \"$triggerPrompt\""
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                groupSuggestions.forEach { item ->
                                    SuggestionItemCard(
                                        item = item,
                                        suggestionLanguage = suggestionLanguage,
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

internal fun formatCallDuration(totalSeconds: Long): String {
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}
