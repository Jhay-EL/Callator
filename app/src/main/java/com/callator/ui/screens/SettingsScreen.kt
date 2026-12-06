package com.callator.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.AppSettings
import com.callator.data.CallAudioSourceOption
import com.callator.data.LiveTranslationEngine
import com.callator.data.RingtoneMode
import com.callator.network.OnDeviceAiStatus
import com.callator.network.OnDeviceLocalStatus

enum class SettingsPage(
    val title: String,
    val subtitle: String? = null
) {
    Root(title = "Settings"),
    Translation(
        title = "Live Translation",
        subtitle = "On-device engine & call context"
    ),
    Ringtone(
        title = "Call Ringtone",
        subtitle = "Incoming call sound & vibration"
    ),
    AiSuggestions(
        title = "AI Reply Suggestions",
        subtitle = "Tone, language, engine & on-device model"
    ),
    AudioSource(
        title = "Audio Capture",
        subtitle = "Shizuku call audio source"
    )
}

@Composable
fun SettingsScreen(
    currentPage: SettingsPage,
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    isRingtonePreviewPlaying: Boolean,
    onNavigate: (SettingsPage) -> Unit,
    onSelectTranslationEngine: (LiveTranslationEngine) -> Unit,
    onToggleUseAiNotesForTranslation: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: (Boolean) -> Unit,
    onPrepareOnDeviceLocalTranslation: () -> Unit,
    onSelectRingtoneMode: (RingtoneMode) -> Unit,
    onPickCustomRingtone: () -> Unit,
    onToggleRingtonePreview: () -> Unit,
    onStopRingtonePreview: () -> Unit,
    onToggleVibrateOnRing: (Boolean) -> Unit,
    onSelectAudioSource: (CallAudioSourceOption) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleAutoRecord: (Boolean) -> Unit,
    onToggleShowOriginal: (Boolean) -> Unit,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onSelectAiSuggestionLanguage: (AiSuggestionLanguage) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectAiSuggestionEngine: (AiSuggestionEngine) -> Unit,
    onPrepareOnDeviceAi: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedContent(
        targetState = currentPage,
        transitionSpec = {
            val forward = targetState != SettingsPage.Root
            val duration = 220
            if (forward) {
                (slideInHorizontally(tween(duration)) { it / 5 } + fadeIn(tween(duration))) togetherWith
                    (slideOutHorizontally(tween(duration)) { -it / 8 } + fadeOut(tween(duration / 2)))
            } else {
                (slideInHorizontally(tween(duration)) { -it / 5 } + fadeIn(tween(duration))) togetherWith
                    (slideOutHorizontally(tween(duration)) { it / 8 } + fadeOut(tween(duration / 2)))
            }
        },
        label = "settings_subpage_transition",
        modifier = modifier.fillMaxSize()
    ) { page ->
        when (page) {
            SettingsPage.Root -> SettingsRootPage(
                settings = settings,
                onDeviceStatus = onDeviceStatus,
                onDeviceLocalStatus = onDeviceLocalStatus,
                onNavigate = onNavigate,
                onToggleAutoStart = onToggleAutoStart,
                onToggleShowOriginal = onToggleShowOriginal,
                onToggleAutoRecord = onToggleAutoRecord
            )

            SettingsPage.Translation -> TranslationSubPage(
                settings = settings,
                onDeviceLocalStatus = onDeviceLocalStatus,
                onSelectTranslationEngine = onSelectTranslationEngine,
                onToggleUseAiNotesForTranslation = onToggleUseAiNotesForTranslation,
                onToggleLocalTtsPlayback = onToggleLocalTtsPlayback,
                onPrepareOnDeviceLocalTranslation = onPrepareOnDeviceLocalTranslation
            )

            SettingsPage.Ringtone -> RingtoneSubPage(
                settings = settings,
                isPreviewPlaying = isRingtonePreviewPlaying,
                onSelectRingtoneMode = onSelectRingtoneMode,
                onPickCustomRingtone = onPickCustomRingtone,
                onTogglePreview = onToggleRingtonePreview,
                onStopPreview = onStopRingtonePreview,
                onToggleVibrateOnRing = onToggleVibrateOnRing
            )

            SettingsPage.AiSuggestions -> AiSuggestionsSubPage(
                settings = settings,
                onDeviceStatus = onDeviceStatus,
                onToggleAiSuggestions = onToggleAiSuggestions,
                onSelectAiSuggestionLanguage = onSelectAiSuggestionLanguage,
                onSelectAiSuggestionTone = onSelectAiSuggestionTone,
                onSelectAiSuggestionEngine = onSelectAiSuggestionEngine,
                onPrepareOnDeviceAi = onPrepareOnDeviceAi
            )

            SettingsPage.AudioSource -> AudioSourceSubPage(
                selectedSource = settings.audioSourceOption,
                onSelectAudioSource = onSelectAudioSource
            )
        }
    }
}

@Composable
private fun SettingsRootPage(
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    onNavigate: (SettingsPage) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleShowOriginal: (Boolean) -> Unit,
    onToggleAutoRecord: (Boolean) -> Unit
) {
    val translationSummary = if (onDeviceLocalStatus is OnDeviceLocalStatus.Downloading) {
        "${settings.translationEngine.shortLabel} · Downloading models..."
    } else {
        settings.translationEngine.shortLabel
    }
    val aiSummary = when {
        !settings.aiSuggestionsEnabled -> "Off"
        onDeviceStatus is OnDeviceAiStatus.Downloading ->
            "${settings.aiSuggestionEngine.shortLabel} · Downloading model..."
        else -> "${settings.aiSuggestionEngine.shortLabel} · ${settings.aiSuggestionTone.chipLabel} · ${settings.aiSuggestionLanguage.shortLabel}"
    }

    val audioSummary = when (settings.audioSourceOption) {
        CallAudioSourceOption.VOICE_DOWNLINK -> "VOICE_DOWNLINK · Caller only"
        CallAudioSourceOption.VOICE_CALL -> "VOICE_CALL · Fallback"
    }

    val ringtoneSummary = buildString {
        append(
            when (settings.ringtoneMode) {
                RingtoneMode.SYSTEM_DEFAULT -> "System Default"
                RingtoneMode.CUSTOM ->
                    settings.customRingtoneTitle.ifBlank { "Custom Ringtone" }
                RingtoneMode.SILENT -> "Silent"
            }
        )
        if (settings.vibrateOnRing) {
            append(" · Vibrate")
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Calls & Translation")

                SettingsNavRow(
                    index = 0,
                    count = 5,
                    icon = Icons.Default.Translate,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Live Translation Engine",
                    subtitle = translationSummary,
                    onClick = { onNavigate(SettingsPage.Translation) }
                )

                SettingsNavRow(
                    index = 1,
                    count = 5,
                    icon = Icons.Default.NotificationsActive,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    title = "Call Ringtone",
                    subtitle = ringtoneSummary,
                    onClick = { onNavigate(SettingsPage.Ringtone) }
                )

                SettingsSwitchRow(
                    index = 2,
                    count = 5,
                    icon = Icons.Default.AutoAwesome,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Auto-translate active calls",
                    subtitle = "Start live translation automatically on answer",
                    checked = settings.autoStartTranslation,
                    onCheckedChange = onToggleAutoStart
                )

                SettingsSwitchRow(
                    index = 3,
                    count = 5,
                    icon = Icons.Default.Subtitles,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    title = "Show original caller speech",
                    subtitle = "Display live caller transcript alongside English",
                    checked = settings.showOriginalSpeech,
                    onCheckedChange = onToggleShowOriginal
                )

                SettingsSwitchRow(
                    index = 4,
                    count = 5,
                    icon = Icons.Default.FiberManualRecord,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = "Auto-record full calls",
                    subtitle = "Save call audio as WAV automatically",
                    checked = settings.autoRecordCalls,
                    onCheckedChange = onToggleAutoRecord
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Intelligence & System")

                SettingsNavRow(
                    index = 0,
                    count = 2,
                    icon = Icons.Default.Assistant,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    title = "AI Reply Suggestions",
                    subtitle = aiSummary,
                    onClick = { onNavigate(SettingsPage.AiSuggestions) }
                )

                SettingsNavRow(
                    index = 1,
                    count = 2,
                    icon = Icons.Default.GraphicEq,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Audio Capture",
                    subtitle = audioSummary,
                    onClick = { onNavigate(SettingsPage.AudioSource) }
                )
            }
        }
    }
}

@Composable
private fun TranslationSubPage(
    settings: AppSettings,
    onDeviceLocalStatus: OnDeviceLocalStatus,
    onSelectTranslationEngine: (LiveTranslationEngine) -> Unit,
    onToggleUseAiNotesForTranslation: (Boolean) -> Unit,
    onToggleLocalTtsPlayback: (Boolean) -> Unit,
    onPrepareOnDeviceLocalTranslation: () -> Unit
) {
    val engines = LiveTranslationEngine.entries

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("On-Device Translation Engine")
                engines.forEachIndexed { index, engine ->
                    SettingsRadioRow(
                        index = index,
                        count = engines.size,
                        title = engine.shortLabel,
                        subtitle = engine.description,
                        selected = settings.translationEngine == engine,
                        enabled = true,
                        onClick = { onSelectTranslationEngine(engine) }
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Voice Output")
                SettingsSwitchRow(
                    index = 0,
                    count = 1,
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    title = "Spoken English Output (Offline TTS)",
                    subtitle = "Optional audio playback of translated caller speech (also toggleable mid-call).",
                    checked = settings.localTtsPlaybackEnabled,
                    onCheckedChange = onToggleLocalTtsPlayback
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Context & Grounding")
                SegmentedListItem(
                    checked = settings.useAiNotesForTranslation,
                    onCheckedChange = onToggleUseAiNotesForTranslation,
                    enabled = true,
                    shapes = ListItemDefaults.segmentedShapes(0, 1),
                    colors = ListItemDefaults.segmentedColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    supportingContent = {
                        Text(
                            text = when (settings.translationEngine) {
                                LiveTranslationEngine.ON_DEVICE_FAST ->
                                    "Applies AI Notes when using Nano Context translation. AI Notes always feed AI Reply Suggestions."
                                LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO ->
                                    "Refines finalized IT→EN translations with your active AI Notes. AI Notes always feed AI Reply Suggestions."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = settings.useAiNotesForTranslation,
                            onCheckedChange = onToggleUseAiNotesForTranslation,
                            enabled = true
                        )
                    }
                ) {
                    Text(
                        text = "Use AI Notes as context",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsSectionHeader("Offline Speech & Translation")
                OnDeviceLocalTranslationStatusCard(
                    status = onDeviceLocalStatus,
                    onAction = onPrepareOnDeviceLocalTranslation
                )
            }
        }
    }
}

@Composable
private fun OnDeviceLocalTranslationStatusCard(
    status: OnDeviceLocalStatus,
    onAction: () -> Unit
) {
    val actionLabel = when (status) {
        is OnDeviceLocalStatus.Downloadable -> "Download"
        is OnDeviceLocalStatus.Ready,
        is OnDeviceLocalStatus.Unavailable,
        is OnDeviceLocalStatus.Downloading,
        is OnDeviceLocalStatus.Error -> "Refresh"
        OnDeviceLocalStatus.Checking -> null
    }
    val progressFraction = if (status is OnDeviceLocalStatus.Downloading) {
        val total = status.totalBytes
        if (total != null && total > 0L) {
            (status.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
    } else {
        null
    }
    OnDeviceModelStatusCard(
        title = "Offline Speech & Translation",
        statusText = formatOnDeviceLocalStatus(status),
        isReady = status is OnDeviceLocalStatus.Ready,
        isError = status is OnDeviceLocalStatus.Error || status is OnDeviceLocalStatus.Unavailable,
        actionLabel = actionLabel,
        isDownloadAction = status is OnDeviceLocalStatus.Downloadable,
        isDownloading = status is OnDeviceLocalStatus.Downloading,
        progressFraction = progressFraction,
        onAction = onAction
    )
}

private fun formatOnDeviceLocalStatus(status: OnDeviceLocalStatus): String = when (status) {
    OnDeviceLocalStatus.Checking -> "Checking on-device speech & translation models..."
    is OnDeviceLocalStatus.Ready -> "${status.asrModeLabel} · ${status.translatorLabel}"
    is OnDeviceLocalStatus.Downloadable -> status.summary
    is OnDeviceLocalStatus.Downloading -> {
        val total = status.totalBytes
        if (total != null && total > 0L) {
            val dlMb = status.downloadedBytes / (1024f * 1024f)
            val totalMb = total / (1024f * 1024f)
            "%s (%.1f / %.1f MB)".format(status.summary, dlMb, totalMb)
        } else {
            status.summary
        }
    }
    is OnDeviceLocalStatus.Unavailable -> status.reason
    is OnDeviceLocalStatus.Error -> status.message
}

@Composable
private fun RingtoneSubPage(
    settings: AppSettings,
    isPreviewPlaying: Boolean,
    onSelectRingtoneMode: (RingtoneMode) -> Unit,
    onPickCustomRingtone: () -> Unit,
    onTogglePreview: () -> Unit,
    onStopPreview: () -> Unit,
    onToggleVibrateOnRing: (Boolean) -> Unit
) {
    DisposableEffect(Unit) {
        onDispose { onStopPreview() }
    }

    val modes = RingtoneMode.entries
    val canPreview = settings.ringtoneMode != RingtoneMode.SILENT

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Ringtone Sound")
                modes.forEachIndexed { index, mode ->
                    val subtitle = if (
                        mode == RingtoneMode.CUSTOM &&
                        settings.customRingtoneTitle.isNotBlank()
                    ) {
                        "Selected: ${settings.customRingtoneTitle}"
                    } else {
                        mode.description
                    }
                    SettingsRadioRow(
                        index = index,
                        count = modes.size,
                        title = mode.shortLabel,
                        subtitle = subtitle,
                        selected = settings.ringtoneMode == mode,
                        enabled = true,
                        onClick = {
                            onStopPreview()
                            if (mode == RingtoneMode.CUSTOM && settings.customRingtoneUri.isBlank()) {
                                onPickCustomRingtone()
                            } else {
                                onSelectRingtoneMode(mode)
                            }
                        }
                    )
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            onStopPreview()
                            onPickCustomRingtone()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Pick Ringtone")
                    }

                    FilledTonalButton(
                        onClick = onTogglePreview,
                        enabled = canPreview,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isPreviewPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isPreviewPlaying) "Stop" else "Preview")
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Vibration")
                SettingsSwitchRow(
                    index = 0,
                    count = 1,
                    icon = Icons.Default.Vibration,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "Vibrate on incoming call",
                    subtitle = "Vibrate along with ringtone when ringer is not silent",
                    checked = settings.vibrateOnRing,
                    onCheckedChange = onToggleVibrateOnRing
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AiSuggestionsSubPage(
    settings: AppSettings,
    onDeviceStatus: OnDeviceAiStatus,
    onToggleAiSuggestions: (Boolean) -> Unit,
    onSelectAiSuggestionLanguage: (AiSuggestionLanguage) -> Unit,
    onSelectAiSuggestionTone: (AiSuggestionTone) -> Unit,
    onSelectAiSuggestionEngine: (AiSuggestionEngine) -> Unit,
    onPrepareOnDeviceAi: () -> Unit
) {
    val bannerColor by animateColorAsState(
        targetValue = if (settings.aiSuggestionsEnabled) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "ai_suggestions_banner_color"
    )
    val bannerContentColor = if (settings.aiSuggestionsEnabled) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Surface(
                color = bannerColor,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAiSuggestions(!settings.aiSuggestionsEnabled) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Use AI reply suggestions",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = bannerContentColor
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Draft live reply ideas from your AI Notes during calls",
                            style = MaterialTheme.typography.bodySmall,
                            color = bannerContentColor.copy(alpha = 0.8f)
                        )
                    }
                    Switch(
                        checked = settings.aiSuggestionsEnabled,
                        onCheckedChange = onToggleAiSuggestions
                    )
                }
            }
        }

        item {
            val tones = AiSuggestionTone.entries
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Reply Tone")
                tones.forEachIndexed { index, tone ->
                    SettingsRadioRow(
                        index = index,
                        count = tones.size,
                        title = tone.shortLabel,
                        subtitle = tone.description,
                        selected = settings.aiSuggestionTone == tone,
                        enabled = settings.aiSuggestionsEnabled,
                        onClick = { onSelectAiSuggestionTone(tone) }
                    )
                }
            }
        }

        item {
            val languages = AiSuggestionLanguage.entries
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Suggestion Language")
                languages.forEachIndexed { index, language ->
                    SettingsRadioRow(
                        index = index,
                        count = languages.size,
                        title = language.shortLabel,
                        subtitle = language.description,
                        selected = settings.aiSuggestionLanguage == language,
                        enabled = settings.aiSuggestionsEnabled,
                        onClick = { onSelectAiSuggestionLanguage(language) }
                    )
                }
            }
        }

        item {
            val engines = AiSuggestionEngine.entries
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Reply Engine")
                engines.forEachIndexed { index, engine ->
                    SettingsRadioRow(
                        index = index,
                        count = engines.size,
                        title = engine.shortLabel,
                        subtitle = engine.description,
                        selected = settings.aiSuggestionEngine == engine,
                        enabled = settings.aiSuggestionsEnabled,
                        onClick = { onSelectAiSuggestionEngine(engine) }
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsSectionHeader("On-Device Model")
                OnDeviceAiStatusCard(
                    onDeviceStatus = onDeviceStatus,
                    onPrepareOnDeviceAi = onPrepareOnDeviceAi
                )
            }
        }
    }
}

@Composable
private fun OnDeviceAiStatusCard(
    onDeviceStatus: OnDeviceAiStatus,
    onPrepareOnDeviceAi: () -> Unit
) {
    val actionLabel = when (onDeviceStatus) {
        OnDeviceAiStatus.Downloadable -> "Download"
        OnDeviceAiStatus.Available,
        OnDeviceAiStatus.Unavailable,
        is OnDeviceAiStatus.Downloading,
        is OnDeviceAiStatus.Error -> "Refresh"
        OnDeviceAiStatus.Checking -> null
    }
    val progressFraction = if (onDeviceStatus is OnDeviceAiStatus.Downloading) {
        val total = onDeviceStatus.totalBytes
        if (total != null && total > 0L) {
            (onDeviceStatus.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
    } else {
        null
    }
    OnDeviceModelStatusCard(
        title = "Gemini Nano (AICore)",
        statusText = formatOnDeviceStatus(onDeviceStatus),
        isReady = onDeviceStatus is OnDeviceAiStatus.Available,
        isError = onDeviceStatus is OnDeviceAiStatus.Error,
        actionLabel = actionLabel,
        isDownloadAction = onDeviceStatus is OnDeviceAiStatus.Downloadable,
        isDownloading = onDeviceStatus is OnDeviceAiStatus.Downloading,
        progressFraction = progressFraction,
        onAction = onPrepareOnDeviceAi
    )
}

@Composable
private fun OnDeviceModelStatusCard(
    title: String,
    statusText: String,
    isReady: Boolean,
    isError: Boolean,
    actionLabel: String?,
    isDownloadAction: Boolean,
    isDownloading: Boolean,
    progressFraction: Float?,
    onAction: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        tint = if (isReady) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }

                if (actionLabel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onAction,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = if (isDownloadAction) {
                                Icons.Default.Download
                            } else {
                                Icons.Default.Refresh
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (isDownloading) {
                if (progressFraction != null) {
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

private fun formatOnDeviceStatus(status: OnDeviceAiStatus): String = when (status) {
    OnDeviceAiStatus.Checking -> "Checking device availability..."
    OnDeviceAiStatus.Available -> "Ready on device"
    OnDeviceAiStatus.Downloadable -> "Available to download"
    is OnDeviceAiStatus.Downloading -> {
        val downloadedMb = status.downloadedBytes / (1024f * 1024f)
        val total = status.totalBytes
        when {
            status.downloadedBytes == 0L && status.waitingForDeviceConstraints ->
                "Queued in AICore (needs unmetered Wi-Fi, no VPN, or charger)."
            total != null && total > 0L -> {
                val totalMb = total / (1024f * 1024f)
                "Downloading (%.1f / %.1f MB)...".format(downloadedMb, totalMb)
            }
            else -> "Downloading (%.1f MB)...".format(downloadedMb)
        }
    }
    OnDeviceAiStatus.Unavailable -> "Unavailable on this device"
    is OnDeviceAiStatus.Error -> status.message
}

@Composable
private fun AudioSourceSubPage(
    selectedSource: CallAudioSourceOption,
    onSelectAudioSource: (CallAudioSourceOption) -> Unit
) {
    val options = CallAudioSourceOption.entries

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                SettingsSectionHeader("Shizuku Capture Source")
                options.forEachIndexed { index, option ->
                    SettingsRadioRow(
                        index = index,
                        count = options.size,
                        title = option.label,
                        subtitle = option.description,
                        selected = selectedSource == option,
                        enabled = true,
                        onClick = { onSelectAudioSource(option) }
                    )
                }
            }
        }

        item {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Callator uses Shizuku to read the remote caller's audio stream without capturing your own microphone. Switch to VOICE_CALL only if live translations stay silent on your device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
    )
}

@Composable
private fun SettingsSwitchRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint
            )
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall
            )
        },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        }
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SettingsNavRow(
    index: Int,
    count: Int,
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint
            )
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor
            )
        },
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun SettingsRadioRow(
    index: Int,
    count: Int,
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    SegmentedListItem(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        leadingContent = {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled
            )
        },
        supportingContent = {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall
            )
        }
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}
